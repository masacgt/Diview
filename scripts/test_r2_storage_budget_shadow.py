from __future__ import annotations

from dataclasses import replace
from datetime import datetime,timedelta,timezone
import time
import unittest

from r2_storage_budget_shadow import (
    PREFIX,CatalogObject,cold_catalog_review,fixture_catalog,project_catalog_growth,
    prove_lossless_cold_archive,verify_archive,
)


NOW=datetime(2027,1,4,tzinfo=timezone.utc)
ACT="2027-01-04-"+"a"*32
PREV="2026-12-30-"+"b"*32
OLD="2026-10-01-"+"c"*32
EXT="2026-09-01-"+"d"*32
RECENT="2026-12-21-"+"e"*32
def key(g):return PREFIX+g+".json"


class StorageShadowTests(unittest.TestCase):
    def fixture(self):
        objects=[CatalogObject(k,1000*index,NOW-timedelta(days=days)) for index,(k,days) in enumerate(
            [(key(ACT),0),(key(PREV),5),(key(OLD),95),(key(EXT),120),(key(RECENT),14),
             ("market/yfinance/v2/catalog/current.json",99),("market/yfinance/v2/archive/events/7203.T/dividends/2000.json",99),
             ("market/yfinance/v2/catalog/generations/unknown.json",99),(key("2027-99-99-"+"x"*32),99)],1)]
        opts=dict(now=NOW,observed_at=NOW,manifest={"active_generation":ACT,"previous_active_generations":[PREV]},
                  externally_referenced_generations={EXT},complete_inventory=True,all_readers_verified=True,writer_fenced=True)
        return objects,opts

    def test_cold_classification_only_keeps_history_and_manifest_references(self):
        objects,opts=self.fixture()
        result=cold_catalog_review(objects,**opts)
        self.assertEqual(result["candidate_review_keys"],[key(OLD)])
        self.assertEqual(result["candidate_review_bytes"],3000)
        self.assertTrue(result["classification_only"])
        self.assertTrue(result["requires_separate_approval"])
        self.assertEqual(len(result["held"]),len(objects)-1)

    def test_unverified_manifest_writer_reader_or_census_never_recommends(self):
        rows,opts=self.fixture()
        for override in ({"complete_inventory":False},{"writer_fenced":False},{"all_readers_verified":False},
                         {"manifest":None},{"manifest":{"active_generation":ACT}},{"observed_at":NOW-timedelta(hours=2)},
                         {"observed_at":NOW+timedelta(minutes=1)}):
            result=cold_catalog_review(rows,**{**opts,**override})
            self.assertEqual(result["candidate_review_keys"],[],override)
        opts["externally_referenced_generations"]={"2026-10-22-"+"f"*32}
        self.assertEqual(cold_catalog_review(rows,**opts)["candidate_review_keys"],[])

    def test_reject_duplicate_invalid_sizes_and_small_grace(self):
        rows,opts=self.fixture()
        for bad in (rows+[rows[0]],rows+[CatalogObject("bad",-1,NOW)]):
            with self.assertRaises(ValueError):cold_catalog_review(bad,**opts)
        with self.assertRaises(ValueError):cold_catalog_review(rows,**opts,grace_days=7)

    def test_lossless_deterministic_and_corrupt_archive_fails(self):
        raw=fixture_catalog(4400)
        start=time.perf_counter()
        proof=prove_lossless_cold_archive(raw)
        elapsed=time.perf_counter()-start
        self.assertEqual(proof,prove_lossless_cold_archive(raw))
        self.assertEqual(verify_archive(proof),raw)
        self.assertLess(proof.gzip_size,proof.raw_size)
        with self.assertRaises(ValueError):
            verify_archive(replace(proof,compressed=proof.compressed[:-1]+b"X"))
        with self.assertRaises(ValueError):
            verify_archive(replace(proof,raw_size=proof.raw_size-1))
        print("Synthetic catalog:",proof.raw_size,proof.gzip_size,
              f"ratio={proof.gzip_size/proof.raw_size:.4f}",f"compress_verify_s={elapsed:.5f}")

    def test_projection_distinguishes_copy_only_from_replacement(self):
        result=project_catalog_growth(bytes_per_generation=5_000_000,
             sessions_per_month=21,publications_per_session=1,months=36,current_account_bytes=2_000_000_000,cold_ratio=.35)
        self.assertEqual(result["generations"],756)
        self.assertEqual(result["raw_growth"],3_780_000_000)
        self.assertEqual(result["compression_write_put"],747)
        self.assertGreater(result["copy_only_growth"],result["raw_growth"])
        self.assertLess(result["future_compressed_replacement_growth"],result["raw_growth"])

if __name__=="__main__":
    unittest.main()
