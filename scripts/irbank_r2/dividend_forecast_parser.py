"""IRBANK disclosure parsing and dividend-per-share normalization."""

from __future__ import annotations

import calendar
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import re
from typing import Any


def decimal_value(value: Any) -> Decimal | None:
    if value is None or isinstance(value, bool):
        return None
    try:
        result = Decimal(str(value))
    except (InvalidOperation, ValueError):
        return None
    return result if result.is_finite() else None


def json_number(value: Decimal) -> int | float:
    return int(value) if value == value.to_integral_value() else float(value)


def round_yen(value: Decimal) -> Decimal:
    return value.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


def _fact_text(facts: list[dict[str, Any]], *element_names: str) -> str:
    accepted = set(element_names)
    return " ".join(str(row.get("value") or "") for row in facts if row.get("element_name") in accepted)


def _forecast_dps_facts(document: dict[str, Any]) -> list[dict[str, Any]]:
    facts = document.get("xbrl_facts")
    if not isinstance(facts, list):
        return []
    result = []
    for row in facts:
        if not isinstance(row, dict) or row.get("element_name") != "DividendPerShare":
            continue
        context = str(row.get("context") or "")
        # Both forms are emitted by IRBANK: ordinary earnings reports omit
        # CurrentMember, while forecast revisions may include it explicitly.
        # Match complete tokens so previous, next-year or unrelated dimensions
        # cannot be mistaken for the current annual forecast.
        tokens = context.split("_")
        allowed = {"CurrentYearDuration", "AnnualMember", "SecondQuarterMember", "YearEndMember",
                   "NonConsolidatedMember", "CurrentMember", "ForecastMember"}
        if (not tokens or tokens[0] != "CurrentYearDuration" or set(tokens) - allowed
                or "NonConsolidatedMember" not in tokens or "ForecastMember" not in tokens
                or sum(token in {"AnnualMember", "SecondQuarterMember", "YearEndMember"} for token in tokens) != 1
                or len(tokens) != len(set(tokens)) or row.get("unit") not in {None, "JPYPerShares"}):
            continue
        value = decimal_value(row.get("value"))
        if value is not None and value >= 0:
            result.append({"context": context, "value": value})
    return result


def _has_forecast_distribution_fact(document: dict[str, Any]) -> bool:
    facts = document.get("xbrl_facts")
    if not isinstance(facts, list):
        return False
    for row in facts:
        if not isinstance(row, dict):
            continue
        element = str(row.get("element_name") or "")
        context = str(row.get("context") or "")
        if (element == "DividendPerShare" or element.startswith("DistributionsPerUnit")) and (
            "ForecastMember" in context and "PreviousMember" not in context
        ):
            return True
    return False


def _has_distribution_element(document: dict[str, Any]) -> bool:
    facts = document.get("xbrl_facts")
    return isinstance(facts, list) and any(
        isinstance(row, dict)
        and (row.get("element_name") == "DividendPerShare"
             or str(row.get("element_name") or "").startswith("DistributionsPerUnit"))
        for row in facts
    )


def _reit_forecast(facts: list[dict[str, Any]], meta: dict[str, Any], as_of: date) -> dict[str, Any] | None:
    """Combine two explicitly reported six-month REIT distributions on a 12-month basis."""
    def fact_date(name: str) -> date | None:
        for row in facts:
            if row.get("element_name") == name:
                try:
                    return date.fromisoformat(str(row.get("value"))[:10])
                except ValueError:
                    return None
        return None

    start = fact_date("CurrentFiscalYearStartDateDEI")
    end = fact_date("CurrentFiscalYearEndDateDEI")
    if start is None or end is None or (end.year - start.year) * 12 + end.month - start.month != 5:
        return None
    if start.day != 1 or end.day != calendar.monthrange(end.year, end.month)[1]:
        return None

    def advance_six_months(value: date) -> date:
        month_index = value.year * 12 + value.month - 1 + 6
        year, month_zero = divmod(month_index, 12)
        return date(year, month_zero + 1, calendar.monthrange(year, month_zero + 1)[1])

    first_end = advance_six_months(end)
    second_end = advance_six_months(first_end)
    # Never keep including a completed distribution in a forward 12-month estimate.
    if first_end <= as_of:
        return None
    components = []
    for context_prefix, period_end in (("NextYearDuration", first_end), ("Next2YearDuration", second_end)):
        matches = []
        for row in facts:
            context = str(row.get("context") or "")
            if (row.get("element_name") != "DistributionsPerUnitIncludingDistributionsInExcessOfProfitREIT"
                    or not context.startswith(context_prefix + "_") or "ForecastMember" not in context
                    or "PreviousMember" in context or row.get("unit") != "JPYPerUnits"):
                continue
            value = decimal_value(row.get("value"))
            if value is not None and value >= 0:
                matches.append(value)
        if not matches or len(set(matches)) != 1:
            return None
        components.append({"period_end": period_end.isoformat(), "reported_dps": json_number(matches[0]),
                           "current_share_basis_dps": json_number(matches[0])})
    doc_id = str(meta.get("doc_id") or "")
    return {
        "status": "available", "fiscal_year": second_end.year, "period_end": second_end.isoformat(),
        "first_period_end": first_end.isoformat(),
        "annual_dps_current_share_basis": json_number(sum(Decimal(str(c["reported_dps"])) for c in components)),
        "amount_basis": "reit_two_period_forecast_including_excess_distributions",
        "disclosed_at": meta.get("disclosed_at"),
        "source_refs": ([{"doc_id": doc_id, "source": meta.get("source") or "tdnet"}] if doc_id else []),
        "components": components,
        "normalization": {"method": "sum_two_reported_six_month_distributions"},
    }


def parse_forecast(document: dict[str, Any], latest_actual_row: dict[str, Any] | None,
                   *, as_of: date | None = None) -> dict[str, Any] | None:
    """Normalize explicit current-year DividendPerShare XBRL facts to one annual DPS."""
    facts = document.get("xbrl_facts")
    if not isinstance(facts, list):
        return None
    facts = [row for row in facts if isinstance(row, dict)]
    reit_forecast = _reit_forecast(facts, document.get("meta") or {},
                                   as_of or datetime.now(timezone(timedelta(hours=9))).date())
    if reit_forecast is not None:
        return reit_forecast
    dps_facts = _forecast_dps_facts({"xbrl_facts": facts})
    if not dps_facts:
        return None

    # Do not select an arbitrary value when equivalent reported contexts differ.
    for member in ("AnnualMember", "SecondQuarterMember", "YearEndMember"):
        if len({row["value"] for row in dps_facts if member in row["context"].split("_")}) > 1:
            return None

    fiscal_end_raw = next((str(row.get("value")) for row in facts
                           if row.get("element_name") == "FiscalYearEnd" and row.get("value")), "")
    period_end = fiscal_end_raw[:10] if re.fullmatch(r"\d{4}-\d{2}-\d{2}.*", fiscal_end_raw) else None
    try:
        end_date = date.fromisoformat(period_end) if period_end else None
    except ValueError:
        return None
    if end_date is None or (as_of is not None and end_date <= as_of):
        return None
    fiscal_year = int(period_end[:4]) if period_end else None

    annual = next((row for row in dps_facts if "AnnualMember" in row["context"]), None)
    components: list[dict[str, Any]] = []
    normalization: dict[str, Any] = {"method": "reported_current_forecast"}
    if annual:
        annual_dps = annual["value"]
        components.append({"period": "annual", "reported_dps": json_number(annual["value"]), "current_share_basis_dps": json_number(annual["value"])})
    else:
        second_quarter = next((row for row in dps_facts if "SecondQuarterMember" in row["context"]), None)
        year_end = next((row for row in dps_facts if "YearEndMember" in row["context"]), None)
        if second_quarter is None or year_end is None:
            return None
        first_half = second_quarter["value"]
        split_notice = "株式分割" in str(document.get("meta", {}).get("title") or "")
        split_notice = split_notice or "株式分割" in _fact_text(facts, "NoticeOfForecastCorrection", "ReasonForDividendForecastCorrection")
        actual_reported = decimal_value((latest_actual_row or {}).get("annual_dps"))
        actual_adjusted = decimal_value((latest_actual_row or {}).get("annual_dps_adjusted"))
        adjustment_factor = actual_reported / actual_adjusted if actual_reported and actual_adjusted and actual_adjusted > 0 else None
        adjusted_first_half = first_half
        if split_notice and adjustment_factor is not None and adjustment_factor > Decimal("1.001"):
            candidate = first_half / adjustment_factor
            # Require the post-split half-year forecasts to agree within one sen.
            # Otherwise the document does not provide enough basis information.
            if abs(round_yen(candidate) - round_yen(year_end["value"])) > Decimal("0.01"):
                return None
            adjusted_first_half = candidate
            normalization = {
                "method": "interim_dps_divided_by_irbank_adjustment_factor",
                "factor": json_number(adjustment_factor),
                "reason": "split announcement and matching post-adjustment half-year DPS",
            }
        annual_dps = adjusted_first_half + year_end["value"]
        components.extend([
            {"period": "second_quarter", "reported_dps": json_number(first_half),
             "current_share_basis_dps": json_number(round_yen(adjusted_first_half))},
            {"period": "year_end", "reported_dps": json_number(year_end["value"]),
             "current_share_basis_dps": json_number(year_end["value"])},
        ])

    if annual_dps < 0:
        return None
    annual_dps = round_yen(annual_dps)
    meta = document.get("meta") if isinstance(document.get("meta"), dict) else {}
    doc_id = str(meta.get("doc_id") or "")
    source = str(meta.get("source") or "tdnet")
    return {
        "status": "available",
        "fiscal_year": fiscal_year,
        "period_end": period_end,
        "annual_dps_current_share_basis": json_number(annual_dps),
        "amount_basis": "irbank_forecast_current_share_basis",
        "disclosed_at": meta.get("disclosed_at"),
        "source_refs": ([{"doc_id": doc_id, "source": source}] if doc_id else []),
        "components": components,
        "normalization": normalization,
    }
