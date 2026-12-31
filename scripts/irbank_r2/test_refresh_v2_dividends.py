import hashlib
import json
import unittest
import os
import sys
import tempfile
from contextlib import redirect_stdout
from datetime import date, datetime, timedelta, timezone
from io import BytesIO, StringIO
from pathlib import Path
from unittest.mock import patch

from refresh_v2_dividends import (
    ApiFailure,
    DEFAULT_R2_KEY,
    DIVIDEND_SHARD_MANIFEST_KEY,
    DIVIDEND_SHARD_ROOT,
    MAX_DISCLOSURE_LIST_PAGES,
    activate_dividend_index_shards,
    build_dividend_index_shards,
    fetch_latest_forecast,
    json_bytes,
    parse_forecast,
    prepare_dividend_index_shards,
)
from refresh_v2_dividend_batch import (
    code_order, forecast_period_state, is_due, may_retry, publish_index, update_forecast, main as batch_main,
)
from refresh_v2_dividends import main as full_refresh_main
from refresh_v2_dividend_yields import main as yield_refresh_main
import run_irbank_forecast_daily as forecast_daily


class MissingR2Key(Exception):
    response = {"Error": {"Code": "NoSuchKey"}}


class FakeR2Client:
    def __init__(self, objects=None):
        self.objects = dict(objects or {})

    def put_object(self, *, Bucket, Key, Body, **_kwargs):
        self.objects[Key] = bytes(Body)
        return {"ETag": "test-etag"}

    def get_object(self, *, Bucket, Key):
        if Key not in self.objects:
            raise MissingR2Key(Key)
        value = self.objects[Key]
        return {"Body": BytesIO(value if isinstance(value, bytes) else json_bytes(value))}


class ProviderResilienceTests(unittest.TestCase):
    def test_only_explicit_empty_records_are_a_successful_empty_observation(self):
        import refresh_v2_dividends as api
        security = {"code": "7203", "edinet_code": "E00001"}
        for payload in ({}, {"records": None}, {"records": {}}, {"records": [None]},
                        {"records": [{"fiscal_year": True}]}, {"records": [{"fiscal_year": 2025}]}, {"records": [{"fiscal_year": 2025, "annual_dps": "error"}]}, {"error": "unavailable"}):
            with self.subTest(payload=payload), patch.object(api, "request_json", return_value=payload):
                with self.assertRaises(ValueError):
                    api.fetch_dividend_record(security, "test", 2025)
        with patch.object(api, "request_json", return_value={"records": []}):
            self.assertEqual(api.fetch_dividend_record(security, "test", 2025)[1]["actual_status"], "empty")
        with patch.object(api, "request_json", return_value={"records": [{"fiscal_year": 2025, "annual_dps": None}]}):
            self.assertEqual(api.fetch_dividend_record(security, "test", 2025)[1]["actual_status"], "available")

    def test_systemic_status_stops_shared_budget_and_keeps_retry_after(self):
        from urllib.error import HTTPError
        import refresh_v2_dividends as api
        for status in (401, 403, 429, 503):
            budget = api.RequestBudget(20)
            with self.subTest(status=status), patch.object(api, "time") as fake_time, \
                    patch.object(api, "wait_for_api_slot"), patch.object(api, "urlopen") as fetch:
                fake_time.time.return_value = 1000.0
                fetch.side_effect = HTTPError("https://example.test", status, "failure", {"Retry-After": "120"}, None)
                for _ in range(2):
                    with self.assertRaises(ApiFailure) as failure:
                        api.request_json("https://example.test/a", "test", budget=budget)
                    self.assertEqual(failure.exception.status, status)
                    self.assertEqual(failure.exception.retry_not_before, 1120)
                self.assertEqual(fetch.call_count, 1)
                self.assertEqual(budget.used, 1)
                self.assertEqual(budget.remaining, 0)
                fake_time.sleep.assert_not_called()

    def test_retry_after_http_date_and_invalid_values(self):
        import refresh_v2_dividends as api
        self.assertEqual(api.retry_not_before_from_headers(
            {"Retry-After": "Thu, 01 Jan 1970 00:02:00 GMT"}, 100), 120)
        for value in ("-1", "bad", "NaN"):
            self.assertIsNone(api.retry_not_before_from_headers({"Retry-After": value}, 100))

    def test_inactive_shard_write_failure_preserves_active_manifest_and_shards(self):
        class BrokenInactiveWrite(FakeR2Client):
            def put_object(self, *, Bucket, Key, Body, **kwargs):
                if Key.startswith(DIVIDEND_SHARD_ROOT + "/b/"):
                    raise RuntimeError("simulated write failure")
                return super().put_object(Bucket=Bucket, Key=Key, Body=Body, **kwargs)
        old_manifest = {"schema_version": 1, "slot": "a", "prefixes": ["72"]}
        old_shard_key = f"{DIVIDEND_SHARD_ROOT}/a/72.json"
        client = BrokenInactiveWrite({DIVIDEND_SHARD_MANIFEST_KEY: old_manifest, old_shard_key: b"old"})
        with self.assertRaisesRegex(RuntimeError, "simulated write failure"):
            prepare_dividend_index_shards(client, "test", {"items": {"7203": {"actual_status": "empty"}}})
        self.assertEqual(client.objects[DIVIDEND_SHARD_MANIFEST_KEY], old_manifest)
        self.assertEqual(client.objects[old_shard_key], b"old")


class IrbankBatchPriorityTests(unittest.TestCase):
    def run_batch(self, items, *, cap, remaining, forecast, actual=None, cursor="1000",
                  forecasts_only=False, usage_attempts=1):
        catalog = [{"code": code, "edinet_code": "E00001"} for code in items]
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "input.json"
            output = Path(directory) / "output.json"
            source.write_text(json.dumps({"items": items, "batch_sync": {"next_code": cursor}}), encoding="utf-8")
            args = ["batch", "--input", str(source), "--output", str(output), "--max-api-requests", str(cap)]
            if forecasts_only:
                args.append("--forecasts-only")

            def usage(url, token, *, budget):
                for _ in range(usage_attempts):
                    budget.consume(url)
                return {"remaining": remaining}

            with (
                patch.dict(os.environ, {"IRBANK_API_KEY": "test"}),
                patch.object(sys, "argv", args),
                patch("refresh_v2_dividend_batch.refresh.load_catalog", return_value=catalog),
                patch("refresh_v2_dividend_batch.refresh.request_json", side_effect=usage),
                patch("refresh_v2_dividend_batch.refresh.fetch_latest_forecast", side_effect=forecast),
                patch("refresh_v2_dividend_batch.refresh.fetch_dividend_record", side_effect=actual) as fetch_actual,
                redirect_stdout(StringIO()),
            ):
                status = batch_main()
            if actual is None:
                fetch_actual.assert_not_called()
            return status, json.loads(output.read_text(encoding="utf-8"))

    def test_systemic_forecast_failure_stops_rotation_and_keeps_previous_good_data(self):
        now = datetime.now(timezone.utc)
        checked = (now - timedelta(days=70)).isoformat()
        old = {"status": "available", "period_end": "2099-03-31", "annual_dps_current_share_basis": 90}
        items = {code: {"forecast_status": "available", "forecast": old,
                        "forecast_checked_at": checked} for code in ("1000", "1001", "1002")}
        calls = []
        def forecast(code, actual, token, *, budget, audit, cached_forecast):
            calls.append(code)
            budget.consume("https://example.test")
            raise ApiFailure(429, "https://example.test", retry_not_before=2000000000)
        status, result = self.run_batch(items, cap=100, remaining=100, forecast=forecast, forecasts_only=True)
        self.assertEqual(status, 1)
        self.assertEqual(len(calls), 1)
        self.assertEqual(result["batch_sync"]["last_run_systemic_provider_failure"], 429)
        self.assertEqual(result["batch_sync"]["provider_retry_not_before"], 2000000000)
        self.assertEqual(result["batch_sync"]["next_code"], "1000")
        for row in result["items"].values():
            self.assertEqual(row["forecast"], old)
            self.assertEqual(row["forecast_checked_at"], checked)

    def test_actual_auth_failure_never_overwrites_prior_records_or_scans_more_issuers(self):
        checked = (datetime.now(timezone.utc) - timedelta(days=100)).isoformat()
        old = {"fiscal_year": 2025, "annual_dps": 100}
        items = {code: {"actual_status": "available", "actual": old, "actual_checked_at": checked,
                        "forecast_status": "empty", "forecast_checked_at": checked} for code in ("1000", "1001")}
        calls = []
        def actual(security, token, year, *, budget):
            calls.append(security["code"])
            budget.consume("https://example.test/dividends")
            raise ApiFailure(401, "https://example.test/dividends")
        def no_forecast(*args, **kwargs):
            self.fail("Authentication failure must stop the whole batch")
        status, result = self.run_batch(items, cap=100, remaining=100, forecast=no_forecast, actual=actual)
        self.assertEqual(status, 1)
        self.assertEqual(len(calls), 1)
        for row in result["items"].values():
            self.assertEqual(row["actual"], old)
            self.assertEqual(row["actual_checked_at"], checked)

    def test_persisted_retry_after_prevents_batch_usage_probe(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "input.json"
            output = Path(directory) / "output.json"
            source.write_text(json.dumps({"items": {"1000": {}},
                "batch_sync": {"provider_retry_not_before": int(datetime.now(timezone.utc).timestamp()) + 600}}),
                encoding="utf-8")
            with patch.object(sys, "argv", ["batch", "--input", str(source), "--output", str(output)]), \
                    patch("refresh_v2_dividend_batch.refresh.load_catalog", return_value=[{"code": "1000"}]), \
                    patch("refresh_v2_dividend_batch.refresh.request_json") as request, redirect_stdout(StringIO()):
                self.assertEqual(batch_main(), 1)
                request.assert_not_called()
            self.assertFalse(output.exists())

    def test_partial_priority_scan_keeps_prior_forecast_and_does_not_starve_regular_cursor(self):
        today = datetime.now(timezone.utc)
        checked = (today - timedelta(days=1)).isoformat()
        old = {"status": "available", "period_end": "2000-03-31", "annual_dps_current_share_basis": 90}
        items = {
            "1000": {"forecast_status": "empty", "forecast_audit_version": 1,
                     "forecast_checked_at": "2000-01-01T00:00:00Z"},
            "1001": {"forecast_status": "empty", "forecast_audit_version": 1,
                     "forecast_checked_at": "2000-01-01T00:00:00Z"},
            "9000": {"forecast_status": "available", "forecast_audit_version": 1,
                     "forecast_checked_at": checked, "forecast": old},
        }
        calls = []

        def forecast(code, actual, token, *, budget, audit, cached_forecast):
            calls.append(code)
            for _ in range(20 if code == "9000" else 18):
                budget.consume("https://example.test/disclosure")
            audit.update(resolution="no_matching_disclosure")
            return None, None

        # 79 calls after usage: priority 19 (stops midway), leaving 60
        # for the normal rotation. Both of the first two issuers advance.
        status, result = self.run_batch(
            items, cap=80, remaining=150, forecast=forecast, forecasts_only=True,
        )
        self.assertEqual(status, 0)
        self.assertEqual(calls, ["9000", "1000", "1001", "9000"])
        sync = result["batch_sync"]
        self.assertEqual(sync["last_run_priority_requests"], 19)
        self.assertEqual(sync["last_run_request_count_including_usage"], 76)
        self.assertEqual(sync["last_run_forecast_updates"], 3)
        self.assertIsNone(result["items"]["9000"]["forecast"])
        self.assertEqual(result["items"]["9000"]["previous_forecast"], old)

    def test_low_quota_counts_usage_retries_and_refreshes_actuals_without_losing_deferred_cursor(self):
        checked = datetime.now(timezone.utc).isoformat()
        items = {"1000": {"forecast_status": "not_requested", "actual_status": "empty",
                          "actual_checked_at": checked},
                 "1001": {"forecast_status": "not_requested"},
                 "1002": {"forecast_status": "not_requested"}}
        refreshes = []

        def actual(security, token, fiscal_year, *, budget):
            budget.consume("https://example.test/actual")
            refreshes.append(security["code"])
            return security["code"], {"actual_status": "empty", "actual": None}

        def forecast(*_args, **_kwargs):
            self.fail("Insufficient quota should not start an 18-request forecast scan")

        status, result = self.run_batch(
            items, cap=200, remaining=4, forecast=forecast, actual=actual, usage_attempts=2,
        )
        sync = result["batch_sync"]
        self.assertEqual(status, 0)
        self.assertEqual(refreshes, ["1001", "1002"])
        self.assertEqual(sync["last_run_request_count_including_usage"], 4)
        self.assertEqual(sync["last_run_priority_requests"], 0)
        self.assertEqual(sync["next_code"], "1000")
        self.assertEqual(sync["pending_forecast_count"], 3)

    def test_priority_failure_keeps_active_observation_and_is_not_retried_in_regular_pass(self):
        yesterday = (datetime.now(timezone.utc) - timedelta(days=1)).isoformat()
        old = {"status": "available", "period_end": "2099-03-31", "annual_dps_current_share_basis": 90}
        calls = []

        def forecast(code, actual, token, *, budget, audit, cached_forecast):
            budget.consume("https://example.test/disclosure")
            calls.append(code)
            raise ApiFailure(503, "https://example.test/disclosure")

        status, result = self.run_batch(
            {"1000": {"forecast_status": "available", "forecast_audit_version": 1,
                      "forecast_checked_at": yesterday, "forecast": old,
                      "forecast_last_error": "http_503", "forecast_last_attempt_at": yesterday}},
            cap=200, remaining=200, forecast=forecast, forecasts_only=True,
        )
        self.assertEqual(status, 1)
        self.assertEqual(calls, ["1000"])
        self.assertEqual(result["items"]["1000"]["forecast"], old)
        self.assertEqual(result["items"]["1000"]["forecast_status"], "available")
        self.assertEqual(result["items"]["1000"]["forecast_checked_at"], yesterday)
        self.assertEqual(result["batch_sync"]["pending_forecast_count"], 1)
        self.assertEqual(result["batch_sync"]["unresolved_forecast_count"], 1)
        self.assertFalse(result["batch_sync"]["coverage_complete"])

    def test_priority_fetch_uses_new_actual_for_forecast_even_when_regular_cursor_is_elsewhere(self):
        calls = []
        fresh_actual = {"annual_dps": 100}

        def actual(security, token, fiscal_year, *, budget):
            calls.append(("actual", security["code"]))
            budget.consume("https://example.test/actual")
            return security["code"], {"actual_status": "available", "actual": fresh_actual}

        def forecast(code, actual, token, *, budget, audit, cached_forecast):
            calls.append(("forecast", code))
            self.assertEqual(actual, fresh_actual)
            budget.consume("https://example.test/disclosure")
            audit.update(resolution="no_matching_disclosure")
            return None, None

        checked = datetime.now(timezone.utc).isoformat()
        items = {"1000": {"actual_status": "empty", "actual_checked_at": checked,
                          "forecast_status": "empty", "forecast_checked_at": checked, "forecast_audit_version": 1},
                 "9000": {"forecast_status": "not_requested"}}
        status, result = self.run_batch(items, cap=200, remaining=200, forecast=forecast, actual=actual)
        self.assertEqual(status, 0)
        self.assertEqual(calls, [("actual", "9000"), ("forecast", "9000")])
        self.assertEqual(result["batch_sync"]["last_run_priority_requests"], 2)
        self.assertEqual(result["batch_sync"]["next_code"], "1000")

    def test_recent_review_is_checked_but_forecast_resolution_is_not_complete(self):
        checked = datetime.now(timezone.utc).isoformat()
        legacy = {
            "forecast_status": "empty", "forecast_audit_version": 1, "forecast_checked_at": checked,
            "forecast_resolution": "review_required",
            "forecast_audit_evidence": {"reason": "unparseable_forecast_or_correction_document"},
            "forecast": None, "actual_status": "empty", "actual_checked_at": checked,
            "previous_forecast": {"annual_dps_current_share_basis": 100},
        }

        def forecast(*_args, **_kwargs):
            self.fail("A freshly reviewed forecast should not repeat before the short recheck interval")

        status, result = self.run_batch({"1000": legacy}, cap=200, remaining=200, forecast=forecast)
        self.assertEqual(status, 0)
        self.assertTrue(result["batch_sync"]["coverage_complete"])
        self.assertFalse(result["batch_sync"]["forecast_resolution_complete"])
        self.assertEqual(result["batch_sync"]["confirmed_forecast_count"], 0)
        self.assertEqual(result["batch_sync"]["unconfirmed_forecast_count"], 1)
        self.assertEqual(result["items"]["1000"]["forecast_status"], "unavailable")
        self.assertEqual(result["items"]["1000"]["previous_forecast"], legacy["previous_forecast"])
        self.assertIsNone(result["items"]["1000"]["forecast"])

    def test_removed_cursor_resumes_at_next_code_instead_of_resetting(self):
        self.assertEqual(code_order(["1000", "1002", "1003"], "1001"), ["1002", "1003", "1000"])

class IrbankForecastParsingTests(unittest.TestCase):
    def test_forecast_disclosure_pagination_stops_at_configured_page_limit(self):
        listings = [
            {"disclosures": [], "next_cursor": f"cursor-{page + 1}"}
            for page in range(MAX_DISCLOSURE_LIST_PAGES)
        ]
        audit = {}

        with patch("refresh_v2_dividends.request_json", side_effect=listings) as request:
            forecast, _ = fetch_latest_forecast(
                "7203", None, "test-token", as_of=date(2026, 11, 1), audit=audit
            )

        self.assertIsNone(forecast)
        self.assertEqual(request.call_count, MAX_DISCLOSURE_LIST_PAGES)
        self.assertEqual(audit["resolution"], "review_required")
        self.assertEqual(audit["evidence"]["reason"], "disclosure_page_limit")
        self.assertEqual(audit["evidence"]["disclosure_pages_read"], MAX_DISCLOSURE_LIST_PAGES)

    def test_batch_reports_failure_with_nonzero_status_after_preserving_partial_output(self):
        catalog = [{"code": "8984", "edinet_code": "G04516"}]
        original = {"items": {"8984": {"forecast_status": "not_requested"}}}
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "input.json"
            output = Path(directory) / "output.json"
            source.write_text(json.dumps(original), encoding="utf-8")
            with patch.dict(os.environ, {"IRBANK_API_KEY": "test"}), \
                 patch.object(sys, "argv", ["batch", "--input", str(source), "--output", str(output),
                                            "--max-api-requests", "20", "--forecast-codes", "8984"]), \
                 patch("refresh_v2_dividend_batch.refresh.load_catalog", return_value=catalog), \
                 patch("refresh_v2_dividend_batch.refresh.request_json", return_value={"remaining": 100}), \
                 patch("refresh_v2_dividend_batch.refresh.fetch_latest_forecast",
                       side_effect=NameError("simulated forecast regression")):
                status = batch_main()
            result = json.loads(output.read_text(encoding="utf-8"))

        self.assertEqual(status, 1)
        self.assertEqual(result["batch_sync"]["last_run_failures"], 1)
        self.assertEqual(result["items"]["8984"]["forecast_last_error"], "NameError")

    def test_daily_runner_audits_then_stops_when_a_batch_reports_failures(self):
        batch_report = json.dumps({
            "api_requests_this_run_including_usage": 21,
            "codes_touched": 1,
            "failures": 1,
        })
        with tempfile.TemporaryDirectory() as directory:
            universe = Path(directory) / "universe.json"
            universe.write_text(json.dumps({"complete": True, "securities": [{"code": "8984"}]}), encoding="utf-8")
            with patch.object(sys, "argv", ["daily", "--universe-json", str(universe)]), \
                 patch("run_irbank_forecast_daily.api.required_env", return_value="test-token"), \
                 patch("run_irbank_forecast_daily.api.request_json", return_value={"remaining": 100}), \
                 patch("run_irbank_forecast_daily.run", side_effect=[batch_report, json.dumps({"coverage_status": "partial"})]) as run:
                status = forecast_daily.main()

        self.assertEqual(status, 1)
        self.assertEqual(run.call_count, 2)
        self.assertTrue(run.call_args_list[0].kwargs["allow_nonzero"])
        self.assertEqual(run.call_args_list[1].kwargs["label"], "audit R2 forecast coverage")

    def test_irbank_current_forecast_without_current_member_and_reject_ambiguous_values(self):
        doc = {"meta": {"doc_id": "20260806513247", "source": "tdnet"}, "xbrl_facts": [
            {"element_name": "FiscalYearEnd", "context": "CurrentYearInstant", "value": "2027-03-31"},
            {"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_ForecastMember", "value": 90, "unit": "JPYPerShares"},
            {"element_name": "DividendPerShare", "context": "CurrentYearDuration_SecondQuarterMember_NonConsolidatedMember_ForecastMember", "value": 30, "unit": "JPYPerShares"},
            {"element_name": "DividendPerShare", "context": "CurrentYearDuration_YearEndMember_NonConsolidatedMember_ForecastMember", "value": 60, "unit": "JPYPerShares"},
            {"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_PreviousMember_ForecastMember", "value": 80, "unit": "JPYPerShares"},
            {"element_name": "DividendPerShare", "context": "NextYearDuration_AnnualMember_NonConsolidatedMember_ForecastMember", "value": 120, "unit": "JPYPerShares"},
        ]}
        result = parse_forecast(doc, None, as_of=date(2026, 11, 1))
        self.assertEqual((result["fiscal_year"], result["annual_dps_current_share_basis"]), (2027, 90))
        self.assertEqual(result["source_refs"][0]["doc_id"], "20260806513247")
        self.assertIsNone(parse_forecast(doc, None, as_of=date(2027, 3, 31)))
        doc["xbrl_facts"].append({"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 95, "unit": "JPYPerShares"})
        self.assertIsNone(parse_forecast(doc, None, as_of=date(2026, 11, 1)))

    def test_unusable_new_forecast_keeps_old_observation_without_serving_it_as_current(self):
        old = {"status": "available", "annual_dps_current_share_basis": 7110}
        item = {"forecast_status": "available", "forecast": old}
        update_forecast(item, None, None, "2027-03-01T00:00:00Z")
        self.assertEqual(item["forecast_status"], "empty")
        self.assertIsNone(item["forecast"])
        self.assertEqual(item["previous_forecast"], old)

    def test_scheduled_sparse_checkout_contains_required_revision_module(self):
        root = Path(__file__).resolve().parents[2]
        workflow = (root / ".github/workflows/irbank-v2-dividend-batch.yml").read_text(encoding="utf-8")
        module = "scripts/yfinance_r2/financial_revision.py"
        self.assertIn(module, workflow)
        self.assertTrue((root / module).is_file())

    def test_incomplete_newer_reit_forecast_never_falls_back_to_older_disclosure(self):
        listing = {"disclosures": [
            {"doc_id": "new", "title": "分配金予想の修正", "disclosed_at": "2026-10-20T00:00:00Z"},
            {"doc_id": "old", "title": "決算短信", "disclosed_at": "2026-10-19T00:00:00Z"}]}
        document = {"meta": {"doc_id": "new"}, "xbrl_facts": [{
            "element_name": "DistributionsPerUnitExcludingDistributionsInExcessOfProfitREIT",
            "context": "CurrentYearDuration_NonConsolidatedMember_CurrentMember_ForecastMember",
            "value": "3020", "unit": "JPYPerUnits"}]}
        with patch("refresh_v2_dividends.request_json", side_effect=[listing, document]) as request:
            result, _ = fetch_latest_forecast("8984", None, "test", as_of=date(2026, 10, 28))
        self.assertIsNone(result)
        self.assertEqual(request.call_count, 2)

    def test_targeted_forecast_refresh_preserves_other_data_and_round_robin_cursor(self):
        catalog = [{"code": "1000", "edinet_code": "E00001"}, {"code": "8984", "edinet_code": "G04516"}]
        original = {"items": {"1000": {"forecast_status": "not_requested"},
                              "8984": {"forecast_status": "not_requested", "actual_status": "empty"}},
                    "batch_sync": {"next_code": "1000", "cycle": 3}}
        forecast = {"status": "available", "annual_dps_current_share_basis": 7110,
                    "first_period_end": "2027-02-28", "period_end": "2027-08-31"}
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "input.json"
            output = Path(directory) / "output.json"
            source.write_text(json.dumps(original), encoding="utf-8")
            with patch.dict(os.environ, {"IRBANK_API_KEY": "test"}), \
                 patch.object(sys, "argv", ["batch", "--input", str(source), "--output", str(output), "--forecast-codes", "8984"]), \
                 patch("refresh_v2_dividend_batch.refresh.load_catalog", return_value=catalog), \
                 patch("refresh_v2_dividend_batch.refresh.request_json", return_value={"remaining": 100}), \
                 patch("refresh_v2_dividend_batch.refresh.fetch_latest_forecast", return_value=(forecast, None)) as fetch:
                batch_main()
            result = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(fetch.call_count, 1)
        self.assertEqual(fetch.call_args.args[0], "8984")
        self.assertEqual(result["items"]["8984"]["forecast"]["annual_dps_current_share_basis"], 7110)
        self.assertEqual(result["items"]["1000"]["forecast_status"], "not_requested")
        self.assertEqual(result["batch_sync"]["next_code"], "1000")
        self.assertEqual(result["batch_sync"]["cycle"], 3)

    def test_reit_forecast_is_due_after_first_forecast_period_and_empty_is_rechecked(self):
        item = {"edinet_code": "G04516", "forecast_status": "available",
                "forecast_audit_version": 1,
                "forecast_checked_at": "2027-02-27T00:00:00Z",
                "forecast": {"first_period_end": "2027-02-28", "period_end": "2027-08-31"}}
        self.assertFalse(is_due(item, "forecast", None, datetime(2027, 2, 27, 12, tzinfo=timezone.utc), 60))
        self.assertTrue(is_due(item, "forecast", None, datetime(2027, 2, 27, 16, tzinfo=timezone.utc), 60))
        item.update(forecast_status="empty", forecast=None, forecast_checked_at="2027-02-01T00:00:00Z")
        self.assertTrue(is_due(item, "forecast", None, datetime(2027, 2, 8, tzinfo=timezone.utc), 60))

    def test_equity_forecast_period_expiry_at_tokyo_midnight_overrides_recent_check(self):
        before = datetime(2027, 3, 30, 14, 59, tzinfo=timezone.utc)
        after = before + timedelta(minutes=1)
        item = {
            "forecast_status": "available", "forecast_audit_version": 1,
            "forecast_checked_at": before.isoformat(),
            "forecast": {"period_end": "2027-03-31", "annual_dps_current_share_basis": 0},
        }
        self.assertFalse(is_due(item, "forecast", None, before, 60))
        self.assertTrue(is_due(item, "forecast", None, after, 60))
        self.assertEqual(forecast_period_state(item, after), "expired")
        item["forecast"]["period_end"] = None
        self.assertEqual(forecast_period_state(item, after), "invalid")

    def test_transient_source_review_is_rechecked_early_but_unavailable_is_not_zero(self):
        now = datetime(2027, 3, 10, tzinfo=timezone.utc)
        old = {"status": "available", "annual_dps_current_share_basis": 90}
        item = {"forecast": old, "forecast_status": "available", "edinet_code": "E12345"}
        update_forecast(item, None, None, now.isoformat(), {
            "resolution": "review_required",
            "evidence": {"reason": "dividend_candidate_document_missing"},
        })
        self.assertIsNone(item["forecast"])
        self.assertEqual(item["forecast_status"], "unavailable")
        self.assertEqual(item["previous_forecast"], old)
        self.assertEqual(item["forecast_resolution"], "review_required")
        self.assertFalse(is_due(item, "forecast", None, now + timedelta(days=6), 60))
        self.assertTrue(is_due(item, "forecast", None, now + timedelta(days=7), 60))
        item["forecast_audit_evidence"]["reason"] = "unparseable_forecast_or_correction_document"
        self.assertTrue(is_due(item, "forecast", None, now + timedelta(days=7), 60))
        item["forecast_audit_evidence"]["reason"] = "candidate_document_limit"
        self.assertFalse(is_due(item, "forecast", None, now + timedelta(days=7), 60))

    def test_recent_success_does_not_mask_failure_but_same_day_retry_is_suppressed(self):
        failed = datetime(2027, 3, 10, 14, 58, tzinfo=timezone.utc)
        item = {"forecast_status": "empty", "forecast_audit_version": 1,
                "forecast_checked_at": (failed - timedelta(days=1)).isoformat(),
                "forecast_last_attempt_at": failed.isoformat(), "forecast_last_error": "http_503"}
        self.assertTrue(is_due(item, "forecast", None, failed, 60))
        self.assertFalse(may_retry(item, "forecast", failed + timedelta(minutes=1)))
        self.assertTrue(may_retry(item, "forecast", failed + timedelta(minutes=2)))

    def test_missing_new_dividend_disclosure_blocks_old_forecast_without_cached_reference(self):
        listing = {"disclosures": [
            {"doc_id": "new", "title": "配当予想の修正", "disclosed_at": "2026-10-20T00:00:00Z"},
            {"doc_id": "old", "title": "決算短信", "disclosed_at": "2026-10-19T00:00:00Z"},
        ]}
        for response, reason in (
            (ApiFailure(404, "https://example.test/disclosure"), "dividend_candidate_document_missing"),
            ({"meta": {"doc_id": "new"}}, "dividend_candidate_xbrl_missing"),
        ):
            with self.subTest(reason=reason):
                audit = {}
                with patch("refresh_v2_dividends.request_json", side_effect=[listing, response]) as request:
                    result, _ = fetch_latest_forecast("7203", None, "test", as_of=date(2026, 10, 28), audit=audit)
                self.assertIsNone(result)
                self.assertEqual(audit["resolution"], "review_required")
                self.assertEqual(audit["evidence"]["reason"], reason)
                self.assertEqual(request.call_count, 2)

    def test_reit_forecast_combines_two_reported_periods_including_excess_distributions(self):
        document = {
            "meta": {"doc_id": "20261019552797", "source": "tdnet", "disclosed_at": "2026-10-19T07:00:00Z"},
            "xbrl_facts": [
                {"element_name": "CurrentFiscalYearStartDateDEI", "value": "2026-03-01"},
                {"element_name": "CurrentFiscalYearEndDateDEI", "value": "2026-08-31"},
                {"element_name": "DistributionsPerUnitExcludingDistributionsInExcessOfProfitREIT", "context": "NextYearDuration_NonConsolidatedMember_ForecastMember", "value": "3020", "unit": "JPYPerUnits"},
                {"element_name": "DistributionsPerUnitIncludingDistributionsInExcessOfProfitREIT", "context": "NextYearDuration_NonConsolidatedMember_ForecastMember", "value": "3460", "unit": "JPYPerUnits"},
                {"element_name": "DistributionsPerUnitIncludingDistributionsInExcessOfProfitREIT", "context": "Next2YearDuration_NonConsolidatedMember_ForecastMember", "value": "3650", "unit": "JPYPerUnits"},
            ],
        }
        result = parse_forecast(document, None, as_of=date(2026, 10, 28))
        self.assertEqual(result["annual_dps_current_share_basis"], 7110)
        self.assertEqual(result["first_period_end"], "2027-02-28")
        self.assertEqual(result["period_end"], "2027-08-31")
        self.assertEqual(result["source_refs"][0]["doc_id"], "20261019552797")
        self.assertIsNone(parse_forecast(document, None, as_of=date(2027, 2, 28)))
        document["xbrl_facts"].pop()
        self.assertIsNone(parse_forecast(document, None, as_of=date(2026, 10, 28)))

    def test_reads_disclosures_from_irbank_security_disclosure_response(self):
        listing = {
            "disclosures": [{
                "doc_id": "20260825525826",
                "title": "株式分割と配当予想の修正",
                "disclosed_at": "2026-08-25T06:30:00Z",
            }],
            "attribution": {"source_label": "金融庁 EDINET / TDnet"},
        }
        document = {
            "meta": {"doc_id": "20260825525826", "source": "tdnet", "title": "株式分割と配当予想の修正"},
            "attribution": {"source_label": "金融庁 EDINET / TDnet"},
            "xbrl_facts": [
                {"element_name": "FiscalYearEnd", "value": "2027-03-31"},
                {"element_name": "ReasonForDividendForecastCorrection", "value": "株式分割に伴う修正"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_SecondQuarterMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 122.5, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_YearEndMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 8.17, "unit": "JPYPerShares"},
            ],
        }
        actual = {"annual_dps": 218, "annual_dps_adjusted": 14.533333333333333}

        with patch("refresh_v2_dividends.request_json", side_effect=[listing, document]) as request:
            forecast, attribution = fetch_latest_forecast("8766", actual, "test-token", as_of=date(2026, 10, 24))

        self.assertEqual(request.call_count, 2)
        self.assertEqual(forecast["annual_dps_current_share_basis"], 16.34)
        self.assertEqual(attribution, listing["attribution"])

    def test_normalizes_tokio_marine_forecast_across_the_15_for_1_split(self):
        document = {
            "meta": {
                "doc_id": "20260825525826",
                "source": "tdnet",
                "title": "株式分割、配当予想の修正に関するお知らせ",
                "disclosed_at": "2026-08-25T06:30:00Z",
            },
            "xbrl_facts": [
                {"element_name": "FiscalYearEnd", "value": "2027-03-31"},
                {"element_name": "ReasonForDividendForecastCorrection", "value": "株式分割に伴う修正"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_SecondQuarterMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 122.5, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_YearEndMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 8.17, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_PreviousMember_ForecastMember", "value": 245, "unit": "JPYPerShares"},
            ],
        }
        actual = {"annual_dps": 218, "annual_dps_adjusted": 14.533333333333333}

        result = parse_forecast(document, actual)

        self.assertIsNotNone(result)
        self.assertEqual(result["annual_dps_current_share_basis"], 16.34)
        self.assertEqual(result["fiscal_year"], 2027)
        self.assertEqual(result["normalization"]["factor"], 15)
        self.assertEqual(result["source_refs"], [{"doc_id": "20260825525826", "source": "tdnet"}])

    def test_uses_current_annual_forecast_without_summing_components(self):
        document = {
            "meta": {"doc_id": "20261001000001", "source": "tdnet", "title": "決算短信"},
            "xbrl_facts": [
                {"element_name": "FiscalYearEnd", "value": "2027-03-31"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 50, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_SecondQuarterMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 20, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_YearEndMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 30, "unit": "JPYPerShares"},
            ],
        }

        result = parse_forecast(document, None)

        self.assertEqual(result["annual_dps_current_share_basis"], 50)
        self.assertEqual(result["normalization"]["method"], "reported_current_forecast")

    def test_does_not_guess_when_split_adjustment_cannot_be_confirmed(self):
        document = {
            "meta": {"doc_id": "20260825525826", "source": "tdnet", "title": "株式分割と配当予想の修正"},
            "xbrl_facts": [
                {"element_name": "FiscalYearEnd", "value": "2027-03-31"},
                {"element_name": "ReasonForDividendForecastCorrection", "value": "株式分割に伴う修正"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_SecondQuarterMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 100, "unit": "JPYPerShares"},
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_YearEndMember_NonConsolidatedMember_CurrentMember_ForecastMember", "value": 4, "unit": "JPYPerShares"},
            ],
        }
        actual = {"annual_dps": 120, "annual_dps_adjusted": 10}

        self.assertIsNone(parse_forecast(document, actual))

    def test_ignores_previous_forecast_without_current_period_facts(self):
        document = {
            "meta": {"doc_id": "20260825525826", "source": "tdnet", "title": "配当予想"},
            "xbrl_facts": [
                {"element_name": "DividendPerShare", "context": "CurrentYearDuration_AnnualMember_NonConsolidatedMember_PreviousMember_ForecastMember", "value": 245, "unit": "JPYPerShares"},
            ],
        }

        self.assertIsNone(parse_forecast(document, None))


class IrbankDividendIndexShardTests(unittest.TestCase):
    def test_builds_balanced_prefix_shards_with_only_index_items(self):
        document = {
            "generated_at": "2026-10-26T00:00:00Z",
            "source": "IRBANK Connect",
            "attribution": {"source_label": "IRBANK"},
            "yield_coverage": {"large_metadata": True},
            "items": {
                "7203": {"actual_status": "available", "actual": {"annual_dps": 100}},
                "7211": {"actual_status": "empty", "actual": None},
                "130A": {"actual_status": "not_fetched", "actual": None},
            },
        }

        shards, manifest = build_dividend_index_shards(document, "b")

        self.assertEqual(set(shards), {
            f"{DIVIDEND_SHARD_ROOT}/b/13.json",
            f"{DIVIDEND_SHARD_ROOT}/b/72.json",
        })
        self.assertEqual(manifest["slot"], "b")
        self.assertEqual(manifest["prefixes"], ["13", "72"])
        self.assertEqual(manifest["item_count"], 3)
        self.assertNotIn(b"yield_coverage", shards[f"{DIVIDEND_SHARD_ROOT}/b/13.json"])

    def test_prepares_inactive_slot_then_activates_only_after_verified_writes(self):
        client = FakeR2Client({DIVIDEND_SHARD_MANIFEST_KEY: {
            "schema_version": 1, "slot": "a", "prefixes": ["72"],
        }})
        document = {
            "generated_at": "2026-10-26T00:00:00Z",
            "source": "IRBANK Connect",
            "items": {"7203": {"actual_status": "available", "actual": {"annual_dps": 100}}},
        }

        manifest = prepare_dividend_index_shards(client, "bucket", document)

        self.assertEqual(manifest["slot"], "b")
        self.assertEqual(manifest["shard_count"], 1)
        current = json_bytes(client.objects[DIVIDEND_SHARD_MANIFEST_KEY])
        self.assertIn(b'"slot":"a"', current)
        self.assertEqual(activate_dividend_index_shards(client, "bucket", manifest),
                         hashlib.sha256(json_bytes(manifest)).hexdigest())
        active = client.objects[DIVIDEND_SHARD_MANIFEST_KEY]
        self.assertIn(b'"slot":"b"', active)
        self.assertEqual(client.get_object(Bucket="bucket", Key=f"{DIVIDEND_SHARD_ROOT}/b/72.json")["Body"].read(),
                         json_bytes({"schema_version": 1, "prefix": "72", "items": document["items"]}))

    def test_batch_publisher_activates_shards_before_advancing_financial_revision(self):
        client = FakeR2Client()
        document = {
            "generated_at": "2026-10-26T00:00:00Z",
            "source": "IRBANK Connect",
            "items": {"7203": {"actual_status": "available", "actual": {"annual_dps": 100}}},
        }

        with patch("refresh_v2_dividend_batch.refresh.bump_financial_revision") as bump_revision:
            digest, etag = publish_index(client, "bucket", DEFAULT_R2_KEY, document)

        self.assertEqual(digest, hashlib.sha256(json_bytes(document)).hexdigest())
        self.assertEqual(etag, "test-etag")
        self.assertEqual(json.loads(client.objects[DIVIDEND_SHARD_MANIFEST_KEY])["slot"], "a")
        self.assertEqual(json.loads(client.objects[f"{DIVIDEND_SHARD_ROOT}/a/72.json"])["items"], document["items"])
        bump_revision.assert_called_once_with(client, "bucket")

    def test_batch_updates_revision_if_manifest_readback_fails_after_write(self):
        class ReadbackFailure(FakeR2Client):
            def get_object(self, *, Bucket, Key):
                if Key == DIVIDEND_SHARD_MANIFEST_KEY and Key in self.objects:
                    raise OSError("manifest readback failed")
                return super().get_object(Bucket=Bucket, Key=Key)

        client = ReadbackFailure()
        document = {"items": {"7203": {"actual_status": "available", "actual": {"annual_dps": 100}}}}
        with patch("refresh_v2_dividend_batch.refresh.bump_financial_revision") as bump:
            with self.assertRaisesRegex(OSError, "manifest readback failed"):
                publish_index(client, "bucket", DEFAULT_R2_KEY, document)
        self.assertIn(DIVIDEND_SHARD_MANIFEST_KEY, client.objects)
        bump.assert_called_once_with(client, "bucket")

    def test_batch_does_not_update_revision_if_preparation_fails(self):
        client = FakeR2Client()
        with patch("refresh_v2_dividend_batch.refresh.prepare_dividend_index_shards", side_effect=OSError("prepare failed")), \
             patch("refresh_v2_dividend_batch.refresh.bump_financial_revision") as bump:
            with self.assertRaisesRegex(OSError, "prepare failed"):
                publish_index(client, "bucket", DEFAULT_R2_KEY, {"items": {}})
        self.assertNotIn(DEFAULT_R2_KEY, client.objects)
        bump.assert_not_called()

    def test_batch_updates_revision_if_index_put_times_out_after_write(self):
        class PutTimeout(FakeR2Client):
            def put_object(self, *, Bucket, Key, Body, **kwargs):
                result = super().put_object(Bucket=Bucket, Key=Key, Body=Body, **kwargs)
                if Key == DEFAULT_R2_KEY:
                    raise TimeoutError("index PUT response lost")
                return result

        client = PutTimeout()
        with patch("refresh_v2_dividend_batch.refresh.bump_financial_revision") as bump:
            with self.assertRaisesRegex(TimeoutError, "response lost"):
                publish_index(client, "bucket", DEFAULT_R2_KEY, {"items": {"7203": {"code": "7203"}}})
        self.assertIn(DEFAULT_R2_KEY, client.objects)
        bump.assert_called_once_with(client, "bucket")

    def test_repeated_publication_reuses_only_verified_inactive_shards(self):
        class TrackingR2(FakeR2Client):
            def __init__(self):
                super().__init__()
                self.headers = {}
                self.operations = []

            def put_object(self, *, Bucket, Key, Body, **kwargs):
                self.operations.append(("put", Key))
                self.headers[Key] = dict(kwargs)
                return super().put_object(Bucket=Bucket, Key=Key, Body=Body, **kwargs)

            def get_object(self, *, Bucket, Key):
                self.operations.append(("get", Key))
                return {**super().get_object(Bucket=Bucket, Key=Key), **self.headers.get(Key, {})}

        client = TrackingR2()
        items = {f"{i:02d}01": {"actual_status": "empty"} for i in range(100)}

        def publish(day):
            client.operations.clear()
            doc = {"generated_at": f"2027-01-0{day}T00:00:00Z", "items": items}
            digest, _ = publish_index(client, "fixture", DEFAULT_R2_KEY, doc)
            self.assertEqual(digest, hashlib.sha256(json_bytes(doc)).hexdigest())
            self.assertEqual(client.objects[DEFAULT_R2_KEY], json_bytes(doc))
            manifest = json.loads(client.objects[DIVIDEND_SHARD_MANIFEST_KEY])
            expected_payloads, expected_manifest = build_dividend_index_shards(doc, manifest["slot"])
            self.assertEqual(manifest["item_count"], expected_manifest["item_count"])
            self.assertEqual(manifest["generated_at"], doc["generated_at"])
            self.assertTrue(all(client.objects[key] == payload for key, payload in expected_payloads.items()))
            return tuple(sum(op == kind for op, _ in client.operations) for kind in ("put", "get"))

        # Initial slot, then the other initially missing slot: every shard
        # needs a write+read-back; later unchanged inactive bytes can be reused.
        self.assertEqual(publish(1), (103, 104))
        self.assertEqual(publish(2), (103, 204))
        self.assertEqual(publish(3), (3, 104))

        slot_b = f"{DIVIDEND_SHARD_ROOT}/b"
        # A corrected DPS, missing shard, wrong metadata and corrupt body each
        # require verified writes. All remaining unchanged bytes can be reused.
        items["0001"]["actual_status"] = "available"
        items["0001"]["actual"] = {"annual_dps": 20}
        del client.objects[f"{slot_b}/01.json"]
        client.headers[f"{slot_b}/02.json"]["CacheControl"] = "no-store"
        client.objects[f"{slot_b}/03.json"] = b"corrupt"
        client.headers[f"{slot_b}/04.json"]["ContentEncoding"] = "gzip"
        self.assertEqual(publish(4), (8, 109))
        self.assertNotIn("ContentEncoding", client.headers[f"{slot_b}/04.json"])
        self.assertEqual(client.headers[f"{slot_b}/02.json"]["CacheControl"], "public, max-age=300")

    def test_inactive_shard_unexpected_read_error_refuses_activation(self):
        class ReadFailure(FakeR2Client):
            def get_object(self, *, Bucket, Key):
                if Key.startswith(DIVIDEND_SHARD_ROOT + "/b/"):
                    raise TimeoutError("inactive read timed out")
                return super().get_object(Bucket=Bucket, Key=Key)

        old_manifest = {"schema_version": 1, "slot": "a", "prefixes": ["72"]}
        old_key = f"{DIVIDEND_SHARD_ROOT}/a/72.json"
        old_index = b"previous-index"
        client = ReadFailure({
            DIVIDEND_SHARD_MANIFEST_KEY: old_manifest,
            old_key: b"previous-shard", DEFAULT_R2_KEY: old_index,
        })
        with patch("refresh_v2_dividends.bump_financial_revision") as bump:
            with self.assertRaisesRegex(TimeoutError, "inactive read timed out"):
                publish_index(client, "fixture", DEFAULT_R2_KEY, {"items": {"7203": {"code": "7203"}}})
        self.assertEqual(client.objects[DIVIDEND_SHARD_MANIFEST_KEY], old_manifest)
        self.assertEqual(client.objects[DEFAULT_R2_KEY], old_index)
        self.assertEqual(client.objects[old_key], b"previous-shard")
        bump.assert_not_called()

    def test_manual_and_batch_publication_match_storage_operations_and_bytes(self):
        class RecordingR2(FakeR2Client):
            def __init__(self, objects):
                super().__init__(objects)
                self.operations = []

            def put_object(self, *, Bucket, Key, Body, **kwargs):
                self.operations.append(("put", Key))
                return super().put_object(Bucket=Bucket, Key=Key, Body=Body, **kwargs)

            def get_object(self, *, Bucket, Key):
                self.operations.append(("get", Key))
                return super().get_object(Bucket=Bucket, Key=Key)

        code = "7203"
        catalog = [{"code": code, "edinet_code": "E00001"}]
        item = {"code": code, "edinet_code": "E00001", "actual_status": "empty", "forecast_status": "not_requested"}
        old_manifest = {"schema_version": 1, "slot": "a", "prefixes": ["72"]}

        for key in (DEFAULT_R2_KEY, "test/issuer-dividends.json"):
            with self.subTest(key=key), tempfile.TemporaryDirectory() as directory:
                output = Path(directory) / "out.json"
                manual = RecordingR2({DIVIDEND_SHARD_MANIFEST_KEY: old_manifest})
                manual_stdout = StringIO()
                with patch.dict(os.environ, {"IRBANK_API_KEY": "test"}), \
                     patch.object(sys, "argv", ["refresh", "--publish", "--bucket", "bucket", "--key", key,
                                                "--output", str(output)]), \
                     patch("refresh_v2_dividends.load_catalog", return_value=catalog), \
                     patch("refresh_v2_dividends.request_json", return_value={"remaining": 100}) as usage, \
                     patch("refresh_v2_dividends.fetch_dividend_record", return_value=(code, item)) as fetch_actual, \
                     patch("refresh_v2_dividends.make_r2_client", return_value=manual), \
                     patch("refresh_v2_dividends.bump_financial_revision",
                           side_effect=lambda *_: manual.operations.append(("revision", None))), \
                     redirect_stdout(manual_stdout):
                    self.assertEqual(full_refresh_main(), 0)
                usage.assert_called_once()
                fetch_actual.assert_called_once()

                batch = RecordingR2({DIVIDEND_SHARD_MANIFEST_KEY: old_manifest})
                with patch("refresh_v2_dividends.bump_financial_revision",
                           side_effect=lambda *_: batch.operations.append(("revision", None))):
                    digest, etag = publish_index(batch, "bucket", key, json.loads(output.read_bytes()))
                self.assertEqual(manual.operations, [("get", key)] + batch.operations)
                self.assertEqual(manual.objects, batch.objects)
                self.assertEqual(batch.objects[key], output.read_bytes())

                report = json.loads(manual_stdout.getvalue().splitlines()[-1])
                self.assertEqual(report["read_back_sha256"], digest)
                self.assertEqual(report["etag"], etag)
                if key == DEFAULT_R2_KEY:
                    shard = f"{DIVIDEND_SHARD_ROOT}/b/72.json"
                    self.assertEqual(batch.operations, [
                        ("get", DIVIDEND_SHARD_MANIFEST_KEY), ("get", shard), ("put", shard), ("get", shard),
                        ("put", key), ("get", key), ("put", DIVIDEND_SHARD_MANIFEST_KEY),
                        ("get", DIVIDEND_SHARD_MANIFEST_KEY), ("revision", None),
                    ])
                    self.assertEqual(report["shard_count"], 1)
                else:
                    self.assertEqual(batch.operations, [("put", key), ("get", key)])
                    self.assertEqual(batch.objects[DIVIDEND_SHARD_MANIFEST_KEY], old_manifest)
                    self.assertIsNone(report["shard_count"])

    def test_full_refresh_updates_revision_if_index_readback_fails_after_write(self):
        class ReadbackFailure(FakeR2Client):
            def get_object(self, *, Bucket, Key):
                if Key == DEFAULT_R2_KEY and Key in self.objects:
                    raise OSError("index readback failed")
                return super().get_object(Bucket=Bucket, Key=Key)

        client = ReadbackFailure()
        catalog = [{"code": "7203", "edinet_code": "E00001"}]
        with tempfile.TemporaryDirectory() as directory, \
             patch.dict(os.environ, {"IRBANK_API_KEY": "test"}), \
             patch.object(sys, "argv", ["refresh", "--publish", "--bucket", "bucket", "--output", str(Path(directory) / "test.json")]), \
             patch("refresh_v2_dividends.load_catalog", return_value=catalog), \
             patch("refresh_v2_dividends.request_json", return_value={"remaining": 100}), \
             patch("refresh_v2_dividends.fetch_dividend_record", return_value=("7203", {"actual_status": "empty"})), \
             patch("refresh_v2_dividends.make_r2_client", return_value=client), \
             patch("refresh_v2_dividends.bump_financial_revision") as bump:
            with self.assertRaisesRegex(OSError, "index readback failed"):
                full_refresh_main()
        self.assertIn(DEFAULT_R2_KEY, client.objects)
        bump.assert_called_once_with(client, "bucket")

    def test_yield_refresh_updates_revision_if_manifest_readback_fails_after_write(self):
        class ReadbackFailure(FakeR2Client):
            def get_object(self, *, Bucket, Key):
                if Key == DIVIDEND_SHARD_MANIFEST_KEY and Key in self.objects:
                    raise OSError("manifest readback failed")
                return super().get_object(Bucket=Bucket, Key=Key)

        client = ReadbackFailure({DEFAULT_R2_KEY: {"items": {"7203": {"code": "7203"}}}})
        meta = {"attribution": {}, "total_count": 0, "duplicate_rows": 0,
                "page_count": 1, "api_remaining_before_fetch": 100}
        with tempfile.TemporaryDirectory() as directory, \
             patch.dict(os.environ, {"IRBANK_API_KEY": "test"}), \
             patch.object(sys, "argv", ["yields", "--publish", "--bucket", "bucket", "--output", str(Path(directory) / "test.json")]), \
             patch("refresh_v2_dividend_yields.make_r2_client", return_value=client), \
             patch("refresh_v2_dividend_yields.fetch_screening_yields", return_value=({}, meta)), \
             patch("refresh_v2_dividend_yields.bump_financial_revision") as bump:
            with self.assertRaisesRegex(OSError, "manifest readback failed"):
                yield_refresh_main()
        self.assertIn(DIVIDEND_SHARD_MANIFEST_KEY, client.objects)
        bump.assert_called_once_with(client, "bucket")


if __name__ == "__main__":
    unittest.main()
