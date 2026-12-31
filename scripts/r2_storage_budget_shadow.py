"""Offline storage proof. No bucket client, credentials, deletion or uploads."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime, timedelta
import gzip
import hashlib
import json
import re
from typing import Iterable


GENERATION = re.compile(r"\d{4}-\d{2}-\d{2}(?:-[a-f0-9]{32})?")
PREFIX = "market/yfinance/v2/catalog/generations/"
FREE_BYTES = 10_000_000_000  # planning assumption, account-wide GB-month


def valid_generation(value: object) -> bool:
    if not isinstance(value, str) or not GENERATION.fullmatch(value):
        return False
    try:
        date.fromisoformat(value[:10])
        return True
    except ValueError:
        return False

def sha256(payload: bytes) -> str:
    return hashlib.sha256(payload).hexdigest()


@dataclass(frozen=True)
class CatalogObject:
    key: str
    size: int
    observed_modified_at: datetime


def cold_catalog_review(objects: Iterable[CatalogObject], *, now: datetime,
                        observed_at: datetime, manifest: dict | None,
                        externally_referenced_generations: set[str],
                        complete_inventory: bool, all_readers_verified: bool,
                        writer_fenced: bool, grace_days: int = 30) -> dict:
    """Produce only a prospective review list, never executable delete actions.

    Every admission requires a recent and complete external census, active and
    prior generation references, verified readers/writers, and a conservative age
    grace. No payloads or other object families are modified. External readers
    include legacy/manual paths and unresolved operational or recovery holds.
    """
    if now.tzinfo is None or observed_at.tzinfo is None or grace_days < 30:
        raise ValueError("require timezone-aware timestamps and >=30 day grace")
    prior = manifest.get("previous_active_generations") if isinstance(manifest, dict) else None
    active = manifest.get("active_generation") if isinstance(manifest, dict) else None
    generations = [active] + (prior if isinstance(prior, list) else []) + list(externally_referenced_generations)
    manifest_valid = bool(isinstance(prior, list) and all(valid_generation(x) for x in generations))
    prerequisites = (complete_inventory and all_readers_verified and writer_fenced and manifest_valid
                     and timedelta(0) <= now - observed_at <= timedelta(hours=1))
    records = list(objects)
    if len({r.key for r in records}) != len(records):
        raise ValueError("duplicate keys in census")
    if any(type(r.size) is not int or r.size < 0 or r.observed_modified_at.tzinfo is None for r in records):
        raise ValueError("invalid census row")
    pinned = {PREFIX + g + ".json" for g in generations if isinstance(g, str)}
    if not pinned <= {r.key for r in records}:
        prerequisites = False
    review, held = [], []
    for r in records:
        generation = r.key[len(PREFIX):-5] if r.key.startswith(PREFIX) and r.key.endswith(".json") else ""
        if not prerequisites:
            reason = "unverified_census_or_references"
        elif not valid_generation(generation):
            reason = "outside_proven_catalog_generation_family"
        elif r.key in pinned:
            reason = "active_previous_or_external_reference"
        elif now - r.observed_modified_at < timedelta(days=grace_days):
            reason = "grace_period_or_future_timestamp"
        else:
            review.append(r);continue
        held.append((r.key, reason))
    return {"classification_only": True, "requires_separate_approval": True,
            "candidate_review_keys": [r.key for r in review], "candidate_review_bytes": sum(r.size for r in review),
            "held": held, "total_observed_bytes": sum(r.size for r in records)}


@dataclass(frozen=True)
class ArchiveProof:
    raw_size: int
    raw_sha256: str
    gzip_size: int
    gzip_sha256: str
    compressed: bytes


def prove_lossless_cold_archive(raw: bytes, level: int = 6) -> ArchiveProof:
    """Produce deterministic compressed bytes and independently verify exact recovery."""
    encoded = gzip.compress(raw, compresslevel=level, mtime=0)
    proof = ArchiveProof(len(raw), sha256(raw), len(encoded), sha256(encoded), encoded)
    verify_archive(proof)
    return proof


def verify_archive(proof: ArchiveProof) -> bytes:
    if len(proof.compressed) != proof.gzip_size or sha256(proof.compressed) != proof.gzip_sha256:
        raise ValueError("compressed digest or length mismatch")
    # Bounded decompression rather than unrestricted expansion.
    import io
    with gzip.GzipFile(fileobj=io.BytesIO(proof.compressed)) as f:
        raw = f.read(proof.raw_size + 1)
        if len(raw) != proof.raw_size or f.read(1):
            raise ValueError("uncompressed length mismatch")
    if sha256(raw) != proof.raw_sha256:
        raise ValueError("uncompressed digest mismatch")
    return raw


def project_catalog_growth(*, bytes_per_generation: int, sessions_per_month: int = 21,
                           publications_per_session: int = 1, months: int = 36,
                           current_account_bytes: int = 0, cold_ratio: float = 0.35,
                           hot_generations: int = 9) -> dict:
    """Static scenarios (not live stored usage, billable monthly average or forecast)."""
    integers = (bytes_per_generation, sessions_per_month, publications_per_session, months,
                current_account_bytes, hot_generations)
    if any(type(x) is not int or x < 0 for x in integers) or not 0 <= cold_ratio <= 1:
        raise ValueError("invalid projection")
    generations = sessions_per_month * publications_per_session * months
    cold = max(0, generations-hot_generations)
    raw_growth = generations * bytes_per_generation
    archive_growth = int(cold * bytes_per_generation * cold_ratio)
    compressed_replacement_growth = (generations-cold)*bytes_per_generation + archive_growth
    return {"generations": generations, "raw_growth": raw_growth,
            "copy_only_growth": raw_growth + archive_growth,
            "future_compressed_replacement_growth": compressed_replacement_growth,
            "raw_end_bytes": current_account_bytes + raw_growth,
            "free_planning_bytes": FREE_BYTES,
            "compression_read_get": cold, "compression_write_put": cold, "verification_get": cold}


def fixture_catalog(rows: int = 4400) -> bytes:
    """Synthetic varied values and common catalog columns. Not user's live data."""
    items = []
    for i in range(rows):
        code = str(1000+i)
        price = round(100 + (i*137.57)%15000, 2)
        dps = round((i*17.1)%180, 2)
        items.append({"code":code,"name":f"Fixture company {i:04d} 株式会社","category":"jp",
             "security_type":"equity","jquants_product_category":"011","price":price,
             "quote_date":"2027-01-04","currency":"JPY","previous_close":price-1,
             "annual_dividend_per_share":dps,"trailing_12_month_distribution_per_share":dps,
             "dividend_period":"next_fiscal_year_forecast","dividend_amount_basis":"yfinance_split_adjusted_assumption",
             "yield_rate":round(dps/price*100,4),"yield_source":"calculated_from_yfinance_dividend_and_quote",
             "yield_basis":"next_fiscal_year_forecast","dividend_status":"has_dividend",
             "status":"ok","market":"fixture","industry":str(i%33)})
    return json.dumps({"generation":"2027-01-04-"+"a"*32,"market_data_date":"2027-01-04",
                       "items":items},ensure_ascii=False,separators=(",",":")).encode()
