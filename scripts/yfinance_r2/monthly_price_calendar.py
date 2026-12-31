"""XTKS date helpers for December month-end close records."""

from __future__ import annotations

import re
from calendar import monthrange
from datetime import date
from functools import lru_cache
from typing import Any

from exchange_session_calendar import calendar_for_dates


@lru_cache(maxsize=128)
def last_xtks_session_of_month(year: int, month: int) -> date:
    import pandas as pd

    start = pd.Timestamp(date(year, month, 1))
    end = pd.Timestamp(date(year, month, monthrange(year, month)[1]))
    calendar = calendar_for_dates("XTKS", start.date(), end.date())
    sessions = calendar.sessions_in_range(start, end)
    if len(sessions) == 0:
        raise RuntimeError(f"XTKS calendar has no sessions for {year}-{month:02d}")
    return sessions[-1].date()


def last_xtks_session_in_december(year: int) -> date:
    return last_xtks_session_of_month(year, 12)

def normalize_december_price_point(point: dict[str, Any]) -> tuple[dict[str, Any], bool]:
    month = str(point.get("month") or "")
    if not re.fullmatch(r"\d{4}-12", month):
        return point, False
    expected_date = last_xtks_session_in_december(int(month[:4])).isoformat()
    if str(point.get("date") or "")[:10] == expected_date:
        return point, False
    return {**point, "date": expected_date}, True
