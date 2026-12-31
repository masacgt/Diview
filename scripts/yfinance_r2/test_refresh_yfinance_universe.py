import io
import json
from datetime import date, datetime, timedelta, timezone
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from irbank_universe import (IRBANK_UNIVERSE_R2_KEY, IRBANK_UNIVERSE_SOURCE, IRBANK_DAILY_SCHEMA,
    normalize_securities, validate_snapshot, dividend_cohort, code_sha256)

IRBANK_SCRIPT_DIR = Path(__file__).resolve().parents[1] / "irbank_r2"
sys.path.insert(0, str(IRBANK_SCRIPT_DIR))
import refresh_yfinance_universe as refresh


class _R2Client:
    def __init__(self) -> None:
        self.objects: dict[str, bytes] = {}
        self.put_count = 0

    def put_object(self, *, Bucket: str, Key: str, Body: bytes, **_kwargs) -> None:
        self.objects[Key] = Body
        self.put_count += 1

    def get_object(self, *, Bucket: str, Key: str):
        return {"Body": io.BytesIO(self.objects[Key])}


def official_list(count=3500):
    # Official list DTO deliberately contains no EDINET or listing status.
    return normalize_securities([
        {"code": str(code), "name": f"Issuer {code}", "market": "TSE", "industry": "Other"}
        for code in range(1000, 1000 + count)
    ], minimum_security_count=count)


def prior_rows(current):
    return [{**row, "irbank_present": True, "listing_status": "active", "collection_eligible": True,
             "edinet_code": f"E{int(row['security_code_display']):05d}", "detail_status": "checked",
             "detail_checked_at": "2026-12-28T00:00:00Z", "detail_listing_status": "listed"}
            for row in current]


class RefreshYfinanceUniverseTests(unittest.TestCase):
    def test_legacy_weekly_snapshot_requires_migration(self):
        self.assertFalse(refresh.has_current_sources({"schema_version": 2}))
        self.assertTrue(refresh.has_current_sources({"schema_version": IRBANK_DAILY_SCHEMA}))

    def test_official_list_without_edinet_and_bounded_detail_publish(self):
        client = _R2Client()
        rows = official_list()
        budget = refresh.irbank_api.RequestBudget(200, used=8)
        def detail(url, token, budget):
            budget.consume(url)
            code = url.rsplit("/", 1)[1]
            return {"code": code, "name": f"Issuer {code}", "listing_status": "listed",
                    "edinet_code": f"E{int(code):05d}", "listing_month": "2020-01"}
        with tempfile.TemporaryDirectory() as directory:
            artifact = Path(directory) / "snapshot.json"
            with patch.object(refresh.irbank_api, "make_r2_client", return_value=client), \
                 patch.object(refresh.irbank_api, "read_r2_document", return_value=None), \
                 patch.object(refresh.irbank_api, "required_env", return_value="test-key"), \
                 patch.object(refresh, "fetch_complete_universe", return_value=(rows, budget, "updated")), \
                 patch.object(refresh.irbank_api, "request_json", side_effect=detail), \
                 patch.object(refresh, "write_github_outputs"), \
                 patch.object(sys, "argv", ["refresh_yfinance_universe.py", "--output", str(artifact)]):
                self.assertEqual(refresh.main(), 0)
            self.assertEqual(client.put_count, 1)
            snapshot = json.loads(client.objects[IRBANK_UNIVERSE_R2_KEY])
            validated = validate_snapshot(snapshot)
            self.assertEqual(len(validated), 3500)
            self.assertEqual(snapshot["schema_version"], IRBANK_DAILY_SCHEMA)
            self.assertEqual(snapshot["irbank_list_count"], 3500)
            self.assertEqual(snapshot["irbank_issuer_count"], 12)
            self.assertEqual(snapshot["detail_requests"], 12)
            self.assertEqual(budget.used, 20)
            self.assertEqual(budget.limit, 200)
            self.assertEqual(len(dividend_cohort(snapshot)[0]), 12)
            self.assertEqual(json.loads(artifact.read_text(encoding="utf-8"))["security_code_sha256"], snapshot["security_code_sha256"])

    def test_complete_list_cursor_and_declared_count(self):
        rows = [{"code": str(code), "name": f"Issuer {code}"} for code in range(1000, 4500)]
        pages = [{"remaining": 200}]
        for offset in range(0, len(rows), 500):
            cursor = str(offset + 500) if offset + 500 < len(rows) else None
            pages.append({"securities": rows[offset:offset + 500], "total_count": len(rows), "next_cursor": cursor})
        with patch.object(refresh.irbank_api, "request_json", side_effect=pages):
            result, _, status = refresh.fetch_complete_universe("offline", 200)
        self.assertEqual(status, "updated")
        self.assertEqual(len(result), 3500)
        self.assertNotIn("edinet_code", result[0])
        with patch.object(refresh.irbank_api, "request_json", side_effect=[{"remaining": 200},
                {"securities": rows[:500], "next_cursor": "same"},
                {"securities": rows[500:1000], "next_cursor": "same"}]):
            with self.assertRaisesRegex(RuntimeError, "repeated a cursor"):
                refresh.fetch_complete_universe("offline", 200)

    def test_disappearance_unknown_only_explicit_effective_delisting_excludes(self):
        original = official_list(20)
        old = {"securities": prior_rows(original) + [{"security_code_display": "92025",
                "sources": ["JPX prior legacy"], "security_type": "listed_security"}]}
        current = original[2:]
        current += normalize_securities([{"code": "130A", "name": "New issue"}], minimum_security_count=1)
        budget = refresh.irbank_api.RequestBudget(200)
        def detail(code):
            budget.consume(code)
            if code == "1000":
                return {"code": code, "listing_status": "delisted", "delisting_date": "2026-12-30"}
            if code == "1001":
                raise refresh.irbank_api.ApiFailure(404, code)
            return {"code": code, "listing_status": "listed", "edinet_code": "E09999", "delisting_date": "2020-01-01"}
        snap = refresh.build_daily_snapshot(current, old, {}, "2026-12-31T00:00:00Z", date(2026, 12, 31), detail, budget)
        by_code = {row["security_code_display"]: row for row in snap["securities"]}
        self.assertEqual(by_code["1000"]["listing_status"], "inactive")
        self.assertFalse(by_code["1000"]["collection_eligible"])
        self.assertEqual(by_code["1001"]["listing_status"], "unknown")
        self.assertTrue(by_code["1001"]["collection_eligible"])
        self.assertEqual(by_code["92025"]["listing_status"], "unknown")
        self.assertTrue(by_code["92025"]["collection_eligible"])
        self.assertEqual(by_code["130A"]["listing_status"], "active")
        self.assertNotIn("delisting_date", by_code["130A"])
        self.assertEqual(by_code["130A"]["edinet_code"], "E09999")

    def test_existing_index_identity_reuse_no_detail_for_unchanged_name(self):
        current = official_list(20)
        old = {"securities": [{**row, "irbank_present": True} for row in current]}
        evidence = {row["security_code_display"]: {"name": row["name"], "edinet_code": "E12345"} for row in current}
        budget = refresh.irbank_api.RequestBudget(200)
        with patch.object(refresh.irbank_api, "request_json") as network:
            snap = refresh.build_daily_snapshot(current, old, evidence, "2026-12-31T00:00:00Z", date(2026, 12, 31), network, budget)
        network.assert_not_called()
        self.assertTrue(all(row["edinet_code"] == "E12345" for row in snap["securities"]))

    def test_list_falling_too_far_and_same_day_capability(self):
        original = official_list(20)
        budget = refresh.irbank_api.RequestBudget(200)
        with self.assertRaisesRegex(ValueError, "below 90%"):
            refresh.build_daily_snapshot(original[:10], {"securities": prior_rows(original)}, {},
                "2026-12-31T00:00:00Z", date(2026, 12, 31), lambda _: {}, budget)

    def test_header_daily_remaining_only_tightens_even_after_temporary_budget(self):
        budget = refresh.irbank_api.RequestBudget(200, used=8)
        reset = int((datetime.now(timezone.utc) + timedelta(hours=1)).timestamp())
        budget.observe_daily_headers({"X-RateLimit-Remaining": "0"})  # minute limit is not daily.
        self.assertEqual(budget.remaining, 192)
        budget.limit = 20
        budget.observe_daily_headers({"X-RateLimit-Daily-Limit": "200", "X-RateLimit-Daily-Remaining": "3",
                                      "X-RateLimit-Daily-Reset": str(reset)})
        budget.limit = 200
        self.assertEqual(budget.remaining, 3)
        for _ in range(3):
            budget.consume("detail")
        with self.assertRaises(refresh.irbank_api.RequestBudgetExceeded):
            budget.consume("detail")


if __name__ == "__main__":
    unittest.main()
