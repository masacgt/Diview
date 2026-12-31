"""One chronological, offline 2027–2029/Jan 2030 endurance scenario.

Real master acquisition, pagination/quota guards, scheduling, collector
orchestration, R2 serialization, publication and identity gates run against
one persistent in-memory object store. Most symbols use a lightweight simulated
provider/collection seam that runs the production exact-close validator; the
representative symbol runs the full collector against raw synthetic charts at
month/year boundaries and recovery checkpoints. This is not a load test or
proof of future actual exchange sessions/provider availability.
"""
from __future__ import annotations

from collections import Counter
from contextlib import ExitStack, redirect_stdout, redirect_stderr
from datetime import date, datetime, time, timedelta, timezone
from io import BytesIO
from itertools import count
import json
import os
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from uuid import UUID
from zoneinfo import ZoneInfo

import pandas as pd
from botocore.exceptions import ClientError
from curl_cffi.requests import Session

import check_market_day as scheduler
import financial_revision
from exchange_session_calendar import calendar_for_dates
from irbank_universe import normalize_securities, validate_snapshot
import sync_v2 as sync
import test_sync_v2 as fixture_tests

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "irbank_r2"))
import refresh_yfinance_universe as master  # noqa: E402
import refresh_v2_dividends as irbank  # noqa: E402


JST = ZoneInfo("Asia/Tokyo")
START = date(2027, 1, 1)
END = date(2030, 1, 10)
REPRESENTATIVE = "1001"
BASE_CODES = {str(code) for code in range(1001, 1021)} | {"92025"}
FIXTURE_MINIMUM = 18  # Only the artificial cohort size, never production gates.
MANIFEST = sync.object_key("manifest.json")
SCHEDULE = sync.object_key("schedules", "current.json")
MASTER = sync.IRBANK_UNIVERSE_R2_KEY
ISSUERS = sync.object_key("issuer_dividends", "current.json")


class VirtualClock(datetime):
    current = datetime(2026, 12, 29, 2, 17, tzinfo=JST)

    @classmethod
    def now(cls, tz=None):
        return cls.current.replace(tzinfo=None) if tz is None else cls.current.astimezone(tz)


class MemoryR2:
    """Minimal boto-compatible byte store; a failed PUT never mutates an object."""

    def __init__(self):
        self.objects = {}
        self.fail_key_once = None

    def get_object(self, *, Bucket, Key, **kwargs):
        if Key not in self.objects:
            raise ClientError({"Error": {"Code": "NoSuchKey"}}, "GetObject")
        return {"Body": BytesIO(self.objects[Key])}

    def put_object(self, *, Bucket, Key, Body, **kwargs):
        if Key == self.fail_key_once:
            self.fail_key_once = None
            raise OSError(f"fixture interrupted PUT {Key}")
        self.objects[Key] = bytes(Body)

    def delete_object(self, *, Bucket, Key, **kwargs):
        self.objects.pop(Key, None)

    def get_paginator(self, operation):
        assert operation == "list_objects_v2"
        return self

    def paginate(self, *, Bucket, Prefix):
        return [{"Contents": [{"Key": key} for key in sorted(self.objects) if key.startswith(Prefix)]}]

    def document(self, key):
        return json.loads(self.objects[key]) if key in self.objects else None

    def committed(self):
        manifest = self.document(MANIFEST)
        return self.document(sync.object_key("catalog", "generations", manifest["active_generation"] + ".json")) if manifest else None


def fixture_validate(value, **kwargs):
    return validate_snapshot(value, minimum_security_count=FIXTURE_MINIMUM, **kwargs)


def fixture_normalize(value):
    return normalize_securities(value, minimum_security_count=FIXTURE_MINIMUM)


def code_path(code):
    return code + "0" if len(code) == 4 else code


def price_for(code, day):
    return round(100 + (day - date(2020, 1, 1)).days * 0.1 + sum(map(ord, code)), 2)


class EnduranceFixture:
    def __init__(self, root):
        self.r2 = MemoryR2()
        self.root = root
        self.output = root / "workflow-output.txt"
        self.metrics = root / "metrics.json"
        self.calls = Counter()
        self.irbank_calls = Counter()
        self.real_collect_days = set()
        self.real_history_calls = Counter()
        self.collect_day = None
        self.real_collect = sync.collect_symbol
        self.published_dates = set()
        self.first_publication = {}
        self.scheduler_decisions = 0
        self.skipped_slots = 0
        self.rejected = 0
        self.interrupted = 0
        self.old_issuer_profile = None

    def provider_rows(self, day):
        codes = set(BASE_CODES)
        if day >= date(2027, 5, 10):
            codes.add("130A")
        if day == date(2027, 6, 7):
            codes.remove("1002")  # transient list omission, no delisting evidence
        if date(2027, 6, 14) <= day < date(2028, 4, 3):
            codes.remove("1003")  # explicit future-effective delisting arrives below
        rows = [{"code": code_path(code), "name": self.name(code, day)} for code in sorted(codes)]
        if day == date(2027, 5, 12):
            return rows[:18]  # structurally complete but sudden >10% loss
        return rows

    @staticmethod
    def edinet(code, day):
        if code == "1003" and day >= date(2028, 4, 3):
            return "E99993"
        return "E" + str(sum((index + 1) * ord(ch) for index, ch in enumerate(code))).zfill(5)

    @staticmethod
    def name(code, day):
        if code == "1004" and day >= date(2028, 7, 3):
            return "Renamed 1004"
        if code == "1003" and day >= date(2028, 4, 3):
            return "Different issuer 1003"
        return f"Issuer {code}"

    def irbank_http(self, request, **kwargs):
        url = urlsplit(request.full_url)
        assert url.netloc == "api.irbank.net"
        day = VirtualClock.current.date()
        self.irbank_calls[(day, url.path)] += 1
        cursor = parse_qs(url.query).get("cursor", [None])[0]
        if url.path.endswith("/usage"):
            body = {"remaining": 200}
        elif url.path.endswith("/securities"):
            rows = self.provider_rows(day)
            if day == date(2027, 1, 12) and cursor:
                body = {"securities": rows[10:], "total_count": len(rows) + 1}  # broken pagination
            elif day == date(2027, 2, 15) and cursor:
                raise HTTPError(request.full_url, 429, "fixture", {"Retry-After": "120"}, BytesIO())
            elif day == date(2027, 3, 10) and cursor:
                raise TimeoutError("fixture IRBANK transport outage")
            elif cursor:
                body = {"securities": rows[10:], "total_count": len(rows)}
            else:
                body = {"securities": rows[:10], "next_cursor": "page2", "total_count": len(rows)}
        else:
            code = master.display_code(url.path.rsplit("/", 1)[-1])
            if code == "1002" and day == date(2027, 6, 7):
                raise HTTPError(request.full_url, 404, "fixture", {}, BytesIO())
            body = {"code": code_path(code), "name": self.name(code, day),
                    "edinet_code": self.edinet(code, day), "listing_status": "listed"}
            if code == "1003" and date(2027, 6, 14) <= day < date(2028, 4, 3):
                body.update(listing_status="delisted", delisting_date="2027-06-16")
        response = BytesIO(json.dumps(body).encode())
        response.headers = {}
        return response

    def master_refresh(self, day):
        VirtualClock.current = datetime.combine(day, time(2, 17), JST)
        self.output.write_text("", encoding="utf-8")
        with patch.object(sys, "argv", ["refresh", "--bucket", "fixture", "--max-api-requests", "200"]):
            result = master.main()
        report = dict(line.split("=", 1) for line in self.output.read_text().splitlines())
        assert result == 0 and report["status"] in {"fresh", "updated"}, report
        assert int(report["requests_used"]) <= 200
        return report

    def chart(self, code, day, *, start=None, end=None, interval="1d", period="1y"):
        if start is None:
            start = day - timedelta(days=14 if period == "5d" else 8 * 366 if period == "max" else 370)
        else:
            start = pd.Timestamp(start).date()
        if end is None:
            end = day + timedelta(days=1)
        else:
            end = pd.Timestamp(end).date()
        calendar = calendar_for_dates("XTKS", start, end)
        dates = [session.date() for session in calendar.sessions_in_range(pd.Timestamp(start), pd.Timestamp(end))
                 if session.date() < end and session.date() <= day]
        if day == date(2029, 12, 28) and code == REPRESENTATIVE:
            dates = [value for value in dates if value != day]  # late final close
        if interval == "1mo":
            monthly = {}
            for value in dates:
                monthly[(value.year, value.month)] = value
            dates = list(monthly.values())
            index = pd.DatetimeIndex([date(value.year, value.month, 1) for value in dates], tz=JST)
        else:
            index = pd.DatetimeIndex(dates, tz=JST)
        dividends = [20.0 if value == sync.last_xtks_session_of_month(value.year, value.month)
                     and value.month in (3, 9) else 0.0 for value in dates]
        return pd.DataFrame({"Close": [price_for(code, value) for value in dates],
                             "Dividends": dividends, "Stock Splits": [0.0] * len(dates)}, index=index)

    def ticker(self, symbol):
        code = symbol.removesuffix(".T")
        assert code == REPRESENTATIVE  # all other provider access must use the bounded seam
        ticker = fixture_tests.OfflineFinancialSyncTests.ticker()
        ticker.get_info.return_value = {"currency": "JPY", "financialCurrency": "JPY", "shortName": self.name(code, self.collect_day)}
        ticker.calendar = {"Ex-Dividend Date": self.collect_day + timedelta(days=20)}

        def history(**kwargs):
            self.real_history_calls[(self.collect_day, kwargs.get("interval", "1d"))] += 1
            return self.chart(code, self.collect_day, start=kwargs.get("start"), end=kwargs.get("end"),
                              interval=kwargs.get("interval", "1d"), period=kwargs.get("period", "1y"))

        ticker.history.side_effect = history
        return ticker

    def collect(self, client, bucket, code, symbol, day, **kwargs):
        self.calls[(day, code)] += 1
        self.collect_day = day
        if day == date(2027, 7, 5):
            # Unmodeled closure/whole-source failure: no valid closing quote.
            sync.completed_close_for_session([{"date": "2027-07-02", "close": 101}], day)
        if day == date(2027, 3, 15) and code == "1020" and kwargs["attempt_count"] == 1:
            raise RuntimeError("HTTP Error 429: fixture Yahoo temporarily unavailable")
        if day == date(2027, 4, 12) and code in {"1019", "1020"} and kwargs["attempt_count"] == 1:
            sync.completed_close_for_session([{"date": day.isoformat(), "close": float("nan")}], day)

        if code == REPRESENTATIVE and (sync.is_last_market_session(day) or sync.recent_year_end_target(day) is not None):
            self.real_collect_days.add(day)
            return self.real_collect(client, bucket, code, symbol, day, **kwargs)

        # Lightweight provider seam: still run the actual exact-date quote
        # validator, R2 writer, profile/current merge and catalog constructor.
        previous_session = calendar_for_dates("XTKS", day).previous_session(pd.Timestamp(day)).date()
        quote = sync.completed_close_for_session([
            {"date": previous_session.isoformat(), "close": price_for(code, previous_session)},
            {"date": day.isoformat(), "close": price_for(code, day)},
        ], day)
        prefix = sync.object_key("securities", symbol)
        profile = sync.read_json(client, bucket, prefix + "/profile.json") or {}
        profile = {**profile, "display_name": self.name(code, day)}
        current = sync.read_json(client, bucket, prefix + "/current.json") or {}
        current["price"] = {**quote, "currency": "JPY"}
        current["updated_at"] = sync.iso_now()
        current.setdefault("field_status", {})["price"] = "available"
        state = {**kwargs["prior_sync_document"], "status": "ok", "last_success_session_date": day.isoformat(),
                 "last_success_at": sync.iso_now(), "failure_reason": None}
        # Preserve full collector-specific standing metadata and history during
        # the lightweight days; do not invent financial/current dividend data.
        sync.put_json_if_changed(client, bucket, prefix + "/profile.json", profile)
        sync.put_json_if_changed(client, bucket, prefix + "/current.json", current)
        sync.put_json_if_changed(client, bucket, prefix + "/sync.json", state)
        item = sync.catalog_item_from_documents(code, kwargs["universe_entry"], profile, current, state)
        return {"status": "ok", "catalog_item": item}

    def run_slot(self, day, hour, minute):
        VirtualClock.current = datetime.combine(day, time(hour, minute), JST)
        self.output.write_text("", encoding="utf-8")
        before = self.r2.committed()
        before_manifest = self.r2.document(MANIFEST)
        self.scheduler_decisions += 1
        assert scheduler.main() == 0
        decision = dict(line.split("=", 1) for line in self.output.read_text().splitlines())
        target = date.fromisoformat(decision["session_date"])
        if decision["is_open"] == "false":
            self.skipped_slots += 1
            assert self.r2.committed() == before
            return

        if (day, hour, minute) == (date(2027, 12, 30), 18, 37):
            self.r2.fail_key_once = MANIFEST
        elif (day, hour, minute) == (date(2028, 12, 29), 18, 37):
            self.r2.fail_key_once = SCHEDULE
        try:
            result = sync.run(publish=True, max_workers=1, dry_run=False, target_session=target)
        except OSError as error:
            assert "fixture interrupted PUT" in str(error), error
            self.interrupted += 1
            if MANIFEST in str(error):
                assert self.r2.committed() == before
                assert self.r2.document(MANIFEST) == before_manifest
            else:
                # A failed mutable schedule mirror cannot roll back a committed generation.
                assert self.r2.committed()["market_data_date"] == target.isoformat()
                self.published_dates.add(target)
                self.first_publication.setdefault(target, VirtualClock.current)
            return
        except RuntimeError as error:
            assert "Refusing catalog publication" in str(error), (target, error)
            self.rejected += 1
            assert self.r2.committed() == before, (target, error)
            assert self.r2.document(MANIFEST)["active_generation"] == before_manifest["active_generation"]
            return

        catalog = self.r2.committed()
        assert result in (0, 1)
        assert catalog["market_data_date"] == target.isoformat(), (target, catalog["market_data_date"])
        if before:
            assert catalog["market_data_date"] >= before["market_data_date"]
        assert catalog["generation"].startswith(target.isoformat() + "-")
        assert all(row.get("quote_date") == target.isoformat() if row.get("price") is not None
                   else row.get("quote_date") is None for row in catalog["items"])
        master_rows = {row["code"]: row for row in catalog["listing_master"]}
        assert len(master_rows) == len(catalog["listing_master"])
        assert all(row["code"] in master_rows for row in catalog["items"])
        blocked = set(catalog.get("identity_review_codes", ())) | set(catalog.get("identity_pending_codes", ()))
        assert not blocked & {row["code"] for row in catalog["items"]}
        self.published_dates.add(target)
        self.first_publication.setdefault(target, VirtualClock.current)

    def install(self, stack):
        # The only external seams: fake HTTP response bytes, fake ticker, and
        # in-memory boto client. All test timestamps are explicit JST values.
        stack.enter_context(patch.dict(os.environ, {"GITHUB_OUTPUT": str(self.output),
            "RECOVER_UNPUBLISHED_ONLY": "true", "ALLOW_CLOSED_MARKET": "false",
            "R2_BUCKET": "fixture", "CLOUDFLARE_ACCOUNT_ID": "fixture", "R2_ACCESS_KEY_ID": "fixture",
            "R2_SECRET_ACCESS_KEY": "fixture", "YFINANCE_SYNC_METRICS_PATH": str(self.metrics),
            "YFINANCE_UNIVERSE_SNAPSHOT_PATH": "", "YFINANCE_AUTO_UPGRADE": "0"}))
        for module in (scheduler, master, irbank, sync, financial_revision):
            stack.enter_context(patch.object(module, "datetime", VirtualClock))
        stack.enter_context(patch.object(irbank.time, "time", side_effect=lambda: VirtualClock.current.timestamp()))
        stack.enter_context(patch.object(irbank.time, "sleep", return_value=None))
        stack.enter_context(patch.object(scheduler.boto3, "client", return_value=self.r2))
        stack.enter_context(patch.object(irbank, "make_r2_client", return_value=self.r2))
        stack.enter_context(patch.object(irbank, "required_env", return_value="fixture"))
        stack.enter_context(patch.object(irbank, "wait_for_api_slot", return_value=None))
        stack.enter_context(patch.object(irbank, "urlopen", side_effect=self.irbank_http))
        stack.enter_context(patch.object(master, "normalize_securities", side_effect=fixture_normalize))
        stack.enter_context(patch.object(master, "validate_snapshot", side_effect=fixture_validate))
        stack.enter_context(patch.object(sync, "validate_snapshot", side_effect=fixture_validate))
        stack.enter_context(patch.object(sync.collector, "configure_yfinance", return_value=None))
        stack.enter_context(patch.object(sync.collector, "get_client", return_value=self.r2))
        stack.enter_context(patch.object(sync.collector, "required_env", return_value="fixture"))
        stack.enter_context(patch.object(sync.yf, "Ticker", side_effect=self.ticker))
        stack.enter_context(patch.object(sync, "collect_symbol", side_effect=self.collect))
        # Fail the test rather than accidentally contact a provider if a future
        # implementation bypasses one of the explicit fixture seams.
        stack.enter_context(patch.object(Session, "request", side_effect=AssertionError("Unexpected external HTTP in endurance fixture")))
        stack.enter_context(patch("socket.create_connection", side_effect=AssertionError("Unexpected external socket in endurance fixture")))
        # Provider call-rate transport is intentionally replaced; fixture
        # asserts application retry caps, not actual Yahoo requests per second.
        limiter = Mock(requests_per_second=8, request_count=0, http_429_count=0)
        limiter.__enter__ = Mock(return_value=limiter)
        limiter.__exit__ = Mock(return_value=False)
        stack.enter_context(patch.object(sync, "GlobalHttpRateLimiter", return_value=limiter))
        ids = count(1)
        for module in (sync, financial_revision):
            stack.enter_context(patch.object(module, "uuid4", side_effect=lambda: UUID(int=next(ids))))


class ThreeYearEnduranceTests(TestCase):
    def test_continuous_virtual_master_market_and_publication_lifecycle(self):
        with TemporaryDirectory() as directory, ExitStack() as stack:
            fixture = EnduranceFixture(Path(directory))
            fixture.install(stack)
            # Suppress thousands of ordinary run lines; failing assertions retain
            # their exact date/subtest and the real collector metrics artifact.
            with open(os.devnull, "w", encoding="utf-8") as quiet, redirect_stdout(quiet), redirect_stderr(quiet):
                fixture.master_refresh(date(2026, 12, 29))
                fixture.master_refresh(date(2026, 12, 30))
                # Prior issuer evidence survives both retirement and code reuse;
                # it belongs to the old issuer, never the new security code owner.
                issuer_evidence = json.dumps({"items": {"1003": {"edinet_code": fixture.edinet("1003", date(2026, 12, 30)),
                    "name": "Issuer 1003", "actual": {"annual_dps": 77}}}}).encode()
                fixture.r2.put_object(Bucket="fixture", Key=ISSUERS, Body=issuer_evidence)
                fixture.run_slot(date(2026, 12, 30), 18, 37)
                day = START
                while day <= END:
                    with self.subTest(day=day):
                        if day.weekday() in range(1, 6):
                            fixture.run_slot(day, 0, 47)
                        original = fixture.r2.objects[MASTER]
                        if day in {date(2027, 1, 12), date(2027, 2, 15), date(2027, 3, 10), date(2027, 5, 12)}:
                            with self.assertRaises((ValueError, RuntimeError)):
                                fixture.master_refresh(day)
                            self.assertEqual(fixture.r2.objects[MASTER], original)
                        else:
                            fixture.master_refresh(day)
                        if day.weekday() in range(1, 6):
                            fixture.run_slot(day, 7, 47)
                        if day.weekday() < 5 and day != date(2028, 2, 29):
                            fixture.run_slot(day, 18, 37)
                            if day == date(2027, 3, 15):
                                failed = next(row for row in fixture.r2.committed()["items"] if row["code"] == "1020")
                                self.assertIsNone(failed["price"])
                                self.assertIsNone(failed["quote_date"])
                                self.assertTrue(fixture.r2.document(SCHEDULE)["retry_pending"])
                            fixture.run_slot(day, 21, 17)
                            if day == date(2027, 3, 15):
                                recovered = next(row for row in fixture.r2.committed()["items"] if row["code"] == "1020")
                                self.assertEqual(recovered["price"], price_for("1020", day))
                                self.assertFalse(fixture.r2.document(SCHEDULE)["retry_pending"])

                        rows = {row["security_code_display"]: row for row in fixture.r2.document(MASTER)["securities"]}
                        if day == date(2027, 5, 10):
                            self.assertEqual(rows["130A"]["irbank_source_code"], "130A0")
                            self.assertEqual(rows["130A"]["listing_status"], "active")
                            self.assertIn("130A", {row["code"] for row in fixture.r2.committed()["items"]})
                        elif day == date(2027, 6, 7):
                            self.assertTrue(rows["1002"]["collection_eligible"])
                            self.assertEqual(rows["1002"]["listing_status"], "unknown")
                        elif day == date(2027, 6, 8):
                            self.assertEqual(rows["1002"]["listing_status"], "active")
                        elif day == date(2027, 6, 14):
                            self.assertTrue(rows["1003"]["collection_eligible"])
                            old_key = sync.object_key("securities", "1003.T", "profile.json")
                            fixture.old_issuer_profile = fixture.r2.objects[old_key]
                        elif day == date(2027, 6, 16):
                            self.assertFalse(rows["1003"]["collection_eligible"])
                            self.assertNotIn((day, "1003"), fixture.calls)
                            listing = next(row for row in fixture.r2.committed()["listing_master"] if row["code"] == "1003")
                            self.assertEqual(listing["listing_status"], "inactive")
                            self.assertEqual(listing["quote_status"], "unavailable")
                        elif day == date(2028, 3, 1):
                            leap_point = next(point for point in sync.read_monthly_points(fixture.r2, "fixture", "1001.T", 2028)
                                              if point["month"] == "2028-02")
                            self.assertEqual(leap_point["date"], "2028-02-29")
                            self.assertEqual(leap_point["close"], price_for(REPRESENTATIVE, date(2028, 2, 29)))
                            self.assertEqual(leap_point["verification_status"], "verified")
                        elif day == date(2028, 4, 3):
                            self.assertTrue(rows["1003"]["collection_eligible"])
                            self.assertIn("1003", fixture.r2.document(MANIFEST)["identity_review_codes"])
                            self.assertEqual(fixture.r2.objects[sync.object_key("securities", "1003.T", "profile.json")], fixture.old_issuer_profile)
                            self.assertEqual(fixture.r2.objects[ISSUERS], issuer_evidence)
                            self.assertNotIn("1003", {row["code"] for row in fixture.r2.committed()["items"]})
                        elif day == date(2028, 7, 3):
                            self.assertEqual(rows["1004"]["name"], "Renamed 1004")
                            self.assertNotIn("1004", fixture.r2.document(MANIFEST)["identity_review_codes"])
                        elif day == date(2029, 12, 28):
                            state = fixture.r2.document(sync.object_key("securities", "1001.T", "sync.json"))
                            self.assertEqual(state["year_end_price_status"], "missing")
                            self.assertNotEqual(state["year_end_price_verified_session"], day.isoformat())
                            self.assertFalse(any(point["month"] == "2029-12" and point.get("verification_status") == "verified"
                                for point in sync.read_monthly_points(fixture.r2, "fixture", "1001.T", 2029)))
                        elif day == date(2030, 1, 4):
                            state = fixture.r2.document(sync.object_key("securities", "1001.T", "sync.json"))
                            self.assertEqual(state["year_end_price_verified_session"], "2029-12-28")
                            self.assertEqual(state["year_end_price_status"], "verified")
                        day += timedelta(days=1)

            # 429 stops immediately; transport retries remain bounded; malformed
            # list never replaces the last complete snapshot (verified above).
            for day, expected in [(date(2027, 1, 12), 2), (date(2027, 2, 15), 2), (date(2027, 3, 10), 6)]:
                self.assertEqual(fixture.irbank_calls[(day, "/v1/securities")], expected)
            self.assertTrue(all(count <= sync.MAX_DAILY_ATTEMPTS for count in fixture.calls.values()))
            daily_requests = Counter()
            for (day, _path), attempts in fixture.irbank_calls.items():
                daily_requests[day] += attempts
            self.assertTrue(all(attempts <= 200 for attempts in daily_requests.values()))
            self.assertEqual(fixture.calls[(date(2027, 3, 15), "1020")], 2)
            self.assertEqual(fixture.calls[(date(2027, 3, 15), "1001")], 1)
            self.assertEqual(fixture.calls[(date(2027, 4, 12), "1019")], 2)
            self.assertEqual(fixture.calls[(date(2027, 4, 12), "1001")], 1)
            self.assertTrue(all(fixture.calls[(date(2027, 7, 5), code)] <= sync.MAX_DAILY_ATTEMPTS for code in BASE_CODES))
            self.assertNotIn(date(2027, 7, 5), fixture.published_dates)
            self.assertIn(date(2027, 7, 6), fixture.published_dates)
            self.assertIn(date(2028, 2, 29), fixture.published_dates)  # missed evening, recovered next morning
            self.assertEqual(fixture.first_publication[date(2028, 2, 29)], datetime(2028, 3, 1, 0, 47, tzinfo=JST))
            self.assertEqual(fixture.interrupted, 2)
            self.assertGreaterEqual(fixture.rejected, 2)
            self.assertGreater(fixture.scheduler_decisions, 2500)
            self.assertGreater(fixture.skipped_slots, 1000)
            modeled = {session.date() for session in calendar_for_dates("XTKS", START, END)
                       .sessions_in_range(pd.Timestamp(START), pd.Timestamp(END))}
            self.assertEqual(fixture.published_dates, (modeled - {date(2027, 7, 5)}) | {date(2026, 12, 30)})
            self.assertGreater(len(fixture.real_collect_days), 35)
            self.assertEqual(fixture.r2.committed()["market_data_date"], END.isoformat())
            self.assertEqual(fixture.r2.document(sync.object_key("securities", "1003.T", "sync.json"))["last_success_session_date"], "2027-06-15")
            for year, expected in ((2026, date(2026, 12, 30)), (2027, date(2027, 12, 30)), (2028, date(2028, 12, 29)), (2029, date(2029, 12, 28))):
                points = sync.read_monthly_points(fixture.r2, "fixture", "1001.T", year)
                final = next(point for point in points if point["month"] == f"{year}-12")
                self.assertEqual(final["date"], expected.isoformat())
                self.assertEqual(final["close"], price_for(REPRESENTATIVE, expected))
                self.assertEqual(final["verification_status"], "verified")
            print(f"Virtual endurance: {(END - START).days + 1} days, {len(fixture.published_dates)} published sessions incl seed, "
                  f"{fixture.scheduler_decisions} scheduler decisions, {fixture.skipped_slots} skips, "
                  f"{sum(fixture.calls.values())} fixture symbol attempts, {len(fixture.real_collect_days)} full-collector dates, "
                  f"{sum(fixture.irbank_calls.values())} IRBANK fixture HTTP calls, {fixture.rejected} rejected publications, {fixture.interrupted} interrupted writes")
