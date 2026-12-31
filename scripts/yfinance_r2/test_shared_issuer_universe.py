"""Offline regressions for the shared weekly/daily issuer contract."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from irbank_universe import (
    build_snapshot, dividend_cohort, ISSUER_METADATA_VERSION,
    merge_jpx_etfs, merge_jpx_reits, normalize_securities,
)
from jpx_reit_universe import MIN_JPX_REIT_COUNT

IRBANK_SCRIPT_DIR = Path(__file__).resolve().parents[1] / "irbank_r2"
sys.path.insert(0, str(IRBANK_SCRIPT_DIR))
import refresh_v2_dividend_batch as batch
import refresh_v2_dividends as refresh
import refresh_yfinance_universe as weekly


def source_snapshot():
    rows = [
        {"code": f"{code:04d}0", "name": f"Issuer {code}", "edinet_code": f"E{code:05d}"}
        for code in range(1000, 4500)
    ]
    rows += [
        {"code": "130A0", "name": "New issuer", "edinet_code": "E99999"},
        {"code": "92025", "name": "Class share", "edinet_code": "E98765"},
        {"code": "99990", "name": "Unknown issuer", "edinet_code": "wrong"},
    ]
    securities = merge_jpx_reits(
        merge_jpx_etfs(normalize_securities(rows), [
            {"security_code_display": str(code), "listing_date": "2024-01-02"}
            for code in range(5000, 5350)
        ]),
        [{"security_code_display": str(code), "listing_date": "2024-02-01"}
         for code in range(6000, 6000 + MIN_JPX_REIT_COUNT)],
    )
    return build_snapshot(securities, "2026-12-30T00:00:00Z",
                          jpx_etf_count=350, jpx_reit_count=MIN_JPX_REIT_COUNT,
                          issuer_metadata_version=ISSUER_METADATA_VERSION)


class SharedIssuerUniverseTests(unittest.TestCase):
    def test_new_alphanumeric_and_class_share_and_jpx_only(self):
        snapshot = source_snapshot()
        self.assertEqual(snapshot["irbank_issuer_count"], 3502)
        cohort, excluded = dividend_cohort(snapshot)
        by_code = {row["code"]: row for row in cohort}
        self.assertEqual(by_code["130A"]["edinet_code"], "E99999")
        self.assertEqual(by_code["92025"]["edinet_code"], "E98765")
        self.assertNotIn("9999", by_code)
        self.assertNotIn("5000", by_code)
        self.assertEqual(excluded, 1 + 350 + MIN_JPX_REIT_COUNT)

    def test_old_snapshot_requires_refresh_and_does_not_fetch_or_overwrite(self):
        snapshot = source_snapshot()
        snapshot.pop("issuer_metadata_version")
        snapshot.pop("irbank_issuer_count")
        self.assertFalse(weekly.has_current_sources(snapshot))
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / "snapshot.json"
            path.write_text(json.dumps(snapshot))
            with patch.object(sys, "argv", ["batch", "--shared-universe-json", str(path), "--publish"]), \
                 patch.object(refresh, "make_r2_client") as r2, \
                 patch.object(refresh, "request_json") as api:
                self.assertEqual(batch.main(), 0)
            r2.assert_not_called()
            api.assert_not_called()

    def test_identity_conflict_preserves_history_and_same_identity_rename(self):
        items = {
            "130A": {"edinet_code": "E88888", "name": "Old issuer", "actual": {"annual_dps": 55}},
            "92025": {"edinet_code": "E98765", "name": "Old name", "forecast": {"annual_dps": 12}},
            "1000": {"name": "Unknown history", "actual": {"annual_dps": 80}},
            "4444": {"edinet_code": "E77777", "name": "Retired", "actual": {"annual_dps": 100}},
        }
        original_old_actual = dict(items["130A"]["actual"])
        safe, conflicts = batch.reconcile_shared_issuer_cohort(
            [{"code": "130A", "name": "New issuer", "edinet_code": "E99999"},
             {"code": "1000", "name": "Known today", "edinet_code": "E00001"},
             {"code": "92025", "name": "New name", "edinet_code": "E98765"},
             {"code": "130B", "name": "New listing", "edinet_code": "E00002"}], items)
        self.assertEqual([row["code"] for row in safe], ["92025", "130B"])
        self.assertEqual(conflicts, ["130A", "1000"])
        self.assertEqual(items["130A"]["actual"], original_old_actual)
        self.assertEqual(items["130A"]["edinet_code"], "E88888")
        self.assertEqual(items["130A"]["universe_identity_status"], "conflict")
        self.assertEqual(items["1000"]["universe_identity_status"], "unverified")
        self.assertEqual(items["92025"]["name"], "New name")
        self.assertEqual(items["4444"]["actual"]["annual_dps"], 100)


    def test_batch_uses_shared_cohort_with_existing_quota_and_retains_removed_issuer(self):
        snapshot = source_snapshot()
        old = {"items": {
            "130A": {"edinet_code": "E99999", "actual": {"annual_dps": 25},
                     "forecast_status": "not_requested"},
            "92025": {"edinet_code": "E11111", "actual": {"annual_dps": 80}},
            "9998": {"edinet_code": "E00003", "forecast": {"annual_dps": 100}},
        }}
        with tempfile.TemporaryDirectory() as root:
            root = Path(root)
            path, input_path, output_path = root / "snapshot.json", root / "index.json", root / "out.json"
            path.write_text(json.dumps(snapshot), encoding="utf-8")
            input_path.write_text(json.dumps(old), encoding="utf-8")
            with patch.object(sys, "argv", ["batch", "--shared-universe-json", str(path),
                        "--input", str(input_path), "--output", str(output_path),
                        "--forecast-codes", "130A", "--max-api-requests", "19"]), \
                 patch.object(refresh, "required_env", return_value="offline"), \
                 patch.object(refresh, "load_catalog") as old_catalog, \
                 patch.object(refresh, "request_json", return_value={"remaining": 200}) as usage, \
                 patch.object(refresh, "fetch_latest_forecast", return_value=(
                     {"annual_dps_current_share_basis": 40, "status": "available"}, None)) as forecast:
                self.assertEqual(batch.main(), 0)
            old_catalog.assert_not_called()
            usage.assert_called_once()
            forecast.assert_called_once()
            self.assertEqual(forecast.call_args.args[0], "130A")
            doc = json.loads(output_path.read_text(encoding="utf-8"))
            self.assertEqual(doc["items"]["130A"]["forecast"]["annual_dps_current_share_basis"], 40)
            self.assertEqual(doc["items"]["92025"]["edinet_code"], "E11111")
            self.assertEqual(doc["items"]["92025"]["actual"]["annual_dps"], 80)
            self.assertEqual(doc["items"]["9998"]["forecast"]["annual_dps"], 100)
            self.assertEqual(doc["batch_sync"]["shared_universe_identity_conflict_count"], 1)
            self.assertEqual(doc["batch_sync"]["universe_source"], "shared_irbank_jpx_snapshot")

    def test_mismatched_forecast_response_is_never_accepted(self):
        with patch.object(refresh, "request_json", return_value={"edinet_code": "E22222", "disclosures": []}):
            with self.assertRaisesRegex(ValueError, "issuer mismatch"):
                refresh.fetch_latest_forecast("1234", None, "offline", expected_edinet_code="E11111")

    def test_mismatched_actual_response_is_never_accepted(self):
        with patch.object(refresh, "request_json", return_value={"edinet_code": "E22222", "records": []}):
            with self.assertRaisesRegex(ValueError, "issuer mismatch"):
                refresh.fetch_dividend_record({"code": "1234", "edinet_code": "E11111"}, "offline", 2024)


class ListingMasterTests(unittest.TestCase):
    def test_missing_quote_is_active_and_source_absence_unknown_without_changing_denominator(self):
        import sync_v2
        from datetime import date
        from unittest.mock import Mock
        with patch.object(sync_v2, "read_json", return_value={"securities": [
            {"code": "4444", "name": "Removed", "status": "active"},
            {"code": "5555", "name": "Still listed", "status": "active"},
        ]}):
            rows = sync_v2.active_universe(Mock(), "bucket",
                        [{"security_code_display": "5555", "name": "Current name", "edinet_code": "E55555"},
                         {"security_code_display": "130A", "name": "New listing", "edinet_code": "E11111"}],
                         date(2026, 12, 30), "2026-12-29T00:00:00Z")
        catalog = {"items": [{"code": "5555", "name": "Stale name", "price": None}]}
        sync_v2.attach_listing_master(catalog, rows, None, "Shared universe")
        by_code = {row["code"]: row for row in catalog["listing_master"]}
        self.assertEqual(len(catalog["items"]), 1)
        self.assertEqual(by_code["5555"]["listing_status"], "active")
        self.assertEqual(by_code["5555"]["quote_status"], "unavailable")
        self.assertEqual(by_code["5555"]["name"], "Current name")
        self.assertEqual(by_code["130A"]["listing_status"], "active")
        self.assertEqual(by_code["4444"]["listing_status"], "unknown")
        self.assertEqual(by_code["4444"]["listing_checked_at"], "2026-12-29T00:00:00Z")


class IdentityReuseTests(unittest.TestCase):
    def test_known_conflict_sticks_and_reactivation_never_guesses_identity(self):
        from sync_v2 import security_identity
        previous = {"edinet_code": "E00001", "isin": "JP3633400001", "status": "active"}
        same_issuer = security_identity(previous, {"edinet_code": "E00001", "name": "Renamed"})
        self.assertEqual(same_issuer["identity_status"], "verified")
        conflict = security_identity(previous, {"edinet_code": "E00002"})
        self.assertEqual(conflict["identity_status"], "review_required")
        self.assertEqual(conflict["known_edinet_code"], "E00001")
        self.assertEqual(security_identity({**conflict, "status": "active"}, {"edinet_code": "E00001"})["identity_status"], "review_required")
        self.assertEqual(security_identity({"status": "inactive", "delisting_confirmed": True}, {"edinet_code": "E00001"})["identity_status"], "review_required")
        self.assertEqual(security_identity({**previous, "status": "inactive", "delisting_confirmed": True}, {"edinet_code": "E00001"})["identity_status"], "review_required")
        self.assertEqual(security_identity({**previous, "status": "inactive", "delisting_confirmed": True}, {"isin": "JP3633400001"})["identity_status"], "verified")
        self.assertEqual(security_identity({"status": "active"}, {"edinet_code": "E00001"})["identity_status"], "unverified")

    def test_isin_checksum_and_irbank_sticky_conflict(self):
        from irbank_universe import issuer_metadata
        self.assertEqual(issuer_metadata({"isin": "JP3633400001"}), {"isin": "JP3633400001"})
        self.assertEqual(issuer_metadata({"isin": "JP3633400002"}), {})
        item = {"code": "7203", "edinet_code": "E00001", "isin": "JP3633400001",
                "universe_identity_status": "conflict", "actual": {"dps": 90}}
        old = {"7203": item}
        eligible, blocked = batch.reconcile_shared_issuer_cohort(
            [{"code": "7203", "edinet_code": "E00001", "isin": "JP3633400001"}], old)
        self.assertEqual(eligible, [])
        self.assertEqual(blocked, ["7203"])
        self.assertEqual(old["7203"]["actual"], {"dps": 90})

    def test_identity_quarantine_skips_all_mutable_quote_reads(self):
        import sync_v2
        from datetime import date
        from unittest.mock import Mock
        with patch.object(sync_v2, "read_json") as read, patch.object(sync_v2, "catalog_item_from_documents") as produce:
            result = sync_v2.publish_catalog(Mock(), "bucket",
                [{"security_code_display": "7203", "identity_status": "review_required"}],
                date(2026, 12, 30), {"items": [{"code": "7203", "price": 3000}]})
        self.assertEqual(result["items"], [])
        read.assert_not_called()
        produce.assert_not_called()


if __name__ == "__main__":
    unittest.main()
