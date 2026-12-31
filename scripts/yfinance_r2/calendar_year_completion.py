"""Finalize calendar-year distributions only from the existing verified history range."""
from __future__ import annotations

from datetime import date
from functools import lru_cache
from typing import Any

from exchange_session_calendar import calendar_for_dates
from sync_v2_values import date_value, finite_number


@lru_cache(maxsize=128)
def year_sessions(year: int) -> tuple[date, date]:
    import pandas as pd
    start, end = date(year, 1, 1), date(year, 12, 31)
    sessions = calendar_for_dates("XTKS", start, end).sessions_in_range(pd.Timestamp(start), pd.Timestamp(end))
    return sessions[0].date(), sessions[-1].date()


def completed_target(session: date, today: date) -> int:
    # The market-session date remains the quote date. On a legitimate January
    # recovery of December's final session, advance only the calendar clock.
    if (today.year == session.year + 1 and today.month == 1 and session.month == 12
            and session == year_sessions(session.year)[1]):
        return session.year
    return session.year - 1


def successful_interval(history: Any, session: date) -> tuple[date, date] | None:
    if not isinstance(history, dict) or history.get("status") != "success":
        return None
    start, end = date_value(history.get("coverage_start")), date_value(history.get("coverage_end"))
    if start is None or end is None or not start <= end <= session:
        return None
    return start, end


def retained_event_count_matches(history: dict[str, Any], interval: tuple[date, date],
                                 events: list[dict[str, Any]], splits: list[dict[str, Any]]) -> bool:
    """Do not mistake a missing stored event partition for a verified zero."""
    for key, rows, field in (("dividend_event_count", events, "amount"),
                             ("split_event_count", splits, "ratio")):
        expected = history.get(key)
        if type(expected) is not int or expected < 0:
            return False
        dates = {day for row in rows if isinstance(row, dict)
                 and (day := date_value(row.get("date"))) is not None
                 and interval[0] <= day <= interval[1]
                 and (finite_number(row.get(field)) or 0) > 0}
        # Legacy gaps may be retained beyond the observed provider event set.
        # Fewer stored dates than the successful response is never complete.
        if len(dates) < expected:
            return False
    return True


@lru_cache(maxsize=128)
def supported_year_sessions(year: int) -> tuple[date, date] | None:
    try:
        return year_sessions(year)
    except (ValueError, OverflowError, IndexError):
        # Cache the unsupported result, avoiding repeated calendar exceptions
        # across the thousands of securities in the daily collector.
        return None


def covered(year: int, intervals: list[tuple[date, date]]) -> bool:
    if not intervals:
        return False
    bounds = supported_year_sessions(year)
    if bounds is None:
        return False
    first, last = bounds
    # Combine only genuinely overlapping successful ranges. A gap is not evidence.
    merged: list[list[date]] = []
    for start, end in sorted(intervals):
        if merged and start <= merged[-1][1]:
            merged[-1][1] = max(end, merged[-1][1])
        else:
            merged.append([start, end])
    return any(start <= first and end >= last for start, end in merged)


def existing_records(previous: Any, target: int) -> dict[int, dict[str, Any]]:
    records: dict[int, dict[str, Any]] = {}
    rows = previous.get("annual_records") if isinstance(previous, dict) else None
    for row in rows if isinstance(rows, list) else []:
        if not isinstance(row, dict):
            continue
        year = row.get("calendar_year")
        amount = finite_number(row.get("calendar_year_distribution_per_share"))
        if type(year) is int and 1900 <= year <= target and amount is not None and amount >= 0:
            records[year] = dict(row)
    return records


def derive(records: dict[int, dict[str, Any]], anchor: int | None) -> tuple[int | None, int | None]:
    if anchor is None or anchor - 1 not in records:
        return None, None
    increase = no_cut = 0
    for strict in (True, False):
        count, year = 0, anchor
        while year - 1 in records:
            a = finite_number(records[year]["calendar_year_distribution_per_share"])
            b = finite_number(records[year - 1]["calendar_year_distribution_per_share"])
            if a < b or (strict and a == b):
                break
            count += 1
            year -= 1
        if strict:
            increase = count
        else:
            no_cut = count
    return increase, no_cut


def annual_completion_metrics(events: list[dict[str, Any]], previous: Any, *,
                              session: date, today: date, retrieval: Any,
                              prior_retrieval: Any, action_status: dict[str, Any],
                              prior_action_status: dict[str, Any], updated_at: str,
                              allow_new_records: bool = True,
                              splits: list[dict[str, Any]] | None = None) -> dict[str, Any]:
    target = completed_target(session, today)
    previous = previous if isinstance(previous, dict) else {}
    records = existing_records(previous, target)
    old_proof = previous.get("completed_calendar_year")
    previously_verified = (isinstance(old_proof, dict) and old_proof.get("year") == target
                           and old_proof.get("status") == "available" and target in records)
    valid = {"available", "empty"}
    current_ok = all(action_status.get(key) in valid for key in ("dividends", "splits"))
    current = successful_interval(retrieval, session) if current_ok and allow_new_records else None
    if current and splits is not None and not retained_event_count_matches(retrieval, current, events, splits):
        current = None
    prior_ok = all(prior_action_status.get(key) in valid for key in ("dividends", "splits"))
    prior = successful_interval(prior_retrieval, session) if prior_ok and current else None
    intervals = [interval for interval in (prior, current) if interval is not None]
    totals: dict[int, float] = {}
    seen: set[tuple[str, float]] = set()
    duplicate_dates: set[str] = set()
    values_by_date: dict[str, float] = {}
    for row in events:
        day = date_value(row.get("date")) if isinstance(row, dict) else None
        amount = finite_number(row.get("amount")) if isinstance(row, dict) else None
        if day is None or not 1900 <= day.year <= target or amount is None or amount <= 0:
            continue
        key = day.isoformat()
        if key in values_by_date and values_by_date[key] != amount:
            duplicate_dates.add(key)
        values_by_date[key] = amount
        if (key, amount) in seen:
            continue
        seen.add((key, amount))
        totals[day.year] = totals.get(day.year, 0.0) + amount
    conflict_years = {int(key[:4]) for key in duplicate_dates}
    # Only consider the loaded years; no invented rows for older unobserved years.
    # A fully covered no-event year is evidence of no observed distribution,
    # not an assumption based on a missing partition. It is distinct in the row.
    candidates = set(totals) | {target}
    if records or totals:
        candidates.update(range(min(set(records) | set(totals)), target + 1))
    proved = False
    for year in sorted(candidates):
        # Older years may lie outside the loaded recent partitions. A prior
        # max-range timestamp alone cannot authorize replacing them with zero.
        # Refresh historical rows only from today's full resolved history;
        # otherwise keep them exactly as previously stored.
        if year != target and not (current and retrieval.get("full_history_refreshed") is True):
            continue
        year_intervals = intervals if year == target else [current]
        if year in conflict_years or not covered(year, year_intervals):
            continue
        amount = round(totals.get(year, 0.0), 8)
        records[year] = {
            "calendar_year": year,
            "calendar_year_distribution_per_share": amount,
            "amount_basis": "yfinance_split_adjusted_assumption",
            "record_basis": ("no_observed_distribution_verified_full_year" if amount == 0
                             else "observed_distribution_total"),
            "source": "Yahoo Finance via yfinance",
        }
        if year == target:
            proved = True
    # A verified prior record remains available on later failed attempts. Never
    # substitute an unverified partial candidate or an assumed zero.
    # If new incomplete evidence contradicts a previously verified annual total,
    # preserve that record but don't represent it as newly confirmed.
    if previously_verified and current_ok and allow_new_records and not proved:
        old_amount = finite_number(records[target].get("calendar_year_distribution_per_share"))
        if target in totals and round(totals[target], 8) != old_amount:
            previously_verified = False
    completion = "available" if proved or previously_verified else "unverified" if target in records else "pending"
    proof = {"year": target, "status": completion}
    if completion != "available" and target in totals and target not in conflict_years:
        proof["observed_distribution_per_share"] = round(totals[target], 8)
    anchor = target if completion == "available" else max(records, default=None)
    increases, no_cuts = derive(records, anchor)
    status = ("available" if completion == "available" and increases is not None and current_ok
              else "stale" if records and (completion != "available" or not current_ok)
              else "insufficient_history" if current_ok else "failed")
    return {
        "history_basis": "calendar_year_observed_distributions",
        "annual_records": [records[year] for year in sorted(records)],
        "latest_completed_year": anchor,
        "completed_calendar_year": proof,
        "consecutive_increase_years": increases,
        "no_cut_years": no_cuts,
        "status": status,
        "updated_at": updated_at,
        "source": "Yahoo Finance via yfinance",
    }
