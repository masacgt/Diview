"""Shared R2 security source snapshot; v3 is IRBANK Free API-only operational membership."""

from __future__ import annotations

import hashlib
import re
from typing import Any

from jpx_reit_universe import JPX_REIT_SOURCE, JPX_REIT_SOURCE_URL, MIN_JPX_REIT_COUNT


IRBANK_UNIVERSE_R2_KEY = "market/yfinance/v2/universe/irbank_source.json"
IRBANK_UNIVERSE_SOURCE = "IRBANK Connect API v1 /securities"
JPX_ETF_SOURCE = "JPX Listed Issues - ETFs"
JPX_ETF_SOURCE_URL = "https://www.jpx.co.jp/english/equities/products/etfs/issues/01.html"
SECURITY_CODE_RE = re.compile(r"^[A-Z0-9]{4,5}$")
MIN_SECURITY_COUNT = 3500
ISSUER_METADATA_VERSION = 1
IRBANK_DAILY_SCHEMA = 3
EDINET_CODE_RE = re.compile(r"^[EG]\d{5}$")
ISSUER_FIELDS = ("edinet_code", "isin", "name", "market", "industry")


def valid_isin(value: str) -> bool:
    if not re.fullmatch(r"[A-Z]{2}[A-Z0-9]{9}[0-9]", value):
        return False
    digits = "".join(str(ord(ch) - 55) if ch.isalpha() else ch for ch in value)
    return sum(int(ch) * (2 if i % 2 else 1) // 10
               + int(ch) * (2 if i % 2 else 1) % 10
               for i, ch in enumerate(reversed(digits))) % 10 == 0


def issuer_metadata(row: dict[str, Any]) -> dict[str, str]:
    """Retain only source-provided, validated issuer evidence."""
    result = {}
    for field in ISSUER_FIELDS:
        value = row.get(field)
        if not isinstance(value, str):
            continue
        value = value.strip()
        if not value or len(value) > 512 or any(ord(ch) < 32 for ch in value):
            continue
        if field == "edinet_code":
            value = value.upper()
            if not EDINET_CODE_RE.fullmatch(value):
                continue
        if field == "isin":
            value = value.upper()
            if not valid_isin(value):
                continue
        result[field] = value
    return result


def display_code(raw_code: Any) -> str | None:
    code = str(raw_code or "").strip().upper()
    if not SECURITY_CODE_RE.fullmatch(code):
        return None
    # IRBANK exposes ordinary TSE codes as five characters with a trailing
    # zero, including newer alphanumeric codes such as 130A0. Keep class-share
    # codes such as 92025 intact.
    if len(code) == 5 and code.endswith("0"):
        return code[:4]
    return code


def code_sha256(codes: list[str]) -> str:
    return hashlib.sha256("\n".join(codes).encode("utf-8")).hexdigest()


def normalize_securities(rows: Any, *, minimum_security_count: int = MIN_SECURITY_COUNT) -> list[dict[str, Any]]:
    if not isinstance(rows, list):
        raise ValueError("IRBANK securities response does not contain securities[]")
    normalized: dict[str, dict[str, Any]] = {}
    for row in rows:
        if not isinstance(row, dict):
            raise ValueError("IRBANK securities response contains a non-object security row")
        raw_code = str(row.get("code") or "").strip().upper()
        if not raw_code:
            raise ValueError("IRBANK securities response contains a row without code")
        code = display_code(raw_code)
        if code is None:
            raise ValueError(f"IRBANK securities response contains an invalid code: {raw_code}")
        if code in normalized:
            raise ValueError(f"Duplicate IRBANK code after display normalization: {code}")
        normalized[code] = {"irbank_source_code": raw_code, **issuer_metadata(row)}
    if len(normalized) < minimum_security_count:
        raise ValueError(f"IRBANK securities list returned only {len(normalized)} valid issues")
    return [
        {
            "security_code_display": code,
            **normalized[code],
            "sources": [IRBANK_UNIVERSE_SOURCE],
        }
        for code in sorted(normalized)
    ]


def merge_jpx_etfs(
    irbank_securities: list[dict[str, Any]],
    jpx_etfs: list[dict[str, Any]],
) -> list[dict[str, Any]]:
    """Union IRBANK listings with JPX ETFs and attach official product metadata."""
    merged = {row["security_code_display"]: dict(row) for row in irbank_securities}
    for etf in jpx_etfs:
        code = display_code(etf.get("security_code_display"))
        if code is None or code != etf.get("security_code_display"):
            raise ValueError(f"JPX ETF list contains an invalid display code: {etf.get('security_code_display')!r}")
        row = merged.setdefault(code, {"security_code_display": code})
        row["security_type"] = "etf"
        row["jquants_product_category"] = "014"
        row["sources"] = sorted(set(row.get("sources", [])) | {JPX_ETF_SOURCE})
        row["jpx_listing_date"] = str(etf.get("listing_date") or "")
        row["jpx_source_url"] = JPX_ETF_SOURCE_URL
    return [merged[code] for code in sorted(merged)]


def merge_jpx_reits(
    securities: list[dict[str, Any]],
    jpx_reits: list[dict[str, Any]],
) -> list[dict[str, Any]]:
    """Attach official REIT classification and add current JPX-listed REITs."""
    merged = {row["security_code_display"]: dict(row) for row in securities}
    for reit in jpx_reits:
        code = display_code(reit.get("security_code_display"))
        if code is None or code != reit.get("security_code_display"):
            raise ValueError(f"JPX REIT list contains an invalid display code: {reit.get('security_code_display')!r}")
        row = merged.setdefault(code, {"security_code_display": code})
        row["security_type"] = "reit"
        row["jquants_product_category"] = "013"
        row["sources"] = sorted(set(row.get("sources", [])) | {JPX_REIT_SOURCE})
        row["jpx_reit_listing_date"] = str(reit.get("listing_date") or "")
        row["jpx_reit_source_url"] = JPX_REIT_SOURCE_URL
    return [merged[code] for code in sorted(merged)]


def build_snapshot(
    securities: list[dict[str, Any]],
    fetched_at: str,
    *,
    jpx_etf_count: int = 0,
    jpx_reit_count: int | None = None,
    issuer_metadata_version: int | None = None,
) -> dict[str, Any]:
    codes = [row["security_code_display"] for row in securities]
    snapshot = {
        "schema_version": 2,
        "source": IRBANK_UNIVERSE_SOURCE,
        "complete": True,
        "fetched_at": fetched_at,
        "supplemental_sources": [{
            "source": JPX_ETF_SOURCE,
            "url": JPX_ETF_SOURCE_URL,
            "fetched_at": fetched_at,
            "listed_etf_count": jpx_etf_count,
        }],
        "security_count": len(codes),
        "security_code_sha256": code_sha256(codes),
        "securities": securities,
    }
    if jpx_reit_count is not None:
        snapshot["supplemental_sources"].append({
            "source": JPX_REIT_SOURCE,
            "url": JPX_REIT_SOURCE_URL,
            "fetched_at": fetched_at,
            "listed_reit_count": jpx_reit_count,
        })
    if issuer_metadata_version is not None:
        snapshot["issuer_metadata_version"] = issuer_metadata_version
        snapshot["irbank_issuer_count"] = sum(
            IRBANK_UNIVERSE_SOURCE in row.get("sources", []) and bool(row.get("edinet_code"))
            for row in securities
        )
    return snapshot


def validate_snapshot(
    snapshot: Any,
    *,
    minimum_security_count: int = MIN_SECURITY_COUNT,
    minimum_jpx_etf_count: int = 350,
    minimum_jpx_reit_count: int = MIN_JPX_REIT_COUNT,
    allow_legacy: bool = False,
) -> list[dict[str, Any]]:
    if not isinstance(snapshot, dict):
        raise ValueError("IRBANK universe snapshot is missing or is not an object")
    schema_version = snapshot.get("schema_version")
    if schema_version not in ({1, 2, 3} if allow_legacy else {2, 3}) or snapshot.get("source") != IRBANK_UNIVERSE_SOURCE:
        raise ValueError("IRBANK universe snapshot has an unsupported schema or source")
    if schema_version == 2:
        supplemental = snapshot.get("supplemental_sources")
        if not isinstance(supplemental, list) or not any(
            isinstance(source, dict)
            and source.get("source") == JPX_ETF_SOURCE
            and source.get("url") == JPX_ETF_SOURCE_URL
            and isinstance(source.get("listed_etf_count"), int)
            and source["listed_etf_count"] >= minimum_jpx_etf_count
            for source in supplemental
        ):
            raise ValueError("Universe snapshot is missing a complete JPX ETF source record")
        reit_source = next((source for source in supplemental if isinstance(source, dict)
                            and source.get("source") == JPX_REIT_SOURCE), None)
        if reit_source is not None and not (
            reit_source.get("url") == JPX_REIT_SOURCE_URL
            and isinstance(reit_source.get("listed_reit_count"), int)
            and reit_source["listed_reit_count"] >= minimum_jpx_reit_count
        ):
            raise ValueError("Universe snapshot has an invalid JPX REIT source record")
    if snapshot.get("complete") is not True:
        raise ValueError("IRBANK universe snapshot is incomplete")
    securities = snapshot.get("securities")
    if not isinstance(securities, list):
        raise ValueError("IRBANK universe snapshot does not contain securities[]")
    codes: list[str] = []
    normalized_rows: list[dict[str, Any]] = []
    for row in securities:
        if not isinstance(row, dict):
            raise ValueError("IRBANK universe snapshot contains an invalid security row")
        code = display_code(row.get("security_code_display"))
        if code is None or code != row.get("security_code_display"):
            raise ValueError("IRBANK universe snapshot contains an invalid display code")
        codes.append(code)
        source_code = str(row.get("irbank_source_code") or code).strip().upper()
        if not SECURITY_CODE_RE.fullmatch(source_code):
            raise ValueError(f"IRBANK universe snapshot contains an invalid source code: {code}")
        if display_code(source_code) != code:
            raise ValueError(f"IRBANK source code does not match its display code: {code}")
        normalized = {"security_code_display": code}
        if schema_version != IRBANK_DAILY_SCHEMA or row.get("irbank_source_code"):
            normalized["irbank_source_code"] = source_code
        security_type = row.get("security_type")
        product_category = row.get("jquants_product_category")
        if security_type is not None:
            if security_type not in {"listed_security", "etf", "reit"}:
                raise ValueError(f"Universe snapshot contains an unsupported security type: {code}")
            normalized["security_type"] = security_type
        if product_category is not None:
            if product_category not in {"011", "012", "013", "014", "021", "023"}:
                raise ValueError(f"Universe snapshot contains an unsupported product category: {code}")
            normalized["jquants_product_category"] = product_category
        sources = row.get("sources")
        if sources is not None:
            if not isinstance(sources, list) or not all(isinstance(source, str) and source for source in sources):
                raise ValueError(f"Universe snapshot contains invalid source metadata: {code}")
            normalized["sources"] = sorted(set(sources))
        if IRBANK_UNIVERSE_SOURCE in normalized.get("sources", []):
            metadata = issuer_metadata(row)
            if any(row.get(key) != value for key, value in metadata.items()):
                raise ValueError(f"Universe snapshot has noncanonical issuer metadata: {code}")
            if any(key in row and key not in metadata for key in ISSUER_FIELDS):
                raise ValueError(f"Universe snapshot has invalid issuer metadata: {code}")
            normalized.update(metadata)
        elif any(key in row for key in ISSUER_FIELDS):
            if schema_version != IRBANK_DAILY_SCHEMA:
                raise ValueError(f"Universe snapshot has issuer metadata without IRBANK source: {code}")
            # Prior legacy JPX-only names may be retained for display, but do not infer an issuer.
            if row.get("edinet_code") or row.get("isin"):
                raise ValueError(f"JPX-only row has unverified IRBANK identifier: {code}")
            normalized.update(issuer_metadata(row))
        if schema_version == IRBANK_DAILY_SCHEMA:
            for field in ("irbank_present", "collection_eligible", "identity_pending"):
                if not isinstance(row.get(field), bool):
                    raise ValueError(f"Daily universe row lacks boolean {field}: {code}")
                normalized[field] = row[field]
            if row.get("listing_status") not in {"active", "inactive", "unknown"}:
                raise ValueError(f"Invalid daily listing status: {code}")
            normalized["listing_status"] = row["listing_status"]
            for field in ("listing_checked_at", "detail_checked_at", "detail_verified_at", "detail_status", "detail_listing_status",
                          "listing_month", "delisting_date", "identity_evidence_source", "irbank_list_name"):
                if row.get(field) is not None:
                    if not isinstance(row[field], str) or len(row[field]) > 128:
                        raise ValueError(f"Invalid daily universe evidence field {field}: {code}")
                    normalized[field] = row[field]
            if row["irbank_present"] and (not row.get("irbank_source_code") or IRBANK_UNIVERSE_SOURCE not in normalized.get("sources", [])):
                raise ValueError(f"Daily source presence has no IRBANK list evidence: {code}")
            if not row["collection_eligible"]:
                if (row["listing_status"] != "inactive" or row.get("detail_listing_status") != "delisted"
                        or not row.get("delisting_date") or row["delisting_date"] > str(snapshot.get("as_of_jst") or "")):
                    raise ValueError(f"Daily collection exclusion lacks effective delisting evidence: {code}")
            elif row["listing_status"] == "inactive":
                raise ValueError(f"Inactive issue is unexpectedly collection-eligible: {code}")
        listing_date = row.get("jpx_listing_date")
        if listing_date is not None:
            if not isinstance(listing_date, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", listing_date):
                raise ValueError(f"Universe snapshot contains invalid JPX listing date: {code}")
            normalized["jpx_listing_date"] = listing_date
        source_url = row.get("jpx_source_url")
        if source_url is not None:
            if source_url != JPX_ETF_SOURCE_URL:
                raise ValueError(f"Universe snapshot contains an unknown JPX source URL: {code}")
            normalized["jpx_source_url"] = source_url
        reit_listing_date = row.get("jpx_reit_listing_date")
        if reit_listing_date is not None:
            if not isinstance(reit_listing_date, str) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", reit_listing_date):
                raise ValueError(f"Universe snapshot contains invalid JPX REIT listing date: {code}")
            normalized["jpx_reit_listing_date"] = reit_listing_date
        reit_source_url = row.get("jpx_reit_source_url")
        if reit_source_url is not None:
            if reit_source_url != JPX_REIT_SOURCE_URL:
                raise ValueError(f"Universe snapshot contains an unknown JPX REIT source URL: {code}")
            normalized["jpx_reit_source_url"] = reit_source_url
        if product_category == "014" and security_type != "etf":
            raise ValueError(f"ETF category is missing ETF security type: {code}")
        if product_category == "013" and security_type != "reit":
            raise ValueError(f"REIT category is missing REIT security type: {code}")
        normalized_rows.append(normalized)
    if len(codes) < minimum_security_count or len(codes) != len(set(codes)):
        raise ValueError("IRBANK universe snapshot is too small or contains duplicate codes")
    if codes != sorted(codes):
        raise ValueError("IRBANK universe snapshot codes are not sorted")
    if snapshot.get("security_count") != len(codes):
        raise ValueError("IRBANK universe snapshot count does not match securities[]")
    if snapshot.get("security_code_sha256") != code_sha256(codes):
        raise ValueError("IRBANK universe snapshot code hash does not match securities[]")
    if schema_version == 2:
        jpx_source = next(source for source in snapshot["supplemental_sources"] if source.get("source") == JPX_ETF_SOURCE)
        tagged_etfs = [row for row in normalized_rows if JPX_ETF_SOURCE in row.get("sources", [])]
        if len(tagged_etfs) != jpx_source["listed_etf_count"]:
            raise ValueError("JPX ETF count does not match the source-tagged securities")
        if any(
            row.get("security_type") != "etf"
            or row.get("jquants_product_category") != "014"
            or not row.get("jpx_listing_date")
            or row.get("jpx_source_url") != JPX_ETF_SOURCE_URL
            for row in tagged_etfs
        ):
            raise ValueError("JPX ETF source metadata is incomplete")
        tagged_reits = [row for row in normalized_rows if JPX_REIT_SOURCE in row.get("sources", [])]
        jpx_reit_source = next((source for source in snapshot["supplemental_sources"] if source.get("source") == JPX_REIT_SOURCE), None)
        if jpx_reit_source is not None:
            if len(tagged_reits) != jpx_reit_source["listed_reit_count"]:
                raise ValueError("JPX REIT count does not match the source-tagged securities")
            if any(
                row.get("security_type") != "reit"
                or row.get("jquants_product_category") != "013"
                or not row.get("jpx_reit_listing_date")
                or row.get("jpx_reit_source_url") != JPX_REIT_SOURCE_URL
                for row in tagged_reits
            ):
                raise ValueError("JPX REIT source metadata is incomplete")
    fetched_at = str(snapshot.get("fetched_at") or "").strip()
    if not fetched_at:
        raise ValueError("IRBANK universe snapshot has no fetched_at timestamp")
    if schema_version == IRBANK_DAILY_SCHEMA:
        present = [row["security_code_display"] for row in normalized_rows if row["irbank_present"]]
        if len(present) < minimum_security_count or len(present) != snapshot.get("irbank_list_count"):
            raise ValueError("Daily IRBANK list count missing/inconsistent")
        if code_sha256(present) != snapshot.get("irbank_list_sha256"):
            raise ValueError("Daily IRBANK list hash mismatch")
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", str(snapshot.get("as_of_jst") or "")):
            raise ValueError("Daily IRBANK snapshot lacks JST observation day")
    if snapshot.get("issuer_metadata_version") is not None:
        if snapshot["issuer_metadata_version"] != ISSUER_METADATA_VERSION:
            raise ValueError("Unsupported issuer metadata version")
        issuer_count = sum(bool(row.get("edinet_code")) for row in normalized_rows)
        if ((schema_version != IRBANK_DAILY_SCHEMA and not issuer_count)
                or snapshot.get("irbank_issuer_count") != issuer_count):
            raise ValueError("IRBANK issuer count missing or inconsistent")
    return normalized_rows


def dividend_cohort(snapshot: dict[str, Any]) -> tuple[list[dict[str, str]], int]:
    """Only authoritative, EDINET-associated securities may join the daily batch."""
    rows = validate_snapshot(snapshot)
    if snapshot.get("issuer_metadata_version") != ISSUER_METADATA_VERSION:
        raise ValueError("Shared snapshot has no validated issuer metadata")
    if snapshot.get("schema_version") != IRBANK_DAILY_SCHEMA and not any(
            source.get("source") == JPX_REIT_SOURCE for source in snapshot.get("supplemental_sources", [])):
        raise ValueError("Shared snapshot lacks validated JPX REIT coverage")
    eligible = [
        {"code": row["security_code_display"], **issuer_metadata(row)}
        for row in rows
        if IRBANK_UNIVERSE_SOURCE in row.get("sources", []) and row.get("edinet_code")
        and row.get("collection_eligible", True) and row.get("irbank_present", True)
        and not row.get("identity_pending", False)
    ]
    return eligible, len(rows) - len(eligible)
