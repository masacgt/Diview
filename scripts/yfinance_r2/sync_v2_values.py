"""Value normalization shared by Yahoo v2 collection and publication."""

from __future__ import annotations

from datetime import date, datetime, timezone
import math
from numbers import Real
from typing import Any

UTC = timezone.utc


def finite_number(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, Real):
        return None
    result = float(value)
    return result if math.isfinite(result) else None


def date_value(value: Any) -> date | None:
    if value is None:
        return None
    try:
        if isinstance(value, (int, float)):
            return datetime.fromtimestamp(float(value), UTC).date()
        if hasattr(value, "date"):
            return value.date()
        text = str(value).strip()
        for pattern in ("%Y/%m/%d", "%m/%d/%Y"):
            try:
                return datetime.strptime(text, pattern).date()
            except ValueError:
                pass
        return date.fromisoformat(text[:10])
    except (ValueError, TypeError, OSError, OverflowError):
        return None


def years_before(day: date, years: int) -> date:
    try:
        return day.replace(year=day.year - years)
    except ValueError:
        return day.replace(year=day.year - years, day=28)
