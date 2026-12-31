"""Instrumented R2 access and per-security document caching for the Yahoo job."""

from __future__ import annotations

from collections import Counter
from contextlib import contextmanager
import json
import threading
import time
from typing import Any

import fetch_and_upload as collector

_R2_DOCUMENT_CACHE = threading.local()


class ActivityTimeline:
    """Measure wall-clock intervals with Yahoo and R2 requests active, including overlap."""

    def __init__(self):
        self.lock = threading.Lock()
        self.intervals: list[tuple[str, float, float]] = []

    def record(self, category: str, started: float, ended: float) -> None:
        if ended <= started:
            return
        with self.lock:
            self.intervals.append((category, started, ended))

    def snapshot(self, window_start: float, window_end: float) -> dict[str, float]:
        if window_end < window_start:
            raise ValueError("activity window end precedes start")
        with self.lock:
            intervals = tuple(self.intervals)
        boundaries: dict[float, dict[str, int]] = {}
        for category, started, ended in intervals:
            left = max(window_start, started)
            right = min(window_end, ended)
            if right <= left:
                continue
            boundaries.setdefault(left, {}).setdefault(category, 0)
            boundaries[left][category] += 1
            boundaries.setdefault(right, {}).setdefault(category, 0)
            boundaries[right][category] -= 1

        active: Counter[str] = Counter()
        totals = Counter()
        points = sorted(set(boundaries) | {window_start, window_end})
        for index, point in enumerate(points[:-1]):
            for category, delta in boundaries.get(point, {}).items():
                active[category] += delta
                if active[category] <= 0:
                    active.pop(category, None)
            duration = points[index + 1] - point
            yahoo_active = active.get("yfinance", 0) > 0
            r2_active = active.get("r2", 0) > 0
            if yahoo_active:
                totals["yfinance_active_wall_seconds"] += duration
            if r2_active:
                totals["r2_active_wall_seconds"] += duration
            if yahoo_active and r2_active:
                totals["overlap_wall_seconds"] += duration
            elif yahoo_active:
                totals["yfinance_only_wall_seconds"] += duration
            elif r2_active:
                totals["r2_only_wall_seconds"] += duration
            else:
                totals["other_wall_seconds"] += duration

        return {
            "window_wall_seconds": round(window_end - window_start, 3),
            **{key: round(totals[key], 3) for key in (
                "yfinance_active_wall_seconds", "r2_active_wall_seconds",
                "overlap_wall_seconds", "yfinance_only_wall_seconds",
                "r2_only_wall_seconds", "other_wall_seconds",
            )},
        }


def r2_object_category(key: str) -> str:
    """Group object paths without retaining or publishing individual symbols."""
    parts = key.strip("/").split("/")
    if parts[:3] == ["market", "yfinance", "securities"]:
        return "legacy/securities"
    if "securities" in parts:
        index = parts.index("securities")
        tail = parts[index + 2:]
        if not tail:
            return "securities/other"
        if tail[0] in {"profile.json", "current.json", "sync.json"}:
            return "securities/" + tail[0]
        return "securities/" + "/".join(tail[:2] if tail[0] == "prices" else tail[:1])
    if "archive" in parts:
        index = parts.index("archive")
        return "archive/" + (parts[index + 1] if len(parts) > index + 1 else "other")
    if len(parts) >= 4 and parts[:3] == ["market", "yfinance", "v2"]:
        return parts[3]
    return "other"


class R2Metrics:
    """Thread-safe timings for R2 operations performed by the sync run."""

    def __init__(self):
        self.lock = threading.Lock()
        self.calls: dict[str, int] = {}
        self.seconds: dict[str, float] = {}
        self.activity = ActivityTimeline()
        self.categories: dict[str, Counter[str]] = {}
        self.read_versions: set[tuple[str, str]] = set()

    def record_object(self, operation: str, bucket: str, key: str, success: bool) -> None:
        if not key:
            return
        category = r2_object_category(key)
        with self.lock:
            counts = self.categories.setdefault(category, Counter())
            counts[operation] += 1
            identity = (bucket, key)
            if operation == "get_object" and success:
                if identity in self.read_versions:
                    counts["repeat_get_without_observed_write"] += 1
                self.read_versions.add(identity)
            elif operation in {"put_object", "delete_object"} and success:
                self.read_versions.discard(identity)

    def record(self, operation: str, elapsed: float, *, started: float | None = None,
               ended: float | None = None) -> None:
        with self.lock:
            self.calls[operation] = self.calls.get(operation, 0) + 1
            self.seconds[operation] = self.seconds.get(operation, 0.0) + elapsed
        if started is not None and ended is not None:
            self.activity.record("r2", started, ended)

    def snapshot(self) -> dict[str, Any]:
        with self.lock:
            return {
                "calls": dict(sorted(self.calls.items())),
                "by_object_type": {key: dict(sorted(value.items())) for key, value in sorted(self.categories.items())},
                "seconds": {key: round(value, 3) for key, value in sorted(self.seconds.items())},
            }


class _MeasuredBody:
    def __init__(self, body: Any, metrics: R2Metrics):
        self.body = body
        self.metrics = metrics

    def read(self, *args: Any, **kwargs: Any) -> Any:
        started = time.perf_counter()
        try:
            return self.body.read(*args, **kwargs)
        finally:
            ended = time.perf_counter()
            self.metrics.record("get_body", ended - started, started=started, ended=ended)

    def __getattr__(self, name: str) -> Any:
        return getattr(self.body, name)


class _MeasuredPaginator:
    def __init__(self, paginator: Any, metrics: R2Metrics):
        self.paginator = paginator
        self.metrics = metrics

    def paginate(self, *args: Any, **kwargs: Any):
        pages = iter(self.paginator.paginate(*args, **kwargs))
        while True:
            started = time.perf_counter()
            try:
                page = next(pages)
            except StopIteration:
                return
            except Exception:
                ended = time.perf_counter()
                self.metrics.record("list_objects_v2", ended - started, started=started, ended=ended)
                self.metrics.record_object("list_objects_v2", str(kwargs.get("Bucket", "")), str(kwargs.get("Prefix", "")), False)
                raise
            ended = time.perf_counter()
            self.metrics.record("list_objects_v2", ended - started, started=started, ended=ended)
            self.metrics.record_object("list_objects_v2", str(kwargs.get("Bucket", "")), str(kwargs.get("Prefix", "")), True)
            yield page

    def __getattr__(self, name: str) -> Any:
        return getattr(self.paginator, name)


class MeasuredR2Client:
    """Transparent boto client proxy that records request and body-read time."""

    _MEASURED_METHODS = {"get_object", "put_object", "delete_object", "head_object"}

    def __init__(self, client: Any, metrics: R2Metrics):
        self.client = client
        self.metrics = metrics

    def __getattr__(self, name: str) -> Any:
        if name == "get_paginator":
            return lambda operation: _MeasuredPaginator(self.client.get_paginator(operation), self.metrics)
        if name not in self._MEASURED_METHODS:
            return getattr(self.client, name)

        method = getattr(self.client, name)

        def measured(*args: Any, **kwargs: Any) -> Any:
            started = time.perf_counter()
            success = False
            try:
                response = method(*args, **kwargs)
                success = True
            finally:
                ended = time.perf_counter()
                self.metrics.record(name, ended - started, started=started, ended=ended)
                self.metrics.record_object(name, str(kwargs.get("Bucket", "")), str(kwargs.get("Key", "")), success)
            if name == "get_object" and isinstance(response, dict) and response.get("Body") is not None:
                response = dict(response)
                response["Body"] = _MeasuredBody(response["Body"], self.metrics)
            return response

        return measured


@contextmanager
def r2_document_cache_scope():
    """Reuse a security's R2 documents during one worker task, then release them."""
    previous = getattr(_R2_DOCUMENT_CACHE, "documents", None)
    previous_listed_prefixes = getattr(_R2_DOCUMENT_CACHE, "listed_prefixes", None)
    _R2_DOCUMENT_CACHE.documents = {}
    _R2_DOCUMENT_CACHE.listed_prefixes = set()
    try:
        yield
    finally:
        _R2_DOCUMENT_CACHE.documents = previous
        _R2_DOCUMENT_CACHE.listed_prefixes = previous_listed_prefixes


def read_object(client: Any, bucket: str, key: str) -> bytes | None:
    cache = getattr(_R2_DOCUMENT_CACHE, "documents", None)
    cache_key = (bucket, key)
    if cache is not None and cache_key in cache:
        return cache[cache_key]
    raw = collector.read_object(client, bucket, key)
    if cache is not None:
        cache[cache_key] = raw
    return raw


def cache_object(client: Any, bucket: str, key: str, raw: bytes | None) -> None:
    cache = getattr(_R2_DOCUMENT_CACHE, "documents", None)
    if cache is not None:
        cache[(bucket, key)] = raw


def delete_object_if_present(client: Any, bucket: str, key: str) -> bool:
    cache = getattr(_R2_DOCUMENT_CACHE, "documents", None)
    cache_key = (bucket, key)
    if cache is not None and cache_key not in cache:
        if any(
            listed_bucket == bucket and key.startswith(prefix)
            for listed_bucket, prefix in getattr(_R2_DOCUMENT_CACHE, "listed_prefixes", set())
        ):
            return False
    raw = read_object(client, bucket, key)
    if raw is None:
        return False
    client.delete_object(Bucket=bucket, Key=key)
    if cache is not None:
        cache[cache_key] = None
    return True


def read_json(client: Any, bucket: str, key: str) -> dict[str, Any] | None:
    raw = read_object(client, bucket, key)
    if raw is None:
        return None
    value = json.loads(raw)
    if not isinstance(value, dict):
        raise ValueError(f"Expected a JSON object at {key}")
    return value


def put_json_if_changed(client: Any, bucket: str, key: str, value: dict[str, Any]) -> bool:
    previous = read_object(client, bucket, key)
    changed = collector.put_json_if_changed(client, bucket, key, value, previous)
    if changed:
        cache_object(client, bucket, key, collector.json_payload(value))
    return changed


def remember_listed_prefix(bucket: str, prefix: str) -> None:
    """Associate a paginated lookup with the active per-security cache."""
    listed_prefixes = getattr(_R2_DOCUMENT_CACHE, "listed_prefixes", None)
    if listed_prefixes is not None:
        listed_prefixes.add((bucket, prefix))


def list_object_keys(client: Any, bucket: str, prefixes: tuple[str, ...]) -> set[str]:
    keys: set[str] = set()
    paginator = client.get_paginator("list_objects_v2")
    for prefix in prefixes:
        remember_listed_prefix(bucket, prefix)
        for page in paginator.paginate(Bucket=bucket, Prefix=prefix):
            keys.update(
                str(item["Key"])
                for item in page.get("Contents", [])
                if isinstance(item, dict) and item.get("Key")
            )
    return keys
