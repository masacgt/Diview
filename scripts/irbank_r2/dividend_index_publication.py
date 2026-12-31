"""Build and publish IRBANK dividend indexes without switching unverified shards."""

from __future__ import annotations

from collections.abc import Callable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass
import hashlib
import json
import re
from typing import Any


DEFAULT_R2_KEY = "market/yfinance/v2/issuer_dividends/current.json"
DIVIDEND_SHARD_MANIFEST_KEY = "market/yfinance/v2/issuer_dividends/shards/current.json"
DIVIDEND_SHARD_ROOT = "market/yfinance/v2/issuer_dividends/shards"
DIVIDEND_SHARD_PREFIX_LENGTH = 2
SECURITY_CODE_RE = re.compile(r"^[A-Z0-9]{4,5}$")
JSON_CONTENT_TYPE = "application/json; charset=utf-8"
SHARD_CACHE_CONTROL = "public, max-age=300"


def read_r2_document(client: Any, bucket: str, key: str) -> dict[str, Any] | None:
    try:
        raw = client.get_object(Bucket=bucket, Key=key)["Body"].read()
    except Exception as error:
        code = str(getattr(error, "response", {}).get("Error", {}).get("Code", ""))
        if code in {"NoSuchKey", "404", "NotFound"}:
            return None
        raise
    document = json.loads(raw)
    return document if isinstance(document, dict) else None


def json_bytes(document: dict[str, Any]) -> bytes:
    return json.dumps(document, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")


def build_dividend_index_shards(document: dict[str, Any], slot: str) -> tuple[dict[str, bytes], dict[str, Any]]:
    if slot not in {"a", "b"}:
        raise ValueError(f"Invalid issuer-dividend shard slot: {slot}")
    items = document.get("items")
    if not isinstance(items, dict) or not items:
        raise ValueError("Issuer dividend index does not contain a non-empty items{}")

    grouped: dict[str, dict[str, Any]] = {}
    for code, item in items.items():
        normalized = str(code).strip().upper()
        if not SECURITY_CODE_RE.fullmatch(normalized) or not isinstance(item, dict):
            raise ValueError(f"Invalid issuer-dividend index item: {code}")
        prefix = normalized[:DIVIDEND_SHARD_PREFIX_LENGTH]
        if normalized in grouped.get(prefix, {}):
            raise ValueError(f"Duplicate normalized issuer-dividend code: {normalized}")
        grouped.setdefault(prefix, {})[normalized] = item

    shard_payloads = {
        f"{DIVIDEND_SHARD_ROOT}/{slot}/{prefix}.json": json_bytes({
            "schema_version": 1,
            "prefix": prefix,
            "items": {code: prefix_items[code] for code in sorted(prefix_items)},
        })
        for prefix, prefix_items in sorted(grouped.items())
    }
    manifest = {
        "schema_version": 1,
        "slot": slot,
        "prefix_length": DIVIDEND_SHARD_PREFIX_LENGTH,
        "prefixes": sorted(grouped),
        "item_count": sum(len(prefix_items) for prefix_items in grouped.values()),
        "generated_at": document.get("generated_at"),
        "source": document.get("source"),
        "attribution": document.get("attribution"),
    }
    return shard_payloads, manifest


def _put_verified_r2_object(client: Any, bucket: str, key: str, payload: bytes) -> str:
    digest = hashlib.sha256(payload).hexdigest()
    client.put_object(
        Bucket=bucket,
        Key=key,
        Body=payload,
        ContentType=JSON_CONTENT_TYPE,
        CacheControl=SHARD_CACHE_CONTROL,
    )
    saved = client.get_object(Bucket=bucket, Key=key)["Body"].read()
    if hashlib.sha256(saved).hexdigest() != digest:
        raise RuntimeError(f"IRBANK v2 dividend shard read-back mismatch: {key}")
    return digest


def _ensure_verified_inactive_shard(
    client: Any, bucket: str, key: str, payload: bytes, *, reuse_existing: bool,
) -> str:
    """Reuse only a directly verified inactive shard; never trust an old manifest digest.

    A successful GET of identical content and serving metadata replaces the
    PUT+read-back. A missing, changed or wrongly configured object still needs
    the original verified write. On other storage errors stop before activating.
    """
    if reuse_existing:
        try:
            existing = client.get_object(Bucket=bucket, Key=key)
        except Exception as error:
            code = str(getattr(error, "response", {}).get("Error", {}).get("Code", ""))
            if code not in {"NoSuchKey", "404", "NotFound"}:
                raise
        else:
            current_payload = existing["Body"].read()
            if (current_payload == payload
                    and existing.get("ContentType") == JSON_CONTENT_TYPE
                    and existing.get("CacheControl") == SHARD_CACHE_CONTROL
                    and not any(existing.get(name) for name in (
                        "ContentEncoding", "ContentDisposition", "ContentLanguage",
                        "Expires", "WebsiteRedirectLocation", "Metadata",
                    ))):
                return hashlib.sha256(payload).hexdigest()
    return _put_verified_r2_object(client, bucket, key, payload)


def prepare_dividend_index_shards(client: Any, bucket: str, document: dict[str, Any]) -> dict[str, Any]:
    current = read_r2_document(client, bucket, DIVIDEND_SHARD_MANIFEST_KEY)
    active_slot = current.get("slot") if isinstance(current, dict) else None
    next_slot = "b" if active_slot == "a" else "a"
    payloads, manifest = build_dividend_index_shards(document, next_slot)
    digests = {
        key: _ensure_verified_inactive_shard(
            client, bucket, key, payload, reuse_existing=active_slot in ("a", "b"),
        )
        for key, payload in payloads.items()
    }
    manifest["shard_count"] = len(payloads)
    manifest["shards_sha256"] = hashlib.sha256(
        "\n".join(f"{key}:{digests[key]}" for key in sorted(digests)).encode("utf-8")
    ).hexdigest()
    return manifest


def activate_dividend_index_shards(client: Any, bucket: str, manifest: dict[str, Any]) -> str:
    if manifest.get("schema_version") != 1 or manifest.get("slot") not in {"a", "b"}:
        raise ValueError("Invalid issuer-dividend shard manifest")
    payload = json_bytes(manifest)
    return _put_verified_r2_object(client, bucket, DIVIDEND_SHARD_MANIFEST_KEY, payload)


@dataclass(frozen=True)
class DividendIndexPublication:
    etag: str
    shard_manifest: dict[str, Any] | None


@contextmanager
def publish_verified_index(
    client: Any,
    bucket: str,
    key: str,
    document: dict[str, Any],
    payload: bytes,
    digest: str,
    *,
    prepare_shards: Callable[[Any, str, dict[str, Any]], dict[str, Any]],
    activate_shards: Callable[[Any, str, dict[str, Any]], str],
    bump_revision: Callable[[Any, str], Any],
) -> Iterator[DividendIndexPublication]:
    """Verify the index and activate prepared shards before the caller reports success.

    Advance the revision for any attempted canonical index write, even if the
    response is lost. Alternate indexes never touch the active manifest.
    """
    canonical = key == DEFAULT_R2_KEY
    shard_manifest = prepare_shards(client, bucket, document) if canonical else None
    try:
        # A timed-out PUT may have succeeded remotely even without a response.
        response = client.put_object(
            Bucket=bucket,
            Key=key,
            Body=payload,
            ContentType="application/json; charset=utf-8",
            CacheControl="public, max-age=300",
        )
        saved = client.get_object(Bucket=bucket, Key=key)["Body"].read()
        if hashlib.sha256(saved).hexdigest() != digest:
            raise RuntimeError(f"IRBANK v2 dividend read-back mismatch: {key}")
        if shard_manifest is not None:
            activate_shards(client, bucket, shard_manifest)
        yield DividendIndexPublication(str(response.get("ETag") or "").strip('"'), shard_manifest)
    finally:
        if canonical:
            bump_revision(client, bucket)
