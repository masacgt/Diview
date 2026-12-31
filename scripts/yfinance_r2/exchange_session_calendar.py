"""Bound exchange schedules to the dates being processed, not the host clock.

The library describes modeled sessions. A modeled open does not independently
prove that an exchange actually traded (e.g. extraordinary suspension).
Publication still requires observed, exact-session closing prices.
"""

from datetime import date, datetime
from functools import lru_cache
from typing import Any
from zoneinfo import ZoneInfo

import exchange_calendars as xcals
import pandas as pd

JST = ZoneInfo("Asia/Tokyo")


@lru_cache(maxsize=32)
def _year_bounded_calendar(name: str, first_year: int, last_year: int) -> Any:
    # A whole-calendar-year buffer gives previous/next-session queries room at
    # January 1 and December 31; the cache avoids rebuilding for each symbol.
    return xcals.get_calendar(name, start=date(first_year - 1, 1, 1).isoformat(),
                              end=date(last_year + 1, 12, 31).isoformat())


def calendar_for_dates(name: str, start: date, end: date | None = None) -> Any:
    end = start if end is None else end
    if start > end:
        raise ValueError("Exchange calendar range is reversed")
    return _year_bounded_calendar(name, start.year, end.year)


def latest_completed_xtks_session(now: datetime, *, calendar: Any | None = None) -> date:
    current = now.replace(tzinfo=JST) if now.tzinfo is None else now.astimezone(JST)
    calendar = calendar if calendar is not None else calendar_for_dates("XTKS", current.date())
    session = calendar.date_to_session(pd.Timestamp(current.date()), direction="previous")
    if session.date() == current.date():
        close = calendar.session_close(session).to_pydatetime().astimezone(JST)
        if current < close:
            session = calendar.previous_session(session)
    return session.date()
