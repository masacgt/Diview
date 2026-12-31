import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from irbank_universe import IRBANK_UNIVERSE_R2_KEY, ISSUER_METADATA_VERSION, JPX_ETF_SOURCE, JPX_REIT_SOURCE, validate_snapshot
from jpx_reit_universe import MIN_JPX_REIT_COUNT

IRBANK_SCRIPT_DIR = Path(__file__).resolve().parents[1] / "irbank_r2"
sys.path.insert(0, str(IRBANK_SCRIPT_DIR))
import refresh_yfinance_universe as refresh  # noqa: E402


class _R2Client:
    def __init__(self) -> None:
        self.objects: dict[str, bytes] = {}
        self.put_count = 0

    def put_object(self, *, Bucket: str, Key: str, Body: bytes, **_kwargs) -> None:
        self.objects[Key] = Body
        self.put_count += 1

    def get_object(self, *, Bucket: str, Key: str):
        return {"Body": io.BytesIO(self.objects[Key])}


class RefreshYfinanceUniverseTests(unittest.TestCase):
    def test_old_v2_snapshot_without_jpx_reit_source_is_due_for_refresh(self):
        self.assertFalse(refresh.has_current_sources({
            "schema_version": 2,
            "supplemental_sources": [{
                "source": "JPX Listed Issues - ETFs",
                "url": "https://www.jpx.co.jp/english/equities/products/etfs/issues/01.html",
            }],
        }))
        self.assertTrue(refresh.has_current_sources({
            "schema_version": 2,
            "issuer_metadata_version": ISSUER_METADATA_VERSION,
            "supplemental_sources": [
                {"source": "JPX Listed Issues - ETFs", "url": "https://www.jpx.co.jp/english/equities/products/etfs/issues/01.html"},
                {"source": JPX_REIT_SOURCE, "url": "https://www.jpx.co.jp/english/equities/products/reits/issues/"},
            ],
        }))

    def test_refresh_publishes_integrated_snapshot_and_verifies_readback(self):
        client = _R2Client()
        irbank_rows = [
            {"security_code_display": f"{code:04d}", "irbank_source_code": f"{code:04d}0", "edinet_code": f"E{code:05d}", "name": f"Issuer {code}", "sources": ["IRBANK Connect API v1 /securities"]}
            for code in range(1000, 4500)
        ]
        jpx_rows = [
            {"security_code_display": f"{code:04d}", "listing_date": "2020-01-02"}
            for code in range(5000, 5350)
        ]
        jpx_reit_rows = [
            {"security_code_display": f"{code:04d}", "listing_date": "2020-01-02"}
            for code in range(1000, 1000 + MIN_JPX_REIT_COUNT)
        ]
        budget = SimpleNamespace(used=12)
        with tempfile.TemporaryDirectory() as directory:
            artifact = Path(directory) / "snapshot.json"
            with patch.object(refresh.irbank_api, "make_r2_client", return_value=client), \
                 patch.object(refresh.irbank_api, "read_r2_document", return_value=None), \
                 patch.object(refresh.irbank_api, "required_env", return_value="test-key"), \
                 patch.object(refresh, "fetch_complete_universe", return_value=(irbank_rows, budget, "updated")), \
                 patch.object(refresh, "fetch_jpx_etfs", return_value=jpx_rows), \
                 patch.object(refresh, "fetch_jpx_reits", return_value=jpx_reit_rows), \
                 patch.object(refresh, "write_github_outputs"), \
                 patch.object(sys, "argv", ["refresh_yfinance_universe.py", "--output", str(artifact)]):
                self.assertEqual(refresh.main(), 0)

            self.assertEqual(client.put_count, 1)
            snapshot = json.loads(client.objects[IRBANK_UNIVERSE_R2_KEY])
            validated = validate_snapshot(snapshot)
            self.assertEqual(len(validated), 3850)
            self.assertEqual(snapshot["irbank_issuer_count"], 3500)
            self.assertEqual(validated[0]["edinet_code"], "E01000")
            self.assertEqual(snapshot["supplemental_sources"][0]["source"], JPX_ETF_SOURCE)
            self.assertEqual(snapshot["supplemental_sources"][0]["listed_etf_count"], 350)
            self.assertEqual(snapshot["supplemental_sources"][1]["source"], JPX_REIT_SOURCE)
            self.assertEqual(snapshot["supplemental_sources"][1]["listed_reit_count"], MIN_JPX_REIT_COUNT)
            self.assertEqual(json.loads(artifact.read_text(encoding="utf-8"))["security_code_sha256"], snapshot["security_code_sha256"])


if __name__ == "__main__":
    unittest.main()
