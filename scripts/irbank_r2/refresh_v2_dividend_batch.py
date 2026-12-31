"""Refresh IRBANK issuer dividends under a resumable 200-request daily cap."""

from __future__ import annotations

import argparse
from bisect import bisect_left
from datetime import date, datetime, timedelta, timezone
import hashlib
import json
import math
from pathlib import Path
import re
import sys
from typing import Any

import refresh_v2_dividends as refresh
from irbank_universe import dividend_cohort


DEFAULT_R2_KEY = "market/yfinance/v2/issuer_dividends/current.json"
DEFAULT_OUTPUT = Path.home() / ".cache" / "diview-irbank-v2-dividend-batch.json"
MAX_DAILY_REQUESTS = 200
FORECAST_AUDIT_VERSION = 1
JST = timezone(timedelta(hours=9))
FORECAST_RECHECK_DAYS = 7
PRIORITY_BUDGET_DIVISOR = 4
TRANSIENT_FORECAST_REVIEW_REASONS = {
    "candidate_documents_unavailable",
    "newer_candidate_document_missing_before_cached_forecast",
    "newer_candidate_xbrl_missing_before_cached_forecast",
    "dividend_candidate_document_missing",
    "dividend_candidate_xbrl_missing",
}
NEWER_FORECAST_REVIEW_REASONS = TRANSIENT_FORECAST_REVIEW_REASONS - {"candidate_documents_unavailable"} | {
    "unparseable_forecast_or_correction_document",
}
MAX_DISCLOSURE_LIST_PAGES = refresh.MAX_DISCLOSURE_LIST_PAGES
MAX_FORECAST_DOCUMENTS = refresh.MAX_FORECAST_DOCUMENTS
MAX_FORECAST_REQUESTS = MAX_DISCLOSURE_LIST_PAGES + MAX_FORECAST_DOCUMENTS


def parse_time(value: Any) -> datetime | None:
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        parsed = datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        return parsed.astimezone(timezone.utc)
    except ValueError:
        return None


def complete_actual(item: dict[str, Any]) -> bool:
    return item.get("actual_status") == "empty" or (
        item.get("actual_status") == "available" and isinstance(item.get("actual"), dict)
    )


def complete_forecast(item: dict[str, Any]) -> bool:
    return item.get("forecast_status") in ("empty", "unavailable") or (
        item.get("forecast_status") == "available" and isinstance(item.get("forecast"), dict)
    )


def initialize_checked_at(item: dict[str, Any], kind: str, generated_at: Any,
                          now: datetime) -> datetime | None:
    key = f"{kind}_checked_at"
    checked = parse_time(item.get(key))
    if checked is not None:
        return checked

    complete = complete_actual(item) if kind == "actual" else complete_forecast(item)
    if not complete:
        return None

    # Older indexes did not record a per-security fetch time. Use the existing
    # index generation time once, then keep that timestamp on the item.
    reference = parse_time(generated_at)
    if kind == "forecast" and isinstance(item.get("forecast"), dict):
        disclosed_at = parse_time(item["forecast"].get("disclosed_at"))
        if disclosed_at is not None:
            reference = disclosed_at
    reference = reference or now
    item[key] = reference.isoformat().replace("+00:00", "Z")
    return reference


def forecast_period_state(item: dict[str, Any], now: datetime) -> str | None:
    """Distinguish an expired forecast from a record with unusable period metadata."""
    forecast = item.get("forecast")
    if item.get("forecast_status") != "available":
        return None
    if not isinstance(forecast, dict):
        return "invalid"
    raw_end = forecast.get("period_end")
    raw_first = forecast.get("first_period_end")
    needs_first = forecast.get("amount_basis") == "reit_two_period_forecast_including_excess_distributions"
    try:
        end = date.fromisoformat(str(raw_end))
        first = date.fromisoformat(str(raw_first)) if needs_first or raw_first else None
    except ValueError:
        return "invalid"
    if end.isoformat() != raw_end or (first is not None and (first.isoformat() != raw_first or first >= end)):
        return "invalid"
    return "expired" if (first or end) <= now.astimezone(JST).date() else "current"


def newer_forecast_requires_review(item: dict[str, Any]) -> bool:
    evidence = item.get("forecast_audit_evidence")
    reason = evidence.get("reason") if isinstance(evidence, dict) else None
    return (item.get("forecast_resolution") == "review_required"
            and isinstance(reason, str) and reason in NEWER_FORECAST_REVIEW_REASONS)


def forecast_waiting_for_source(item: dict[str, Any]) -> bool:
    evidence = item.get("forecast_audit_evidence")
    reason = evidence.get("reason") if isinstance(evidence, dict) else None
    return newer_forecast_requires_review(item) or item.get("forecast_resolution") == "xbrl_missing" or (
        item.get("forecast_resolution") == "review_required"
        and isinstance(reason, str) and reason in TRANSIENT_FORECAST_REVIEW_REASONS
    )


def is_due(item: dict[str, Any], kind: str, generated_at: Any, now: datetime,
           refresh_days: int) -> bool:
    if item.get(f"{kind}_last_error"):
        return True
    if kind == "forecast" and (
        item.get("forecast_audit_version") != FORECAST_AUDIT_VERSION
        or forecast_period_state(item, now) in ("expired", "invalid")
    ):
        return True
    checked = initialize_checked_at(item, kind, generated_at, now)
    if checked is None:
        return True
    if kind == "forecast" and (
        forecast_waiting_for_source(item)
        or (str(item.get("edinet_code") or "").startswith("G") and item.get("forecast_status") == "empty")
    ):
        refresh_days = min(refresh_days, FORECAST_RECHECK_DAYS)
    return now - checked >= timedelta(days=refresh_days)


def may_retry(item: dict[str, Any], kind: str, now: datetime) -> bool:
    """An outstanding error is still due, but is not retried on the same JST day."""
    attempted = parse_time(item.get(f"{kind}_last_attempt_at"))
    return not item.get(f"{kind}_last_error") or attempted is None or (
        attempted.astimezone(JST).date() < now.astimezone(JST).date()
    )


def priority_codes(items: dict[str, dict[str, Any]], ordered: list[str],
                   generated_at: Any, now: datetime, refresh_days: int,
                   *, forecasts_only: bool) -> list[tuple[str, bool, bool]]:
    # Start with forecasts at their period boundary, then failures, then initial
    # checks. Within each tier, repeated attempts move behind older attempts.
    candidates = []
    for code in ordered:
        item = items[code]
        period_state = forecast_period_state(item, now)
        forecast_retry = bool(item.get("forecast_last_error")) or forecast_waiting_for_source(item)
        forecast_initial = item.get("forecast_audit_version") != FORECAST_AUDIT_VERSION
        forecast_urgent = period_state in ("expired", "invalid") or forecast_retry or forecast_initial
        forecast_due = (forecast_urgent and is_due(item, "forecast", generated_at, now, refresh_days)
                        and may_retry(item, "forecast", now))
        actual_due = (not forecasts_only and is_due(item, "actual", generated_at, now, refresh_days)
                      and may_retry(item, "actual", now))
        actual_retry = actual_due and bool(item.get("actual_last_error"))
        if not forecast_due and not actual_retry:
            continue
        tier = 0 if forecast_due and period_state == "expired" else (
            1 if actual_retry or forecast_retry or period_state == "invalid" else 2
        )
        timestamps = [
            parse_time(item.get(f"{kind}_{field}"))
            for kind in (("forecast",) if forecast_due else ("actual",))
            for field in ("last_attempt_at", "checked_at")
        ]
        last_try = max((value for value in timestamps if value), default=datetime.min.replace(tzinfo=timezone.utc))
        candidates.append((tier, last_try, code, actual_due, forecast_due))
    candidates.sort(key=lambda row: row[:2])
    return [(code, actual_due, forecast_due) for _, _, code, actual_due, forecast_due in candidates]


class PriorityBudget:
    """Reserve most of the existing quota for the regular issuer rotation."""
    def __init__(self, parent: refresh.RequestBudget):
        self.parent = parent
        self.start_used = parent.used
        self.allowance = parent.remaining // PRIORITY_BUDGET_DIVISOR

    @property
    def remaining(self) -> int:
        return min(self.parent.remaining, max(0, self.allowance - self.used))

    @property
    def used(self) -> int:
        return self.parent.used - self.start_used

    def observe_daily_headers(self, headers: Any) -> None:
        self.parent.observe_daily_headers(headers)

    def stop_for_systemic_failure(self, error: refresh.ApiFailure) -> None:
        self.parent.stop_for_systemic_failure(error)

    def ensure_not_stopped(self) -> None:
        self.parent.ensure_not_stopped()

    def consume(self, url: str) -> None:
        if self.parent.systemic_failure:
            raise self.parent.systemic_failure
        if not self.remaining:
            raise refresh.RequestBudgetExceeded("IRBANK priority allowance reached")
        self.parent.consume(url)


def code_order(codes: list[str], next_code: Any) -> list[str]:
    if not codes:
        return []
    start = bisect_left(codes, str(next_code or "").upper()) % len(codes)
    return codes[start:] + codes[:start]


def update_actual(item: dict[str, Any], fetched: dict[str, Any], checked_at: str) -> None:
    for key in ("code", "name", "edinet_code", "actual_status", "actual"):
        if key in fetched:
            item[key] = fetched[key]
    if fetched.get("attribution"):
        item["attribution"] = fetched["attribution"]
    item["actual_checked_at"] = checked_at
    item.pop("actual_last_error", None)
    item.pop("actual_last_attempt_at", None)


def update_forecast(item: dict[str, Any], forecast: dict[str, Any] | None,
                    attribution: dict[str, Any] | None, checked_at: str,
                    audit: dict[str, Any] | None = None) -> None:
    if forecast is None and isinstance(item.get("forecast"), dict):
        # Keep the previous observation for audit, but do not expose it as a
        # current forecast when the latest disclosure cannot be normalized.
        item["previous_forecast"] = item["forecast"]
    item["forecast"] = forecast
    item["forecast_status"] = "available" if forecast else "empty"
    item["forecast_checked_at"] = checked_at
    if attribution:
        item["forecast_attribution"] = attribution
    if audit is not None:
        item["forecast_resolution"] = str(audit.get("resolution") or "review_required")
        item["forecast_audit_version"] = FORECAST_AUDIT_VERSION
        item["forecast_audit_checked_at"] = checked_at
        item["forecast_audit_evidence"] = audit.get("evidence") or {}
        if forecast is None and newer_forecast_requires_review(item):
            # The existing Worker treats empty/not_requested as gaps that may
            # receive a dated issuer supplement. A known unreadable newer
            # disclosure is not such a gap; prevent an older supplement.
            item["forecast_status"] = "unavailable"
    item.pop("forecast_last_error", None)
    item.pop("forecast_last_attempt_at", None)


def record_failure(item: dict[str, Any], kind: str, error: Exception, attempted_at: str) -> None:
    item[f"{kind}_last_attempt_at"] = attempted_at
    item[f"{kind}_last_error"] = f"http_{error.status}" if isinstance(error, refresh.ApiFailure) else type(error).__name__


def classify_batch_failure(error: Exception) -> str:
    if isinstance(error, refresh.ApiFailure):
        return f"api_http_{error.status}"
    if isinstance(error, (TimeoutError, refresh.URLError, OSError)):
        return "transport"
    if isinstance(error, (ValueError, TypeError, KeyError)):
        return "response_or_data"
    return "other"


def record_batch_failure(failure_class_counts: dict[str, int], failure_samples: list[dict[str, Any]],
                         *, code: str, kind: str, error: Exception) -> None:
    category = classify_batch_failure(error)
    exception_type = type(error).__name__
    key = f"{kind}:{category}:{exception_type}"
    failure_class_counts[key] = failure_class_counts.get(key, 0) + 1
    if len(failure_samples) >= 20:
        return
    message = str(error)
    message = re.sub(r"(?i)(https?://[^\s?]+)\?[^\s]+", r"\1?[redacted]", message)
    message = re.sub(r"(?i)(bearer\s+)\S+", r"\1[redacted]", message)
    failure_samples.append({
        "code": code,
        "kind": kind,
        "category": category,
        "http_status": error.status if isinstance(error, refresh.ApiFailure) else None,
        "exception_type": exception_type,
        "message": message[:240],
    })


def count_pending(items: dict[str, dict[str, Any]], codes: list[str], generated_at: Any,
                  now: datetime, refresh_days: int) -> tuple[int, int]:
    pending_actual = 0
    pending_forecast = 0
    for code in codes:
        item = items[code]
        pending_actual += int(is_due(item, "actual", generated_at, now, refresh_days))
        pending_forecast += int(is_due(item, "forecast", generated_at, now, refresh_days))
    return pending_actual, pending_forecast


def publish_index(client: Any, bucket: str, key: str, document: dict[str, Any]) -> tuple[str, str]:
    payload = refresh.json_bytes(document)
    digest = hashlib.sha256(payload).hexdigest()
    index_write_attempted = False
    try:
        shard_manifest = (
            refresh.prepare_dividend_index_shards(client, bucket, document)
            if key == DEFAULT_R2_KEY else None
        )
        # A timed-out PUT may have succeeded remotely even without a response.
        index_write_attempted = True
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
            refresh.activate_dividend_index_shards(client, bucket, shard_manifest)
        return digest, str(response.get("ETag") or "").strip('"')
    finally:
        if index_write_attempted and key == DEFAULT_R2_KEY:
            refresh.bump_financial_revision(client, bucket)


def reconcile_shared_issuer_cohort(
    securities: list[dict[str, Any]], items: dict[str, dict[str, Any]]
) -> tuple[list[dict[str, Any]], list[str]]:
    """Do not rebind historic financials when today's issuer cannot be matched."""
    safe = []
    conflicts = []
    for security in securities:
        code = str(security["code"]).upper()
        item = items.get(code)
        expected = security["edinet_code"]
        if item:
            prior = str(item.get("edinet_code") or "")
            has_history = any(isinstance(item.get(field), dict)
                              for field in ("actual", "forecast", "previous_forecast"))
            known_isin = item.get("isin")
            current_isin = security.get("isin")
            previous_review = item.get("universe_identity_status") in {"conflict", "unverified"}
            if (previous_review or (prior and prior != expected) or (has_history and not prior)
                    or (known_isin and current_isin and known_isin != current_isin)):
                item["universe_identity_status"] = "conflict" if prior else "unverified"
                item["universe_edinet_code"] = expected
                conflicts.append(code)
                continue
            item["universe_identity_status"] = "confirmed"
            item["universe_edinet_code"] = expected
            item["edinet_code"] = expected
            if security.get("isin"):
                item["isin"] = security["isin"]
            if security.get("name"):
                item["name"] = security["name"]
        safe.append(security)
    return safe, conflicts


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog-url", default=refresh.DEFAULT_CATALOG_URL)
    parser.add_argument("--shared-universe-json", type=Path, help="Validated weekly Yahoo/IRBANK source snapshot")
    parser.add_argument("--universe-json", type=Path,
                        help="Local snapshot from fetch_irbank_security_catalog.py")
    parser.add_argument("--allow-partial-universe", action="store_true",
                        help="Process only securities in an incomplete snapshot; coverage remains incomplete")
    parser.add_argument("--forecasts-only", action="store_true",
                        help="Process the supplied IRBANK universe without refreshing annual actuals")
    parser.add_argument("--from-fiscal-year", type=int, default=2024)
    parser.add_argument("--max-api-requests", type=int, default=MAX_DAILY_REQUESTS)
    parser.add_argument("--refresh-days", type=int, default=60)
    parser.add_argument("--target-days", type=int, default=60)
    parser.add_argument("--forecast-codes", default="", help="Refresh only these issuer forecasts without moving the batch cursor")
    parser.add_argument("--input", type=Path, help="Local dividend index for a non-publishing run")
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--publish", action="store_true")
    parser.add_argument("--bucket", default="diview-market-data")
    parser.add_argument("--key", default=DEFAULT_R2_KEY)
    args = parser.parse_args()
    if not 1 <= args.max_api_requests <= MAX_DAILY_REQUESTS:
        raise ValueError(f"--max-api-requests must be between 1 and {MAX_DAILY_REQUESTS}")
    if args.refresh_days < 1:
        raise ValueError("--refresh-days must be at least 1")
    if args.target_days < 1:
        raise ValueError("--target-days must be at least 1")
    if not args.publish and not args.input:
        parser.error("--input is required unless --publish is set")

    if args.shared_universe_json and args.universe_json:
        parser.error("--shared-universe-json and --universe-json are mutually exclusive")
    shared_excluded = 0
    shared_checked_at = None
    issuer_conflicts = []
    universe_complete = True
    universe_next_cursor_present = False
    if args.shared_universe_json:
        universe = json.loads(args.shared_universe_json.read_text(encoding="utf-8"))
        try:
            securities, shared_excluded = dividend_cohort(universe)
        except ValueError as exc:
            print(f"::warning::Shared universe unavailable for dividend processing; index preserved: {exc}")
            return 0
        shared_checked_at = universe.get("fetched_at")
    elif args.universe_json:
        universe = json.loads(args.universe_json.read_text(encoding="utf-8"))
        if not isinstance(universe, dict) or not isinstance(universe.get("securities"), list):
            raise ValueError("Universe JSON does not contain securities[]")
        universe_complete = bool(universe.get("complete")) and not bool(universe.get("next_cursor"))
        universe_next_cursor_present = bool(universe.get("next_cursor"))
        if not universe_complete and not args.allow_partial_universe:
            raise ValueError("IRBANK security universe is incomplete; finish cursor pagination first")
        securities = [row for row in universe["securities"]
                      if isinstance(row, dict) and refresh.SECURITY_CODE_RE.fullmatch(
                          str(row.get("code") or "").upper())]
    else:
        securities = refresh.load_catalog(args.catalog_url)
    securities = sorted(securities, key=lambda row: str(row["code"]).upper())
    codes = [str(row["code"]).upper() for row in securities]
    if not securities:
        raise ValueError("IRBANK catalog is empty; refusing to publish")

    client = refresh.make_r2_client(1) if args.publish else None
    if client:
        existing = refresh.read_r2_document(client, args.bucket, args.key)
        if existing is None:
            raise RuntimeError(f"Refusing to create a partial issuer dividend index: {args.key} is missing")
    else:
        existing = json.loads(args.input.read_text(encoding="utf-8"))
    if not isinstance(existing, dict) or not isinstance(existing.get("items"), dict):
        raise ValueError("Issuer dividend index does not contain items{}")
    if args.shared_universe_json and not args.forecast_codes.strip():
        prior_run = parse_time((existing.get("batch_sync") or {}).get("last_run_at"))
        if prior_run is not None and prior_run.astimezone(JST).date() == datetime.now(JST).date():
            print("IRBANK regular dividend batch already completed this JST day; skipping duplicate rerun.")
            return 0

    items = {
        str(code).upper(): dict(item)
        for code, item in existing["items"].items()
        if isinstance(item, dict)
    }
    if args.shared_universe_json:
        securities, issuer_conflicts = reconcile_shared_issuer_cohort(securities, items)
        codes = [str(row["code"]).upper() for row in securities]
        if not codes:
            print("::warning::No verified issuer identities can be processed; index preserved.")
            return 0
    previous_batch = existing.get("batch_sync") or {}
    cooldown = previous_batch.get("provider_retry_not_before")
    if isinstance(cooldown, int) and cooldown > int(refresh.time.time()):
        print("::warning::IRBANK Retry-After still active; existing dividend index preserved.")
        return 1
    token = refresh.required_env("IRBANK_API_KEY")

    # The usage lookup is counted as one of the daily requests to keep the cap
    # safe even if IRBANK includes this endpoint in its quota.
    usage_budget = refresh.RequestBudget(args.max_api_requests)
    usage = refresh.request_json(f"{refresh.API_BASE}/usage", token, budget=usage_budget)
    try:
        quota_remaining = max(0, int(usage.get("remaining")))
    except (TypeError, ValueError):
        raise ValueError("IRBANK usage response has no valid remaining request count")
    # Count every usage lookup attempt, even if IRBANK treats it as free.
    budget_limit = min(args.max_api_requests, quota_remaining,
                       usage_budget.provider_limit if usage_budget.provider_limit is not None else args.max_api_requests)
    budget = refresh.RequestBudget(budget_limit, used=max(1, usage_budget.used))

    generated_at = existing.get("generated_at")
    for security in securities:
        code = str(security["code"]).upper()
        item = items.setdefault(code, {})
        item.setdefault("code", code)
        item.setdefault("name", str(security.get("name") or code))
        item.setdefault("edinet_code", security.get("edinet_code"))
        if args.shared_universe_json:
            item["universe_identity_status"] = "confirmed"
            item["universe_edinet_code"] = security["edinet_code"]
            item["universe_checked_at"] = shared_checked_at
            if security.get("isin"):
                item["isin"] = security["isin"]
        if "market" in security:
            item["market"] = security.get("market")
        if "industry" in security:
            item["industry"] = security.get("industry")
        if "actual_status" not in item:
            item["actual_status"] = "available" if isinstance(item.get("actual"), dict) else "not_fetched"
        item.setdefault("actual", None)
        if "forecast_status" not in item:
            item["forecast_status"] = "available" if isinstance(item.get("forecast"), dict) else "not_requested"
        item.setdefault("forecast", None)
        # Preserve existing audit evidence from earlier runs without waiting
        # for the next scheduled source check.
        if item["forecast_status"] == "empty" and item["forecast"] is None and newer_forecast_requires_review(item):
            item["forecast_status"] = "unavailable"

    previous_sync = existing.get("batch_sync")
    sync = dict(previous_sync) if isinstance(previous_sync, dict) else {}
    rotating = code_order(codes, sync.get("next_code"))
    if not rotating:
        raise ValueError("IRBANK catalog contains no valid security codes")
    ordered = rotating
    target_codes = list(dict.fromkeys(code.strip().upper() for code in args.forecast_codes.split(",") if code.strip()))
    if target_codes:
        unknown = set(target_codes) - set(codes)
        if unknown:
            raise ValueError(f"Forecast codes missing from IRBANK catalog: {', '.join(sorted(unknown))}")
        ordered = target_codes

    now = datetime.now(timezone.utc)
    now_iso = now.replace(microsecond=0).isoformat().replace("+00:00", "Z")
    attempted_at = now_iso
    failures = 0
    failure_class_counts: dict[str, int] = {}
    failure_samples: list[dict[str, Any]] = []
    actual_updates = 0
    forecast_updates = 0
    forecast_cache_reuses = 0
    touched_codes: set[str] = set()
    actual_attempted: set[str] = set()
    forecast_attempted: set[str] = set()
    first_deferred_code = None
    next_code = ordered[0]
    stopped_for_budget = False
    systemic_failure = None
    security_by_code = {str(row["code"]).upper(): row for row in securities}

    def refresh_actual(code: str, request_budget: refresh.RequestBudget | PriorityBudget) -> bool:
        nonlocal failures, actual_updates, systemic_failure
        security = security_by_code[code]
        item = items[code]
        try:
            _, fetched = refresh.fetch_dividend_record(
                security, token, args.from_fiscal_year, budget=request_budget
            )
            if args.shared_universe_json and fetched.get("edinet_code") != security["edinet_code"]:
                raise ValueError("Fetched dividend identity does not match verified universe")
        except refresh.RequestBudgetExceeded:
            return False
        except Exception as error:
            failures += 1
            record_failure(item, "actual", error, attempted_at)
            record_batch_failure(failure_class_counts, failure_samples,
                                 code=code, kind="actual", error=error)
            actual_attempted.add(code)
            if isinstance(error, refresh.ApiFailure) and error.systemic:
                systemic_failure = error
                budget.stop_for_systemic_failure(error)
                return False
            return True
        update_actual(item, fetched, attempted_at)
        actual_updates += 1
        actual_attempted.add(code)
        return True

    def refresh_forecast(code: str, forecast_budget: refresh.RequestBudget | PriorityBudget) -> bool:
        nonlocal failures, forecast_updates, forecast_cache_reuses, systemic_failure
        item = items[code]
        try:
            forecast_audit: dict[str, Any] = {}
            forecast, attribution = refresh.fetch_latest_forecast(
                code, item.get("actual"), token, budget=forecast_budget, audit=forecast_audit,
                cached_forecast=item.get("forecast"),
                **({"expected_edinet_code": security_by_code[code]["edinet_code"]} if args.shared_universe_json else {}),
            )
            forecast_cache_reuses += int(bool(
                (forecast_audit.get("evidence") or {}).get("cached_document_reused")
            ))
            update_forecast(item, forecast, attribution, attempted_at, forecast_audit)
            forecast_updates += 1
        except refresh.RequestBudgetExceeded:
            # No successful check took place. Let the regular rotation or
            # next run retry rather than publishing a misleading empty result.
            return False
        except Exception as error:
            # Preserve the previous observation on transport/API failures.
            failures += 1
            record_failure(item, "forecast", error, attempted_at)
            record_batch_failure(failure_class_counts, failure_samples,
                                 code=code, kind="forecast", error=error)
            if isinstance(error, refresh.ApiFailure) and error.systemic:
                systemic_failure = error
                budget.stop_for_systemic_failure(error)
                forecast_attempted.add(code)
                return False
        forecast_attempted.add(code)
        return True

    priority_budget = PriorityBudget(budget)
    if not target_codes:
        for code, actual_due, forecast_due in priority_codes(
            items, rotating, generated_at, now, args.refresh_days, forecasts_only=args.forecasts_only,
        ):
            if priority_budget.remaining < int(actual_due) + (MAX_FORECAST_REQUESTS if forecast_due else 0):
                # A one-call actual retry can still use the leftover quota.
                continue
            touched_codes.add(code)
            # Use the newly fetched actual first for split normalization.
            if actual_due and not refresh_actual(code, priority_budget):
                break
            if forecast_due and priority_budget.remaining >= MAX_FORECAST_REQUESTS:
                if not refresh_forecast(code, priority_budget):
                    break

    priority_requests_used = priority_budget.used

    # If the priority pass encountered an account-wide failure, do not advance
    # the regular cursor or make a second provider request.
    for index, code in enumerate(ordered if systemic_failure is None else []):
        item = items[code]
        actual_due = (code not in actual_attempted and not target_codes and not args.forecasts_only
                      and is_due(item, "actual", generated_at, now, args.refresh_days)
                      and may_retry(item, "actual", now))
        forecast_due = code not in forecast_attempted and (
            bool(target_codes) or (is_due(item, "forecast", generated_at, now, args.refresh_days)
                                   and may_retry(item, "forecast", now))
        )
        after_code = ordered[(index + 1) % len(ordered)]
        if not actual_due and not forecast_due:
            next_code = after_code
            continue

        if actual_due and budget.remaining < 1:
            next_code = code
            stopped_for_budget = True
            break

        if actual_due:
            touched_codes.add(code)
            if not refresh_actual(code, budget):
                next_code = code
                stopped_for_budget = True
                break

        # Keep the first deferred forecast as the next cursor. Leftover
        # requests below the forecast reservation can still refresh actuals.
        if forecast_due:
            if budget.remaining < MAX_FORECAST_REQUESTS:
                first_deferred_code = first_deferred_code or code
            else:
                touched_codes.add(code)
                if not refresh_forecast(code, budget):
                    next_code = code
                    stopped_for_budget = True
                    break

        next_code = after_code
        if budget.remaining == 0:
            stopped_for_budget = True
            break

    if first_deferred_code is not None:
        next_code = first_deferred_code
        stopped_for_budget = True
    if not stopped_for_budget:
        next_code = ordered[0]
    if target_codes:
        next_code = rotating[0]

    codes_touched = len(touched_codes)
    unresolved_forecast = sum(
        items[code].get("forecast_resolution") in ("review_required", "xbrl_missing", "xbrl_item_missing")
        or bool(items[code].get("forecast_last_error"))
        or forecast_period_state(items[code], now) == "invalid"
        for code in codes
    )
    expired_forecast = sum(forecast_period_state(items[code], now) == "expired" for code in codes)
    # Pending counts are a lower bound: a forecast can require multiple
    # disclosure-document calls, while every pending item needs at least one.
    pending_actual, pending_forecast = count_pending(items, codes, generated_at, now, args.refresh_days)
    if args.forecasts_only:
        pending_actual = 0
    completed_actual = sum(complete_actual(items.get(code, {})) for code in codes)
    completed_forecast = sum(complete_forecast(items.get(code, {})) for code in codes)
    minimum_requests_remaining = pending_actual + pending_forecast
    usable_per_day = max(0, args.max_api_requests - 1)
    minimum_days_remaining = (
        math.ceil(minimum_requests_remaining / usable_per_day)
        if usable_per_day > 0 else (0 if minimum_requests_remaining == 0 else None)
    )
    backfill_started = parse_time(sync.get("backfill_started_at")) or now
    elapsed_days = max(0, (now.date() - backfill_started.date()).days)
    days_remaining_in_target = max(0, args.target_days - elapsed_days)
    target_date = (backfill_started + timedelta(days=args.target_days)).date().isoformat()
    coverage_complete = (universe_complete and not issuer_conflicts and pending_forecast == 0
                         and (args.forecasts_only or pending_actual == 0))
    # A complete scheduled check can still yield no confirmed forecast.
    def confirmed_forecast(item: dict[str, Any]) -> bool:
        if (forecast_period_state(item, now) != "current"
                or item.get("forecast_last_error")
                or item.get("forecast_audit_version") != FORECAST_AUDIT_VERSION):
            return False
        forecast = item["forecast"]
        value = refresh.decimal_value(forecast.get("annual_dps_current_share_basis"))
        return (forecast.get("status") == "available"
                and item.get("forecast_resolution") in ("forecast_available", "explicit_zero_forecast")
                and value is not None and value >= 0)

    confirmed_forecasts = sum(confirmed_forecast(items[code]) for code in codes)
    unconfirmed_forecasts = len(codes) - confirmed_forecasts
    forecast_resolution_complete = universe_complete and not issuer_conflicts and pending_forecast == 0 and unconfirmed_forecasts == 0
    initial_completion_at = parse_time(sync.get("initial_backfill_complete_at"))
    if coverage_complete and initial_completion_at is None:
        initial_completion_at = now
    initial_completion_within_target = (
        initial_completion_at.date().isoformat() <= target_date if initial_completion_at else None
    )
    minimum_estimate_within_target = (
        None if not universe_complete else (
            initial_completion_within_target
            if initial_completion_at is not None
            else minimum_days_remaining is not None and minimum_days_remaining <= days_remaining_in_target
        )
    )

    old_cycle = int(sync.get("cycle") or 0)
    if not stopped_for_budget and not target_codes:
        old_cycle += 1
    sync.update({
        "policy": "round_robin_irbank_dividend_and_forecast_with_bounded_priority",
        "actual_processing_enabled": not args.forecasts_only,
        "daily_request_limit": args.max_api_requests,
        "refresh_interval_days": args.refresh_days,
        "target_days": args.target_days,
        "backfill_started_at": backfill_started.replace(microsecond=0).isoformat().replace("+00:00", "Z"),
        "target_date": target_date,
        "elapsed_days": elapsed_days,
        "days_remaining_in_target": days_remaining_in_target,
        "initial_backfill_complete_at": (
            initial_completion_at.replace(microsecond=0).isoformat().replace("+00:00", "Z")
            if initial_completion_at else None
        ),
        "initial_backfill_completed_within_target": initial_completion_within_target,
        "catalog_count": len(codes),
        "shared_universe_checked_at": shared_checked_at,
        "shared_universe_missing_edinet_count": shared_excluded,
        "shared_universe_identity_conflict_count": len(issuer_conflicts),
        "shared_universe_identity_conflict_codes": issuer_conflicts,
        "universe_complete": universe_complete,
        "universe_next_cursor_present": universe_next_cursor_present,
        "next_code": next_code,
        "cycle": old_cycle,
        "last_run_at": attempted_at,
        "last_run_request_count_including_usage": budget.used,
        "last_run_actual_updates": actual_updates,
        "last_run_forecast_updates": forecast_updates,
        "last_run_forecast_cache_reuses": forecast_cache_reuses,
        "last_run_forecast_detail_calls_saved": forecast_cache_reuses,
        "last_run_codes_touched": codes_touched,
        "last_run_priority_requests": priority_requests_used,
        "unresolved_forecast_count": unresolved_forecast,
        "expired_forecast_count": expired_forecast,
        "last_run_failures": failures,
        "last_run_failure_class_counts": failure_class_counts,
        "quota_remaining_at_start": quota_remaining,
        "pending_actual_count": pending_actual,
        "pending_forecast_count": pending_forecast,
        "minimum_requests_remaining": minimum_requests_remaining,
        "minimum_days_remaining_at_200_per_day": minimum_days_remaining,
        "minimum_estimate_within_target": minimum_estimate_within_target,
        "coverage_complete": coverage_complete,
        "forecast_resolution_complete": forecast_resolution_complete,
        "confirmed_forecast_count": confirmed_forecasts,
        "unconfirmed_forecast_count": unconfirmed_forecasts,
        "universe_source": "shared_irbank_jpx_snapshot" if args.shared_universe_json else (
            "irbank_securities_api_snapshot" if universe_complete
            else "irbank_securities_api_partial_snapshot"
        ) if args.universe_json else "irbank_worker_catalog",
        "last_run_stopped_for_budget": stopped_for_budget,
        "last_run_systemic_provider_failure": systemic_failure.status if systemic_failure else None,
        "provider_retry_not_before": systemic_failure.retry_not_before if systemic_failure else None,
    })

    updated = dict(existing)
    updated.update({
        "schema_version": int(existing.get("schema_version") or 1),
        "generated_at": attempted_at,
        "source": existing.get("source") or "IRBANK Connect REST API",
        "count": len(items),
        "items": {code: items[code] for code in sorted(items)},
        "batch_sync": sync,
    })
    args.output.parent.mkdir(parents=True, exist_ok=True)
    payload = refresh.json_bytes(updated)
    args.output.write_bytes(payload)
    digest = hashlib.sha256(payload).hexdigest()

    report = {
        "catalog_count": len(codes),
        "shared_universe_checked_at": shared_checked_at,
        "shared_universe_missing_edinet_count": shared_excluded,
        "shared_universe_identity_conflict_count": len(issuer_conflicts),
        "shared_universe_identity_conflict_codes": issuer_conflicts,
        "universe_complete": universe_complete,
        "universe_next_cursor_present": universe_next_cursor_present,
        "actual_complete": completed_actual,
        "forecast_complete": completed_forecast,
        "actual_pending": pending_actual,
        "forecast_pending": pending_forecast,
        "forecast_unresolved": unresolved_forecast,
        "forecast_expired": expired_forecast,
        "priority_requests": priority_requests_used,
        "minimum_requests_remaining": minimum_requests_remaining,
        "minimum_days_remaining_at_200_per_day": minimum_days_remaining,
        "target_date": target_date,
        "minimum_estimate_within_target": minimum_estimate_within_target,
        "api_requests_this_run_including_usage": budget.used,
        "quota_remaining_at_start": quota_remaining,
        "actual_updates": actual_updates,
        "forecast_updates": forecast_updates,
        "forecast_cache_reuses": forecast_cache_reuses,
        "forecast_detail_calls_saved": forecast_cache_reuses,
        "codes_touched": codes_touched,
        "failures": failures,
        "failure_class_counts": failure_class_counts,
        "failure_sample_count": len(failure_samples),
        "systemic_provider_failure": systemic_failure.status if systemic_failure else None,
        "provider_retry_not_before": systemic_failure.retry_not_before if systemic_failure else None,
        "failure_samples": failure_samples,
        "next_code": next_code,
        "coverage_complete": sync["coverage_complete"],
        "forecast_resolution_complete": forecast_resolution_complete,
        "confirmed_forecast_count": confirmed_forecasts,
        "unconfirmed_forecast_count": unconfirmed_forecasts,
        "sha256": digest,
    }
    print(json.dumps(report, ensure_ascii=False))

    if client:
        saved_digest, etag = publish_index(client, args.bucket, args.key, updated)
        print(json.dumps({"published_key": args.key, "etag": etag, "read_back_sha256": saved_digest}, ensure_ascii=False))
    return 1 if failures else 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"fatal: {error}", file=sys.stderr)
        raise
