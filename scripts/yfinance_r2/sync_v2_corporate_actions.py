"""Corporate action collection, reconciliation, and historical R2 partitions."""

from __future__ import annotations

from datetime import date
import hashlib
import json
import re
import sys
from typing import Any, NamedTuple

import fetch_and_upload as collector
from sync_v2_values import date_value, finite_number, years_before


class CorporateActions(NamedTuple):
    dividends: list[dict[str, Any]]
    splits: list[dict[str, Any]]
    prior_dividends: list[dict[str, Any]]
    status: dict[str, str]
    retrieval: dict[str, Any]
    years: dict[str, set[str]]
    fresh_dividends: list[dict[str, Any]] | None
    fresh_splits: list[dict[str, Any]] | None
    legacy_dividends: list[dict[str, Any]]
    legacy_splits: list[dict[str, Any]]
    full_history_required: bool
    full_history_attempted: bool
    full_history_refreshed: bool
    new_split_detected: bool
    market_history_frame: Any


def canonical_event_date(value: Any) -> str | None:
    parsed = date_value(value)
    return parsed.isoformat() if parsed is not None else None


def normalize_event_rows(rows: list[dict[str, Any]], key: str) -> list[dict[str, Any]]:
    normalized: list[dict[str, Any]] = []
    for row in rows:
        if not isinstance(row, dict):
            continue
        copied = dict(row)
        event_date = canonical_event_date(copied.get(key))
        if event_date is not None:
            copied[key] = event_date
        normalized.append(copied)
    return normalized


def preserve_legacy_event_gaps(
    rows: list[dict[str, Any]], legacy_rows: list[dict[str, Any]], key: str,
) -> list[dict[str, Any]]:
    """Keep legacy events that Yahoo omitted while replacing a refreshed history range."""
    result = normalize_event_rows(rows, key)
    seen = {canonical_event_date(row.get(key)) for row in result}
    for legacy_row in normalize_event_rows(legacy_rows, key):
        event_date = canonical_event_date(legacy_row.get(key))
        if event_date is not None and event_date not in seen:
            result.append(legacy_row)
            seen.add(event_date)
    return result


def action_partitions_need_persist(
    fresh_dividends: list[dict[str, Any]] | None,
    fresh_splits: list[dict[str, Any]] | None,
    legacy_dividends: list[dict[str, Any]],
    legacy_splits: list[dict[str, Any]],
) -> bool:
    # A no-change daily chart is only a verification signal. Keep existing
    # historical partitions intact instead of rewriting every year each day.
    return (
        fresh_dividends is not None
        or fresh_splits is not None
        or bool(legacy_dividends or legacy_splits)
    )


def action_events_changed(
    candidate: list[dict[str, Any]], previous: list[dict[str, Any]], *,
    value_field: str, coverage_start: date, coverage_end: date,
) -> bool:
    def signature(rows: list[dict[str, Any]]) -> set[tuple[str, float]]:
        result = set()
        for row in rows:
            event_date = str(row.get("date") or "")[:10]
            value = finite_number(row.get(value_field))
            if coverage_start.isoformat() <= event_date <= coverage_end.isoformat() and value is not None and value > 0:
                result.add((event_date, round(value, 12)))
        return result

    return signature(candidate) != signature(previous)


def action_event_fingerprint(dividends: list[dict[str, Any]], splits: list[dict[str, Any]]) -> str:
    canonical = {
        "dividends": sorted(
            (str(row.get("date") or "")[:10], round(finite_number(row.get("amount")) or 0.0, 12))
            for row in dividends
        ),
        "splits": sorted(
            (str(row.get("date") or "")[:10], round(finite_number(row.get("ratio")) or 0.0, 12))
            for row in splits
        ),
    }
    return hashlib.sha256(json.dumps(canonical, separators=(",", ":")).encode("utf-8")).hexdigest()


def pending_action_repair_period(field_status: dict[str, Any], action_history: dict[str, Any]) -> str | None:
    if field_status.get("dividend_history") != "failed" and field_status.get("split_history") != "failed":
        return None
    period = action_history.get("repair_attempt_period")
    return period if period in {"1y", "max"} else None


def replace_dated_history(
    previous: list[dict[str, Any]], fresh: list[dict[str, Any]], key: str,
    coverage_start: date, coverage_end: date,
) -> list[dict[str, Any]]:
    """Replace all stored actions in a successfully fetched range, including removed/corrected events."""
    start_text = coverage_start.isoformat()
    end_text = coverage_end.isoformat()
    normalized_previous = normalize_event_rows(previous, key)
    normalized_fresh = normalize_event_rows(fresh, key)
    retained = [
        row for row in normalized_previous
        if str(row.get(key) or "")[:10] < start_text or str(row.get(key) or "")[:10] > end_text
    ]
    return collector.merge_dated(retained, normalized_fresh, key)


def has_duplicate_event_dates(rows: list[dict[str, Any]], key: str = "date") -> bool:
    """Detect repeated event dates that require rebuilding the partition from Yahoo."""
    seen: set[str] = set()
    for row in rows:
        event_date = str(row.get(key) or "")[:10]
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", event_date):
            continue
        if event_date in seen:
            return True
        seen.add(event_date)
    return False


def merge_legacy_event_overlap(
    stored: list[dict[str, Any]], legacy: list[dict[str, Any]], value_field: str,
) -> tuple[list[dict[str, Any]], bool]:
    """Preserve v2 precedence, retain legacy-only dates, flag conflicting values."""
    by_date = {str(row.get("date") or "")[:10]: row for row in stored if row.get("date")}
    legacy_only = []
    conflict = False
    for row in legacy:
        day = str(row.get("date") or "")[:10]
        previous = by_date.get(day)
        if previous is None:
            legacy_only.append(row)
        elif (finite_number(previous.get(value_field)) is None
              or finite_number(row.get(value_field)) is None
              or finite_number(previous.get(value_field)) != finite_number(row.get(value_field))):
            conflict = True
    return stored + legacy_only, conflict


def legacy_event_conflicts(stored: list[dict[str, Any]], legacy: list[dict[str, Any]],
                           family: str, value_field: str) -> list[dict[str, Any]]:
    by_date = {canonical_event_date(row.get("date")): row for row in stored if canonical_event_date(row.get("date"))}
    result = []
    for row in legacy:
        day = canonical_event_date(row.get("date"))
        previous = by_date.get(day)
        if previous is None:
            continue
        current = finite_number(previous.get(value_field))
        old = finite_number(row.get(value_field))
        if current is None or old is None or current != old:
            result.append({"family": family, "date": day, "v2": current, "legacy": old})
    return sorted(result, key=lambda item: (item["family"], item["date"]))


def legacy_conflict_fingerprint(conflicts: list[dict[str, Any]]) -> str | None:
    if not conflicts:
        return None
    return hashlib.sha256(json.dumps(conflicts, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()).hexdigest()


def confirmed_legacy_resolution(conflicts: list[dict[str, Any]],
                                fresh_dividends: list[dict[str, Any]], fresh_splits: list[dict[str, Any]],
                                start: date, end: date) -> bool:
    fresh = {
        "dividends": {canonical_event_date(row.get("date")): finite_number(row.get("amount")) for row in fresh_dividends},
        "splits": {canonical_event_date(row.get("date")): finite_number(row.get("ratio")) for row in fresh_splits},
    }
    return all(start.isoformat() <= item["date"] <= end.isoformat()
               and fresh[item["family"]].get(item["date"]) is not None for item in conflicts)


def has_new_split(
    fresh_splits: list[dict[str, Any]], prior_splits: list[dict[str, Any]],
) -> bool:
    """Detect a newly reported event or changed ratio, independent of prior fetch dates."""
    previous = {
        str(row.get("date") or "")[:10]: finite_number(row.get("ratio"))
        for row in prior_splits if row.get("date")
    }
    return any(
        (event_date := str(row.get("date") or "")[:10])
        and (event_date not in previous or finite_number(row.get("ratio")) != previous[event_date])
        for row in fresh_splits
    )

def collect_corporate_actions(
    client: Any, bucket: str, symbol: str, ticker: Any, as_of: date, *,
    old: dict[str, Any], prior_sync: dict[str, Any], prior_current: dict[str, Any],
    prior_field_status: dict[str, Any], prior_action_history: dict[str, Any],
    prior_repair_period: str | None, forced_repair_expected: bool, skip_action_retry: bool,
    refresh_full_history: bool, market_history_frame: Any, market_history_error: Exception | None,
    load_all_year_records, load_recent_year_records, fetch_repaired_action_history,
    fetch_daily_history_with_actions, action_candidate_from_history,
    count_action_history_repair_trigger, iso_now, yfinance_version: str,
) -> CorporateActions:
    """Resolve corporate actions without writing, sharing the existing quote frame when possible."""
    old_actions = old.get("actions") if isinstance(old.get("actions"), dict) else {}
    legacy_dividends = normalize_event_rows(
        [row for row in old_actions.get("dividends", []) if isinstance(row, dict)], "date",
    )
    legacy_splits = normalize_event_rows(
        [row for row in old_actions.get("stock_splits", []) if isinstance(row, dict)], "date",
    )
    full_action_history_required = (
        forced_repair_expected
        or bool(legacy_dividends or legacy_splits)
        or not prior_action_history.get("candidate_fingerprint")
        or not isinstance(
            (prior_current.get("dividend") or {}).get("calendar_year_metrics"), dict,
        )
    )
    if full_action_history_required:
        prior_dividends = load_all_year_records(client, bucket, symbol, "dividends", include_archive=True)
        prior_splits = load_all_year_records(client, bucket, symbol, "splits", include_archive=True)
    else:
        prior_dividends = load_recent_year_records(client, bucket, symbol, "dividends", as_of)
        prior_splits = load_recent_year_records(client, bucket, symbol, "splits", as_of)
    prior_legacy_resolution = prior_action_history.get("legacy_event_resolution")
    prior_legacy_resolution = prior_legacy_resolution if isinstance(prior_legacy_resolution, dict) else {}
    legacy_conflicts = (legacy_event_conflicts(prior_dividends, legacy_dividends, "dividends", "amount")
                        + legacy_event_conflicts(prior_splits, legacy_splits, "splits", "ratio"))
    legacy_conflicts.sort(key=lambda item: (item["family"], item["date"]))
    conflict_fingerprint = legacy_conflict_fingerprint(legacy_conflicts)
    conflict_verified = bool(conflict_fingerprint and prior_legacy_resolution.get("fingerprint") == conflict_fingerprint
                             and prior_legacy_resolution.get("status") == "confirmed")
    stored_duplicate_events = (has_duplicate_event_dates(prior_dividends) or has_duplicate_event_dates(prior_splits)
                               or bool(legacy_conflicts and not conflict_verified))
    prior_dividends, _ = merge_legacy_event_overlap(prior_dividends, legacy_dividends, "amount")
    prior_splits, _ = merge_legacy_event_overlap(prior_splits, legacy_splits, "ratio")
    if stored_duplicate_events and not full_action_history_required:
        # Load every hot/archive partition before a full Yahoo rebuild so rows
        # outside the recent three-year window are retained or repaired too.
        full_action_history_required = True
        prior_dividends = load_all_year_records(client, bucket, symbol, "dividends", include_archive=True)
        prior_splits = load_all_year_records(client, bucket, symbol, "splits", include_archive=True)
        legacy_conflicts = (legacy_event_conflicts(prior_dividends, legacy_dividends, "dividends", "amount")
                            + legacy_event_conflicts(prior_splits, legacy_splits, "splits", "ratio"))
        legacy_conflicts.sort(key=lambda item: (item["family"], item["date"]))
        conflict_fingerprint = legacy_conflict_fingerprint(legacy_conflicts)
        conflict_verified = bool(conflict_fingerprint and prior_legacy_resolution.get("fingerprint") == conflict_fingerprint
                                 and prior_legacy_resolution.get("status") == "confirmed")
        stored_duplicate_events = (has_duplicate_event_dates(prior_dividends) or has_duplicate_event_dates(prior_splits)
                                   or bool(legacy_conflicts and not conflict_verified))
        prior_dividends, _ = merge_legacy_event_overlap(prior_dividends, legacy_dividends, "amount")
        prior_splits, _ = merge_legacy_event_overlap(prior_splits, legacy_splits, "ratio")
    if stored_duplicate_events:
        # Corrupt stored partitions must bypass same-session reuse and refresh
        # the complete Yahoo history before their derived totals are published.
        skip_action_retry = False
        forced_repair_expected = True
    action_status: dict[str, str] = {}
    action_retrieval: dict[str, Any] = {
        "source": "yfinance_history_chart",
        "yfinance_version": yfinance_version,
        "period": "max" if refresh_full_history else "1y",
        "repair": False,
        "repair_on_change": True,
        "full_history_refreshed": False,
        "full_history_coverage_end": prior_action_history.get("full_history_coverage_end"),
        "candidate_fingerprint": prior_action_history.get("candidate_fingerprint"),
        "dividend_amount_basis": "yfinance_split_adjusted_assumption",
        "split_ratio_reapplied_to_dividends": False,
    }
    full_history_attempted = (
        refresh_full_history
        or prior_sync.get("long_history_retry_pending") is True
        or prior_repair_period == "max"
        or stored_duplicate_events
    )
    full_history_refreshed = False
    new_split_detected = False
    forced_repair = False
    repair_period = "1y"
    actions_changed = False
    fresh_dividends: list[dict[str, Any]] | None = None
    fresh_splits: list[dict[str, Any]] | None = None
    if conflict_verified:
        action_retrieval["legacy_event_resolution"] = dict(prior_legacy_resolution)
    if stored_duplicate_events:
        action_retrieval["repair_reason"] = "duplicate_or_conflicting_stored_events"
    if skip_action_retry:
        dividends = prior_dividends
        splits = prior_splits
        action_status["dividends"] = str(prior_field_status.get("dividend_history") or "empty")
        action_status["splits"] = str(prior_field_status.get("split_history") or "empty")
        action_retrieval = dict(prior_action_history)
        action_retrieval["retry_status"] = "reused_successful_same_session"
    else:
        try:
            forced_repair = (
                refresh_full_history
                or prior_sync.get("long_history_retry_pending") is True
                or bool(prior_repair_period)
                or stored_duplicate_events
            )
            repair_period = "max" if (
                refresh_full_history
                or prior_sync.get("long_history_retry_pending") is True
                or prior_repair_period == "max"
                or stored_duplicate_events
            ) else "1y"
            prior_full_coverage_end = str(prior_action_history.get("full_history_coverage_end") or "")
            if forced_repair:
                repair_triggers = []
                if refresh_full_history:
                    repair_triggers.append("scheduled_full_history_bucket")
                if prior_sync.get("long_history_retry_pending") is True:
                    repair_triggers.append("pending_full_history_retry")
                if prior_repair_period:
                    repair_triggers.append(f"pending_action_repair_{prior_repair_period}")
                if stored_duplicate_events:
                    repair_triggers.append("duplicate_stored_events")
                if not repair_triggers:
                    repair_triggers.append("other_forced_repair")
                for trigger in set(repair_triggers):
                    count_action_history_repair_trigger(trigger)
                fresh_dividends, fresh_splits, action_coverage_start, action_coverage_end = fetch_repaired_action_history(
                    ticker, as_of, period=repair_period,
                )
                new_split_detected = has_new_split(fresh_splits, prior_splits)
                full_history_refreshed = repair_period == "max"
            else:
                if market_history_frame is None:
                    if market_history_error is not None:
                        raise market_history_error
                    _, market_history_frame = fetch_daily_history_with_actions(
                        ticker, as_of, period="1y",
                    )
                candidate_dividends, candidate_splits, candidate_start, candidate_end = action_candidate_from_history(
                    market_history_frame, as_of,
                )
                candidate_fingerprint = action_event_fingerprint(candidate_dividends, candidate_splits)
                new_split_detected = has_new_split(candidate_splits, prior_splits)
                previous_candidate_fingerprint = prior_action_history.get("candidate_fingerprint")
                actions_changed = (
                    candidate_fingerprint != previous_candidate_fingerprint
                    if previous_candidate_fingerprint
                    else (
                        action_events_changed(candidate_dividends, prior_dividends, value_field="amount",
                                              coverage_start=candidate_start, coverage_end=candidate_end)
                        or action_events_changed(candidate_splits, prior_splits, value_field="ratio",
                                                 coverage_start=candidate_start, coverage_end=candidate_end)
                    )
                )
                if new_split_detected:
                    # A newly observed split can change the interpretation of older actions and prices.
                    if not full_action_history_required:
                        prior_dividends = load_all_year_records(
                            client, bucket, symbol, "dividends", include_archive=True,
                        )
                        prior_splits = load_all_year_records(
                            client, bucket, symbol, "splits", include_archive=True,
                        )
                        prior_dividends, _ = merge_legacy_event_overlap(prior_dividends, legacy_dividends, "amount")
                        prior_splits, _ = merge_legacy_event_overlap(prior_splits, legacy_splits, "ratio")
                        full_action_history_required = True
                    full_history_attempted = True
                    count_action_history_repair_trigger("new_split_detected")
                    fresh_dividends, fresh_splits, action_coverage_start, action_coverage_end = fetch_repaired_action_history(
                        ticker, as_of, period="max",
                    )
                    full_history_refreshed = True
                elif actions_changed:
                    count_action_history_repair_trigger("recent_action_candidate_changed")
                    fresh_dividends, fresh_splits, action_coverage_start, action_coverage_end = fetch_repaired_action_history(
                        ticker, as_of, period="1y",
                    )
                else:
                    fresh_dividends = fresh_splits = None
                    action_coverage_start, action_coverage_end = candidate_start, candidate_end
                    dividends, splits = prior_dividends, prior_splits
                    action_status["dividends"] = "available" if candidate_dividends else "empty"
                    action_status["splits"] = "available" if candidate_splits else "empty"
                    action_retrieval.update({
                        "status": "success",
                        "period": "1y",
                        "repair": False,
                        "change_detected": False,
                        "candidate_fingerprint": candidate_fingerprint,
                        "coverage_start": candidate_start.isoformat(),
                        "coverage_end": candidate_end.isoformat(),
                        "dividend_event_count": len(candidate_dividends),
                        "split_event_count": len(candidate_splits),
                        "stored_repaired_events_reused": True,
                    })
            if fresh_dividends is not None and fresh_splits is not None:
                if legacy_conflicts and not conflict_verified and (not full_history_refreshed or not confirmed_legacy_resolution(
                    legacy_conflicts, fresh_dividends, fresh_splits, action_coverage_start, action_coverage_end,
                )):
                    raise RuntimeError("Yahoo repaired history did not confirm every conflicting legacy event")
                action_retrieval["repair_attempt_period"] = "max" if full_history_refreshed else "1y"
                if not forced_repair:
                    action_retrieval["candidate_fingerprint"] = candidate_fingerprint
                action_retrieval["source"] = "yfinance_history"
                action_retrieval["repair"] = True
                action_retrieval["change_detected"] = not forced_repair
                dividends = preserve_legacy_event_gaps(
                    replace_dated_history(
                        prior_dividends, fresh_dividends, "date", action_coverage_start, action_coverage_end,
                    ),
                    legacy_dividends, "date",
                )
                splits = preserve_legacy_event_gaps(
                    replace_dated_history(
                        prior_splits, fresh_splits, "date", action_coverage_start, action_coverage_end,
                    ),
                    legacy_splits, "date",
                )
                resolved_conflicts = (legacy_event_conflicts(dividends, legacy_dividends, "dividends", "amount")
                                      + legacy_event_conflicts(splits, legacy_splits, "splits", "ratio"))
                resolved_conflicts.sort(key=lambda item: (item["family"], item["date"]))
                if legacy_conflicts and resolved_conflicts and full_history_refreshed and confirmed_legacy_resolution(
                    legacy_conflicts, fresh_dividends, fresh_splits, action_coverage_start, action_coverage_end,
                ):
                    action_retrieval["legacy_event_resolution"] = {
                        "status": "confirmed", "fingerprint": legacy_conflict_fingerprint(resolved_conflicts),
                        "verified_at": iso_now(), "verified_session_date": as_of.isoformat(),
                        "source": "Yahoo Finance via yfinance history repair=True", "conflict_count": len(resolved_conflicts),
                    }
                elif conflict_verified and legacy_conflict_fingerprint(resolved_conflicts) == conflict_fingerprint:
                    action_retrieval["legacy_event_resolution"] = dict(prior_legacy_resolution)
                else:
                    action_retrieval.pop("legacy_event_resolution", None)
                action_status["dividends"] = "available" if fresh_dividends else "empty"
                action_status["splits"] = "available" if fresh_splits else "empty"
                action_retrieval.update({
                    "status": "success",
                    "period": "max" if full_history_refreshed else "1y",
                    "full_history_refreshed": full_history_refreshed,
                    "full_history_attempted": full_history_attempted,
                    "full_history_coverage_end": (
                        action_coverage_end.isoformat() if full_history_refreshed
                        else prior_full_coverage_end or None
                    ),
                    "coverage_start": action_coverage_start.isoformat(),
                    "coverage_end": action_coverage_end.isoformat(),
                    "dividend_event_count": len(fresh_dividends),
                    "split_event_count": len(fresh_splits),
                    "stored_repaired_events_reused": False,
                })
        except Exception as exc:
            full_history_refreshed = False
            dividends = prior_dividends
            splits = prior_splits
            action_status["dividends"] = "failed"
            action_status["splits"] = "failed"
            action_retrieval.update({
                "status": "failed",
                "repair_attempt_period": repair_period if forced_repair or actions_changed or new_split_detected else None,
                "failure_reason": f"{type(exc).__name__}: {exc}"[:500],
            })
            print(f"Dividend history unavailable for {symbol}: {type(exc).__name__}: {exc}"[:500], file=sys.stderr)
    action_years: dict[str, set[str]] = {
        "dividends": {str(row.get("date") or "")[:4] for row in prior_dividends + dividends if row.get("date")},
        "splits": {str(row.get("date") or "")[:4] for row in prior_splits + splits if row.get("date")},
    }
    return CorporateActions(
        dividends, splits, prior_dividends, action_status, action_retrieval, action_years,
        fresh_dividends, fresh_splits, legacy_dividends, legacy_splits,
        full_action_history_required, full_history_attempted, full_history_refreshed,
        new_split_detected, market_history_frame,
    )


def persist_corporate_actions(
    client: Any, bucket: str, symbol: str, safe: str, as_of: date,
    actions: CorporateActions, *, object_key, put_json_if_changed, read_json,
    delete_object_if_present, iso_now,
) -> None:
    """Store corrected action partitions, verifying archive writes before continuing."""
    dividends, splits = actions.dividends, actions.splits
    action_retrieval, action_years = actions.retrieval, actions.years
    fresh_dividends, fresh_splits = actions.fresh_dividends, actions.fresh_splits
    legacy_dividends, legacy_splits = actions.legacy_dividends, actions.legacy_splits
    cutoff10 = years_before(as_of, 10).isoformat()
    for family, rows, event_key in (("dividends", dividends, "date"), ("splits", splits, "date")):
        by_year: dict[str, list[dict[str, Any]]] = {}
        archive_by_year: dict[str, list[dict[str, Any]]] = {}
        for row in rows:
            event_date = str(row.get(event_key) or "")[:10]
            if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", event_date):
                continue
            target = by_year if event_date >= cutoff10 else archive_by_year
            target.setdefault(event_date[:4], []).append(row)
        should_persist = action_retrieval.get("status") != "failed" and action_partitions_need_persist(
            fresh_dividends, fresh_splits, legacy_dividends, legacy_splits,
        )
        years = (action_years[family] | set(by_year) | set(archive_by_year)) if should_persist else set()
        for year in sorted(years):
            hot_key = object_key("securities", safe, family, f"{year}.json")
            archive_key = object_key("archive", "events", safe, family, f"{year}.json")
            if archive_by_year.get(year):
                put_json_if_changed(client, bucket, archive_key, {
                    "schema_version": 1, "symbol": symbol, "year": int(year),
                    "records": archive_by_year[year], "action_history": action_retrieval,
                    "updated_at": iso_now(), "source": "Yahoo Finance via yfinance",
                })
                saved = read_json(client, bucket, archive_key)
                if not saved or saved.get("records") != archive_by_year[year]:
                    raise RuntimeError(f"Event archive read-back failed: {archive_key}")
            else:
                delete_object_if_present(client, bucket, archive_key)
            if year in by_year:
                put_json_if_changed(client, bucket, hot_key, {
                    "schema_version": 1, "symbol": symbol, "year": int(year),
                    "records": by_year[year], "action_history": action_retrieval,
                    "updated_at": iso_now(), "source": "Yahoo Finance via yfinance",
                })
            else:
                delete_object_if_present(client, bucket, hot_key)
