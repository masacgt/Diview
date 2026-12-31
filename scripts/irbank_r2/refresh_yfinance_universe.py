"""Refresh the IRBANK Free operational security master before daily market collection."""

from __future__ import annotations

import argparse
from datetime import date, datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import sys
from zoneinfo import ZoneInfo
from urllib.parse import urlencode, quote


ROOT = Path(__file__).resolve().parents[2]
YFINANCE_DIR = ROOT / "scripts" / "yfinance_r2"
sys.path.insert(0, str(YFINANCE_DIR))

import refresh_v2_dividends as irbank_api  # noqa: E402
from irbank_universe import (  # noqa: E402
    IRBANK_UNIVERSE_R2_KEY, IRBANK_UNIVERSE_SOURCE, IRBANK_DAILY_SCHEMA,
    ISSUER_METADATA_VERSION, code_sha256, display_code, issuer_metadata,
    normalize_securities, validate_snapshot,
)

API_BASE = "https://api.irbank.net/v1"
DEFAULT_BUCKET = "diview-market-data"
PAGE_SIZE = 500
DEFAULT_MAX_API_REQUESTS = 200
MAX_DETAIL_REQUESTS = 12
DIVIDEND_RESERVE = 20
ISSUER_INDEX_KEY = "market/yfinance/v2/issuer_dividends/current.json"
JST = ZoneInfo("Asia/Tokyo")


def parse_timestamp(value: object) -> datetime | None:
    raw = str(value or "").strip()
    if not raw:
        return None
    try:
        parsed = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed.astimezone(timezone.utc) if parsed.tzinfo else parsed.replace(tzinfo=timezone.utc)


def has_current_sources(snapshot: object) -> bool:
    return isinstance(snapshot, dict) and snapshot.get("schema_version") == IRBANK_DAILY_SCHEMA


def parse_detail(response: dict, expected_code: str) -> dict:
    """Validate documented IRBANK detail code, status and effective delisting date."""
    row = response.get("security") if isinstance(response.get("security"), dict) else response
    if display_code(row.get("code")) != expected_code:
        raise ValueError("IRBANK security detail code mismatch")
    raw_status = str(row.get("listing_status") or "").lower()
    result = {**issuer_metadata(row), "detail_listing_status": raw_status if raw_status in {"listed", "delisted"} else "unknown"}
    raw_date = row.get("delisting_date")
    if isinstance(raw_date, str):
        try:
            parsed = date.fromisoformat(raw_date)
            if parsed.isoformat() == raw_date:
                result["delisting_date"] = raw_date
        except ValueError:
            pass
    listing_month = row.get("listing_month")
    if isinstance(listing_month, str) and len(listing_month) == 7:
        try:
            date.fromisoformat(listing_month + "-01")
            result["listing_month"] = listing_month
        except ValueError:
            pass
    return result


def build_daily_snapshot(current: list[dict], previous: dict | None, issuer_items: dict,
                         fetched_at: str, as_of: date, fetch_detail, budget,
                         *, max_detail_requests: int = MAX_DETAIL_REQUESTS) -> dict:
    """Merge one complete list with existing evidence; only effective delisting excludes collection."""
    previous_rows = {row["security_code_display"]: row for row in (previous or {}).get("securities", [])}
    listed = {row["security_code_display"]: row for row in current}
    old_present = {code for code, row in previous_rows.items()
                   if row.get("irbank_present", IRBANK_UNIVERSE_SOURCE in row.get("sources", []))}
    if old_present and len(listed) * 100 < len(old_present) * 90:
        raise ValueError("IRBANK list fell below 90% of last complete list; previous snapshot retained")
    rows = {}
    detail_queue = []
    day = as_of.isoformat()
    for code in sorted(set(previous_rows) | set(listed)):
        old = previous_rows.get(code, {})
        current_row = listed.get(code)
        present = current_row is not None
        row = dict(old)
        row["security_code_display"] = code
        row["irbank_present"] = present
        row["listing_checked_at"] = fetched_at
        row["identity_pending"] = bool(old.get("identity_pending"))
        if present:
            # Source list does not contain EDINET. Existing verified evidence is
            # reused only for a continuously observed, unchanged name.
            was_present = code in old_present
            reappeared = bool(old) and not was_present
            old_list_name = old.get("irbank_list_name") or old.get("name")
            name_changed = bool(old_list_name and current_row.get("name") and old_list_name != current_row["name"])
            row.update(current_row)
            if current_row.get("name"):
                row["irbank_list_name"] = current_row["name"]
            row["sources"] = sorted(set(old.get("sources", [])) | set(current_row.get("sources", [])))
            if reappeared or name_changed or (not old and code in issuer_items):
                row["identity_pending"] = True
                # Keep old identity evidence in the old collector/index; it is
                # not asserted as the identity of the newly observed list row.
                row.pop("edinet_code", None)
                row.pop("isin", None)
                row.pop("identity_evidence_source", None)
            elif not row.get("edinet_code") and was_present:
                evidence = issuer_items.get(code) or {}
                if evidence.get("name") == row.get("name") and evidence.get("universe_identity_status") not in {"conflict", "unverified"}:
                    metadata = issuer_metadata(evidence)
                    for field in ("edinet_code", "isin"):
                        if field in metadata:
                            row[field] = metadata[field]
                    if row.get("edinet_code"):
                        row["identity_evidence_source"] = "existing_irbank_dividend_index"
            if not old or reappeared or name_changed or row.get("identity_pending"):
                detail_queue.append((0, code))
                row["detail_status"] = "pending"
            elif not row.get("edinet_code") or row.get("listing_status") == "inactive":
                last = parse_timestamp(row.get("detail_checked_at"))
                retry_days = 1 if row.get("detail_status") == "unavailable" else 30
                if last is None or (datetime.fromisoformat(fetched_at.replace("Z", "+00:00")) - last) >= timedelta(days=retry_days):
                    detail_queue.append((2, code))
                    row["detail_status"] = "pending"
        elif code in old_present and row.get("irbank_source_code"):
            # List disappearance is not delisting. Probe changed membership only.
            detail_queue.append((1, code))
            row["detail_status"] = "pending"
        elif row.get("irbank_source_code") and row.get("listing_status") != "inactive":
            last = parse_timestamp(row.get("detail_checked_at"))
            if last is None or (datetime.fromisoformat(fetched_at.replace("Z", "+00:00")) - last) >= timedelta(days=30):
                detail_queue.append((2, code))
                row["detail_status"] = "pending"
        # Source-only legacy rows retain old classifications but are never
        # treated as a verified new listing or newly probed via unlicensed sources.
        row.setdefault("detail_status", "not_checked")
        rows[code] = row

    calls = 0
    detail_start = budget.used
    original_limit = budget.limit
    detail_allowance = min(max_detail_requests, max(0, budget.remaining - DIVIDEND_RESERVE))
    budget.limit = budget.used + detail_allowance
    for _, code in sorted(set(detail_queue), key=lambda item: (
            item[0], rows[item[1]].get("detail_checked_at") or "", item[1])):
        if calls >= detail_allowance or budget.remaining <= 0:
            break
        row = rows[code]
        source_code = row.get("irbank_source_code")
        if not source_code:
            continue
        calls += 1
        row["detail_checked_at"] = fetched_at
        try:
            detail = parse_detail(fetch_detail(source_code), code)
        except (irbank_api.ApiFailure, ValueError, OSError) as error:
            row["detail_status"] = "unavailable"
            # A transport failure can never confirm delisting.
            if row.get("irbank_present"):
                row.pop("detail_listing_status", None)
                row.pop("delisting_date", None)
            print(f"IRBANK detail unavailable for {code}: {type(error).__name__}", flush=True)
            continue
        except irbank_api.RequestBudgetExceeded:
            row["detail_status"] = "pending"
            break
        row.update(detail)
        row["detail_status"] = "checked"
        row["detail_verified_at"] = fetched_at
        if detail.get("edinet_code") or detail.get("isin"):
            row["identity_evidence_source"] = "irbank_security_detail"
            row["identity_pending"] = False
        if detail.get("detail_listing_status") == "listed":
            row.pop("delisting_date", None)
        elif "delisting_date" not in detail:
            row.pop("delisting_date", None)

    budget.limit = original_limit
    for code, row in rows.items():
        explicit_delisted = (row.get("detail_listing_status") == "delisted"
                             and bool(row.get("delisting_date"))
                             and row["delisting_date"] <= day
                             and not (row["irbank_present"] and row.get("detail_status") != "checked"))
        row["listing_status"] = "inactive" if explicit_delisted else "active" if row["irbank_present"] and not row["identity_pending"] else "unknown"
        row["collection_eligible"] = not explicit_delisted

    ordered = [rows[code] for code in sorted(rows)]
    snapshot = {
        "schema_version": IRBANK_DAILY_SCHEMA,
        "source": IRBANK_UNIVERSE_SOURCE, "complete": True,
        "fetched_at": fetched_at, "as_of_jst": day,
        "issuer_metadata_version": ISSUER_METADATA_VERSION,
        "security_count": len(ordered), "security_code_sha256": code_sha256(sorted(rows)),
        "irbank_list_count": len(listed), "irbank_list_sha256": code_sha256(sorted(listed)),
        "irbank_issuer_count": sum(bool(row.get("edinet_code")) for row in ordered),
        "detail_requests": budget.used - detail_start, "detail_symbols_attempted": calls, "securities": ordered,
        # Supplemental JPX records are frozen prior evidence, not refreshed HP imports.
        "supplemental_sources": (previous or {}).get("supplemental_sources", []),
    }
    return snapshot


def write_json(path: Path, document: dict[str, object]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(document, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def write_github_outputs(requests_used: int, status: str) -> None:
    output_path = os.environ.get("GITHUB_OUTPUT", "").strip()
    if not output_path:
        return
    with Path(output_path).open("a", encoding="utf-8", newline="") as handle:
        handle.write(f"requests_used={requests_used}\nstatus={status}\n")


def fetch_complete_universe(token: str, max_api_requests: int) -> tuple[list[dict[str, str]] | None, irbank_api.RequestBudget, str]:
    budget = irbank_api.RequestBudget(max_api_requests)
    try:
        usage = irbank_api.request_json(f"{API_BASE}/usage", token, budget=budget)
        try:
            quota_remaining = max(0, int(usage.get("remaining")))
        except (TypeError, ValueError) as error:
            raise ValueError("IRBANK usage response has no valid remaining request count") from error
        # Count the usage request against our workflow cap and conservatively
        # bound the complete refresh by the provider's remaining quota.
        budget.limit = min(max_api_requests, max(1, quota_remaining))
        if budget.remaining == 0:
            return None, budget, "deferred_quota"

        rows: list[dict[str, object]] = []
        declared_total: int | None = None
        cursor: str | None = None
        seen_cursors: set[str] = set()
        while True:
            if budget.remaining == 0:
                return None, budget, "deferred_budget"
            params: dict[str, str | int] = {"limit": PAGE_SIZE}
            if cursor:
                params["cursor"] = cursor
            page = irbank_api.request_json(
                f"{API_BASE}/securities?{urlencode(params)}", token, budget=budget,
            )
            securities = page.get("securities")
            if not isinstance(securities, list):
                raise ValueError("IRBANK securities response does not contain securities[]")
            if len(securities) > PAGE_SIZE or (not securities and page.get("next_cursor")):
                raise ValueError("IRBANK securities page is invalid or unexpectedly empty")
            rows.extend(securities)
            page_total = page.get("total_count")
            if page_total is not None:
                if not isinstance(page_total, int) or isinstance(page_total, bool) or page_total < len(rows):
                    raise ValueError("IRBANK securities total_count is invalid")
                if declared_total is not None and declared_total != page_total:
                    raise ValueError("IRBANK securities total_count changed during pagination")
                declared_total = page_total
            raw_cursor = page.get("next_cursor")
            if raw_cursor is not None and not isinstance(raw_cursor, str):
                raise ValueError("IRBANK securities next_cursor is invalid")
            next_cursor = raw_cursor or None
            if not next_cursor:
                if page.get("has_more") is True or (declared_total is not None and declared_total != len(rows)):
                    raise ValueError("IRBANK securities pagination ended before declared completeness")
                return normalize_securities(rows), budget, "updated"
            if next_cursor in seen_cursors:
                raise RuntimeError("IRBANK securities API repeated a cursor; previous R2 snapshot retained")
            seen_cursors.add(next_cursor)
            cursor = next_cursor
    except Exception as error:
        setattr(error, "irbank_requests_used", budget.used)
        raise


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bucket", default=os.environ.get("R2_BUCKET", DEFAULT_BUCKET))
    parser.add_argument("--max-api-requests", type=int, default=DEFAULT_MAX_API_REQUESTS)
    parser.add_argument("--refresh-days", type=int, default=1, help="Compatibility option; current master refreshes once per JST business day")
    parser.add_argument("--output", type=Path, help="Write the active snapshot for the Actions artifact")
    args = parser.parse_args()
    if not 1 <= args.max_api_requests <= DEFAULT_MAX_API_REQUESTS:
        raise ValueError(f"--max-api-requests must be between 1 and {DEFAULT_MAX_API_REQUESTS}")
    if args.refresh_days < 1:
        raise ValueError("--refresh-days must be at least 1")

    requests_used = 0
    status = "failed"
    try:
        client = irbank_api.make_r2_client(1)
        existing = irbank_api.read_r2_document(client, args.bucket, IRBANK_UNIVERSE_R2_KEY)
        if existing is not None:
            try:
                validate_snapshot(existing, allow_legacy=True)
            except ValueError as error:
                raise RuntimeError(f"Existing IRBANK universe snapshot is invalid; preserving it for review: {error}") from error
            else:
                fetched_at = parse_timestamp(existing.get("fetched_at"))
                now = datetime.now(timezone.utc)
                same_jst_day = fetched_at is not None and fetched_at.astimezone(JST).date() == now.astimezone(JST).date()
                weekend = now.astimezone(JST).weekday() >= 5
                if has_current_sources(existing) and fetched_at is not None and fetched_at <= now and (same_jst_day or weekend):
                    if args.output:
                        write_json(args.output, existing)
                    print(
                        f"IRBANK yfinance universe is fresh: count={existing['security_count']}, "
                        f"fetched_at={existing['fetched_at']}, api_requests=0",
                        flush=True,
                    )
                    status = "fresh"
                    return 0

        token = irbank_api.required_env("IRBANK_API_KEY")
        try:
            snapshot_securities, budget, fetch_status = fetch_complete_universe(token, args.max_api_requests)
        except Exception as error:
            requests_used = max(requests_used, int(getattr(error, "irbank_requests_used", 0)))
            raise
        requests_used = budget.used
        if fetch_status.startswith("deferred") or snapshot_securities is None:
            print(
                f"IRBANK yfinance universe refresh deferred ({fetch_status}); "
                f"previous R2 snapshot preserved; api_requests={requests_used}",
                flush=True,
            )
            if existing is not None and args.output:
                write_json(args.output, existing)
            status = fetch_status
            return 0

        fetched_at = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
        as_of = datetime.now(JST).date()
        issuer_index = irbank_api.read_r2_document(client, args.bucket, ISSUER_INDEX_KEY) or {}
        issuer_items = issuer_index.get("items") if isinstance(issuer_index.get("items"), dict) else {}
        try:
            snapshot = build_daily_snapshot(snapshot_securities, existing, issuer_items, fetched_at, as_of,
                lambda code: irbank_api.request_json(f"{API_BASE}/securities/{quote(code, safe='')}", token, budget=budget),
                budget)
        finally:
            requests_used = budget.used
        validate_snapshot(snapshot)
        previous_codes = {row["security_code_display"] for row in (existing or {}).get("securities", [])}
        current_codes = {row["security_code_display"] for row in snapshot_securities}
        body = irbank_api.json_bytes(snapshot)
        client.put_object(
            Bucket=args.bucket,
            Key=IRBANK_UNIVERSE_R2_KEY,
            Body=body,
            ContentType="application/json; charset=utf-8",
            CacheControl="no-store",
        )
        response = client.get_object(Bucket=args.bucket, Key=IRBANK_UNIVERSE_R2_KEY)
        read_back = response["Body"].read()
        if read_back != body:
            raise RuntimeError("IRBANK yfinance universe R2 read-back does not match the uploaded snapshot")
        if args.output:
            write_json(args.output, snapshot)
        print(json.dumps({
            "status": "updated",
            "source": snapshot["source"],
            "fetched_at": snapshot["fetched_at"],
            "security_count": snapshot["security_count"],
            "irbank_security_count": len(snapshot_securities),
            "irbank_issuer_count": snapshot["irbank_issuer_count"],
            "detail_requests": snapshot["detail_requests"],
            "confirmed_inactive_count": sum(row["listing_status"] == "inactive" for row in snapshot["securities"]),
            "unknown_listing_count": sum(row["listing_status"] == "unknown" for row in snapshot["securities"]),
            "security_code_sha256": snapshot["security_code_sha256"],
            "added_codes": len(current_codes - previous_codes),
            "removed_codes": len(previous_codes - current_codes),
            "api_requests": requests_used,
            "r2_key": IRBANK_UNIVERSE_R2_KEY,
            "read_back_sha256": hashlib.sha256(read_back).hexdigest(),
        }, ensure_ascii=False), flush=True)
        status = "updated"
        return 0
    finally:
        write_github_outputs(requests_used, status)


if __name__ == "__main__":
    raise SystemExit(main())
