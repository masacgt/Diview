from contextlib import ExitStack
from copy import deepcopy
from datetime import date, datetime
import io
import json
import os
import tempfile
from pathlib import Path
from unittest import TestCase
from unittest.mock import Mock, call, patch

import pandas as pd

import benchmark_v2 as benchmark
import refresh_financial_v2 as financial_refresh
import sync_v2 as sync
import migrate_legacy_financials as financial_migration
import repair_monthly_price_dates as monthly_date_repair
import monthly_price_calendar as monthly_calendar
import audit_split_transition_dividends as split_audit
from irbank_universe import build_snapshot, merge_jpx_etfs, normalize_securities, validate_snapshot as validate_irbank_snapshot


class SplitTransitionAuditTests(TestCase):
    def test_security_csv_row_excludes_internal_comparisons(self):
        row = split_audit.security_csv_row({
            "code": "7203",
            "split_events": [{"date": "2021-09-29", "ratio": 5.0}],
            "comparisons": [{"fiscal_year": 2022, "within_tolerance": True}],
        })

        self.assertEqual(set(row), set(split_audit.SECURITY_CSV_FIELDS))
        self.assertEqual(json.loads(row["split_events"]), [{"date": "2021-09-29", "ratio": 5.0}])
        self.assertNotIn("comparisons", row)

    def test_event_dates_are_grouped_by_reported_fiscal_period_ends(self):
        period_ends = [date(2020, 3, 31), date(2021, 3, 31), date(2022, 3, 31)]
        self.assertEqual(split_audit.fiscal_year_for_event(date(2020, 9, 29), period_ends), 2021)
        self.assertEqual(split_audit.fiscal_year_for_event(date(2021, 3, 30), period_ends), 2021)

    def test_split_adjusted_yfinance_events_match_adjusted_issuer_fiscal_dps(self):
        comparisons = split_audit.compare_fiscal_dividends(
            [{"event_type": "annual_reported", "fiscal_year": 2021, "annual_dps_adjusted": 48}],
            [
                {"date": "2020-09-29", "amount": 21},
                {"date": "2021-03-30", "amount": 27},
                {"date": "2021-03-30", "amount": 27},
            ],
            [date(2020, 3, 31), date(2021, 3, 31)],
            first_year=2021,
            last_year=2021,
        )
        self.assertEqual(comparisons, [{
            "fiscal_year": 2021,
            "issuer_adjusted_dps": 48.0,
            "yfinance_event_total": 48.0,
            "difference": 0.0,
            "within_tolerance": True,
        }])

    def test_positive_issuer_dps_without_events_is_reported_as_mismatch(self):
        comparisons = split_audit.compare_fiscal_dividends(
            [{"event_type": "annual_reported", "fiscal_year": 2022, "annual_dps_adjusted": 52.25}],
            [],
            [date(2021, 3, 31), date(2022, 3, 31)],
            first_year=2022,
            last_year=2022,
        )
        self.assertFalse(comparisons[0]["within_tolerance"])

    def test_recent_split_selection_excludes_non_split_share_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            events_path = Path(directory) / "events.csv"
            events_path.write_text(
                "code,effective_date,factor,event_type\n"
                "0001,2026-01-01,2,split\n"
                "0002,2026-01-01,0.1,reverse_split\n"
                "0003,2026-01-01,2,share_change\n",
                encoding="utf-8",
            )
            selected = split_audit.recent_current_split_codes(
                events_path, {"0001", "0002", "0003"}, date(2026, 10, 17),
            )

        self.assertEqual(set(selected), {"0001", "0002"})


class FinancialRefreshPartitionTests(TestCase):
    def test_shards_are_disjoint_and_cover_all_securities(self):
        securities = ["1301", "1605", "2349", "2914", "7203", "9984"]
        shards = [financial_refresh.partition_securities(securities, index, 3) for index in range(3)]

        self.assertEqual(len(set().union(*map(set, shards))), len(securities))
        self.assertEqual(sum(map(len, shards)), len(securities))
        self.assertEqual([shard for shard in shards], [["1301", "2914"], ["1605", "7203"], ["2349", "9984"]])

    def test_shard_index_must_be_in_range(self):
        with self.assertRaises(ValueError):
            financial_refresh.partition_securities(["1301"], 2, 2)


class NetDeRatioTests(TestCase):
    def test_equity_ratio_keeps_seed_ratio_when_refreshed_yfinance_input_has_a_different_unit_basis(self):
        result = sync.equity_ratio_result(
            {
                "total_assets": 105_522_331,
                "equity_ratio_computed": 37.829768942,
            },
            {"stockholders_equity": 39_918_854_000_000},
            {"total_assets": "million_jpy", "equity_ratio_computed": "percent"},
            {"stockholders_equity": "jpy"},
        )

        self.assertEqual(result["value"], 37.829768942)
        self.assertEqual(result["source"], "seed")
        self.assertEqual(result["reason"], "mixed_source_inputs_not_recalculated")

    def test_equity_ratio_is_calculated_when_yfinance_inputs_share_native_unit(self):
        result = sync.equity_ratio_result(
            {"total_assets": 100},
            {"stockholders_equity": 40, "total_assets": 200},
            {},
            {"stockholders_equity": "yfinance_native", "total_assets": "yfinance_native"},
        )

        self.assertEqual(result["value"], 20)
        self.assertEqual(result["source"], "calculated")
        self.assertEqual(result["input_sources"], {"equity": "yfinance", "total_assets": "yfinance"})

    def test_yfinance_native_ratio_replaces_stale_seed_ratio_without_cross_source_amount_comparison(self):
        result = sync.equity_ratio_result(
            {"total_assets": 6073, "equity_ratio_computed": 35.15439778},
            {"stockholders_equity": 47_541_000_000, "total_assets": 146_294_000_000},
            {"total_assets": "million_jpy", "equity_ratio_computed": "percent"},
            {"stockholders_equity": "yfinance_native", "total_assets": "yfinance_native"},
        )

        self.assertAlmostEqual(result["value"], 32.495, places=2)
        self.assertEqual(result["source"], "calculated")
        self.assertEqual(result["input_units"], {
            "equity": "yfinance_native", "total_assets": "yfinance_native",
        })

    def test_seed_ratio_is_preserved_when_yfinance_native_amount_is_not_comparable(self):
        result = sync.equity_ratio_result(
            {"total_assets": 416206, "equity_ratio_computed": 25.8795},
            {"stockholders_equity": 811640000},
            {"total_assets": "million_jpy", "equity_ratio_computed": "percent"},
            {"stockholders_equity": "yfinance_native"},
        )

        self.assertEqual(result["value"], 25.8795)
        self.assertEqual(result["source"], "seed")

    def test_equity_ratio_stays_unavailable_for_mixed_sources_without_same_source_seed_ratio(self):
        result = sync.equity_ratio_result(
            {"total_assets": 100},
            {"stockholders_equity": 40},
            {"total_assets": "million_jpy"},
            {"stockholders_equity": "yfinance_native"},
        )

        self.assertIsNone(result["value"])
        self.assertEqual(result["reason"], "mixed_source_inputs_not_comparable")


    def test_financial_source_values_keep_seed_and_yfinance_rows_separate(self):
        seed, yfinance = sync.financial_source_values({
            "period_end": "2025-03-31",
            "field_status": {"sales": "legacy_migrated", "operating_income": "available"},
            "sales": 100.0,
            "operating_income": 12.0,
        })

        self.assertEqual(seed, {"sales": 100.0})
        self.assertEqual(yfinance, {"operating_income": 12.0})

    def test_financial_source_values_preserve_explicit_seed_when_yfinance_changes_value(self):
        seed, yfinance = sync.financial_source_values({
            "sales": 120.0,
            "source_values": {
                "seed": {"source": "IRBANK", "values": {"sales": 100.0}},
                "yfinance": {"source": "Yahoo Finance via yfinance", "values": {"sales": 120.0}},
            },
        })

        self.assertEqual(seed, {"sales": 100.0})
        self.assertEqual(yfinance, {"sales": 120.0})

    def test_financial_source_values_do_not_mislabel_computed_equity_ratio(self):
        seed, yfinance = sync.financial_source_values({
            "equity_ratio_computed": 24.0,
            "field_status": {"equity_ratio_computed": "available"},
            "source_values": {
                "calculated": {
                    "values": {
                        "equity_ratio_computed": {
                            "value": 24.0,
                            "formula": "equity / total_assets * 100",
                            "input_sources": {"equity": "seed", "total_assets": "yfinance"},
                        },
                    },
                },
            },
        })

        self.assertEqual(seed, {})
        self.assertEqual(yfinance, {})

    def test_financial_migration_retains_seed_when_flat_yfinance_value_exists(self):
        row, added = financial_migration.merge_row(
            {
                "fiscal_year": "2025/03",
                "period_end": "2025-03-31",
                "sales": 120.0,
                "field_status": {"sales": "available"},
                "source_values": {
                    "yfinance": {"source": "Yahoo Finance via yfinance", "values": {"sales": 120.0}},
                },
            },
            "2025/03",
            "2025-03-31",
            {"sales": 100.0},
            source_key="market/irbank/v1/securities/72030/overview.json",
        )

        self.assertEqual(added, 1)
        self.assertEqual(row["sales"], 120.0)
        self.assertEqual(row["source_values"]["seed"]["values"]["sales"], 100.0)
        self.assertEqual(row["source_values"]["yfinance"]["values"]["sales"], 120.0)

    def test_calculates_net_de_ratio_from_total_debt_and_cash_for_one_period(self):
        result = sync.calculate_net_de_metrics({
            "stockholders_equity": 100.0,
            "total_debt": 40.0,
            "cash_and_short_term_investments": 62.0,
        })

        self.assertEqual(result["net_debt"], -22.0)
        self.assertEqual(result["net_de_ratio"], -0.22)
        self.assertEqual(result["net_debt_source_field"], "total_debt_minus_cash_and_short_term_investments")
        self.assertEqual(result["net_de_equity_source_field"], "stockholders_equity")

    def test_prefers_yahoo_net_debt_and_accepts_gross_equity_fallback(self):
        result = sync.calculate_net_de_metrics({
            "net_debt": 30.0,
            "total_debt": 100.0,
            "cash_and_equivalents": 90.0,
            "total_equity_gross_minority_interest": 150.0,
        })

        self.assertEqual(result["net_debt"], 30.0)
        self.assertEqual(result["net_debt_source_field"], "net_debt")
        self.assertEqual(result["net_de_ratio"], 0.2)
        self.assertEqual(result["net_de_equity_source_field"], "total_equity_gross_minority_interest")

    def test_does_not_assume_missing_cash_is_zero_or_use_nonpositive_equity(self):
        self.assertEqual(sync.calculate_net_de_metrics({
            "stockholders_equity": 100.0,
            "total_debt": 20.0,
        }), {})
        self.assertEqual(sync.calculate_net_de_metrics({
            "stockholders_equity": 0.0,
            "net_debt": 20.0,
        }), {})

    def test_financial_metric_missing_reasons_name_required_inputs(self):
        reasons = sync.financial_metric_missing_reasons(
            fresh_balance={"stockholders_equity": 100.0, "total_debt": 20.0},
            fresh_cash={},
            retrieval_status={"balance_sheet": "available", "cash_flow": "available"},
            calculated_doe=None,
            net_de_metrics={},
        )

        self.assertEqual(reasons["calculated_doe"], ["dividend_paid_missing"])
        self.assertEqual(reasons["net_de_ratio"], ["cash_input_missing"])


class IncomeAdviceFinancialUnitTests(TestCase):
    def test_payout_ratio_uses_declared_ratio_or_percent_unit(self):
        ratio_value = sync.income_advice_metrics({
            "statistics": {"payoutRatio": 0.25},
            "statistics_field_units": {"payoutRatio": "ratio"},
            "field_status": {"statistics_payoutRatio": "available"},
        }, [], None)
        percent_value = sync.income_advice_metrics({
            "statistics": {"payoutRatio": 25, "operatingMargins": 10},
            "statistics_field_units": {"payoutRatio": "percent", "operatingMargins": "percent"},
            "field_status": {"statistics_payoutRatio": "available"},
        }, [], None)
        ratio_operating_margin = sync.income_advice_metrics({
            "statistics": {"operatingMargins": 0.1},
            "statistics_field_units": {"operatingMargins": "ratio"},
            "field_status": {"statistics_operatingMargins": "available"},
        }, [], None)
        unknown_unit = sync.income_advice_metrics({
            "statistics": {"payoutRatio": 25},
            "statistics_field_units": {"payoutRatio": "unknown"},
            "field_status": {"statistics_payoutRatio": "available"},
        }, [], None)

        self.assertEqual(ratio_value["payout_ratio"], 25)
        self.assertEqual(percent_value["payout_ratio"], 25)
        self.assertEqual(percent_value["operating_margin"], 10)
        self.assertEqual(ratio_operating_margin["operating_margin"], 10)
        self.assertIsNone(unknown_unit["payout_ratio"])
        self.assertEqual(unknown_unit["fields"]["payout_ratio"], "unsupported")


class IncomeAdvicePartitionFallbackTests(TestCase):
    @staticmethod
    def current_record():
        return {
            "price": {"currency": "JPY"},
            "field_status": {
                "dividend_history": "available",
                "forecast_dividend": "available",
            },
            "dividend": {"next_fiscal_year_forecast_per_share": 60},
        }

    def test_missing_oldest_completed_year_is_read_when_it_completes_a_recurring_month(self):
        missing_key = sync.object_key(
            "securities", sync.safe_symbol("7203.T"), "dividends", "2023.json",
        )
        records = [{"date": "2023-03-15", "amount": 25.0}]

        class Body:
            def read(self):
                return json.dumps({"records": records}).encode()

        class Client:
            def __init__(self):
                self.keys = []

            def get_object(self, **kwargs):
                self.keys.append(kwargs["Key"])
                if kwargs["Key"] == missing_key:
                    return {"Body": Body()}
                raise AssertionError(f"unexpected R2 read: {kwargs['Key']}")

        client = Client()
        candidate = sync.income_advice_candidate_with_missing_partition(
            client, "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [
                {"date": "2024-03-15", "amount": 30.0},
                {"date": "2025-09-15", "amount": 35.0},
            ],
            date(2026, 11, 16),
            allow_missing_year_read=True,
        )

        self.assertEqual(candidate["observed_months"], [3])
        self.assertEqual(client.keys, [missing_key])

    def test_missing_oldest_year_expands_months_for_existing_candidate(self):
        missing_key = sync.object_key(
            "securities", sync.safe_symbol("7203.T"), "dividends", "2023.json",
        )

        class Body:
            def read(self):
                return json.dumps({"records": [{"date": "2023-06-15", "amount": 20.0}]}).encode()

        class Client:
            def __init__(self):
                self.keys = []

            def get_object(self, **kwargs):
                self.keys.append(kwargs["Key"])
                if kwargs["Key"] != missing_key:
                    raise AssertionError("unexpected R2 read")
                return {"Body": Body()}

        client = Client()
        candidate = sync.income_advice_candidate_with_missing_partition(
            client, "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [
                {"date": "2024-03-15", "amount": 30.0},
                {"date": "2024-06-15", "amount": 20.0},
                {"date": "2025-03-15", "amount": 35.0},
            ],
            date(2026, 11, 16),
            allow_missing_year_read=True,
        )

        self.assertEqual(candidate["observed_months"], [3, 6])
        self.assertEqual(candidate["monthly_estimate_per_100_shares"], 3000.0)
        self.assertEqual(client.keys, [missing_key])

    def test_missing_year_is_not_read_without_recent_completed_year_dividends(self):
        class Client:
            def get_object(self, **kwargs):
                raise AssertionError(f"unexpected R2 read: {kwargs['Key']}")

        candidate = sync.income_advice_candidate_with_missing_partition(
            Client(), "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [{"date": "2026-03-15", "amount": 30.0}],
            date(2026, 11, 16),
            allow_missing_year_read=True,
        )

        self.assertIsNone(candidate)

    def test_existing_oldest_year_is_not_read_again(self):
        class Client:
            def get_object(self, **kwargs):
                raise AssertionError(f"unexpected R2 read: {kwargs['Key']}")

        candidate = sync.income_advice_candidate_with_missing_partition(
            Client(), "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [
                {"date": "2023-03-15", "amount": 25.0},
                {"date": "2024-03-15", "amount": 30.0},
                {"date": "2025-09-15", "amount": 35.0},
            ],
            date(2026, 11, 16),
            allow_missing_year_read=True,
        )

        self.assertEqual(candidate["observed_months"], [3])

    def test_missing_year_is_not_read_when_full_history_is_already_loaded(self):
        class Client:
            def get_object(self, **kwargs):
                raise AssertionError(f"unexpected R2 read: {kwargs['Key']}")

        candidate = sync.income_advice_candidate_with_missing_partition(
            Client(), "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [
                {"date": "2024-03-15", "amount": 30.0},
                {"date": "2025-09-15", "amount": 35.0},
            ],
            date(2026, 11, 16),
            allow_missing_year_read=False,
        )

        self.assertIsNone(candidate)

    def test_missing_year_read_failure_keeps_the_available_candidate(self):
        class Client:
            def get_object(self, **kwargs):
                raise RuntimeError("temporary R2 read failure")

        candidate = sync.income_advice_candidate_with_missing_partition(
            Client(), "bucket", "7203.T", "7203", "Toyota", self.current_record(),
            [
                {"date": "2024-03-15", "amount": 30.0},
                {"date": "2025-03-15", "amount": 35.0},
            ],
            date(2026, 11, 16),
            allow_missing_year_read=True,
        )

        self.assertEqual(candidate["observed_months"], [3])


class SyncPriceTests(TestCase):
    def test_daily_valuation_uses_close_and_latest_eps_or_book_value(self):
        self.assertEqual(
            sync.calculate_daily_valuation(3000, 200, 1000),
            {"trailingPE": 15.0, "priceToBook": 3.0},
        )
        self.assertEqual(
            sync.calculate_daily_valuation(3000, -10, 0),
            {"trailingPE": None, "priceToBook": None},
        )

    def test_daily_price_change_uses_previous_close_from_same_chart(self):
        index = pd.DatetimeIndex(["2026-10-14", "2026-10-15"], tz="Asia/Tokyo")
        frame = pd.DataFrame({"Close": [99.0, 100.0]}, index=index)

        self.assertEqual(
            sync.daily_price_change(frame, date(2026, 10, 15), 100),
            {"change": 1.0, "change_percent": 1.01010101, "previous_close": 99.0},
        )

    def test_v2_current_fields_keep_only_used_inputs_and_update_markers(self):
        self.assertEqual(set(sync.CURRENT_FIELDS), {
            "trailingEps", "forwardEps", "bookValue", "dividendRate", "dividendYield",
            "trailingPE", "priceToBook", "operatingMargins", "payoutRatio",
            "exDividendDate", "lastFiscalYearEnd", "mostRecentQuarter",
        })
        self.assertTrue({"trailingPE", "priceToBook"}.issubset(sync.DERIVED_STATISTIC_FIELDS))
        self.assertTrue(set(sync.DERIVED_STATISTIC_FIELDS).issubset(sync.CURRENT_FIELDS))

    def test_company_info_failure_is_stored_with_class_and_reason(self):
        error = TimeoutError("request timed out")
        self.assertEqual(sync.company_info_failure_metadata(error), {
            "failure_class": "transient",
            "exception_type": "TimeoutError",
            "reason": "request timed out",
        })

    def test_unused_previous_statistics_are_archived_once(self):
        previous = {
            "trailingPE": 12.5, "priceToBook": 2.3, "operatingMargins": 0.1,
            "enterpriseValue": 1000, "forwardEps": 42.0,
        }
        with patch.object(sync, "read_json", return_value=None), \
             patch.object(sync, "put_json_if_changed") as write:
            sync.archive_unused_statistics(object(), "bucket", "7203.T", previous)

        self.assertEqual(write.call_count, 1)
        archived = write.call_args.args[3]
        self.assertEqual(archived["statistics"], {"enterpriseValue": 1000})

    def test_monthly_price_point_date_is_normalized_without_changing_close(self):
        point = {"month": "2024-12", "date": "2024-12-01", "close": 3146.0}
        with patch.object(monthly_calendar, "last_xtks_session_in_december", return_value=date(2024, 12, 30)):
            normalized, changed = sync.normalize_december_price_point(point)

        self.assertTrue(changed)
        self.assertEqual(normalized, {"month": "2024-12", "date": "2024-12-30", "close": 3146.0})
        self.assertEqual(point["date"], "2024-12-01")

    def test_monthly_price_repair_normalizes_all_december_points(self):
        document = {
            "symbol": "7203.T",
            "points": [
                {"month": "2024-12", "date": "2024-12-01", "close": 3146.0},
                {"month": "2025-12", "date": "2025-12-30", "close": 3356.0},
                {"month": "2025-11", "date": "2025-11-28", "close": 3200.0},
            ],
        }
        with patch.object(monthly_calendar, "last_xtks_session_in_december", side_effect=lambda year: {
            2024: date(2024, 12, 30), 2025: date(2025, 12, 30),
        }[year]):
            repaired, changed = monthly_date_repair.normalize_points(document)

        self.assertEqual(changed, 1)
        self.assertEqual(repaired["points"][0], {"month": "2024-12", "date": "2024-12-30", "close": 3146.0})
        self.assertEqual(repaired["points"][1], document["points"][1])
        self.assertEqual(repaired["points"][2], document["points"][2])
        self.assertEqual(document["points"][0]["date"], "2024-12-01")

    def test_no_action_rows_are_recorded_as_empty_history_when_chart_has_coverage(self):
        class Ticker:
            def history(self, **kwargs):
                index = pd.DatetimeIndex(["2026-10-15"], tz="Asia/Tokyo")
                return pd.DataFrame({
                    "Close": [100.0], "Dividends": [0.0], "Stock Splits": [0.0],
                }, index=index)

        with patch.object(sync, "count_yfinance_call"):
            dividends, splits, start, end = sync.fetch_action_event_candidate(
                Ticker(), date(2026, 10, 15), period="1y"
            )

        self.assertEqual(dividends, [])
        self.assertEqual(splits, [])
        self.assertEqual(start, date(2026, 10, 15))
        self.assertEqual(end, date(2026, 10, 15))

    def test_one_daily_chart_provides_close_and_action_candidates(self):
        index = pd.DatetimeIndex(["2026-10-14", "2026-10-15"], tz="Asia/Tokyo")

        class Ticker:
            calls = 0

            def history(self, **kwargs):
                self.calls += 1
                self.kwargs = kwargs
                return pd.DataFrame({
                    "Close": [99.0, 100.0],
                    "Dividends": [0.0, 2.5],
                    "Stock Splits": [0.0, 2.0],
                }, index=index)

        ticker = Ticker()
        with patch.object(sync, "count_yfinance_call"):
            daily, frame = sync.fetch_daily_history_with_actions(
                ticker, date(2026, 10, 15), period="1y",
            )
            dividends, splits, start, end = sync.action_candidate_from_history(
                frame, date(2026, 10, 15),
            )

        self.assertEqual(ticker.calls, 1)
        self.assertEqual(ticker.kwargs["actions"], True)
        self.assertEqual(ticker.kwargs["auto_adjust"], False)
        self.assertEqual(daily[-1], {"date": "2026-10-15", "close": 100.0})
        self.assertEqual(dividends, [{"date": "2026-10-15", "amount": 2.5}])
        self.assertEqual(splits, [{"date": "2026-10-15", "ratio": 2.0}])
        self.assertEqual((start, end), (date(2026, 10, 14), date(2026, 10, 15)))

    def test_missing_action_columns_are_not_treated_as_no_events(self):
        index = pd.DatetimeIndex(["2026-10-15"], tz="Asia/Tokyo")
        frame = pd.DataFrame({"Close": [100.0]}, index=index)

        with self.assertRaisesRegex(RuntimeError, "omitted dividend or split"):
            sync.action_candidate_from_history(frame, date(2026, 10, 15))


class CatalogTests(TestCase):
    def test_catalog_recalculates_yield_when_reported_info_is_from_older_session(self):
        current = {"price":{"close":2000,"date":"2026-10-19"},
                   "statistics_last_fetched_session_date":"2026-10-16",
                   "statistics":{"dividendYield":0.1},
                   "dividend":{"yield_basis":"next_fiscal_year_forecast",
                               "next_fiscal_year_forecast_per_share":100,
                               "yield_rate":10,"yield_source":"yfinance_reported_dividendYield"}}
        item = sync.catalog_item_from_documents('7203', {}, {'display_name':'Toyota'}, current, {})
        self.assertEqual((item['yield_rate'],item['yield_source']), (5.0,'calculated_from_yfinance_dividend_and_quote'))
        current['statistics_last_fetched_session_date'] = '2026-10-19'
        item = sync.catalog_item_from_documents('7203', {}, {'display_name':'Toyota'}, current, {})
        self.assertEqual((item['yield_rate'],item['yield_source']), (10.0,'yfinance_reported_dividendYield'))
        current['statistics_last_fetched_session_date'] = '2026-10-16'
        current['dividend']['next_fiscal_year_forecast_per_share'] = None
        item = sync.catalog_item_from_documents('7203', {}, {'display_name':'Toyota'}, current, {})
        self.assertIsNone(item['yield_rate'])

    def test_catalog_keeps_annual_forecast_separate_from_trailing_distributions(self):
        item = sync.catalog_item_from_documents(
            "7203",
            {"security_type": "listed_security"},
            {"display_name": "トヨタ"},
            {"price": {"close": 3000, "date": "2026-10-16"}, "updated_at": "2026-10-16T00:00:00Z",
             "dividend": {
                 "yield_basis": "next_fiscal_year_forecast",
                 "next_fiscal_year_forecast_per_share": 100,
                 "current_fiscal_year_per_share": 95,
                 "trailing_12_month_per_share": 630,
                 "dividend_status": "has_dividend",
                 "yield_rate": 3.33,
             }},
            {"status": "ok"},
        )

        self.assertEqual(item["annual_dividend_per_share"], 100)
        self.assertEqual(item["trailing_12_month_distribution_per_share"], 630)
        self.assertEqual(item["dividend_period"], "next_fiscal_year_forecast")

    def test_catalog_does_not_reuse_yield_when_current_annual_dps_is_unknown(self):
        item = sync.catalog_item_from_documents(
            "7203",
            {"security_type": "listed_security"},
            {"display_name": "トヨタ"},
            {"price": {"close": 3000}, "updated_at": "2026-10-16T00:00:00Z",
             "dividend": {
                 "yield_basis": None,
                 "next_fiscal_year_forecast_per_share": None,
                 "current_fiscal_year_per_share": None,
                 "trailing_12_month_per_share": 630,
                 "yield_rate": 21,
                 "yield_source": "stale_yield",
                 "dividend_status": "unknown",
             }},
            {"status": "ok"},
        )

        self.assertIsNone(item["annual_dividend_per_share"])
        self.assertIsNone(item["yield_rate"])
        self.assertIsNone(item["yield_source"])

    def test_official_forecast_replaces_stale_yahoo_value_and_accepts_an_updated_value(self):
        self.assertEqual(sync.next_fiscal_year_forecast_dps("8214", 120, date(2026, 10, 17)), 90)
        self.assertEqual(sync.next_fiscal_year_forecast_dps("8058", 126, date(2026, 10, 17)), 125)
        self.assertEqual(sync.next_fiscal_year_forecast_dps("7203", 100, date(2026, 10, 17)), 100)
        self.assertEqual(sync.next_fiscal_year_forecast_dps("8214", 90, date(2026, 10, 17)), 90)
        self.assertEqual(sync.next_fiscal_year_forecast_dps("8214", 100, date(2026, 10, 17)), 100)
        self.assertEqual(sync.next_fiscal_year_forecast_dps("8214", 120, date(2027, 4, 1)), 120)

    def test_catalog_rebuilds_legacy_trailing_total_rows_from_current_documents(self):
        current = {
            "updated_at": "2026-10-16T00:00:00Z",
            "price": {"close": 1800, "date": "2026-10-16"},
            "dividend": {
                "dividend_status": "has_dividend",
                "yield_basis": "next_fiscal_year_forecast",
                "next_fiscal_year_forecast_per_share": 120,
                "trailing_12_month_per_share": 630,
            },
        }
        documents = {
            sync.object_key("securities", "8214.T", "profile.json"): {"display_name": "AOKI"},
            sync.object_key("securities", "8214.T", "current.json"): current,
            sync.object_key("securities", "8214.T", "sync.json"): {"status": "ok"},
        }
        previous = {"items": [{
            "code": "8214", "name": "AOKI", "price": 1800,
            "annual_dividend_per_share": 630,
            "trailing_12_month_distribution_per_share": 630,
            "dividend_period": "trailing_12_months",
        }]}

        with patch.object(sync, "read_json", side_effect=lambda _client, _bucket, key: documents.get(key)):
            catalog = sync.publish_catalog(
                object(), "bucket", [{"security_code_display": "8214", "security_type": "listed_security"}],
                date(2026, 10, 17), previous,
            )

        item = catalog["items"][0]
        self.assertEqual(item["annual_dividend_per_share"], 90)
        self.assertEqual(item["trailing_12_month_distribution_per_share"], 630)
        self.assertEqual(item["dividend_period"], "next_fiscal_year_forecast")
        self.assertEqual(item["yield_rate"], 5.0)

    def test_catalog_reuses_previous_rows_without_r2_reads(self):
        previous = {"items": [
            {"code": "1111", "name": "Old Name", "price": 10.0, "status": "ok"},
            {"code": "2222", "name": "Failed Name", "price": 20.0, "status": "ok"},
        ]}
        universe = [
            {"security_code_display": "1111", "security_type": "listed_security"},
            {"security_code_display": "2222", "security_type": "listed_security"},
        ]
        updated = {
            "1111": {
                "code": "1111", "name": "Updated Name", "price": 11.0,
                "status": "ok", "security_type": "listed_security",
            },
        }
        with patch.object(sync, "read_json", side_effect=AssertionError("unexpected R2 catalog read")):
            catalog = sync.publish_catalog(
                object(), "bucket", universe, date(2026, 10, 15), previous,
                processed_items=updated, failures={"2222": "Yahoo timeout"},
            )

        self.assertEqual(catalog["items"][0]["name"], "Updated Name")
        self.assertEqual(catalog["items"][0]["price"], 11.0)
        self.assertEqual(catalog["items"][1]["price"], 20.0)
        self.assertEqual(catalog["items"][1]["status"], "failed")
        self.assertEqual(catalog["items"][1]["failure_reason"], "Yahoo timeout")


class CalendarYearDividendMetricsTests(TestCase):
    def test_missing_completed_years_are_assumed_zero_within_successful_history(self):
        metrics = sync.calendar_year_dividend_metrics(
            [
                {"date": "2023-06-30", "amount": 5.0},
                {"date": "2025-06-30", "amount": 10.0},
            ],
            None,
            date(2026, 7, 1),
        )

        records = {row["calendar_year"]: row for row in metrics["annual_records"]}
        self.assertEqual(set(records), {2023, 2024, 2025})
        self.assertEqual(records[2024]["calendar_year_distribution_per_share"], 0.0)
        self.assertEqual(records[2024]["record_basis"], "no_observed_distribution_assumed_zero")
        self.assertEqual(metrics["consecutive_increase_years"], 1)
        self.assertEqual(metrics["no_cut_years"], 1)


class R2MetricsTests(TestCase):
    def test_activity_timeline_separates_and_counts_overlapping_work(self):
        timeline = sync.ActivityTimeline()
        timeline.record("yfinance", 1.0, 4.0)
        timeline.record("r2", 3.0, 5.0)

        self.assertEqual(timeline.snapshot(0.0, 6.0), {
            "window_wall_seconds": 6.0,
            "yfinance_active_wall_seconds": 3.0,
            "r2_active_wall_seconds": 2.0,
            "overlap_wall_seconds": 1.0,
            "yfinance_only_wall_seconds": 2.0,
            "r2_only_wall_seconds": 1.0,
            "other_wall_seconds": 2.0,
        })

    def test_measured_client_counts_requests_and_body_reads(self):
        class Body:
            def read(self):
                return b"{}"

        class Paginator:
            def paginate(self, **kwargs):
                yield {"Contents": []}

        class Client:
            def get_object(self, **kwargs):
                return {"Body": Body()}

            def put_object(self, **kwargs):
                return {"ETag": "test"}

            def get_paginator(self, operation):
                return Paginator()

        metrics = sync.R2Metrics()
        client = sync.MeasuredR2Client(Client(), metrics)
        self.assertEqual(client.get_object(Bucket="test", Key="test")["Body"].read(), b"{}")
        client.put_object(Bucket="test", Key="test", Body=b"{}")
        list(client.get_paginator("list_objects_v2").paginate(Bucket="test"))
        snapshot = metrics.snapshot()

        self.assertEqual(snapshot["calls"]["get_object"], 1)
        self.assertEqual(snapshot["calls"]["get_body"], 1)
        self.assertEqual(snapshot["calls"]["put_object"], 1)
        self.assertEqual(snapshot["calls"]["list_objects_v2"], 1)
        self.assertGreaterEqual(snapshot["seconds"]["list_objects_v2"], 0.0)

    def test_r2_object_categories_and_repeated_reads_reset_on_write(self):
        metrics = sync.R2Metrics()
        key = "market/yfinance/v2/securities/7203.T/current.json"
        metrics.record_object("get_object", "bucket", key, True)
        metrics.record_object("get_object", "bucket", key, True)
        metrics.record_object("put_object", "bucket", key, False)
        metrics.record_object("get_object", "bucket", key, True)
        metrics.record_object("put_object", "bucket", key, True)
        metrics.record_object("get_object", "bucket", key, True)
        self.assertEqual(metrics.snapshot()["by_object_type"]["securities/current.json"], {
            "get_object": 4, "put_object": 2, "repeat_get_without_observed_write": 2,
        })
        self.assertEqual(sync.r2_object_category("market/yfinance/securities/7203.T.json"), "legacy/securities")
        self.assertEqual(sync.r2_object_category("market/yfinance/v2/securities/7203.T/prices/monthly/2025.json"), "securities/prices/monthly")
        self.assertEqual(sync.r2_object_category("market/yfinance/v2/archive/dividends/7203.T/2020.json"), "archive/dividends")

    def test_sync_metrics_artifact_is_atomic_json(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "reports" / "sync-metrics.json"
            sync.write_sync_metrics_artifact(path, {
                "r2_metrics_final": {"calls": {"put_object": 2}},
                "top_level_failures": [{"code": "7203", "reason": "HTTP 404"}],
            })

            self.assertEqual(json.loads(path.read_text(encoding="utf-8")), {
                "r2_metrics_final": {"calls": {"put_object": 2}},
                "top_level_failures": [{"code": "7203", "reason": "HTTP 404"}],
            })
            self.assertFalse(path.with_name(path.name + ".tmp").exists())

    def test_recent_split_lookup_reads_exact_three_years_without_listing(self):
        class MissingObject(Exception):
            response = {"Error": {"Code": "NoSuchKey"}}

        class Body:
            def read(self):
                return b'{"records":[{"date":"2025-04-01","ratio":2}]}'

        class Client:
            def __init__(self):
                self.keys = []

            def get_paginator(self, operation):
                raise AssertionError("bounded recent split lookup must not LIST")

            def get_object(self, **kwargs):
                key = kwargs["Key"]
                self.keys.append(key)
                if key.endswith("/2025.json"):
                    return {"Body": Body()}
                raise MissingObject(key)

        client = Client()
        with sync.r2_document_cache_scope():
            result = sync.load_recent_year_records(client, "bucket", "7203.T", "splits", date(2026, 10, 30))
            self.assertEqual(result, [{"date": "2025-04-01", "ratio": 2}])
            self.assertEqual(sync.load_recent_year_records(
                client, "bucket", "7203.T", "splits", date(2026, 10, 30),
            ), result)
        self.assertEqual(client.keys, [sync.object_key("securities", "7203.T", "splits", f"{year}.json")
                                       for year in (2024, 2025, 2026)])

        with patch.object(client, "get_object", side_effect=RuntimeError("offline")):
            with self.assertRaisesRegex(RuntimeError, "offline"):
                sync.load_recent_year_records(client, "bucket", "7203.T", "splits", date(2026, 10, 30))

    def test_legacy_event_overlap_preserves_v2_and_detects_conflict(self):
        stored = [{"date": "2025-03-01", "amount": 10, "source": "v2"}]
        legacy = [{"date": "2025-03-01", "amount": 10}, {"date": "2024-03-01", "amount": 8}]
        merged, conflict = sync.merge_legacy_event_overlap(stored, legacy, "amount")
        self.assertFalse(conflict)
        self.assertEqual(merged, [stored[0], legacy[1]])
        _, conflict = sync.merge_legacy_event_overlap(stored, [{"date": "2025-03-01", "amount": 11}], "amount")
        self.assertTrue(conflict)
        _, conflict = sync.merge_legacy_event_overlap(stored, [{"date": "2025-03-01"}], "amount")
        self.assertTrue(conflict)
        _, conflict = sync.merge_legacy_event_overlap([{"date": "2025-03-01", "ratio": 2}], [{"date": "2025-03-01", "ratio": 3}], "ratio")
        self.assertTrue(conflict)

    def test_legacy_conflict_confirmation_fingerprint_and_coverage(self):
        legacy = [{"date": "2025-03-01", "amount": 9}]
        stored = [{"date": "2025-03-01", "amount": 10}]
        conflicts = sync.legacy_event_conflicts(stored, legacy, "dividends", "amount")
        fingerprint = sync.legacy_conflict_fingerprint(conflicts)
        self.assertIsNotNone(fingerprint)
        self.assertNotEqual(fingerprint, sync.legacy_conflict_fingerprint(
            sync.legacy_event_conflicts(stored, [{"date": "2025-03-01", "amount": 8}], "dividends", "amount")))
        self.assertNotEqual(fingerprint, sync.legacy_conflict_fingerprint(
            sync.legacy_event_conflicts([{"date": "2025-03-01", "amount": 11}], legacy, "dividends", "amount")))
        start, end = date(2025, 1, 1), date(2025, 12, 31)
        self.assertTrue(sync.confirmed_legacy_resolution(conflicts, stored, [], start, end))
        self.assertFalse(sync.confirmed_legacy_resolution(conflicts, [], [], start, end))
        self.assertFalse(sync.confirmed_legacy_resolution(conflicts, stored, [], date(2025, 4, 1), end))
        self.assertFalse(sync.confirmed_legacy_resolution(conflicts, [{"date": "2025-03-01", "amount": None}], [], start, end))

    def test_security_cache_reuses_reads_and_tracks_successful_writes(self):
        class MissingObject(Exception):
            response = {"Error": {"Code": "NoSuchKey"}}

        class Body:
            def __init__(self, value):
                self.value = value

            def read(self):
                return self.value

        class Client:
            def __init__(self):
                self.get_count = 0
                self.put_count = 0
                self.objects = {}

            def get_object(self, **kwargs):
                self.get_count += 1
                key = kwargs["Key"]
                if key not in self.objects:
                    raise MissingObject(key)
                return {"Body": Body(self.objects[key])}

            def put_object(self, **kwargs):
                self.put_count += 1
                self.objects[kwargs["Key"]] = kwargs["Body"]

        client = Client()
        with sync.r2_document_cache_scope():
            self.assertIsNone(sync.read_object(client, "bucket", "security/current.json"))
            self.assertIsNone(sync.read_object(client, "bucket", "security/current.json"))
            sync.put_json_if_changed(client, "bucket", "security/current.json", {"price": 10})
            self.assertEqual(
                sync.read_json(client, "bucket", "security/current.json"),
                {"price": 10},
            )

        self.assertEqual(client.get_count, 1)
        self.assertEqual(client.put_count, 1)

    def test_monthly_price_migration_reads_only_listed_objects_and_skips_absent_deletes(self):
        class Body:
            def __init__(self, value):
                self.value = value

            def read(self):
                return self.value

        class Paginator:
            def __init__(self, client):
                self.client = client

            def paginate(self, **kwargs):
                prefix = kwargs["Prefix"]
                matches = [
                    {"Key": key} for key in self.client.objects
                    if key.startswith(prefix)
                ]
                self.client.list_count += 1
                yield {"Contents": matches}

        class Client:
            def __init__(self, objects):
                self.objects = objects
                self.get_count = 0
                self.put_count = 0
                self.delete_count = 0
                self.list_count = 0

            def get_paginator(self, operation):
                self.asserted_operation = operation
                return Paginator(self)

            def get_object(self, **kwargs):
                self.get_count += 1
                key = kwargs["Key"]
                if key not in self.objects:
                    from botocore.exceptions import ClientError
                    raise ClientError({"Error": {"Code": "NoSuchKey"}}, "GetObject")
                return {"Body": Body(self.objects[key])}

            def put_object(self, **kwargs):
                self.put_count += 1
                self.objects[kwargs["Key"]] = kwargs["Body"]

            def delete_object(self, **kwargs):
                self.delete_count += 1
                self.objects.pop(kwargs["Key"], None)

        safe = "7203.T"
        hot_key = sync.object_key("securities", safe, "prices", "monthly", "2025.json")
        existing = {
            "schema_version": 1,
            "symbol": "7203.T",
            "year": 2025,
            "points": [{"month": "2025-12", "date": "2025-12-30", "close": 100.0}],
            "updated_at": "2026-01-01T00:00:00Z",
            "source": "Yahoo Finance via yfinance",
        }
        client = Client({
            hot_key: json.dumps(existing, separators=(",", ":")).encode("utf-8"),
        })

        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [], as_of=date(2026, 10, 16))

        self.assertEqual(client.list_count, 2)
        self.assertEqual(client.get_count, 1)
        self.assertEqual(client.delete_count, 0)
        self.assertEqual(client.put_count, 0)
        self.assertEqual(json.loads(client.objects[hot_key]), existing)

        # A changed point must still be persisted; then the same point is a no-op.
        corrected = {**existing["points"][0], "close": 110.0}
        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [corrected], as_of=date(2026, 10, 16))
        self.assertEqual(client.put_count, 1)
        self.assertEqual(json.loads(client.objects[hot_key])["points"], [corrected])
        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [corrected], as_of=date(2026, 10, 16))
        self.assertEqual(client.put_count, 1)

        # When a partition crosses the hot/archive cutoff, archive must be
        # written and checked before deleting its old hot copy.
        archive_key = sync.object_key("archive", "prices", "monthly", safe, "2025.json")
        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [], as_of=date(2027, 2, 1))
        self.assertEqual(client.put_count, 2)
        self.assertNotIn(hot_key, client.objects)
        self.assertEqual(json.loads(client.objects[archive_key])["points"], [corrected])
        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [], as_of=date(2027, 2, 1))
        self.assertEqual(client.put_count, 2)

        # Reference-only knows the exact bounded partitions (2025-2027).
        # It never discovers/prunes older archive partitions, but full
        # archive operations retain the existing LIST path above.
        old_archive = sync.object_key("archive", "prices", "monthly", safe, "2024.json")
        client.objects[old_archive] = b'{"points":[]}'
        before = dict(client.objects)
        counts = client.list_count, client.get_count, client.put_count, client.delete_count
        with sync.r2_document_cache_scope():
            sync.save_monthly_prices(client, "bucket", "7203.T", [], as_of=date(2027, 2, 1),
                                     reference_only=True)
        self.assertEqual(client.list_count - counts[0], 0)
        self.assertEqual(client.get_count - counts[1], 6)
        self.assertEqual(client.put_count - counts[2], 0)
        self.assertEqual(client.delete_count - counts[3], 0)
        self.assertEqual(client.objects, before)

        # Errors other than missing keys must not be treated as absent data.
        from botocore.exceptions import ClientError
        with patch.object(client, "get_object", side_effect=ClientError({"Error": {"Code": "AccessDenied"}}, "GetObject")):
            with sync.r2_document_cache_scope(), self.assertRaises(ClientError):
                sync.save_monthly_prices(client, "bucket", "7203.T", [], as_of=date(2027, 2, 1),
                                         reference_only=True)
        self.assertEqual(client.objects, before)


class EventPartitionPersistenceTests(TestCase):
    def test_duplicate_event_dates_are_detected_for_yfinance_rebuild(self):
        self.assertTrue(sync.has_duplicate_event_dates([
            {"date": "2026-03-30", "amount": 24.5},
            {"date": "2026-03-30", "amount": 24.5},
        ]))
        self.assertFalse(sync.has_duplicate_event_dates([
            {"date": "2026-03-30", "amount": 24.5},
            {"date": "2026-09-29", "amount": 26.0},
        ]))

    def test_unchanged_daily_chart_does_not_rewrite_event_partitions(self):
        self.assertFalse(sync.action_partitions_need_persist(None, None, [], []))

    def test_repaired_or_migrated_event_history_is_written(self):
        self.assertTrue(sync.action_partitions_need_persist([], [], [], []))
        self.assertTrue(sync.action_partitions_need_persist(
            None, None, [{"date": "2020-01-01", "amount": 1.0}], [],
        ))

    def test_normal_event_refresh_reads_only_recent_year_partitions(self):
        class MissingObject(Exception):
            response = {"Error": {"Code": "NoSuchKey"}}

        class Body:
            def read(self):
                return json.dumps({"records": [{"date": "2025-03-01", "amount": 1.0}]}).encode()

        class Client:
            def __init__(self):
                self.keys = []
                self.list_count = 0

            def get_object(self, **kwargs):
                self.keys.append(kwargs["Key"])
                if kwargs["Key"] == sync.object_key("securities", "7203.T", "dividends", "2025.json"):
                    return {"Body": Body()}
                raise MissingObject(kwargs["Key"])

            def get_paginator(self, operation):
                self.list_count += 1
                raise AssertionError("normal event refresh must not list archive partitions")

        client = Client()
        with sync.r2_document_cache_scope():
            records = sync.load_recent_year_records(
                client, "bucket", "7203.T", "dividends", date(2026, 10, 16),
            )

        self.assertEqual(records, [{"date": "2025-03-01", "amount": 1.0}])
        self.assertEqual(len(client.keys), 3)
        self.assertTrue(all("/archive/" not in key for key in client.keys))
        self.assertEqual(client.list_count, 0)

    def test_full_event_lookup_marks_hot_and_archive_prefixes_for_cache(self):
        hot = sync.object_key("securities", "7203.T", "dividends") + "/"
        archive = sync.object_key("archive", "events", "7203.T", "dividends") + "/"
        client = Mock()
        client.get_paginator.return_value.paginate.return_value = [{"Contents": []}]
        with sync.r2_document_cache_scope():
            self.assertEqual(
                sync.load_all_year_records(client, "bucket", "7203.T", "dividends", include_archive=True), [],
            )
            self.assertFalse(sync.delete_object_if_present(client, "bucket", hot + "2026.json"))
            self.assertFalse(sync.delete_object_if_present(client, "bucket", archive + "2015.json"))
        self.assertEqual(
            client.get_paginator.return_value.paginate.call_args_list,
            [call(Bucket="bucket", Prefix=hot), call(Bucket="bucket", Prefix=archive)],
        )
        client.get_object.assert_not_called()
        client.delete_object.assert_not_called()

    def test_unchanged_profile_keeps_timestamp_to_avoid_rewriting_r2(self):
        previous = {"display_name": "会社", "field_status": {"display_name": "available"}, "updated_at": "old"}
        profile = {"display_name": "会社", "field_status": {"display_name": "available"}, "updated_at": "new"}

        result = sync.preserve_profile_timestamp_if_unchanged(profile, previous)

        self.assertEqual(result["updated_at"], "old")

    def test_changed_profile_gets_new_timestamp(self):
        previous = {"display_name": "旧社名", "updated_at": "old"}
        profile = {"display_name": "新社名", "updated_at": "new"}

        result = sync.preserve_profile_timestamp_if_unchanged(profile, previous)

        self.assertEqual(result["updated_at"], "new")


class SyncPolicyTests(TestCase):
    def test_company_info_rotation_selects_each_security_once_per_twenty_sessions(self):
        for number in range(1000, 1020):
            code = str(number)
            selected = [
                bucket for bucket in range(sync.COMPANY_INFO_BUCKETS)
                if sync.should_refresh_company_info(code, bucket, True, False)
            ]
            self.assertEqual(selected, [sync.bucket_for(code, sync.COMPANY_INFO_BUCKETS)])
            self.assertTrue(all(
                sync.should_refresh_company_info(code, bucket, False, False)
                for bucket in range(sync.COMPANY_INFO_BUCKETS)
            ))
            self.assertTrue(all(
                sync.should_refresh_company_info(code, bucket, True, True)
                for bucket in range(sync.COMPANY_INFO_BUCKETS)
            ))

    def test_same_session_catalog_item_is_reused_only_when_successful(self):
        session_date = date(2026, 10, 23)
        item = {"code": "7203", "status": "ok", "name": "Toyota"}
        previous_items = {"7203": item}

        reused = sync.reusable_same_session_catalog_item(
            previous_items, session_date.isoformat(), "7203", session_date,
        )

        self.assertEqual(reused, item)
        self.assertIsNot(reused, item)
        self.assertIsNone(sync.reusable_same_session_catalog_item(
            previous_items, "2026-10-22", "7203", session_date,
        ))
        self.assertIsNone(sync.reusable_same_session_catalog_item(
            {"7203": {"code": "7203", "status": "partial"}},
            session_date.isoformat(), "7203", session_date,
        ))

    def test_yahoo_missing_data_and_transient_errors_are_classified(self):
        class YFPricesMissingError(Exception):
            pass

        class HttpError(Exception):
            response = type("Response", (), {"status_code": 404})()

        class RateLimited(Exception):
            response = type("Response", (), {"status_code": 429})()

        class ServerFailure(Exception):
            response = type("Response", (), {"status_code": 503})()

        self.assertEqual(sync.classify_yfinance_error(YFPricesMissingError()), "no_data")
        self.assertEqual(sync.classify_yfinance_error(YFPricesMissingError("HTTP Error 429")), "transient")
        self.assertEqual(sync.classify_yfinance_error(HttpError("missing")), "no_data")
        self.assertEqual(sync.classify_yfinance_error(RateLimited("rate limited")), "transient")
        self.assertEqual(sync.classify_yfinance_error(ServerFailure("unavailable")), "transient")
        self.assertEqual(sync.classify_yfinance_error(TimeoutError("timed out")), "transient")
        self.assertEqual(sync.classify_yfinance_error(ValueError("bad response")), "unknown")
        self.assertEqual(sync.classify_yfinance_error(RuntimeError("HTTP 404 Not Found")), "no_data")

    def test_no_data_is_skipped_only_after_it_failed_in_the_same_session(self):
        prior = {
            "failure_class": "no_data",
            "retry_policy": "next_market_session",
            "retry_session_date": "2026-10-16",
            "status": "failed",
        }
        self.assertTrue(sync.skip_same_session_no_data_retry(prior, date(2026, 10, 16)))
        self.assertFalse(sync.skip_same_session_no_data_retry(prior, date(2026, 10, 19)))
        self.assertFalse(sync.skip_same_session_no_data_retry({**prior, "failure_class": "transient"}, date(2026, 10, 16)))

    def test_no_data_failure_state_preserves_the_last_success_and_defers_retry(self):
        previous = {
            "status": "ok",
            "last_success_session_date": "2026-10-15",
            "last_success_at": "2026-10-15T12:00:00+00:00",
        }
        with patch.object(sync, "read_json", return_value=previous), \
             patch.object(sync, "put_json_if_changed") as write:
            sync.save_failure(
                object(), "bucket", "7203", "7203.T", date(2026, 10, 16),
                RuntimeError("HTTP Error 404: Not Found"), attempt_count=1,
            )

        saved = write.call_args.args[3]
        self.assertEqual(saved["status"], "failed")
        self.assertEqual(saved["failure_class"], "no_data")
        self.assertEqual(saved["retry_policy"], "next_market_session")
        self.assertEqual(saved["last_success_session_date"], "2026-10-15")
        self.assertEqual(saved["attempt_count_today"], 1)

    def test_first_company_info_failure_is_recorded_with_structured_reason(self):
        with patch.object(sync, "read_json", return_value={}), \
             patch.object(sync, "put_json_if_changed") as write:
            sync.save_failure(
                object(), "bucket", "7203", "7203.T", date(2026, 10, 19),
                TimeoutError("Yahoo request timed out"), attempt_count=1, retry_info=True,
            )

        saved = write.call_args.args[3]
        self.assertEqual(saved["info_last_attempt_session_date"], "2026-10-19")
        self.assertEqual(saved["info_last_attempt_status"], "failed")
        self.assertTrue(saved["info_refresh_pending"])
        self.assertEqual(saved["info_refresh_failure"], {
            "failure_class": "transient",
            "exception_type": "TimeoutError",
            "reason": "Yahoo request timed out",
        })

    def test_action_sample_includes_recent_split_and_reverse_split_codes(self):
        universe = [
            {"security_code_display": f"{number:04d}", "security_type": "listed_security"}
            for number in range(1, 9)
        ]
        with tempfile.TemporaryDirectory() as temp_dir:
            events_path = Path(temp_dir) / "events.csv"
            events_path.write_text(
                "code,effective_date,factor,event_type\n"
                "0001,2026-06-01,2,split\n"
                "0002,2026-07-01,0.1,reverse_split\n"
                "0003,2024-01-01,3,split\n",
                encoding="utf-8",
            )
            sample, summary = benchmark.action_stratified_sample(
                universe, universe[:6], 6, date(2026, 10, 16), events_path,
            )

        codes = {row["security_code_display"] for row in sample}
        self.assertEqual(len(sample), 6)
        self.assertTrue({"0001", "0002"}.issubset(codes))
        self.assertEqual(summary["known_recent_event_codes_in_jquants_universe"], 2)
        self.assertEqual(summary["sampled_recent_event_types"], {"reverse_split": 1, "split": 1})

    def test_action_method_comparison_covers_the_entire_sample(self):
        sample = [{"security_code_display": f"{number:04d}"} for number in range(12)]

        def measured(symbol, method, session_date):
            return {"symbol": symbol, "method": method, "event_fingerprint": "same"}

        with patch.object(benchmark, "measure_action_method", side_effect=measured) as mock_measure:
            summary, details = benchmark.compare_action_methods(sample, date(2026, 10, 16))

        self.assertEqual(mock_measure.call_count, 24)
        self.assertEqual(summary["comparison_count"], 12)
        self.assertEqual(summary["equal_event_fingerprints"], 12)
        self.assertEqual(len(details), 24)

    def test_pre_market_sync_uses_latest_completed_xtks_session(self):
        before_open = datetime(2026, 10, 16, 6, 0, tzinfo=sync.JST)
        after_close = datetime(2026, 10, 16, 21, 30, tzinfo=sync.JST)

        self.assertEqual(sync.latest_completed_xtks_session(before_open), date(2026, 10, 15))
        self.assertEqual(sync.latest_completed_xtks_session(after_close), date(2026, 10, 16))

    def test_weekend_benchmark_uses_latest_completed_xtks_session(self):
        saturday = datetime(2026, 10, 17, 12, 0, tzinfo=sync.JST)

        self.assertEqual(benchmark.benchmark_session_date(saturday), date(2026, 10, 16))
        self.assertEqual(
            benchmark.benchmark_session_date(saturday, date(2026, 10, 15)),
            date(2026, 10, 15),
        )

    def test_missing_rolling_close_retries_with_an_exclusive_end_and_uses_new_frame(self):
        ticker = Mock()
        history = pd.DataFrame({"Close": [3429, 3319]}, index=pd.to_datetime(["2026-12-15", "2026-12-16"]))
        ticker.history.side_effect = [history.iloc[:1], history]
        rows, frame = sync.fetch_session_history(ticker, date(2026, 12, 16), "1y")
        self.assertEqual(rows[-1]["close"], 3319)
        self.assertIs(frame, history)
        self.assertEqual(ticker.history.call_args.kwargs["end"], "2026-12-17")
        self.assertNotIn("period", ticker.history.call_args.kwargs)
        ticker.history.side_effect = [history.iloc[:1], history.iloc[:1]]
        with self.assertRaisesRegex(RuntimeError, "after bounded retry"):
            sync.fetch_session_history(ticker, date(2026, 12, 16), "5d")

    def test_publication_rejects_mass_staleness_and_removes_isolated_stale_prices(self):
        day = date(2026, 12, 16)
        rows = [{"code": str(i), "price": 100, "quote_date": day.isoformat()} for i in range(20)]
        catalog = {"items": rows}
        previous = dict(deepcopy(catalog), market_data_date=day.isoformat())
        rows[0]["quote_date"] = "2026-12-15"
        with self.assertRaisesRegex(RuntimeError, "same-session"):
            sync.validate_publication_quotes(catalog, day, previous, 20)
        with self.assertRaisesRegex(RuntimeError, "95%"):
            sync.validate_publication_quotes(catalog, day, None, 21)
        sync.validate_publication_quotes(catalog, day, None, 20)
        self.assertIsNone(rows[0]["price"])
        self.assertIsNone(rows[0]["quote_date"])
        self.assertEqual(rows[0]["status"], "failed")
        self.assertEqual(rows[1]["price"], 100)

    def test_publication_protects_both_priced_catalog_and_full_universe(self):
        day = date(2026, 12, 18)
        rows = [{"code": str(i), "price": 100, "quote_date": day.isoformat()} for i in range(100)]
        previous = {"items": deepcopy(rows), "market_data_date": "2026-12-17"}
        for row in rows[:5]:
            row["quote_date"] = "2026-12-17"
        with self.assertRaisesRegex(RuntimeError, "90% universe"):
            sync.validate_publication_quotes({"items": rows}, day, previous, 106)
        with self.assertRaisesRegex(RuntimeError, "95%"):
            sync.validate_publication_quotes({"items": rows[6:]}, day, previous, 104)
        sync.validate_publication_quotes({"items": rows}, day, previous, 104)
        self.assertEqual(sum(row["price"] is not None for row in rows), 95)

    def test_only_confirmed_absence_is_nonfatal_after_publication(self):
        failures = {str(i): "missing" for i in range(158)}
        with patch("sys.stdout", new_callable=io.StringIO) as stdout:
            self.assertEqual(sync.publication_exit_code({}, set()), 0)
            self.assertEqual(sync.publication_exit_code(failures, set(failures)), 0)
            self.assertIn("::warning::", stdout.getvalue())
            for cause in ("R2 HTTP 404", "HTTP Error 429", "timeout", "unknown"):
                self.assertEqual(sync.publication_exit_code({**failures, "7203": cause}, set(failures)), 1)

    def test_interrupted_new_attempt_does_not_inherit_yesterday_missing_symbol(self):
        with patch.object(sync.collector, "put_json"):
            running = sync.record_attempt_start(object(), "b", "7203", "7203.T", date(2026, 12, 21), 1,
                previous_sync={"failure_class": "no_data", "confirmed_yahoo_no_data": True,
                               "retry_session_date": "2026-12-18"})
        self.assertFalse(sync.skip_same_session_no_data_retry(running, date(2026, 12, 21)))
        self.assertFalse(running["confirmed_yahoo_no_data"])

    def test_delayed_schedule_uses_latest_completed_tokyo_session(self):
        import check_market_day as calendar
        for now, expected in [
            (datetime(2026, 12, 19, 7, 47), date(2026, 12, 18)),
            (datetime(2026, 12, 21, 14, 56), date(2026, 12, 18)),
            (datetime(2026, 12, 21, 18, 37), date(2026, 12, 21)),
            (datetime(2026, 12, 22, 0, 47), date(2026, 12, 21)),
        ]:
            self.assertEqual(calendar.latest_completed_session(now), expected)

    def test_recovery_schedule_skips_complete_publications_and_retries_operational_errors(self):
        import check_market_day as calendar
        with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
            output = Path(tmp) / "output"
            stack.enter_context(patch.dict(calendar.os.environ, {
                "RECOVER_UNPUBLISHED_ONLY": "true", "ALLOW_CLOSED_MARKET": "false", "GITHUB_OUTPUT": str(output),
            }))
            stack.enter_context(patch.object(calendar, "latest_completed_session", return_value=date(2026, 12, 17)))
            stack.enter_context(patch.object(calendar, "publication_state", side_effect=[
                ("2026-12-16", False), ("2026-12-17", False), ("2026-12-17", True), ("2026-12-18", True),
            ]))
            calendar.main()
            calendar.main()
            calendar.main()
            calendar.main()
            self.assertEqual(output.read_text().splitlines(), [
                "is_open=true", "session_date=2026-12-17", "is_open=false", "session_date=2026-12-17",
                "is_open=true", "session_date=2026-12-17", "is_open=false", "session_date=2026-12-17",
            ])

    def test_today_close_requires_exact_session_date(self):
        rows = [
            {"date": "2026-10-14", "close": 100.0},
            {"date": "2026-10-15", "close": 101.5},
        ]
        selected = sync.completed_close_for_session(rows, date(2026, 10, 15))
        self.assertEqual(selected["close"], 101.5)

    def test_stale_close_is_not_published_as_today(self):
        with self.assertRaisesRegex(RuntimeError, "no closing price for Japan session"):
            sync.completed_close_for_session(
                [{"date": "2026-10-14", "close": 100.0}], date(2026, 10, 15)
            )

    def test_new_split_requests_full_history_refresh_once(self):
        self.assertTrue(sync.has_new_split(
            [{"date": "2025-04-01", "ratio": 2.0}], []
        ))
        self.assertFalse(sync.has_new_split(
            [{"date": "2026-10-14", "ratio": 2.0}],
            [{"date": "2026-10-14", "ratio": 2.0}],
        ))
        self.assertTrue(sync.has_new_split(
            [{"date": "2026-10-14", "ratio": 3.0}],
            [{"date": "2026-10-14", "ratio": 2.0}],
        ))

    def test_new_split_forces_eight_year_price_refresh(self):
        self.assertTrue(sync.year_end_price_refresh_required(
            previous_monthly=True,
            refresh_monthly=False,
            initialize_monthly=False,
            retry_monthly=False,
            new_split_detected=True,
        ))

    def test_initial_prices_keep_only_december_closes_for_eight_years(self):
        index = pd.to_datetime([
            f"{year}-{month:02d}-01" for year in range(2019, 2027) for month in (6, 12)
        ]).tz_localize("Asia/Tokyo")
        frame = pd.DataFrame({"Close": [float(value) for value in range(1, len(index) + 1)]}, index=index)

        class Ticker:
            def history(self, **kwargs):
                self.kwargs = kwargs
                return frame

        ticker = Ticker()
        with patch.object(sync, "year_end_price_years", return_value=(2019, 2026)), \
             patch.object(sync, "last_xtks_session_in_december", side_effect=lambda year: date(year, 12, 30)), \
             patch.object(sync, "count_yfinance_call"):
            result = sync.monthly_history_rows(ticker, initial=True, as_of=date(2027, 2, 1))

        self.assertEqual(ticker.kwargs["interval"], "1mo")
        self.assertEqual(ticker.kwargs["auto_adjust"], False)
        self.assertEqual(len(result), 8)
        self.assertTrue(all(item["month"].endswith("-12") for item in result))
        self.assertEqual([item["month"] for item in result], [f"{year}-12" for year in range(2019, 2027)])

    def test_initial_monthly_prices_exclude_unclosed_december_and_recent_repair_target(self):
        ticker = Mock()
        ticker.history.return_value = pd.DataFrame(
            {"Close": [99.0, 123.0]}, index=pd.DatetimeIndex(["2025-12-01", "2026-12-01"], tz="Asia/Tokyo"))
        with patch.object(sync, "count_yfinance_call"):
            before = sync.monthly_history_rows(ticker, initial=True, as_of=date(2026, 12, 29))
            repair = sync.monthly_history_rows(ticker, initial=True, as_of=date(2027, 1, 4),
                                               exclude_session=date(2026, 12, 30))
        self.assertEqual(before, [{"month": "2025-12", "date": "2025-12-30", "close": 99.0}])
        self.assertEqual(repair, before)

    def test_incremental_year_end_selects_actual_final_session_not_first_row(self):
        ticker = Mock()
        ticker.history.return_value = pd.DataFrame(
            {"Close": [124.0, 125.0, 128.0, 129.0, 130.0]},
            index=pd.DatetimeIndex(["2026-12-24", "2026-12-25", "2026-12-28", "2026-12-29", "2026-12-30"], tz="Asia/Tokyo"))
        with patch.object(sync, "count_yfinance_call"):
            result = sync.monthly_history_rows(ticker, initial=False, as_of=date(2026, 12, 30))
        self.assertEqual(result, [{"month": "2026-12", "date": "2026-12-30", "close": 130.0}])

    def test_incremental_year_end_does_not_relabel_earlier_day_or_invalid_close(self):
        ticker = Mock()
        ticker.history.return_value = pd.DataFrame(
            {"Close": [129.0, float("nan"), 131.0]},
            index=pd.DatetimeIndex(["2026-12-29", "2026-12-30", "2027-01-04"], tz="Asia/Tokyo"))
        with patch.object(sync, "count_yfinance_call"):
            result = sync.monthly_history_rows(ticker, initial=False, as_of=date(2027, 1, 4))
        self.assertEqual(result, [])

    def test_january_repair_reuses_daily_chart_without_extra_request(self):
        ticker = Mock()
        target = date(2026, 12, 30)
        frame = pd.DataFrame({"Close": [129.0, 130.0, 131.0]},
                             index=pd.DatetimeIndex(["2026-12-29", "2026-12-30", "2027-01-04"], tz="Asia/Tokyo"))
        point = sync.verified_year_end_point(ticker, frame, target)
        self.assertEqual(point, {"month": "2026-12", "date": "2026-12-30", "close": 130.0, "verification_status": "verified"})
        ticker.history.assert_not_called()

    def test_final_session_retry_reuses_available_exact_current_price(self):
        ticker = Mock()
        point = sync.verified_year_end_point(ticker, None, date(2026, 12, 30),
                                              current_close={"date": "2026-12-30", "close": 130})
        self.assertEqual(point["close"], 130)
        ticker.history.assert_not_called()

    def test_missing_daily_chart_uses_one_exact_date_request_not_full_history(self):
        ticker = Mock()
        target = date(2026, 12, 30)
        ticker.history.return_value = pd.DataFrame({"Close": [130.0]},
                                                   index=pd.DatetimeIndex(["2026-12-30"], tz="Asia/Tokyo"))
        with patch.object(sync, "count_yfinance_call") as count:
            point = sync.verified_year_end_point(ticker, None, target,
                                                  current_close={"date": "2027-01-04", "close": 131.0})
        self.assertEqual(point["close"], 130)
        count.assert_called_once_with("history_year_end_price_exact_session")
        ticker.history.assert_called_once()
        self.assertEqual(ticker.history.call_args.kwargs["start"], "2026-12-30")
        self.assertEqual(ticker.history.call_args.kwargs["end"], "2026-12-31")
        self.assertNotIn("period", ticker.history.call_args.kwargs)

    def test_missing_or_invalid_final_session_refuses_publication_even_after_exact_retry(self):
        ticker = Mock()
        ticker.history.return_value = pd.DataFrame({"Close": [129.0, 0.0, 131.0]},
                                                   index=pd.DatetimeIndex(["2026-12-29", "2026-12-30", "2027-01-04"], tz="Asia/Tokyo"))
        with patch.object(sync, "count_yfinance_call"), self.assertRaisesRegex(RuntimeError, "2026-12-30"):
            sync.verified_year_end_point(ticker, None, date(2026, 12, 30))
        ticker.history.assert_called_once()

    def test_japan_year_end_repair_window_is_exact_final_and_seven_following_sessions(self):
        target = date(2026, 12, 30)
        self.assertIsNone(sync.recent_year_end_target(date(2026, 12, 29)))
        self.assertEqual(sync.recent_year_end_target(target), target)
        self.assertIsNone(sync.recent_year_end_target(date(2026, 12, 31)))
        self.assertIsNone(sync.recent_year_end_target(date(2027, 1, 1)))
        self.assertEqual(sync.recent_year_end_target(date(2027, 1, 4)), target)
        self.assertEqual(sync.recent_year_end_target(date(2027, 1, 13)), target)
        self.assertIsNone(sync.recent_year_end_target(date(2027, 1, 14)))
        self.assertIsNone(sync.recent_year_end_target(date(2027, 2, 1)))

    def test_repair_policy_skips_verified_and_same_session_attempt_but_recovers_missed_job(self):
        target, january = date(2026, 12, 30), date(2027, 1, 4)
        self.assertTrue(sync.year_end_repair_due({"last_success_session_date": "2026-12-29"}, january, target))
        self.assertTrue(sync.year_end_repair_due({"year_end_price_last_attempt_session": "2026-12-30"}, january, target))
        self.assertFalse(sync.year_end_repair_due({"year_end_price_last_attempt_session": "2027-01-04"}, january, target))
        self.assertFalse(sync.year_end_repair_due({"year_end_price_verified_session": "2026-12-30"}, january, target))
        self.assertFalse(sync.year_end_repair_due({}, january, None))

    def test_financial_refresh_on_new_reporting_period_marker(self):
        info = {"lastFiscalYearEnd": "2025-03-31", "mostRecentQuarter": "2025-12-31"}
        prior = {
            "financials_initialized": True,
            "financial_refresh_policy_version": sync.FINANCIAL_REFRESH_POLICY_VERSION,
            "financial_period_marker": sync.financial_period_marker(info),
            "financials_last_checked_session_date": "2026-01-01",
        }
        changed = {**info, "mostRecentQuarter": "2026-03-31"}
        due, marker, marker_changed = sync.financial_refresh_due(
            info=changed, prior_sync=prior, as_of=date(2026, 4, 2),
            initialize_due=False, retry_pending=False,
        )
        self.assertTrue(due)
        self.assertTrue(marker_changed)
        self.assertNotEqual(marker, prior["financial_period_marker"])

    def test_financial_refresh_has_max_age_fallback(self):
        due, _, marker_changed = sync.financial_refresh_due(
            info={},
            prior_sync={
                "financials_initialized": True,
                "financials_last_checked_session_date": "2026-01-01",
            },
            as_of=date(2026, 2, 16), initialize_due=False, retry_pending=False,
        )
        self.assertTrue(due)
        self.assertFalse(marker_changed)

    def test_same_session_retry_reuses_successful_financial_groups(self):
        requested = sync.financial_groups_to_fetch(
            same_session_retry=True,
            retry_pending=True,
            due=True,
            failed_groups={"cash_flow"},
        )
        self.assertEqual(requested, {"balance_sheet", "cash_flow"})

    def test_retry_of_failed_financial_groups_does_not_repeat_successful_groups(self):
        self.assertEqual(
            sync.financial_failed_groups({
                "financial_income_statement": "available",
                "financial_balance_sheet": "failed",
                "financial_cash_flow": "empty",
                "financial_valuation": "available",
            }),
            {"balance_sheet"},
        )

    def test_same_session_partial_retry_is_identified_after_attempt_start(self):
        self.assertTrue(sync.same_session_partial_retry({
            "status": "running",
            "retry_session_date": "2026-10-15",
            "last_success_session_date": "2026-10-15",
        }, date(2026, 10, 15)))

    def test_financial_period_marker_changes_only_when_reporting_dates_change(self):
        first = sync.financial_period_marker({
            "lastFiscalYearEnd": "2025-03-31", "mostRecentQuarter": "2025-12-31",
        })
        same = sync.financial_period_marker({
            "lastFiscalYearEnd": "2025-03-31", "mostRecentQuarter": "2025-12-31",
        })
        changed = sync.financial_period_marker({
            "lastFiscalYearEnd": "2025-03-31", "mostRecentQuarter": "2026-03-31",
        })
        self.assertEqual(first, same)
        self.assertNotEqual(first, changed)

    def test_failed_financial_retry_falls_back_to_all_groups_without_field_status(self):
        self.assertEqual(
            sync.financial_groups_to_fetch(
                same_session_retry=False,
                retry_pending=True,
                due=False,
                failed_groups=set(),
            ),
            set(sync.FINANCIAL_GROUPS),
        )


class AttributeErrorTracebackTests(TestCase):
    def setUp(self):
        with sync._ATTRIBUTE_ERROR_TRACEBACK_LOCK:
            self.previous_keys = set(sync._ATTRIBUTE_ERROR_TRACEBACK_KEYS)
            sync._ATTRIBUTE_ERROR_TRACEBACK_KEYS.clear()

    def tearDown(self):
        with sync._ATTRIBUTE_ERROR_TRACEBACK_LOCK:
            sync._ATTRIBUTE_ERROR_TRACEBACK_KEYS.clear()
            sync._ATTRIBUTE_ERROR_TRACEBACK_KEYS.update(self.previous_keys)

    def test_same_origin_string_get_error_is_logged_only_once(self):
        output = io.StringIO()
        with patch("sys.stderr", output):
            try:
                "text".get("key")
            except AttributeError as exc:
                sync.log_attribute_error_traceback(exc)
                sync.log_attribute_error_traceback(exc)

        self.assertEqual(output.getvalue().count("DIAGNOSTIC AttributeError traceback"), 1)
        self.assertIn("Traceback (most recent call last)", output.getvalue())


if __name__ == "__main__":
    import unittest

    unittest.main()

class OfflineFinancialSyncTests(TestCase):
    class Store:
        def __init__(self, documents=None):
            self.documents = deepcopy(documents or {})
            self.writes = []
            self.direct_writes = []
            self.reads = []

        def read(self, client, bucket, key):
            self.reads.append(key)
            return deepcopy(self.documents.get(key))

        def write(self, client, bucket, key, value):
            self.documents[key] = deepcopy(value)
            self.writes.append(key)
            return True

        def put_object(self, *, Bucket, Key, Body, **kwargs):
            self.direct_writes.append(Key)
            self.documents[Key] = json.loads(Body.decode("utf-8"))

        def get_object(self, *, Bucket, Key):
            body = json.dumps(self.documents[Key], sort_keys=True).encode("utf-8")
            return {"Body": io.BytesIO(body)}

        def get_paginator(self, name):
            return self

        def paginate(self, *, Bucket, Prefix):
            return [{"Contents": [{"Key": key} for key in self.documents if key.startswith(Prefix)]}]

    @staticmethod
    def ticker():
        ticker = Mock()
        ticker.get_income_stmt.return_value = pd.DataFrame({"2026-03-31": {
            "TotalRevenue": 1000, "OperatingIncome": 100, "BasicEPS": 99,
        }})
        ticker.get_balance_sheet.return_value = pd.DataFrame({"2026-03-31": {
            "TotalAssets": 800, "StockholdersEquity": 400,
        }})
        ticker.get_cash_flow.return_value = pd.DataFrame({"2026-03-31": {
            "OperatingCashFlow": 120, "InvestingCashFlow": -30, "CashDividendsPaid": -20,
        }})
        ticker.get_valuation_measures.side_effect = AssertionError("unsupported valuation route")
        return ticker

    def test_missing_december_close_is_repaired_on_first_january_session_without_archive_refetch(self):
        prefix = sync.object_key("securities", "7203.T")
        archive = sync.object_key("archive", "prices", "monthly", "7203.T", "2025.json")
        hot = prefix + "/prices/monthly/2026.json"
        old_point = {"month": "2025-12", "date": "2025-12-30", "close": 100.0}
        store = self.Store({
            prefix + "/profile.json": {"display_name": "Toyota"},
            prefix + "/current.json": {
                "price": {"date": "2026-12-29", "close": 129, "currency": "JPY"},
                "field_status": {"price": "available", "monthly_prices": "available", "dividend_history": "available", "split_history": "available"},
                "dividend": {"calendar_year_metrics": {"status": "available", "annual_records": []}},
                "action_history": {"candidate_fingerprint": sync.action_event_fingerprint([], [])},
            },
            archive: {"schema_version": 1, "symbol": "7203.T", "year": 2025, "points": [old_point]},
        })
        prior = {"monthly_history_schema_version": 2, "monthly_history_initialized": True,
                 "financials_initialized": True, "full_history_initialized": True,
                 "financials_last_checked_session_date": "2026-12-29", "last_success_session_date": "2026-12-29"}
        ticker = self.ticker()
        ticker.calendar = {}
        ticker.get_info.return_value = {"currency": "JPY"}
        missing_chart = pd.DataFrame({"Close": [129.0], "Dividends": [0], "Stock Splits": [0]},
                                     index=pd.DatetimeIndex(["2026-12-29"], tz="Asia/Tokyo"))
        recovered_chart = pd.DataFrame({"Close": [130.0, 131.0], "Dividends": [0, 0], "Stock Splits": [0, 0]},
                                       index=pd.DatetimeIndex(["2026-12-30", "2027-01-04"], tz="Asia/Tokyo"))
        ticker.history.return_value = missing_chart
        with patch.object(sync.yf, "Ticker", return_value=ticker), \
             patch.object(sync, "read_json", side_effect=store.read), \
             patch.object(sync, "put_json_if_changed", side_effect=store.write), \
             patch.object(sync, "legacy_document", return_value={}), \
             patch.object(sync, "delete_object_if_present", return_value=False), \
             patch.object(sync, "fetch_session_history", side_effect=[
                 ([{"date": "2026-12-29", "close": 129}], missing_chart),
                 ([{"date": "2027-01-14", "close": 135}], pd.DataFrame()),
                 ([{"date": "2027-01-04", "close": 131}], recovered_chart),
             ]), \
             patch.object(sync, "action_candidate_from_history", return_value=([], [], date(2025, 12, 30), date(2027, 1, 4))), \
             patch.object(sync, "monthly_history_rows", side_effect=AssertionError("unnecessary archive fetch")):
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 12, 30),
                                prior_sync_document=prior, refresh_monthly=True)
            first = store.documents[prefix + "/sync.json"]
            self.assertEqual(first["year_end_price_status"], "missing")
            self.assertFalse(first["monthly_retry_pending"])
            self.assertNotIn(hot, store.documents)
            self.assertEqual(store.documents[archive]["points"], [old_point])
            missing_snapshot = deepcopy(store.documents)
            # Simulate the pre-fix writer having saved an earlier close with the
            # final date. The expired window never silently verifies or rewrites it.
            wrongly_labeled = {"month": "2026-12", "date": "2026-12-30", "close": 124.0}
            store.documents[hot] = {"schema_version": 1, "symbol": "7203.T", "year": 2026, "points": [wrongly_labeled]}
            ticker.history.reset_mock()
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2027, 1, 14), prior_sync_document=first)
            unresolved = store.documents[prefix + "/sync.json"]
            self.assertEqual(unresolved["year_end_price_status"], "unresolved")
            self.assertEqual(unresolved["year_end_price_target_session"], "2026-12-30")
            self.assertIsNone(unresolved["year_end_price_verified_session"])
            self.assertEqual(store.documents[prefix + "/current.json"]["field_status"]["monthly_prices"], "stale")
            self.assertEqual(store.documents[hot]["points"], [{**wrongly_labeled, "verification_status": "unverified"}])
            ticker.history.assert_not_called()
            # Alternate timeline: recover on the first eligible January session,
            # replacing a pre-fix wrongly labeled point only with verified data.
            store.documents = missing_snapshot
            store.documents[hot] = {"schema_version": 1, "symbol": "7203.T", "year": 2026, "points": [{**wrongly_labeled, "verification_status": "unverified"}]}
            ticker.history.reset_mock()
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2027, 1, 4), prior_sync_document=first)
            ticker.history.assert_not_called()
        final = store.documents[prefix + "/sync.json"]
        self.assertEqual(final["year_end_price_verified_session"], "2026-12-30")
        self.assertEqual(final["year_end_price_status"], "verified")
        self.assertEqual(store.documents[archive]["points"], [old_point])
        self.assertEqual(store.documents[hot]["points"], [{"month": "2026-12", "date": "2026-12-30", "close": 130.0, "currency": "JPY", "verification_status": "verified"}])

    def test_archive_rebuild_cannot_replace_quarantined_evidence_with_unverified_monthly_candle(self):
        hot = sync.object_key("securities", "7203.T", "prices", "monthly", "2026.json")
        retained = {"month": "2026-12", "date": "2026-12-30", "close": 124, "verification_status": "unverified"}
        store = self.Store({hot: {"schema_version": 1, "symbol": "7203.T", "year": 2026, "points": [retained]}})
        with patch.object(sync, "read_json", side_effect=store.read), patch.object(sync, "put_json_if_changed", side_effect=store.write):
            sync.save_monthly_prices(store, "b", "7203.T", [{"month": "2026-12", "date": "2026-12-30", "close": 129}], as_of=date(2027, 1, 14))
        self.assertEqual(store.documents[hot]["points"], [retained])

    def test_reference_month_end_uses_exact_daily_rows_without_december_or_partial_month(self):
        # February 2028 is a leap month; July 2027 closes on Friday 30.
        as_of = date(2028, 3, 15)
        sessions = sync.completed_month_sessions(as_of)
        self.assertEqual(len(sessions), 12)
        self.assertEqual(sessions[0], date(2027, 3, 31))
        self.assertEqual(sessions[-1], date(2028, 2, 29))
        self.assertIn(date(2027, 7, 30), sessions)
        chart = pd.DataFrame({"Close": [90, 100, 130, 140, 200, 210, 300]},
            index=pd.to_datetime(["2027-07-29", "2027-07-30", "2027-12-30",
                                 "2028-02-28", "2028-02-29", "2028-02-29", "2028-03-15"]))
        rows = sync.verified_reference_months(chart, as_of)
        self.assertEqual(rows, [{"month": "2027-07", "date": "2027-07-30", "close": 100.0,
                                 "verification_status": "verified"}])
        last_day = date(2027, 7, 30)
        rows = sync.verified_reference_months(None, last_day, {"date": last_day.isoformat(), "close": 111})
        self.assertEqual(rows[0]["close"], 111)
        self.assertEqual(sync.verified_reference_months(None, date(2027, 7, 29),
                         {"date": "2027-07-29", "close": 111}), [])

    def test_reference_refresh_keeps_daily_work_unchanged_after_month_check(self):
        as_of = date(2027, 8, 2)
        chart = pd.DataFrame({"Close": [100]}, index=pd.to_datetime(["2027-07-30"]))
        rows, checked, incremental = sync.reference_month_refresh({}, as_of, chart, None,
            full_daily_frame=False, new_split=False)
        self.assertEqual((len(rows), checked, incremental), (1, None, "2027-07"))
        previous = {"reference_monthly_incremental_through": incremental}
        rows, checked, incremental = sync.reference_month_refresh(previous, as_of, chart, None,
            full_daily_frame=True, new_split=False)
        self.assertEqual((len(rows), checked, incremental), (1, "2027-07", "2027-07"))
        previous["reference_monthly_checked_through"] = checked
        self.assertEqual(sync.reference_month_refresh(previous, date(2027, 8, 3), chart, None,
            full_daily_frame=True, new_split=False), ([], checked, incremental))
        previous["reference_monthly_split_refresh_pending"] = True
        self.assertEqual(len(sync.reference_month_refresh(previous, as_of, chart, None,
            full_daily_frame=True, new_split=False)[0]), 1)
        missing = pd.DataFrame({"Close": [100]}, index=pd.to_datetime(["2027-06-30"]))
        rows, checked, incremental = sync.reference_month_refresh({}, as_of, missing, None,
            full_daily_frame=True, new_split=False)
        self.assertEqual((len(rows), checked, incremental), (1, "2027-07", None))
        recovered, _, incremental = sync.reference_month_refresh(
            {"reference_monthly_checked_through": checked}, as_of, chart, None,
            full_daily_frame=True, new_split=False)
        self.assertEqual((len(recovered), incremental), (1, "2027-07"))

    def test_reference_month_storage_keeps_december_and_quarantines_old_split_basis(self):
        hot = sync.object_key("securities", "7203.T", "prices", "monthly", "2027.json")
        annual = sync.object_key("archive", "prices", "monthly", "7203.T", "2024.json")
        old_dec = {"month": "2024-12", "date": "2024-12-30", "close": 250}
        previous = {"month": "2027-06", "date": "2027-06-30", "close": 100, "verification_status": "verified"}
        exact = {"month": "2027-07", "date": "2027-07-30", "close": 200, "verification_status": "verified"}
        store = self.Store({hot: {"points": [previous]}, annual: {"points": [old_dec]}})
        with patch.object(sync, "read_json", side_effect=store.read) as read, patch.object(sync, "put_json_if_changed", side_effect=store.write):
            sync.save_monthly_prices(store, "b", "7203.T", [exact], as_of=date(2027, 8, 2),
                                     invalidate_reference_months=True, reference_only=True)
            self.assertFalse(any(call.args[2] == annual for call in read.call_args_list))
            self.assertEqual(store.documents[hot]["points"], [{**previous, "verification_status": "unverified"}, exact])
            self.assertEqual(store.documents[annual]["points"], [old_dec])
            # An ordinary monthly candle cannot replace either the quarantined or verified point.
            sync.save_monthly_prices(store, "b", "7203.T", [{**previous, "verification_status": None, "close": 1},
                {**exact, "verification_status": None, "close": 1}], as_of=date(2027, 8, 3))
            self.assertEqual(store.documents[hot]["points"], [{**previous, "verification_status": "unverified"}, exact])
            sync.save_monthly_prices(store, "b", "7203.T", [previous], as_of=date(2027, 8, 3))
            self.assertEqual(store.documents[hot]["points"], [previous, exact])

    def test_compact_statement_keys_and_unsupported_valuation(self):
        ticker = self.ticker()
        with patch.object(sync, "read_json", return_value=None):
            annual, valuations, status, _ = sync.collect_financials(
                ticker, {}, self.Store(), "b", "7203.T", financial_currency="JPY",
            )
        row = annual[0]
        for field, value in {"sales": 1000, "operating_profit": 100, "total_assets": 800,
                             "operating_cf": 120, "investing_cf": -30, "calculated_doe": 5}.items():
            self.assertEqual(row[field], value)
            self.assertEqual(row["field_status"][field], "available")
        self.assertEqual(status["valuation"], "unsupported")
        self.assertEqual(valuations[0]["field_status"]["eps_adjusted"], "unsupported")
        self.assertNotIn("eps_adjusted", valuations[0])
        self.assertEqual(annual[0]["source_values"]["yfinance"]["field_units"]["total_assets"], "yfinance_native")
        self.assertEqual(annual[0]["source_values"]["yfinance"]["field_reported_currencies"]["total_assets"], "JPY")
        self.assertEqual(annual[0]["source_values"]["yfinance"]["reported_financial_currency_status"], "reported_unverified")
        self.assertEqual(row["operating_margin"], 10)
        self.assertEqual(row["fcf_margin"], 9)
        self.assertEqual(row["source_values"]["calculated"]["values"]["operating_margin"]["input_units"], {
            "operating_profit": "yfinance_native", "sales": "yfinance_native",
        })
        ticker.get_valuation_measures.assert_not_called()
        for mapping in (sync.INCOME_FIELDS, sync.BALANCE_FIELDS, sync.CASH_FLOW_FIELDS):
            for key, value in mapping.items():
                self.assertEqual(mapping[key.replace(" ", "")], value)

    def test_statement_money_uses_native_unit_even_when_reported_currency_is_missing(self):
        ticker = self.ticker()
        with patch.object(sync, "read_json", return_value=None):
            annual, _, _, _ = sync.collect_financials(
                ticker, {}, self.Store(), "b", "6269.T", financial_currency="USD",
            )
        row = annual[0]
        self.assertEqual(row["source_values"]["yfinance"]["field_units"]["total_assets"], "yfinance_native")
        self.assertEqual(row["source_values"]["yfinance"]["field_reported_currencies"]["total_assets"], "USD")
        self.assertEqual(row["source_values"]["yfinance"]["reported_financial_currency_status"], "reported_unverified")

        ticker = self.ticker()
        with patch.object(sync, "read_json", return_value=None):
            annual, _, _, _ = sync.collect_financials(ticker, {}, self.Store(), "b", "6269.T")
        row = annual[0]
        self.assertEqual(row["total_assets"], 800)
        self.assertEqual(row["source_values"]["yfinance"]["field_units"]["total_assets"], "yfinance_native")
        self.assertIsNone(row["source_values"]["yfinance"]["reported_financial_currency"])
        self.assertEqual(row["source_values"]["yfinance"]["reported_financial_currency_status"], "not_reported")

    def test_same_period_yfinance_ratio_replaces_stale_seed_ratio(self):
        ticker = self.ticker()
        ticker.get_income_stmt.return_value = pd.DataFrame({"2023-03-31": {"TotalRevenue": 272_167_000_000}})
        ticker.get_balance_sheet.return_value = pd.DataFrame({"2023-03-31": {
            "StockholdersEquity": 47_541_000_000, "TotalAssets": 146_294_000_000,
        }})
        ticker.get_cash_flow.return_value = pd.DataFrame({"2023-03-31": {"CashDividendsPaid": -972_000_000}})
        key = sync.object_key("securities", "1301.T", "financials", "2023-03-31.json")
        seed = {
            "source": "IRBANK",
            "values": {"total_assets": 6073, "equity_ratio_computed": 35.15439778},
            "field_units": {"total_assets": "million_jpy", "equity_ratio_computed": "percent"},
        }
        store = self.Store({key: {"annual": {
            "fiscal_year": "2023/03", "period_end": "2023-03-31",
            "total_assets": 6073, "equity_ratio_computed": 35.15439778,
            "field_status": {"equity_ratio_computed": "legacy_migrated"},
            "source_values": {"seed": seed},
        }}})
        with patch.object(sync, "read_json", side_effect=store.read):
            rows, _, _, _ = sync.collect_financials(
                ticker, {}, store, "b", "1301.T", financial_currency="JPY",
            )

        row = rows[0]
        self.assertAlmostEqual(row["equity_ratio_computed"], 32.495, places=2)
        self.assertEqual(row["source_values"]["calculated"]["values"]["equity_ratio_computed"]["input_units"], {
            "equity": "yfinance_native", "total_assets": "yfinance_native",
        })
        self.assertEqual(row["source_values"]["seed"]["values"]["equity_ratio_computed"], 35.15439778)

    def test_slash_dates_and_legacy_valuation_are_retained_stale(self):
        old = {"valuation_history": {"yearly": [{"period_end": "03/31/2026", "values": {
            "EPS": 12, "Book Value": 200, "Dividend Yield": 2.5,
        }}]}}
        self.assertEqual(sync.date_value("2026/03/31"), date(2026, 3, 31))
        self.assertIsNone(sync.date_value("02/30/2026"))
        annual, valuations, status, _ = sync.collect_financials(self.ticker(), old, self.Store(), "b", "7203.T")
        self.assertEqual(len(annual), 1)
        for field, value in {"eps_adjusted": 12, "bps_adjusted": 200, "dividend_yield_adjusted": 2.5}.items():
            self.assertEqual(valuations[0][field], value)
            self.assertEqual(valuations[0]["field_status"][field], "stale")
        self.assertEqual(status["valuation"], "unsupported")

    def test_doe_retry_fetches_both_fresh_inputs_and_recovers(self):
        for failed in ("balance_sheet", "cash_flow"):
            for same_session in (False, True):
                with self.subTest(failed=failed, same_session=same_session):
                    ticker = self.ticker()
                    groups = sync.financial_groups_to_fetch(
                        same_session_retry=same_session, retry_pending=True,
                        due=False, failed_groups={failed},
                    )
                    self.assertEqual(groups, {"balance_sheet", "cash_flow"})
                    rows, _, _, _ = sync.collect_financials(
                        ticker, {}, self.Store(), "b", "7203.T", fetch_groups=groups,
                    )
                    self.assertEqual(rows[0]["calculated_doe"], 5)
                    self.assertEqual(rows[0]["field_status"]["calculated_doe"], "available")
                    ticker.get_balance_sheet.assert_called_once()
                    ticker.get_cash_flow.assert_called_once()
                    ticker.get_income_stmt.assert_not_called()
        self.assertEqual(sync.financial_groups_to_fetch(
            same_session_retry=True, retry_pending=True, due=True,
            failed_groups={"income_statement"},
        ), {"income_statement"})

    def test_doe_does_not_combine_different_periods_or_failed_fresh_inputs(self):
        ticker = self.ticker()
        ticker.get_cash_flow.return_value.columns = ["2025-03-31"]
        rows, _, _, _ = sync.collect_financials(ticker, {}, self.Store(), "b", "7203.T")
        self.assertTrue(all("calculated_doe" not in row for row in rows))
        prefix = sync.object_key("securities", "7203.T", "financials", "2026-03-31.json")
        store = self.Store({prefix: {"annual": {
            "period_end": "2026-03-31", "calculated_doe": 4,
            "stockholders_equity": 500, "cash_dividends_paid": -20,
        }}})
        ticker = self.ticker()
        ticker.get_balance_sheet.side_effect = RuntimeError("offline simulated failure")
        with patch.object(sync, "read_json", side_effect=store.read):
            rows, _, status, _ = sync.collect_financials(
                ticker, {}, store, "b", "7203.T", financial_currency="JPY",
            )
        self.assertEqual(rows[0]["calculated_doe"], 4)
        self.assertEqual(rows[0]["field_status"]["calculated_doe"], "stale")
        self.assertEqual(status["balance_sheet"], "failed")

    def test_margin_guard_preserves_all_seed_amounts(self):
        seed = {"source": "IRBANK", "source_key": "legacy/7203.json", "unit": "million_JPY",
                "values": {"sales": 1000, "operating_profit": 100,
                           "operating_cf": 120, "investing_cf": -30}}
        key = sync.object_key("securities", "7203.T", "financials", "2026-03-31.json")
        store = self.Store({key: {"annual": {
            "period_end": "2026-03-31", "source_values": {"seed": seed}, **seed["values"],
        }}})
        with patch.object(sync, "read_json", side_effect=store.read):
            rows, _, _, _ = sync.collect_financials(
                self.ticker(), {}, store, "b", "7203.T", fetch_groups=set(),
            )
        for field, value in seed["values"].items():
            self.assertEqual(rows[0][field], value)
            self.assertEqual(rows[0]["field_status"][field], "legacy_migrated")
        actual_seed = rows[0]["source_values"]["seed"]
        self.assertEqual({key: value for key, value in actual_seed.items() if key != "field_units"}, seed)
        self.assertEqual(actual_seed["field_units"], {
            "sales": "million_jpy", "operating_profit": "million_jpy",
            "operating_cf": "million_jpy", "investing_cf": "million_jpy",
        })

    def test_repaired_seeds_keep_values_and_provenance_during_refresh_and_failure(self):
        for source, source_key in (("J-Quants API /fins/summary", "jquants:/v2/fins/summary"),
                                   ("IRBANK Connect", "market/irbank/v1/securities/7203/overview.json")):
            for failed in (False, True):
                with self.subTest(source=source, failed=failed):
                    seed = {"source": source, "source_key": source_key,
                            "values": {"sales": 2000, "total_assets": 1600, "equity_ratio_computed": 40},
                            "field_units": {"sales": "jpy", "total_assets": "jpy", "equity_ratio_computed": "percent"},
                            "attribution": {"source_label": "issuer disclosures"}}
                    key = sync.object_key("securities", "7203.T", "financials", "2026-03-31.json")
                    store = self.Store({key: {"annual": {"period_end": "2026-03-31", "source_values": {"seed": seed}}}})
                    ticker = self.ticker()
                    if failed:
                        ticker.get_income_stmt.side_effect = RuntimeError("offline")
                    with patch.object(sync, "read_json", side_effect=store.read):
                        rows, _, status, _ = sync.collect_financials(ticker, {}, store, "b", "7203.T", financial_currency="JPY")
                    self.assertEqual(rows[0]["source_values"]["seed"], seed)
                    self.assertEqual(rows[0]["source_values"]["yfinance"]["values"]["total_assets"], 800)
                    if failed:
                        self.assertEqual(status["income_statement"], "failed")

    def test_margin_guard_nulls_seed_in_both_failure_directions_and_survives_reread(self):
        for failed, guarded in (
            ("cash_flow", ("operating_cf", "investing_cf")),
            ("income_statement", ("sales", "operating_profit")),
        ):
            with self.subTest(failed=failed):
                seed = {"source": "IRBANK", "source_key": "legacy/7203.json",
                        "unit": "million_JPY",
                        "values": {"sales": 1000, "operating_profit": 100,
                                   "operating_cf": 120, "investing_cf": -30}}
                expected_seed = {**seed, "field_units": {
                    "sales": "million_jpy", "operating_profit": "million_jpy",
                    "operating_cf": "million_jpy", "investing_cf": "million_jpy",
                }}
                key = sync.object_key("securities", "7203.T", "financials", "2026-03-31.json")
                store = self.Store({key: {"annual": {
                    "period_end": "2026-03-31", "source_values": {"seed": seed},
                    **seed["values"],
                }}})
                ticker = self.ticker()
                method = ticker.get_cash_flow if failed == "cash_flow" else ticker.get_income_stmt
                method.side_effect = RuntimeError("offline simulated failure")
                with patch.object(sync, "read_json", side_effect=store.read):
                    for attempt in range(2):
                        rows, _, status, _ = sync.collect_financials(
                            ticker, {}, store, "b", "7203.T", financial_currency="JPY",
                        )
                        row = rows[0]
                        self.assertEqual(status[failed], "failed")
                        self.assertEqual(row["source_values"]["seed"], expected_seed)
                        for field in guarded:
                            self.assertIn(field, row)
                            self.assertIsNone(row[field])
                            self.assertEqual(row["field_status"][field], "unsupported")
                            self.assertEqual(row["field_status_reason"][field],
                                             ["mixed_source_units_not_comparable"])
                        for field in set(seed["values"]) - set(guarded):
                            self.assertIsNotNone(row[field])
                            self.assertEqual(row["field_status"][field], "available")
                        store.documents[key] = {"annual": deepcopy(row)}
                    # A later unscheduled run must not resurrect the flat seed amounts.
                    rows, _, _, _ = sync.collect_financials(
                        ticker, {}, store, "b", "7203.T", fetch_groups=set(), financial_currency="JPY",
                    )
                    for field in guarded:
                        self.assertIsNone(rows[0][field])
                    self.assertEqual(rows[0]["source_values"]["seed"], expected_seed)

    def test_margin_guard_handles_partial_statement_and_zero_yahoo_amount(self):
        seed = {"source": "IRBANK", "source_key": "legacy/7203.json",
                "values": {"sales": 1000, "operating_profit": 100}}
        key = sync.object_key("securities", "7203.T", "financials", "2026-03-31.json")
        store = self.Store({key: {"annual": {
            "period_end": "2026-03-31", "source_values": {"seed": seed}, **seed["values"],
        }}})
        ticker = self.ticker()
        ticker.get_income_stmt.return_value = pd.DataFrame({"2026-03-31": {"OperatingIncome": 0}})
        with patch.object(sync, "read_json", side_effect=store.read):
            rows, _, _, _ = sync.collect_financials(
                ticker, {}, store, "b", "7203.T", fetch_groups={"income_statement"}, financial_currency="JPY",
            )
        self.assertIsNone(rows[0]["sales"])
        self.assertEqual(rows[0]["operating_profit"], 0)
        expected_seed = {**seed, "field_units": {
            "sales": "million_jpy", "operating_profit": "million_jpy",
        }}
        self.assertEqual(rows[0]["source_values"]["seed"], expected_seed)

    def test_confirmed_conflict_is_reused_until_values_change(self):
        prefix = sync.object_key("securities", "7203.T")
        event_key = prefix + "/dividends/2025.json"
        store = self.Store({
            prefix + "/profile.json": {"display_name": "Toyota"},
            prefix + "/current.json": {
                "price": {"date": "2026-10-19", "close": 2000, "currency": "JPY"},
                "statistics": {},
                "field_status": {"price": "available", "dividend_history": "available", "split_history": "available"},
                "dividend": {"trailing_12_month_per_share": 10,
                             "calendar_year_metrics": {"status": "available", "annual_records": []}},
                "action_history": {"candidate_fingerprint": sync.action_event_fingerprint([], [])},
            },
            event_key: {"records": [{"date": "2025-03-01", "amount": 10}]},
        })
        prior = {"monthly_history_schema_version": 2, "financials_initialized": True,
                 "financials_last_checked_session_date": "2026-10-19", "full_history_initialized": True,
                 "last_success_session_date": "2026-10-18"}
        legacy = {"actions": {"dividends": [{"date": "2025-03-01", "amount": 9}]}}
        ticker = self.ticker()
        ticker.calendar = {}
        with patch.object(sync.yf, "Ticker", return_value=ticker), \
             patch.object(sync, "read_json", side_effect=store.read), \
             patch.object(sync, "put_json_if_changed", side_effect=store.write), \
             patch.object(sync, "delete_object_if_present", return_value=False), \
             patch.object(sync, "archived_legacy_document"), \
             patch.object(sync, "legacy_document", return_value=legacy), \
             patch.object(sync, "fetch_daily_history_with_actions", return_value=([{"date": "2026-10-19", "close": 2000}], pd.DataFrame())), \
             patch.object(sync, "action_candidate_from_history", return_value=([], [], date(2025, 10, 19), date(2026, 10, 19))), \
             patch.object(sync, "fetch_repaired_action_history", return_value=([{"date": "2025-03-01", "amount": 10}], [], date(2025, 1, 1), date(2026, 10, 19))) as repair:
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19), prior_sync_document=prior)
            state = store.documents[prefix + "/current.json"]["action_history"]["legacy_event_resolution"]
            self.assertEqual(state["status"], "confirmed")
            self.assertEqual(repair.call_count, 1)
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19), prior_sync_document=store.documents[prefix + "/sync.json"])
            self.assertEqual(repair.call_count, 1)
            self.assertEqual(store.documents[prefix + "/current.json"]["action_history"]["legacy_event_resolution"], state)
            legacy["actions"]["dividends"][0]["amount"] = 8
            sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19), prior_sync_document=store.documents[prefix + "/sync.json"])
            self.assertEqual(repair.call_count, 2)

    def test_failed_conflict_refresh_retains_prior_history_and_dividend_values(self):
        prefix = sync.object_key("securities", "7203.T")
        event_key = prefix + "/dividends/2025.json"
        store = self.Store({
            prefix + "/profile.json": {"display_name": "Toyota"},
            prefix + "/current.json": {
                "price": {"date": "2026-10-19", "close": 2000, "currency": "JPY"},
                "statistics": {},
                "field_status": {"price": "available", "dividend_history": "available", "split_history": "available"},
                "dividend": {"trailing_12_month_per_share": 42, "current_fiscal_year_per_share": 35,
                             "calendar_year_metrics": {"status": "available", "annual_records": []}},
                "action_history": {"candidate_fingerprint": "prior"},
            },
            event_key: {"records": [{"date": "2025-03-01", "amount": 10}]},
        })
        prior_sync = {"monthly_history_schema_version": 2, "financials_initialized": True,
                      "financials_last_checked_session_date": "2026-10-19", "full_history_initialized": True,
                      "last_success_session_date": "2026-10-18"}
        legacy = {"actions": {"dividends": [{"date": "2025-03-01", "amount": 9}]}}
        ticker = self.ticker()
        ticker.calendar = {}
        with patch.object(sync.yf, "Ticker", return_value=ticker), \
             patch.object(sync, "read_json", side_effect=store.read), \
             patch.object(sync, "put_json_if_changed", side_effect=store.write), \
             patch.object(sync, "legacy_document", return_value=legacy), \
             patch.object(sync, "fetch_daily_history_with_actions", return_value=([{"date": "2026-10-19", "close": 2000}], pd.DataFrame())), \
             patch.object(sync, "fetch_repaired_action_history", side_effect=RuntimeError("offline")):
            result = sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19),
                                         prior_sync_document=prior_sync)
        current = store.documents[prefix + "/current.json"]
        self.assertEqual(result["status"], "partial")
        self.assertEqual(current["field_status"]["dividend_history"], "failed")
        self.assertEqual(current["dividend"]["trailing_12_month_per_share"], 42)
        self.assertEqual(current["dividend"]["current_fiscal_year_per_share"], 35)
        self.assertNotIn("legacy_event_resolution", current["action_history"])
        self.assertNotIn(event_key, store.writes)
        self.assertEqual(store.documents[event_key]["records"], [{"date": "2025-03-01", "amount": 10}])

    def test_collect_symbol_persists_annual_valuation_and_daily_multiples(self):
        prefix = sync.object_key("securities", "7203.T")
        store = self.Store({
            prefix + "/profile.json": {"display_name": "Toyota"},
            prefix + "/current.json": {
                "price": {"date": "2026-10-19", "close": 2000, "currency": "JPY"},
                "statistics": {"trailingEps": 100, "bookValue": 1000},
                "field_status": {"price": "available", "financial_cash_flow": "failed"},
            },
            prefix + "/financials/2026-03-31.json": {
                "annual": {"period_end": "2026-03-31", "sales": 900},
                "valuation": {"period_end": "2026-03-31", "eps_adjusted": 12},
            },
        })
        ticker = self.ticker()
        ticker.calendar = {}
        prior_sync = {
            "status": "partial", "retry_session_date": "2026-10-19",
            "last_success_session_date": "2026-10-19", "financial_retry_pending": True,
            "monthly_history_schema_version": 2,
        }
        with patch.object(sync.yf, "Ticker", return_value=ticker), \
             patch.object(sync, "read_json", side_effect=store.read), \
             patch.object(sync, "put_json_if_changed", side_effect=store.write), \
             patch.object(sync, "legacy_document", return_value={}):
            result = sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19),
                                         prior_sync_document=prior_sync)
        saved = store.documents[prefix + "/financials/2026-03-31.json"]
        self.assertEqual(saved["valuation"]["eps_adjusted"], 12)
        self.assertEqual(saved["valuation"]["field_status"]["eps_adjusted"], "stale")
        self.assertEqual(saved["annual"]["calculated_doe"], 5)
        current = store.documents[prefix + "/current.json"]
        self.assertEqual(current["statistics"]["trailingPE"], 20)
        self.assertEqual(current["statistics"]["priceToBook"], 2)
        self.assertFalse(store.documents[prefix + "/sync.json"]["financial_retry_pending"])
        self.assertEqual(result["status"], "ok")

    def test_cached_reported_metrics_are_recalculated_for_new_price(self):
        prefix = sync.object_key('securities', '7203.T')
        store = self.Store({prefix + '/profile.json': {'display_name':'Toyota'},
            prefix + '/current.json': {
                'price':{'date':'2026-10-19','close':2000,'currency':'JPY'},
                'statistics':{'trailingEps':100,'bookValue':1000,'dividendRate':100,
                              'dividendYield':0.1,'trailingPE':10,'priceToBook':1},
                'valuation_calculation':{'sources':{'trailingPE':'yfinance_reported','priceToBook':'yfinance_reported'}},
                'field_status':{'price':'available'}}})
        ticker = self.ticker()
        ticker.calendar = {}
        prior_sync = {'status':'partial', 'retry_session_date':'2026-10-19',
                      'last_success_session_date':'2026-10-19',
                      'info_last_fetched_session_date':'2026-10-16',
                      'monthly_history_schema_version':2}
        with patch.object(sync.yf, 'Ticker', return_value=ticker), \
             patch.object(sync, 'read_json', side_effect=store.read), \
             patch.object(sync, 'put_json_if_changed', side_effect=store.write), \
             patch.object(sync, 'legacy_document', return_value={}):
            sync.collect_symbol(store, 'b', '7203', '7203.T', date(2026,10,19),
                                prior_sync_document=prior_sync)
        current = store.documents[prefix + '/current.json']
        self.assertEqual(current['dividend']['yield_rate'], 5.0)
        self.assertEqual(current['dividend']['yield_source'], 'calculated_from_yfinance_dividend_and_quote')
        self.assertEqual(current['field_status']['dividend_yield'], 'stale')
        self.assertEqual(current['statistics']['trailingPE'],20)
        self.assertEqual(current['statistics']['priceToBook'],2)
        self.assertEqual(current['valuation_calculation']['sources']['trailingPE'],'calculated_fallback')
        self.assertEqual(current['field_status']['statistics_trailingPE'],'stale')

    def test_stale_reported_metrics_without_recalculation_inputs_are_unavailable(self):
        prefix = sync.object_key('securities', '7203.T')
        store = self.Store({prefix + '/profile.json': {'display_name':'Toyota'},
            prefix + '/current.json': {'price':{'date':'2026-10-19','close':2000,'currency':'JPY'},
                'statistics':{'dividendYield':0.1,'trailingPE':10,'priceToBook':1},
                'valuation_calculation':{'sources':{'trailingPE':'yfinance_reported','priceToBook':'yfinance_reported'}},
                'field_status':{'price':'available'}}})
        ticker = self.ticker()
        ticker.calendar = {}
        prior_sync = {'status':'partial', 'retry_session_date':'2026-10-19',
                      'last_success_session_date':'2026-10-19', 'info_last_fetched_session_date':'2026-10-16',
                      'monthly_history_schema_version':2}
        with patch.object(sync.yf, 'Ticker', return_value=ticker), \
             patch.object(sync, 'read_json', side_effect=store.read), \
             patch.object(sync, 'put_json_if_changed', side_effect=store.write), \
             patch.object(sync, 'legacy_document', return_value={}):
            sync.collect_symbol(store, 'b', '7203', '7203.T', date(2026,10,19), prior_sync_document=prior_sync)
        current = store.documents[prefix + '/current.json']
        self.assertIsNone(current['dividend']['yield_rate'])
        self.assertNotIn('trailingPE',current['statistics'])
        self.assertNotIn('priceToBook',current['statistics'])
        self.assertEqual(current['field_status']['statistics_trailingPE'],'empty')

    def test_fresh_reported_metrics_for_the_price_session_remain_preferred(self):
        prefix = sync.object_key('securities', '7203.T')
        store = self.Store({prefix + '/profile.json': {'display_name':'Toyota'},
            prefix + '/current.json': {'price':{'date':'2026-10-19','close':2000,'currency':'JPY'},
                                       'statistics':{'trailingEps':100,'bookValue':1000},
                                       'field_status':{'price':'available'}}})
        ticker = self.ticker()
        ticker.calendar = {}
        ticker.get_info.return_value = {'shortName':'Toyota','currency':'JPY', 'dividendRate':100,
            'dividendYield':0.04,'trailingEps':100,'bookValue':1000,'trailingPE':18,'priceToBook':1.8}
        prior_sync = {'status':'partial','retry_session_date':'2026-10-19',
                      'last_success_session_date':'2026-10-19','monthly_history_schema_version':2}
        with patch.object(sync.yf, 'Ticker', return_value=ticker), \
             patch.object(sync, 'read_json', side_effect=store.read), \
             patch.object(sync, 'put_json_if_changed', side_effect=store.write), \
             patch.object(sync, 'legacy_document', return_value={}):
            sync.collect_symbol(store, 'b', '7203', '7203.T', date(2026,10,19),
                                prior_sync_document=prior_sync, force_refresh_info=True)
        current = store.documents[prefix + '/current.json']
        self.assertEqual(current['dividend']['yield_rate'],4.0)
        self.assertEqual(current['dividend']['yield_source'],'yfinance_reported_dividendYield')
        self.assertEqual(current['statistics']['trailingPE'],18)
        self.assertEqual(current['statistics']['priceToBook'],1.8)
        self.assertEqual(current['valuation_calculation']['sources']['trailingPE'],'yfinance_reported')

    def test_failed_company_info_refresh_recalculates_from_cached_inputs(self):
        prefix = sync.object_key('securities', '7203.T')
        store = self.Store({prefix + '/profile.json': {'display_name':'Toyota'},
            prefix + '/current.json': {'price':{'date':'2026-10-19','close':2000,'currency':'JPY'},
                'statistics':{'trailingEps':100,'bookValue':1000,'dividendRate':100,
                              'dividendYield':0.1,'trailingPE':10,'priceToBook':1},
                'field_status':{'price':'available'}}})
        ticker = self.ticker()
        ticker.calendar = {}
        ticker.get_info.side_effect = RuntimeError('offline')
        prior_sync = {'status':'partial','retry_session_date':'2026-10-19','last_success_session_date':'2026-10-19',
                      'info_last_fetched_session_date':'2026-10-16','monthly_history_schema_version':2}
        with patch.object(sync.yf, 'Ticker', return_value=ticker), \
             patch.object(sync, 'read_json', side_effect=store.read), \
             patch.object(sync, 'put_json_if_changed', side_effect=store.write), \
             patch.object(sync, 'legacy_document', return_value={}):
            sync.collect_symbol(store, 'b', '7203', '7203.T', date(2026,10,19),
                                prior_sync_document=prior_sync, force_refresh_info=True)
        current = store.documents[prefix + '/current.json']
        self.assertEqual((current['dividend']['yield_rate'],current['statistics']['trailingPE'],
                          current['statistics']['priceToBook']), (5.0,20.0,2.0))
        self.assertEqual(current['field_status']['statistics_refresh'],'failed')
        self.assertEqual(store.documents[prefix + '/sync.json']['info_refresh_status'],'failed_using_cache')

    def test_profile_404_requires_confirmed_chart_absence_to_warn(self):
        for reason, expected in [("HTTP Error 404", sync.YahooSymbolUnavailable),
                                 ("HTTP Error 429", RuntimeError)]:
            store = self.Store()
            ticker = self.ticker()
            ticker.get_info.side_effect = RuntimeError("HTTP Error 404")
            with ExitStack() as stack:
                stack.enter_context(patch.object(sync.yf, "Ticker", return_value=ticker))
                stack.enter_context(patch.object(sync, "read_json", side_effect=store.read))
                stack.enter_context(patch.object(sync, "put_json_if_changed", side_effect=store.write))
                stack.enter_context(patch.object(sync, "legacy_document", return_value={}))
                stack.enter_context(patch.object(sync, "fetch_session_history", side_effect=RuntimeError(reason)))
                with self.assertRaises(RuntimeError) as caught:
                    sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19),
                                        prior_sync_document={}, force_refresh_info=True)
                self.assertIs(type(caught.exception), expected)
                sync.save_failure(store, "b", "7203", "7203.T", date(2026, 10, 19), caught.exception,
                                  attempt_count=1)
                saved = store.read(store, "b", sync.object_key("securities", "7203.T", "sync.json"))
                self.assertEqual(saved["confirmed_yahoo_no_data"], expected is sync.YahooSymbolUnavailable)

    def test_profile_404_does_not_discard_an_available_daily_chart(self):
        store = self.Store()
        ticker = self.ticker()
        ticker.calendar = {}
        ticker.get_info.side_effect = RuntimeError("HTTP Error 404: Not Found")
        ticker.history.return_value = pd.DataFrame(
            {"Close": [1990, 2000], "Dividends": [0, 0], "Stock Splits": [0, 0]},
            index=pd.to_datetime(["2026-10-16", "2026-10-19"]),
        )
        with ExitStack() as stack:
            stack.enter_context(patch.object(sync.yf, "Ticker", return_value=ticker))
            stack.enter_context(patch.object(sync, "read_json", side_effect=store.read))
            stack.enter_context(patch.object(sync, "put_json_if_changed", side_effect=store.write))
            stack.enter_context(patch.object(sync, "legacy_document", return_value={}))
            result = sync.collect_symbol(store, "b", "7203", "7203.T", date(2026, 10, 19),
                                         prior_sync_document={}, force_refresh_info=True)
        self.assertTrue(result["info_refresh_failed"])
        self.assertEqual(result["catalog_item"]["price"], 2000)
        self.assertEqual(result["catalog_item"]["quote_date"], "2026-10-19")

    def test_repeated_publication_keeps_immutable_generations_and_consistent_references(self):
        legacy_key = sync.object_key("catalog", "generations", "2026-10-19.json")
        old_item = {"code": "7203", "name": "Toyota", "status": "ok", "price": 100, "quote_date": "2026-10-18",
                    "income_advice": {"code": "7203", "source_catalog_generation": "2026-10-19"}}
        legacy = {
            "generation": "2026-10-19", "market_data_date": "2026-10-19",
            "items": [old_item],
        }
        irbank_snapshot = build_snapshot(
            normalize_securities([{"code": "72030"}], minimum_security_count=1),
            "2026-10-19T12:00:00Z",
            jpx_etf_count=0,
        )
        store = self.Store({
            sync.IRBANK_UNIVERSE_R2_KEY: irbank_snapshot,
            legacy_key: legacy,
            sync.object_key("catalog", "current.json"): legacy,
            sync.object_key("securities", "7203.T", "profile.json"): {"display_name": "Toyota"},
            sync.object_key("securities", "7203.T", "current.json"): {
                "price": {"close": 200, "date": "2026-10-19", "currency": "JPY"},
                "dividend": {"current_fiscal_year_per_share": 10, "yield_basis": "current_fiscal_year"},
                "field_status": {"dividend_history": "available"},
                "action_history": {"full_history_coverage_end": "2025-12-31"},
            },
            sync.object_key("securities", "7203.T", "dividends", "2024.json"): {
                "records": [{"date": "2024-03-29", "amount": 10}]},
            sync.object_key("securities", "7203.T", "dividends", "2025.json"): {
                "records": [{"date": "2025-03-28", "amount": 10}]},
            sync.object_key("securities", "7203.T", "sync.json"): {
                "status": "ok", "last_success_session_date": "2026-10-19",
            },
        })
        limiter = Mock(requests_per_second=8, request_count=0, http_429_count=0)
        limiter.__enter__ = Mock(return_value=limiter)
        limiter.__exit__ = Mock(return_value=False)
        with ExitStack() as stack:
            stack.enter_context(patch.object(sync.collector, "configure_yfinance", create=True))
            stack.enter_context(patch.object(sync.collector, "get_client", return_value=store))
            stack.enter_context(patch.object(sync.collector, "required_env", return_value="b"))
            stack.enter_context(patch.object(
                sync, "validate_snapshot",
                side_effect=lambda snapshot: validate_irbank_snapshot(
                    snapshot, minimum_security_count=1, minimum_jpx_etf_count=0,
                ),
            ))
            stack.enter_context(patch.object(sync, "latest_completed_xtks_session", return_value=date(2026, 10, 19)))
            stack.enter_context(patch.object(sync, "is_last_market_session", return_value=False))
            stack.enter_context(patch.object(sync, "GlobalHttpRateLimiter", return_value=limiter))
            stack.enter_context(patch.object(sync, "read_json", side_effect=store.read))
            stack.enter_context(patch.object(sync, "put_json_if_changed", side_effect=store.write))
            generations = []
            for iteration in range(2):
                if iteration:
                    # Identical retry must keep the already verified immutable
                    # generation and every compatibility reference untouched.
                    before = deepcopy(store.documents)
                    before_writes = list(store.writes)
                    before_revision_writes = list(store.direct_writes)
                    self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
                    self.assertEqual(store.documents, before)
                    self.assertEqual(store.writes, before_writes)
                    self.assertEqual(store.direct_writes, before_revision_writes)
                    # A real metadata change still exercises immutable generation
                    # creation, pointer order, and preservation of the old one.
                    store.documents[sync.IRBANK_UNIVERSE_R2_KEY]["fetched_at"] = "2026-10-19T12:01:00Z"
                self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
                catalog = store.documents[sync.object_key("catalog", "current.json")]
                self.assertEqual(catalog["items"][0]["price"], 200)
                self.assertEqual(catalog["items"][0]["quote_date"], "2026-10-19")
                generation = catalog["generation"]
                generations.append(generation)
                self.assertRegex(generation, r"^2026-10-19-[0-9a-f]{32}$")
                self.assertEqual(store.documents[sync.object_key("catalog", "generations", generation + ".json")], catalog)
                self.assertEqual(store.documents[sync.object_key("publications", "current.json")]["generation"], generation)
                self.assertEqual(store.documents[sync.object_key("manifest.json")]["active_generation"], generation)
                self.assertEqual(store.documents[sync.object_key("manifest.json")]["previous_active_generations"],
                                 generations[:-1])
                # Complete immutable quote before exposing the pointer, then
                # update mutable compatibility mirrors for old readers.
                positions = {key: max(i for i, value in enumerate(store.writes) if value == key)
                             for key in (
                                 sync.object_key("catalog", "generations", generation + ".json"),
                                 sync.object_key("manifest.json"),
                                 sync.object_key("catalog", "current.json"),
                                 sync.object_key("publications", "current.json"),
                             )}
                self.assertLess(positions[sync.object_key("catalog", "generations", generation + ".json")],
                                positions[sync.object_key("manifest.json")])
                for kind in ("catalog", "publications"):
                    self.assertLess(positions[sync.object_key("manifest.json")],
                                    positions[sync.object_key(kind, "current.json")])
                advice = store.documents[sync.object_key("derived", "income_advice", "current.json")]
                self.assertEqual(advice["generation"], generation)
                self.assertEqual(advice["items"][0]["source_catalog_generation"], generation)
                self.assertEqual(catalog["items"][0]["income_advice"]["source_catalog_generation"], generation)
            self.assertNotEqual(*generations)
        self.assertEqual(store.documents[legacy_key], legacy)
        self.assertNotIn(legacy_key, store.writes)
        for generation in generations:
            key = sync.object_key("catalog", "generations", generation + ".json")
            self.assertEqual(store.writes.count(key), 1)
            self.assertEqual(store.documents[key]["generation"], generation)

    def test_catalog_previous_close_requires_available_same_currency_quote(self):
        price = {"close": 200, "previous_close": 190, "date": "2026-10-19", "currency": "JPY"}
        profile = {"display_name": "Fixture"}
        for state, currency, expected in (
            ("available", "JPY", 190.0),
            ("failed", "JPY", None),
            ("available", "USD", None),
        ):
            row = sync.catalog_item_from_documents(
                "7203", {}, profile,
                {"price": {**price, "currency": currency}, "field_status": {"price": state}},
                {},
            )
            self.assertEqual(row.get("previous_close"), expected)

    def test_catalog_publication_preserves_existing_advice_for_foreign_etfs(self):
        previous = {
            "generation": "2026-10-19-old",
            "items": [{
                "code": "162A",
                "name": "Foreign ETF",
                "status": "ok",
                "security_type": "listed_security",
                "jquants_product_category": "023",
                "income_advice": {"code": "162A", "source_catalog_generation": "2026-10-19-old"},
            }],
        }

        catalog = sync.publish_catalog(
            None,
            "unused",
            [{"security_code_display": "162A", "security_type": "listed_security",
              "jquants_product_category": "023"}],
            date(2026, 10, 20),
            previous,
        )

        self.assertEqual(
            catalog["items"][0]["income_advice"],
            {"code": "162A", "source_catalog_generation": catalog["generation"]},
        )


class DailySyncRecoveryTests(TestCase):
    DAY = date(2026, 12, 30)
    FAILED_CODE = "1020"

    def prepare(self, directory, failure, *, extra_catalog_fields=None):
        day = self.DAY.isoformat()
        # Nineteen current closes of twenty meet the existing 95% gate.
        codes = [str(code) for code in range(1001, 1021)]
        previous_day = "2026-12-29"
        previous_generation = previous_day
        previous_catalog = {
            "generation": previous_generation, "market_data_date": previous_day,
            "items": [
                {"code": code, "name": code, "status": "ok", "price": 110, "quote_date": previous_day}
                for code in codes
            ],
        }
        store = OfflineFinancialSyncTests.Store({
            sync.IRBANK_UNIVERSE_R2_KEY: {
                "source": "fixture", "fetched_at": "2026-12-30T03:00:00+00:00", "security_code_sha256": "fixture",
            },
            sync.object_key("manifest.json"): {"active_generation": previous_generation},
            sync.object_key("catalog", "generations", previous_generation + ".json"): previous_catalog,
            sync.object_key("catalog", "current.json"): previous_catalog,
        })
        calls = []

        def collect(client, bucket, code, symbol, session_date, **kwargs):
            calls.append(code)
            failure(code, kwargs["attempt_count"])
            row = {"code": code, "name": code, "status": "ok", "price": 120, "quote_date": day,
                   **(extra_catalog_fields or {}).get(code, {})}
            store.write(client, bucket, sync.object_key("securities", symbol, "sync.json"), {
                "status": "ok", "last_success_session_date": day,
            })
            return {"status": "ok", "catalog_item": row}

        limiter = Mock(requests_per_second=8, request_count=0, http_429_count=0)
        limiter.__enter__ = Mock(return_value=limiter)
        limiter.__exit__ = Mock(return_value=False)
        path = directory / "metrics.json"
        stack = ExitStack()
        self.addCleanup(stack.close)
        stack.enter_context(patch.dict(os.environ, {
            "YFINANCE_SYNC_METRICS_PATH": str(path), "YFINANCE_UNIVERSE_SNAPSHOT_PATH": "",
        }))
        stack.enter_context(patch.object(sync.collector, "configure_yfinance", create=True))
        stack.enter_context(patch.object(sync.collector, "get_client", return_value=store))
        stack.enter_context(patch.object(sync.collector, "required_env", return_value="b"))
        stack.enter_context(patch.object(sync.collector, "put_json", side_effect=store.write))
        stack.enter_context(patch.object(sync, "validate_snapshot", side_effect=lambda _: [
            {"security_code_display": code} for code in codes
        ]))
        stack.enter_context(patch.object(sync, "latest_completed_xtks_session", return_value=self.DAY))
        stack.enter_context(patch.object(sync, "is_last_market_session", return_value=False))
        stack.enter_context(patch.object(sync, "GlobalHttpRateLimiter", return_value=limiter))
        stack.enter_context(patch.object(sync, "read_json", side_effect=store.read))
        stack.enter_context(patch.object(sync, "put_json_if_changed", side_effect=store.write))
        stack.enter_context(patch.object(sync, "collect_symbol", side_effect=collect))
        return store, calls, path, previous_catalog

    def test_retry_only_failed_security_and_stop_after_cap_without_hiding_failure(self):
        def failure(code, _):
            if code == self.FAILED_CODE:
                raise TypeError("argument of type 'NoneType' is not iterable")

        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, _ = self.prepare(Path(temporary), failure)
            for attempt in range(1, sync.MAX_DAILY_ATTEMPTS + 2):
                result = sync.run(publish=True, max_workers=1, dry_run=False)
                self.assertEqual(result, 1, "operational failure must remain a failing run")
                report = json.loads(metrics.read_text(encoding="utf-8"))
                self.assertEqual(report["publication_status"], "published" if attempt <= sync.MAX_DAILY_ATTEMPTS else "retained_unchanged")
                self.assertEqual(report["publication"]["operational_failure_count"], 1)
                failure_row = report["top_level_failures"][0]
                self.assertEqual(failure_row["code"], self.FAILED_CODE)
                self.assertEqual(failure_row["reason"], "TypeError: argument of type 'NoneType' is not iterable")
                self.assertFalse(failure_row["confirmed_yahoo_no_data"])
                self.assertEqual(failure_row["retry_same_session"], attempt < sync.MAX_DAILY_ATTEMPTS)
                self.assertRegex(failure_row["origin"], r"^test_sync_v2\.py:\d+:failure$")
                schedule = store.documents[sync.object_key("schedules", "current.json")]
                self.assertEqual(schedule["retry_pending"], attempt < sync.MAX_DAILY_ATTEMPTS)
                catalog = store.documents[sync.object_key("catalog", "current.json")]
                self.assertEqual(catalog["items"][0]["price"], 120)
                self.assertEqual(catalog["items"][0]["quote_date"], self.DAY.isoformat())
                self.assertIsNone(catalog["items"][-1]["price"], "do not relabel a prior close as current")
                self.assertEqual(calls.count("1001"), 1)
                self.assertEqual(calls.count(self.FAILED_CODE), min(attempt, sync.MAX_DAILY_ATTEMPTS))

    def _exhausted_missing_fixture(self, directory):
        message = f"Completed security has no publishable current record: {self.FAILED_CODE}"
        def failure(code, _):
            if code == self.FAILED_CODE:
                raise RuntimeError(message)
        store, calls, metrics, _ = self.prepare(directory, failure)
        for _ in range(sync.MAX_DAILY_ATTEMPTS):
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
        checkpoint = sync.object_key("securities", f"{self.FAILED_CODE}.T", "sync.json")
        store.documents[checkpoint].update(
            status="partial", last_success_session_date=self.DAY.isoformat(),
            retry_session_date=self.DAY.isoformat(), attempt_count_today=sync.MAX_DAILY_ATTEMPTS,
        )
        # Simulate a prior buggy run's schedule that reopened a terminal checkpoint.
        schedule_key = sync.object_key("schedules", "current.json")
        store.documents[schedule_key]["retry_pending"] = True
        return store, calls, metrics, checkpoint

    def test_missing_exhausted_checkpoint_retains_generation_and_closes_retry_once(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, checkpoint = self._exhausted_missing_fixture(Path(temporary))
            manifest_key = sync.object_key("manifest.json")
            revision_key = sync.REVISION_KEY
            schedule_key = sync.object_key("schedules", "current.json")
            before_manifest = deepcopy(store.documents[manifest_key])
            before_revision = deepcopy(store.documents[revision_key])
            before_checkpoint = deepcopy(store.documents[checkpoint])
            before_calls = list(calls)
            store.writes.clear()
            store.direct_writes.clear()
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertEqual(store.writes, [schedule_key])
            self.assertEqual(store.direct_writes, [])
            self.assertFalse(store.documents[schedule_key]["retry_pending"])
            self.assertEqual(store.documents[manifest_key], before_manifest)
            self.assertEqual(store.documents[revision_key], before_revision)
            self.assertEqual(store.documents[checkpoint], before_checkpoint)
            self.assertEqual(calls, before_calls)
            report = json.loads(metrics.read_text(encoding="utf-8"))
            self.assertEqual(report["publication_status"], "retained_unchanged")
            self.assertEqual(report["current_run"]["yfinance_call_count"], 0)
            self.assertEqual(report["top_level_failures"][0]["code"], self.FAILED_CODE)
            self.assertFalse(report["top_level_failures"][0]["confirmed_yahoo_no_data"])
            self.assertFalse(report["top_level_failures"][0]["retry_same_session"])
            self.assertEqual(report["publication"]["generation"], before_manifest["active_generation"])

            # Even an explicit same-session rerun is harmless; no R2 writes.
            store.writes.clear()
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertEqual(store.writes, [])
            self.assertEqual(store.direct_writes, [])
            self.assertEqual(calls, before_calls)
            self.assertEqual(store.documents[manifest_key], before_manifest)

            # Next real trading session starts a new attempt budget for this code.
            next_day = date(2027, 1, 4)
            collected_attempts = {}
            def next_collect(client, bucket, code, symbol, session_date, **kwargs):
                collected_attempts[code] = kwargs["attempt_count"]
                store.write(client, bucket, sync.object_key("securities", symbol, "sync.json"), {
                    "status": "ok", "last_success_session_date": session_date.isoformat(),
                })
                return {"status": "ok", "catalog_item": {
                    "code": code, "name": code, "status": "ok", "price": 121,
                    "quote_date": session_date.isoformat(),
                }}
            with patch.object(sync, "latest_completed_xtks_session", return_value=next_day), \
                    patch.object(sync, "collect_symbol", side_effect=next_collect):
                self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
            self.assertEqual(len(collected_attempts), 20)
            self.assertEqual(collected_attempts[self.FAILED_CODE], 1)
            self.assertTrue(store.documents[manifest_key]["active_generation"].startswith(next_day.isoformat()))
            self.assertTrue(all(row["price"] == 121 for row in
                                store.documents[sync.object_key("catalog", "current.json")]["items"]))

    def test_completed_missing_checkpoint_only_retries_with_proven_remaining_budget(self):
        for counter in (1, None, sync.MAX_DAILY_ATTEMPTS):
            with self.subTest(counter=counter), tempfile.TemporaryDirectory() as temporary:
                store, calls, _, checkpoint = self._exhausted_missing_fixture(Path(temporary))
                store.documents[checkpoint].update(status="ok", attempt_count_today=counter)
                attempts = []
                def collect(client, bucket, code, symbol, session_date, **kwargs):
                    attempts.append((code, kwargs["attempt_count"]))
                    store.write(client, bucket, checkpoint, {"status": "ok", "last_success_session_date": self.DAY.isoformat()})
                    return {"status": "ok", "catalog_item": {"code": code, "name": code, "status": "ok",
                            "price": 120, "quote_date": self.DAY.isoformat()}}
                with patch.object(sync, "collect_symbol", side_effect=collect):
                    result = sync.run(publish=True, max_workers=1, dry_run=False)
                if counter == 1:
                    self.assertEqual(result, 0)
                    self.assertEqual(attempts, [(self.FAILED_CODE, 2)])
                else:
                    self.assertEqual(result, 1)
                    self.assertEqual(attempts, [])

    def test_partial_missing_checkpoint_without_valid_budget_is_terminal(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, checkpoint = self._exhausted_missing_fixture(Path(temporary))
            store.documents[checkpoint].update(attempt_count_today=None)
            prior_calls = list(calls)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertEqual(calls, prior_calls)
            self.assertFalse(store.documents[sync.object_key("schedules", "current.json")]["retry_pending"])
            self.assertFalse(json.loads(metrics.read_text(encoding="utf-8"))["top_level_failures"][0]["retry_same_session"])

    def test_missing_mirror_or_real_storage_failure_does_not_claim_no_change(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, _ = self._exhausted_missing_fixture(Path(temporary))
            manifest_key = sync.object_key("manifest.json")
            active = store.documents[manifest_key]["active_generation"]
            store.documents.pop(sync.object_key("catalog", "current.json"))
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertNotEqual(store.documents[manifest_key]["active_generation"], active)
            self.assertEqual(json.loads(metrics.read_text(encoding="utf-8"))["publication_status"], "published")
            with patch.object(sync, "restore_catalog_item", side_effect=OSError("R2 read failed")):
                self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertTrue(store.documents[sync.object_key("schedules", "current.json")]["retry_pending"])
            row = json.loads(metrics.read_text(encoding="utf-8"))["top_level_failures"][0]
            self.assertTrue(row["retry_same_session"])
            self.assertFalse(row["confirmed_yahoo_no_data"])
            self.assertIn("R2 read failed", row["reason"])

    def test_restore_missing_unpriced_documents_is_typed_not_transport_failure(self):
        for profile, current in (({}, {"price": {"close": 10}}), ({"name": "x"}, {}),
                                 ({"name": "x"}, {"price": {"close": 0}}),
                                 ({"name": "x"}, {"price": {"close": float("inf")}})):
            with self.subTest(profile=profile, current=current), patch.object(sync, "read_json", side_effect=[profile, current]):
                with self.assertRaisesRegex(sync.CompletedSecurityRecordMissing, "Completed security has no publishable"):
                    sync.restore_catalog_item(None, "b", self.FAILED_CODE, {}, {}, self.DAY)
        with patch.object(sync, "read_json", side_effect=OSError("fixture transport")):
            with self.assertRaisesRegex(OSError, "fixture transport"):
                sync.restore_catalog_item(None, "b", self.FAILED_CODE, {}, {}, self.DAY)

    def test_retry_success_replaces_only_failed_item_and_clears_schedule(self):
        def failure(code, attempt):
            if code == self.FAILED_CODE and attempt == 1:
                raise TimeoutError("fixture")

        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, _ = self.prepare(Path(temporary), failure)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
            schedule = store.documents[sync.object_key("schedules", "current.json")]
            self.assertFalse(schedule["retry_pending"])
            self.assertEqual(calls[20:], [self.FAILED_CODE])
            catalog = store.documents[sync.object_key("catalog", "current.json")]
            self.assertTrue(all(item["price"] == 120 for item in catalog["items"]))
            self.assertEqual(json.loads(metrics.read_text(encoding="utf-8"))["top_level_failures"], [])

    def test_no_data_remains_deferred_and_unconfirmed_is_not_success(self):
        def failure(code, _):
            if code == self.FAILED_CODE:
                raise RuntimeError("HTTP Error 404")

        with tempfile.TemporaryDirectory() as temporary:
            store, calls, metrics, _ = self.prepare(Path(temporary), failure)
            for _ in range(2):
                self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 1)
                self.assertFalse(store.documents[sync.object_key("schedules", "current.json")]["retry_pending"])
                report = json.loads(metrics.read_text(encoding="utf-8"))
                self.assertEqual(report["publication"]["unavailable_count"], 0)
                self.assertFalse(report["top_level_failures"][0]["retry_same_session"])
            self.assertEqual(calls.count(self.FAILED_CODE), 1)

    def test_coverage_rejection_keeps_published_date_and_records_failed_set(self):
        def failure(code, _):
            if code in {"1019", self.FAILED_CODE}:
                raise TimeoutError("fixture")

        with tempfile.TemporaryDirectory() as temporary:
            store, _, metrics, previous = self.prepare(Path(temporary), failure)
            with self.assertRaisesRegex(RuntimeError, r"less than 95% current closes"):
                sync.run(publish=True, max_workers=1, dry_run=False)
            self.assertEqual(store.documents[sync.object_key("manifest.json")]["active_generation"], previous["generation"])
            self.assertEqual(store.documents[sync.object_key("catalog", "current.json")], previous)
            self.assertNotIn(sync.object_key("schedules", "current.json"), store.documents)
            report = json.loads(metrics.read_text(encoding="utf-8"))
            self.assertEqual(report["publication_status"], "rejected_coverage")
            self.assertIsNone(report["publication"])
            self.assertEqual(report["previous_market_data_date"], previous["market_data_date"])
            self.assertEqual(report["requested_session_date"], self.DAY.isoformat())
            self.assertEqual([row["code"] for row in report["top_level_failures"]], ["1019", self.FAILED_CODE])

    def test_generation_and_advice_are_prepared_before_the_manifest_and_mirrors(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, _, _ = self.prepare(Path(temporary), lambda *_: None)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
            manifest_key = sync.object_key("manifest.json")
            active = store.documents[manifest_key]["active_generation"]
            generation_key = sync.object_key("catalog", "generations", active + ".json")
            mirror_key = sync.object_key("catalog", "current.json")
            self.assertEqual(store.documents[generation_key], store.documents[mirror_key])
            self.assertEqual(len(calls), 20)
            publication_keys = {
                sync.object_key("universe", "current.json"),
                generation_key,
                sync.object_key("derived", "income_advice", "current.json"),
                manifest_key,
                sync.object_key("publications", "current.json"),
                mirror_key,
                sync.object_key("schedules", "current.json"),
            }
            self.assertEqual([key for key in store.writes if key in publication_keys], [
                sync.object_key("universe", "current.json"),
                generation_key,
                sync.object_key("derived", "income_advice", "current.json"),
                manifest_key,
                sync.object_key("publications", "current.json"),
                mirror_key,
                sync.object_key("schedules", "current.json"),
            ])

    def test_manifest_write_failure_keeps_committed_catalog_readable(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, _, previous = self.prepare(Path(temporary), lambda *_: None)
            write = store.write
            manifest_key = sync.object_key("manifest.json")
            def interrupted(client, bucket, key, value):
                if key == manifest_key:
                    raise OSError("manifest PUT interrupted")
                return write(client, bucket, key, value)
            with patch.object(sync, "put_json_if_changed", side_effect=interrupted):
                with self.assertRaisesRegex(OSError, "manifest PUT interrupted"):
                    sync.run(publish=True, max_workers=1, dry_run=False)
            self.assertEqual(store.documents[manifest_key]["active_generation"], previous["generation"])
            self.assertEqual(store.documents[sync.object_key("catalog", "generations", previous["generation"] + ".json")], previous)
            self.assertEqual(len(calls), 20)

    def test_after_manifest_crash_same_session_does_not_refetch_successful_quotes(self):
        with tempfile.TemporaryDirectory() as temporary:
            store, calls, _, previous = self.prepare(Path(temporary), lambda *_: None)
            schedule_key = sync.object_key("schedules", "current.json")
            manifest_key = sync.object_key("manifest.json")
            write = store.write
            def interrupted(client, bucket, key, value):
                if key == schedule_key:
                    raise OSError("schedule PUT interrupted")
                return write(client, bucket, key, value)
            with patch.object(sync, "put_json_if_changed", side_effect=interrupted):
                with self.assertRaisesRegex(OSError, "schedule PUT interrupted"):
                    sync.run(publish=True, max_workers=1, dry_run=False)
            active = store.documents[manifest_key]["active_generation"]
            self.assertNotEqual(active, previous["generation"])
            self.assertEqual(store.documents[sync.object_key("catalog", "generations", active + ".json")]["market_data_date"], self.DAY.isoformat())
            self.assertNotIn(schedule_key, store.documents)
            self.assertEqual(len(calls), 20)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
            self.assertEqual(len(calls), 20)
            self.assertFalse(store.documents[schedule_key]["retry_pending"])

    def test_daily_income_advice_publication_excludes_etf_without_removing_it_from_market_catalog(self):
        fields = {
            code: {"security_type": kind, "income_advice": {"code": code}}
            for code, kind in [("1001", "equity"), ("1002", "etf"), ("1003", "reit")]
        }
        with tempfile.TemporaryDirectory() as temporary:
            store, _, _, _ = self.prepare(Path(temporary), lambda *_: None, extra_catalog_fields=fields)
            self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False), 0)
            catalog = store.documents[sync.object_key("catalog", "current.json")]
            advice = store.documents[sync.object_key("derived", "income_advice", "current.json")]
            self.assertEqual([row["code"] for row in catalog["items"][:3]], ["1001", "1002", "1003"])
            self.assertEqual([row["code"] for row in advice["items"]], ["1001", "1003"])
            self.assertEqual(advice["generation"], catalog["generation"])
