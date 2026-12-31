"""Fetch IRBANK annual dividend records and selected company forecasts for v2."""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextlib import AbstractContextManager
from datetime import date, datetime, timedelta, timezone
from email.utils import parsedate_to_datetime
import math
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import threading
import time
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

from dividend_forecast_parser import (
    _has_distribution_element,
    _has_forecast_distribution_fact,
    decimal_value,
    json_number,
    parse_forecast,
    round_yen,
)
from dividend_index_publication import (
    DEFAULT_R2_KEY,
    DIVIDEND_SHARD_MANIFEST_KEY,
    DIVIDEND_SHARD_PREFIX_LENGTH,
    DIVIDEND_SHARD_ROOT,
    DividendIndexPublication,
    SECURITY_CODE_RE,
    activate_dividend_index_shards,
    build_dividend_index_shards,
    json_bytes,
    prepare_dividend_index_shards,
    publish_verified_index,
    read_r2_document,
)

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "yfinance_r2"))
from financial_revision import bump_financial_revision


API_BASE = "https://api.irbank.net/v1"
DEFAULT_CATALOG_URL = "https://diview-irbank.omasa.workers.dev/api/v1/irbank/catalog"
DEFAULT_OUTPUT = Path(tempfile.gettempdir()) / "diview-irbank-v2-dividends-current.json"
EDINET_CODE_RE = re.compile(r"^[EG]\d{5}$")
FORECAST_TITLE_RE = re.compile(r"配当|分配|決算|業績|運用状況|dividend|distribution|earnings|results|forecast", re.IGNORECASE)
DIVIDEND_TITLE_RE = re.compile(r"配当|分配|dividend|distribution", re.IGNORECASE)
FORECAST_WORD_RE = re.compile(r"予想|予測|forecast|outlook|guidance", re.IGNORECASE)
FORECAST_CORRECTION_TITLE_RE = re.compile(r"訂正|修正|変更|correction|revision|amend", re.IGNORECASE)
MAX_DISCLOSURE_LIST_PAGES = 10
MAX_FORECAST_DOCUMENTS = 8
# IRBANK currently allows 60 requests/minute per account. Keep a small margin
# for requests made outside this process while reducing idle time between calls.
API_REQUEST_INTERVAL_SECONDS = 1.02
_api_rate_lock = threading.Lock()
_api_next_request_at = 0.0


SYSTEMIC_HTTP_STATUSES = {401, 403, 429}


class ApiFailure(RuntimeError):
    def __init__(self, status: int, url: str, *, retry_not_before: int | None = None):
        super().__init__(f"IRBANK API returned HTTP {status}: {url.split('?')[0]}")
        self.status = status
        self.retry_not_before = retry_not_before

    @property
    def systemic(self) -> bool:
        return self.status in SYSTEMIC_HTTP_STATUSES or (
            self.status in {408, 425, 500, 502, 503, 504} and self.retry_not_before is not None)


def retry_not_before_from_headers(headers: Any, now: float | None = None) -> int | None:
    """Parse both RFC Retry-After forms. Never sleep through a provider cooldown."""
    value = headers.get("Retry-After") if headers is not None else None
    if not value:
        return None
    now = time.time() if now is None else now
    try:
        text = str(value).strip()
        if text.isascii() and text.isdecimal() and len(text) <= 12:
            return math.ceil(now) + int(text)
        dt = parsedate_to_datetime(text)
        if dt.tzinfo is None:
            return None
        return max(math.ceil(now), math.ceil(dt.timestamp()))
    except (ValueError, TypeError, OverflowError, OSError):
        return None


class RequestBudgetExceeded(RuntimeError):
    """Raised before an IRBANK request would exceed the configured daily cap."""


class RequestBudget:
    def __init__(self, limit: int, *, used: int = 0):
        self.limit = max(0, limit)
        self.used = max(0, used)
        self.provider_limit: int | None = None
        self.systemic_failure: ApiFailure | None = None
        self._lock = threading.Lock()

    @property
    def remaining(self) -> int:
        with self._lock:
            limit = min(self.limit, self.provider_limit) if self.provider_limit is not None else self.limit
            return 0 if self.systemic_failure else max(0, limit - self.used)

    def stop_for_systemic_failure(self, error: ApiFailure) -> None:
        with self._lock:
            self.systemic_failure = error

    def ensure_not_stopped(self) -> None:
        with self._lock:
            if self.systemic_failure:
                raise self.systemic_failure

    def observe_daily_headers(self, headers: Any) -> None:
        """IRBANK API+MCP shared daily quota; never interpret minute-limit headers."""
        if headers is None:
            return
        try:
            daily_limit = int(headers.get("X-RateLimit-Daily-Limit"))
            remaining = int(headers.get("X-RateLimit-Daily-Remaining"))
            reset = int(headers.get("X-RateLimit-Daily-Reset"))
        except (AttributeError, TypeError, ValueError):
            return
        # Missing/invalid headers leave the prechecked /usage budget intact.
        # A response from a prior day must never expand our local limit.
        if not (0 <= remaining <= daily_limit and daily_limit > 0 and reset >= int(time.time()) - 60):
            return
        with self._lock:
            observed = self.used + remaining
            self.provider_limit = observed if self.provider_limit is None else min(self.provider_limit, observed)

    def consume(self, url: str) -> None:
        with self._lock:
            if self.systemic_failure:
                raise self.systemic_failure
            limit = min(self.limit, self.provider_limit) if self.provider_limit is not None else self.limit
            if self.used >= limit:
                raise RequestBudgetExceeded(
                    f"IRBANK daily request limit reached before {url.split('?')[0]}"
                )
            self.used += 1


def iso_now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def wait_for_api_slot(token: str | None) -> None:
    global _api_next_request_at
    if not token:
        return
    with _api_rate_lock:
        now = time.monotonic()
        wait_seconds = max(0.0, _api_next_request_at - now)
        _api_next_request_at = max(now, _api_next_request_at) + API_REQUEST_INTERVAL_SECONDS
    if wait_seconds:
        time.sleep(wait_seconds)


def request_json(url: str, token: str | None = None, *, attempts: int = 5,
                 budget: RequestBudget | None = None) -> dict[str, Any]:
    headers = {"Accept": "application/json", "User-Agent": "Diview/IRBANK-v2-dividends"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    for attempt in range(attempts):
        if token and budget:
            budget.consume(url)
        if not url.endswith("/usage"):
            wait_for_api_slot(token)
        if token and budget and hasattr(budget, "ensure_not_stopped"):
            budget.ensure_not_stopped()
        request = Request(url, headers=headers)
        try:
            with urlopen(request, timeout=30) as response:
                if token and budget and hasattr(budget, "observe_daily_headers"):
                    budget.observe_daily_headers(getattr(response, "headers", None))
                parsed = json.loads(response.read())
            if not isinstance(parsed, dict):
                raise ValueError(f"Expected a JSON object from {url.split('?')[0]}")
            return parsed
        except HTTPError as error:
            if token and budget and hasattr(budget, "observe_daily_headers"):
                budget.observe_daily_headers(getattr(error, "headers", None))
            failure = ApiFailure(error.code, url, retry_not_before=retry_not_before_from_headers(error.headers))
            if failure.systemic:
                if token and budget and hasattr(budget, "stop_for_systemic_failure"):
                    budget.stop_for_systemic_failure(failure)
                raise failure from error
            if error.code not in {408, 425, 500, 502, 503, 504} or attempt + 1 >= attempts:
                raise ApiFailure(error.code, url) from error
        except (TimeoutError, URLError, OSError) as error:
            if attempt + 1 >= attempts:
                raise RuntimeError(f"IRBANK API transport failed: {url.split('?')[0]}") from error
        time.sleep(min(2 ** attempt, 16))
    raise RuntimeError(f"IRBANK API failed after retries: {url.split('?')[0]}")


def latest_actual(records: Any) -> dict[str, Any] | None:
    rows = [row for row in records if isinstance(row, dict)] if isinstance(records, list) else []
    rows.sort(key=lambda row: int(row.get("fiscal_year") or 0))
    return dict(rows[-1]) if rows else None


def fetch_latest_forecast(code: str, actual: dict[str, Any] | None, token: str,
                          *, as_of: date | None = None,
                          budget: RequestBudget | None = None,
                          audit: dict[str, Any] | None = None,
                          cached_forecast: dict[str, Any] | None = None,
                          expected_edinet_code: str | None = None) -> tuple[dict[str, Any] | None, dict[str, Any] | None]:
    def check_explicit_issuer(obj: dict[str, Any]) -> None:
        if not expected_edinet_code:
            return
        if obj.get("edinet_code") is not None and obj["edinet_code"] != expected_edinet_code:
            raise ValueError("IRBANK forecast response issuer mismatch")

    as_of = as_of or datetime.now(timezone(timedelta(hours=9))).date()
    cached_doc_id = None
    cached_period_end = None
    cached_value = decimal_value(
        cached_forecast.get("annual_dps_current_share_basis")
        if isinstance(cached_forecast, dict) else None
    )
    if isinstance(cached_forecast, dict) and cached_forecast.get("status") == "available":
        period_raw = str(cached_forecast.get("period_end") or "")
        try:
            cached_period_end = date.fromisoformat(period_raw[:10])
        except ValueError:
            cached_period_end = None
        refs = cached_forecast.get("source_refs")
        if isinstance(refs, list):
            cached_doc_id = next((str(ref.get("doc_id") or "") for ref in refs
                                  if isinstance(ref, dict) and ref.get("doc_id")), None)
        normalization = cached_forecast.get("normalization")
        normalization_method = (normalization.get("method")
                                if isinstance(normalization, dict) else None)
        if (not cached_doc_id or cached_value is None or cached_value < 0
                or cached_period_end is None or cached_period_end <= as_of
                or normalization_method not in (None, "reported_current_forecast")):
            cached_doc_id = None
    from_date = (as_of - timedelta(days=1095)).isoformat()
    cursor: str | None = None
    seen_cursors: set[str] = set()
    pages_read = 0
    candidate_count = 0
    inspected_doc_ids: list[str] = []
    xbrl_docs = 0
    distribution_element_docs = 0
    forecast_fact_docs = 0
    missing_xbrl_docs = 0
    listing_attribution: dict[str, Any] | None = None

    def finish(forecast: dict[str, Any] | None, attribution: dict[str, Any] | None,
               resolution: str, reason: str | None = None,
               *, cached_document_reused: bool = False) -> tuple[dict[str, Any] | None, dict[str, Any] | None]:
        if audit is not None:
            evidence: dict[str, Any] = {
                "disclosure_pages_read": pages_read,
                "candidate_disclosure_count": candidate_count,
                "documents_inspected": len(inspected_doc_ids),
                "inspected_doc_ids": inspected_doc_ids,
                "xbrl_documents": xbrl_docs,
                "missing_xbrl_documents": missing_xbrl_docs,
                "documents_with_distribution_elements": distribution_element_docs,
                "documents_with_forecast_facts": forecast_fact_docs,
            }
            if reason:
                evidence["reason"] = reason
            if cached_document_reused:
                evidence["cached_document_reused"] = True
            if forecast:
                refs = forecast.get("source_refs")
                if isinstance(refs, list) and refs:
                    evidence["selected_doc_id"] = refs[0].get("doc_id")
            audit.update({"resolution": resolution, "evidence": evidence})
        return forecast, attribution or listing_attribution

    while pages_read < MAX_DISCLOSURE_LIST_PAGES:
        params = {"from": from_date, "limit": 100}
        if cursor:
            params["cursor"] = cursor
        try:
            listing = request_json(
                f"{API_BASE}/securities/{code}/disclosures?{urlencode(params)}", token, budget=budget
            )
        except ApiFailure as error:
            if error.status == 404 and pages_read == 0:
                return finish(None, None, "not_supported_by_disclosure_api", "disclosure_list_404")
            raise
        pages_read += 1
        check_explicit_issuer(listing)
        disclosures = listing.get("disclosures")
        if not isinstance(disclosures, list) or any(not isinstance(row, dict) for row in disclosures):
            raise ValueError("IRBANK disclosure list does not contain valid disclosures[]")
        listing_attribution = listing.get("attribution") or listing_attribution
        candidates = [row for row in disclosures if isinstance(row, dict)
                      and FORECAST_TITLE_RE.search(str(row.get("title") or ""))]
        candidates.sort(key=lambda row: str(row.get("disclosed_at") or ""), reverse=True)
        candidate_count += len(candidates)

        for row in candidates:
            check_explicit_issuer(row)
            doc_id = str(row.get("doc_id") or "")
            if not doc_id:
                continue
            if cached_doc_id and doc_id == cached_doc_id:
                # Newer candidates in the ordered listing have already been
                # inspected. Reuse the old XBRL result only if its period is
                # still current and it did not depend on a split adjustment.
                value = decimal_value(cached_forecast.get("annual_dps_current_share_basis"))
                resolution = "explicit_zero_forecast" if value == 0 else "forecast_available"
                return finish(dict(cached_forecast), listing_attribution, resolution,
                              cached_document_reused=True)
            if len(inspected_doc_ids) >= MAX_FORECAST_DOCUMENTS:
                return finish(None, None, "review_required", "candidate_document_limit")
            inspected_doc_ids.append(doc_id)
            title = str(row.get("title") or "")
            is_dividend_document = DIVIDEND_TITLE_RE.search(title) is not None
            is_dividend_correction = is_dividend_document and FORECAST_CORRECTION_TITLE_RE.search(title) is not None
            is_dividend_update = is_dividend_correction or (
                is_dividend_document and FORECAST_WORD_RE.search(title) is not None
            )
            try:
                document = request_json(
                    f"{API_BASE}/disclosures/{doc_id}?include=meta,xbrl_facts", token, budget=budget
                )
            except ApiFailure as error:
                if error.status == 404:
                    if cached_doc_id:
                        return finish(None, None, "review_required",
                                      "newer_candidate_document_missing_before_cached_forecast")
                    if is_dividend_update:
                        return finish(None, None, "review_required", "dividend_candidate_document_missing")
                    continue
                raise

            check_explicit_issuer(document)
            if isinstance(document.get("meta"), dict):
                check_explicit_issuer(document["meta"])
            facts = document.get("xbrl_facts")
            if isinstance(facts, list):
                xbrl_docs += 1
            else:
                missing_xbrl_docs += 1
                if cached_doc_id:
                    return finish(None, document.get("attribution"), "review_required",
                                  "newer_candidate_xbrl_missing_before_cached_forecast")
                if is_dividend_update:
                    return finish(None, document.get("attribution"), "review_required",
                                  "dividend_candidate_xbrl_missing")
            has_distribution_element = _has_distribution_element(document)
            has_forecast_fact = _has_forecast_distribution_fact(document)
            distribution_element_docs += int(has_distribution_element)
            forecast_fact_docs += int(has_forecast_fact)

            forecast = parse_forecast(document, actual, as_of=as_of)
            if forecast:
                value = decimal_value(forecast.get("annual_dps_current_share_basis"))
                resolution = "explicit_zero_forecast" if value == 0 else "forecast_available"
                return finish(forecast, document.get("attribution"), resolution)

            if has_forecast_fact or is_dividend_correction or (has_distribution_element and is_dividend_document):
                return finish(None, document.get("attribution"), "review_required",
                              "unparseable_forecast_or_correction_document")

        next_cursor = listing.get("next_cursor")
        if not next_cursor:
            if candidate_count == 0:
                return finish(None, None, "no_matching_disclosure")
            if missing_xbrl_docs and not xbrl_docs:
                return finish(None, None, "xbrl_missing")
            if distribution_element_docs:
                return finish(None, None, "review_required", "distribution_element_without_current_forecast")
            if xbrl_docs:
                return finish(None, None, "xbrl_item_missing")
            return finish(None, None, "review_required", "candidate_documents_unavailable")
        next_cursor = str(next_cursor)
        if next_cursor in seen_cursors:
            return finish(None, None, "review_required", "repeated_disclosure_cursor")
        seen_cursors.add(next_cursor)
        cursor = next_cursor

    return finish(None, None, "review_required", "disclosure_page_limit")


def load_catalog(url: str) -> list[dict[str, Any]]:
    catalog = request_json(url)
    rows = catalog.get("securities")
    if not isinstance(rows, list):
        raise ValueError("IRBANK catalog response does not contain securities[]")
    return [row for row in rows if isinstance(row, dict)
            and row.get("has_overview") is not False
            and EDINET_CODE_RE.fullmatch(str(row.get("edinet_code") or ""))
            and SECURITY_CODE_RE.fullmatch(str(row.get("code") or "").upper())]


def parse_codes(raw: str | None, codes_file: Path | None, catalog: list[dict[str, Any]]) -> list[dict[str, Any]]:
    selected = {code.upper() for code in (raw or "").split(",") if code.strip()}
    if codes_file:
        selected.update(line.strip().upper() for line in codes_file.read_text(encoding="utf-8").splitlines()
                        if line.strip() and not line.lstrip().startswith("#"))
    if not selected:
        return catalog
    unknown = selected - {str(row["code"]).upper() for row in catalog}
    if unknown:
        raise ValueError(f"Codes missing from IRBANK catalog: {', '.join(sorted(unknown))}")
    return [row for row in catalog if str(row["code"]).upper() in selected]


def fetch_dividend_record(security: dict[str, Any], token: str, from_fiscal_year: int,
                          *, budget: RequestBudget | None = None) -> tuple[str, dict[str, Any]]:
    code = str(security["code"]).upper()
    query = urlencode({"edinet_code": security["edinet_code"], "from_fiscal_year": from_fiscal_year})
    document = request_json(f"{API_BASE}/dividends?{query}", token, budget=budget)
    # The endpoint is requested by EDINET; reject any explicit contradictory identity.
    returned_issuer = document.get("edinet_code")
    if returned_issuer is not None and returned_issuer != security["edinet_code"]:
        raise ValueError("IRBANK dividend response issuer mismatch")
    records = document.get("records")
    if not isinstance(records, list) or any(
        not isinstance(row, dict)
        or isinstance(row.get("fiscal_year"), bool)
        or not re.fullmatch(r"[0-9]{4}", str(row.get("fiscal_year", "")))
        or int(row["fiscal_year"]) < 1900
        or not any(key in row for key in ("annual_dps", "annual_dps_adjusted"))
        or any(row.get(key) is not None and (
            decimal_value(row[key]) is None or decimal_value(row[key]) < 0
        ) for key in ("annual_dps", "annual_dps_adjusted"))
        for row in records
    ):
        raise ValueError("IRBANK dividend response does not contain valid records[]")
    actual = latest_actual(records)
    result = {
        "code": code,
        "name": str(security.get("name") or code),
        "edinet_code": security["edinet_code"],
        "actual_status": "available" if actual else "empty",
        "actual": actual,
        "forecast_status": "not_requested",
        "forecast": None,
        "attribution": document.get("attribution"),
    }
    return code, result


def required_env(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Required environment variable is missing: {name}")
    return value


def make_r2_client(workers: int):
    import boto3
    from botocore.config import Config

    account_id = required_env("CLOUDFLARE_ACCOUNT_ID")
    return boto3.client(
        "s3",
        endpoint_url=os.environ.get("R2_ENDPOINT_URL", f"https://{account_id}.r2.cloudflarestorage.com"),
        aws_access_key_id=required_env("R2_ACCESS_KEY_ID"),
        aws_secret_access_key=required_env("R2_SECRET_ACCESS_KEY"),
        region_name="auto",
        config=Config(max_pool_connections=max(10, workers * 2), retries={"max_attempts": 4, "mode": "standard"}),
    )


def publish_dividend_index(client: Any, bucket: str, key: str, document: dict[str, Any],
                           payload: bytes, digest: str) -> AbstractContextManager[DividendIndexPublication]:
    """Supply the common R2 publisher with this entry point's storage hooks."""
    return publish_verified_index(
        client, bucket, key, document, payload, digest,
        prepare_shards=prepare_dividend_index_shards,
        activate_shards=activate_dividend_index_shards,
        bump_revision=bump_financial_revision,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog-url", default=DEFAULT_CATALOG_URL)
    parser.add_argument("--codes", help="Comma-separated listed codes; omit to refresh the full IRBANK catalog")
    parser.add_argument("--codes-file", type=Path)
    parser.add_argument("--forecast-codes", default="", help="Codes whose recent TDnet/EDINET disclosures should also be parsed")
    parser.add_argument("--from-fiscal-year", type=int, default=2024)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--reserve-calls", type=int, default=8)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--publish", action="store_true")
    parser.add_argument("--bucket", default="diview-market-data")
    parser.add_argument("--key", default=DEFAULT_R2_KEY)
    args = parser.parse_args()

    token = required_env("IRBANK_API_KEY")
    catalog = load_catalog(args.catalog_url)
    securities = parse_codes(args.codes, args.codes_file, catalog)
    if not securities:
        raise ValueError("No IRBANK securities selected")
    forecast_codes = {code.strip().upper() for code in args.forecast_codes.split(",") if code.strip()}
    known_codes = {str(row["code"]).upper() for row in securities}
    if forecast_codes - known_codes:
        raise ValueError("Every forecast code must also be selected for dividend refresh")

    usage = request_json(f"{API_BASE}/usage", token)
    remaining = int(usage.get("remaining") or 0)
    estimated_calls = len(securities) + args.reserve_calls + 9 * len(forecast_codes)
    if remaining < estimated_calls:
        raise RuntimeError(f"IRBANK quota preflight: need about {estimated_calls} requests, {remaining} remain")

    budget = RequestBudget(remaining)
    items: dict[str, dict[str, Any]] = {}
    failures: list[dict[str, Any]] = []
    attribution: dict[str, Any] | None = None
    with ThreadPoolExecutor(max_workers=max(1, min(args.workers, 12))) as executor:
        futures = {executor.submit(fetch_dividend_record, row, token, args.from_fiscal_year, budget=budget): row for row in securities}
        for completed, future in enumerate(as_completed(futures), start=1):
            row = futures[future]
            code = str(row.get("code") or "")
            try:
                result_code, result = future.result()
                items[result_code] = result
                attribution = attribution or result.get("attribution")
            except ApiFailure as error:
                failures.append({"code": code, "status": error.status})
            except Exception as error:
                failures.append({"code": code, "error": type(error).__name__})
            if completed % 100 == 0 or completed == len(securities):
                print(f"dividend actuals {completed}/{len(securities)}; failures={len(failures)}", flush=True)

    if failures:
        raise RuntimeError(f"Dividend fetch incomplete for {len(failures)} securities; refusing to publish a partial index")

    for code in sorted(forecast_codes):
        security = next(row for row in securities if str(row["code"]).upper() == code)
        latest = items[code].get("actual")
        try:
            forecast, forecast_attribution = fetch_latest_forecast(code, latest, token, budget=budget)
        except ApiFailure as error:
            if error.status == 404:
                forecast, forecast_attribution = None, None
            else:
                raise
        items[code]["forecast"] = forecast
        items[code]["forecast_status"] = "available" if forecast else "empty"
        items[code]["name"] = str(security.get("name") or code)
        attribution = attribution or forecast_attribution

    r2_client = make_r2_client(args.workers) if args.publish else None
    if r2_client:
        existing = read_r2_document(r2_client, args.bucket, args.key)
        if existing is None and len(securities) != len(catalog):
            raise RuntimeError("Refusing to publish a partial index before a full index exists in R2")
        if existing and isinstance(existing.get("items"), dict):
            old_items = existing["items"]
            for code, item in items.items():
                previous = old_items.get(code)
                if (item.get("forecast_status") == "not_requested" and isinstance(previous, dict)
                    and previous.get("forecast") is not None):
                    item["forecast"] = previous["forecast"]
                    item["forecast_status"] = previous.get("forecast_status", "available")
            items = {**old_items, **items}

    document = {
        "schema_version": 1,
        "generated_at": iso_now(),
        "source": "IRBANK Connect REST API",
        "attribution": attribution,
        "count": len(items),
        "items": {code: items[code] for code in sorted(items)},
    }
    payload = json_bytes(document)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(payload)
    digest = hashlib.sha256(payload).hexdigest()
    print(json.dumps({"output": str(args.output), "count": len(items), "forecast_count": sum(bool(row.get("forecast")) for row in items.values()),
                      "sha256": digest, "bytes": len(payload), "api_remaining_before_fetch": remaining}, ensure_ascii=False))

    if args.publish:
        with publish_dividend_index(r2_client, args.bucket, args.key, document, payload, digest) as publication:
            shard_manifest = publication.shard_manifest
            print(json.dumps({"published_key": args.key, "etag": publication.etag,
                              "read_back_sha256": digest,
                              "shard_count": shard_manifest.get("shard_count") if shard_manifest else None,
                              "shard_manifest_sha256": (
                                  hashlib.sha256(json_bytes(shard_manifest)).hexdigest() if shard_manifest else None
                              )}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as error:
        print(f"fatal: {error}", file=sys.stderr)
        raise
