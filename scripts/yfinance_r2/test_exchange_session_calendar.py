"""Deterministic 2027–2029 modeled sessions; no network or wall-clock changes."""

from datetime import date, datetime, timedelta
from unittest import TestCase
from unittest.mock import Mock
from zoneinfo import ZoneInfo

import pandas as pd

import calculate_rights_dates as rights
import check_market_day as workflow_calendar
from exchange_session_calendar import calendar_for_dates, latest_completed_xtks_session
from monthly_price_calendar import last_xtks_session_of_month
import sync_v2 as sync


JST = ZoneInfo("Asia/Tokyo")
NY = ZoneInfo("America/New_York")
# Weekday closures from the installed XTKS calendar model (2026-12 snapshot).
# This is a test fixture, not a promise that future legislation or emergencies
# cannot change the schedule; a changed model must be reviewed deliberately.
CLOSED_WEEKDAYS = set("""
2027-01-01 2027-01-11 2027-02-11 2027-02-23 2027-03-22 2027-04-29
2027-05-03 2027-05-04 2027-05-05 2027-07-19 2027-08-11 2027-09-20
2027-09-23 2027-10-11 2027-11-03 2027-11-23 2027-12-31
2028-01-03 2028-01-10 2028-02-11 2028-02-23 2028-03-20 2028-05-03
2028-05-04 2028-05-05 2028-07-17 2028-08-11 2028-09-18 2028-09-22
2028-10-09 2028-11-03 2028-11-23
2029-01-01 2029-01-02 2029-01-03 2029-01-08 2029-02-12 2029-02-23
2029-03-20 2029-04-30 2029-05-03 2029-05-04 2029-07-16 2029-09-17
2029-09-24 2029-10-08 2029-11-23 2029-12-31
2030-01-01 2030-01-02 2030-01-03
""".split())


def modeled_open(day: date) -> bool:
    return day.weekday() < 5 and day.isoformat() not in CLOSED_WEEKDAYS


class ExchangeSessionCalendarTests(TestCase):
    def test_virtual_dates_2027_through_jan10_2030_and_both_entry_points(self):
        last_completed = date(2026, 12, 30)
        day = date(2027, 1, 1)
        days = 0
        while day <= date(2030, 1, 10):
            with self.subTest(day=day):
                before = datetime(day.year, day.month, day.day, 15, 29, tzinfo=JST)
                after = before + timedelta(minutes=1)
                self.assertEqual(workflow_calendar.latest_completed_session(before), last_completed)
                self.assertEqual(sync.latest_completed_xtks_session(before.astimezone(NY)), last_completed)
                calendar = calendar_for_dates("XTKS", day)
                self.assertEqual(calendar.is_session(pd.Timestamp(day)), modeled_open(day))
                if modeled_open(day):
                    last_completed = day
                self.assertEqual(workflow_calendar.latest_completed_session(after), last_completed)
                self.assertEqual(sync.latest_completed_xtks_session(after.astimezone(NY)), last_completed)
            day += timedelta(days=1)
            days += 1
        self.assertEqual(days, 1106)

    def test_every_month_boundary_including_february_leap_day_and_january_2030(self):
        for year in (2027, 2028, 2029, 2030):
            for month in range(1, 13 if year < 2030 else 2):
                with self.subTest(year=year, month=month):
                    next_month = date(year + (month == 12), month % 12 + 1, 1)
                    expected = next_month - timedelta(days=1)
                    # January 2030 fixture extends only to day 10; use the
                    # known calendar model for the rest of that test month.
                    if year == 2030:
                        expected = date(2030, 1, 31)
                    while not modeled_open(expected):
                        expected -= timedelta(days=1)
                    self.assertEqual(last_xtks_session_of_month(year, month), expected)
                    self.assertTrue(sync.is_last_market_session(expected))
        self.assertEqual(last_xtks_session_of_month(2028, 2), date(2028, 2, 29))

    def test_year_end_repair_is_bounded_by_modeled_sessions_across_three_rollovers(self):
        for year in (2027, 2028, 2029):
            target = last_xtks_session_of_month(year, 12)
            with self.subTest(year=year):
                self.assertEqual(sync.recent_year_end_target(target), target)
                calendar = calendar_for_dates("XTKS", target, date(year + 1, 1, 31))
                sessions = calendar.sessions_in_range(pd.Timestamp(target), pd.Timestamp(date(year + 1, 1, 31)))
                for index, session in enumerate(sessions[:9]):
                    self.assertEqual(sync.recent_year_end_target(session.date()), target if index <= 7 else None)

    def test_injected_extraordinary_closure_never_invents_a_completed_session(self):
        now = datetime(2028, 2, 29, 18, 0, tzinfo=JST)
        calendar = Mock()
        calendar.date_to_session.return_value = pd.Timestamp("2028-02-28")
        self.assertEqual(latest_completed_xtks_session(now, calendar=calendar), date(2028, 2, 28))
        calendar.session_close.assert_not_called()

    def test_injected_changed_close_time_respects_calendar_instead_of_fixed_clock(self):
        calendar = Mock()
        calendar.date_to_session.return_value = pd.Timestamp("2028-02-29")
        calendar.session_close.return_value = pd.Timestamp("2028-02-29T08:00:00Z")  # 17:00 JST
        calendar.previous_session.return_value = pd.Timestamp("2028-02-28")
        self.assertEqual(latest_completed_xtks_session(datetime(2028, 2, 29, 16, 59, tzinfo=JST), calendar=calendar), date(2028, 2, 28))
        self.assertEqual(latest_completed_xtks_session(datetime(2028, 2, 29, 17, 0, tzinfo=JST), calendar=calendar), date(2028, 2, 29))

    def test_no_quotes_on_unmodeled_emergency_closure_does_not_advance_publication(self):
        previous = {"market_data_date": "2028-02-28", "items": [{"code": "7203", "price": 100, "quote_date": "2028-02-28"}]}
        candidate = {"items": [{"code": "7203", "price": 100, "quote_date": "2028-02-28"}]}
        with self.assertRaisesRegex(RuntimeError, "less than 95% current closes"):
            sync.validate_publication_quotes(candidate, date(2028, 2, 29), previous, 1)
        self.assertEqual(previous["market_data_date"], "2028-02-28")
        self.assertEqual(previous["items"][0]["price"], 100)

    def test_rights_calendar_includes_lookback_and_next_year_after_2029(self):
        as_of = date(2029, 12, 31)
        calendars = rights.calendars_for_as_of(as_of)
        for calendar in calendars.values():
            self.assertLess(calendar.first_session.date(), date(2024, 1, 1))
            self.assertGreater(calendar.last_session.date(), date(2030, 12, 31))
        self.assertEqual(rights.event_partition_years(as_of.year), range(2024, 2030))
        self.assertIs(calendars["XTKS"], rights.calendars_for_as_of(as_of)["XTKS"])
