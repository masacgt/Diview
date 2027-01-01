"""Assemble and validate the generation exchanged with the market API."""

from __future__ import annotations

from datetime import date
from typing import Any

from sync_v2_values import finite_number


def build_catalog(client: Any, bucket: str, universe: list[dict[str, str]], session_date: date,
                    previous_catalog: dict[str, Any] | None,
                    processed_items: dict[str, dict[str, Any]] | None = None,
                    failures: dict[str, str] | None = None, *,
                    market_symbol, safe_symbol, read_json, object_key,
                    catalog_item_from_documents, iso_now, uuid4) -> dict[str, Any]:
    generation = f"{session_date.isoformat()}-{uuid4().hex}"
    old_items = {str(row.get("code")): row for row in (previous_catalog or {}).get("items", []) if isinstance(row, dict)}
    processed_items = processed_items or {}
    failures = failures or {}
    items: list[dict[str, Any]] = []
    for security in universe:
        code = security["security_code_display"]
        if security.get("identity_status") == "review_required" or security.get("identity_pending"):
            continue
        old_item = old_items.get(code)
        item = processed_items.get(code)
        if item is None and old_item and old_item.get("dividend_period") == "trailing_12_months":
            symbol = market_symbol(code)
            safe = safe_symbol(symbol)
            profile = read_json(client, bucket, object_key("securities", safe, "profile.json"))
            current = read_json(client, bucket, object_key("securities", safe, "current.json"))
            sync = read_json(client, bucket, object_key("securities", safe, "sync.json")) or {}
            item = catalog_item_from_documents(
                code, security, profile or {}, current or {}, sync,
                previous_name=old_item.get("name"),
            )
            if item is None:
                # Preserve quote metadata while making the unknown DPS basis explicit.
                item = {
                    **old_item,
                    "annual_dividend_per_share": None,
                    "dividend_period": "unknown",
                    "yield_rate": None,
                    "yield_basis": None,
                    "dividend_status": "unknown",
                }
        if item is None:
            item = old_item
        if item is None:
            symbol = market_symbol(code)
            safe = safe_symbol(symbol)
            profile = read_json(client, bucket, object_key("securities", safe, "profile.json"))
            current = read_json(client, bucket, object_key("securities", safe, "current.json"))
            sync = read_json(client, bucket, object_key("securities", safe, "sync.json")) or {}
            item = catalog_item_from_documents(
                code, security, profile or {}, current or {}, sync,
                previous_name=old_items.get(code, {}).get("name"),
            )
        if item is None:
            continue
        item = {**item}
        if isinstance(item.get("income_advice"), dict):
            item["income_advice"] = {
                **item["income_advice"], "source_catalog_generation": generation,
            }
        if code in failures:
            item["status"] = "failed"
            item["failure_reason"] = failures[code][:500]
        items.append(item)
    items.sort(key=lambda item: item["code"])
    if len(items) != len({item["code"] for item in items}):
        raise RuntimeError("v2 search catalog contains duplicate security codes")
    return {
        "schema_version": 1,
        "generation": generation,
        "generated_at": iso_now(),
        "market_data_date": session_date.isoformat(),
        "ranking": "security_code",
        "items": items,
    }


def validate_publication_quotes(catalog: dict[str, Any], session_date: date,
                                previous: dict[str, Any] | None, universe_size: int,
                                identity_review_codes: set[str] | None = None) -> None:
    """Never advance the public catalog on widespread quote loss."""
    day = session_date.isoformat()
    items = catalog["items"]
    fresh = {row["code"] for row in items if row.get("quote_date") == day
             and (finite_number(row.get("price")) or 0) > 0}
    prior = {row["code"] for row in (previous or {}).get("items", [])
             if (finite_number(row.get("price")) or 0) > 0}
    # The issuer universe includes codes with no Yahoo chart. Protect both the
    # established catalog and the universe so a shrinking catalog cannot pass.
    expected = max(len(items), len(prior)) if prior else max(len(items), universe_size)
    print(f"Closing prices for {day}: fresh={len(fresh)}, catalog={expected}, universe={universe_size}", flush=True)
    if not fresh or len(fresh) * 100 < expected * 95:
        raise RuntimeError(f"Refusing catalog publication: less than 95% current closes for {day}")
    if len(fresh) * 100 < universe_size * 90:
        raise RuntimeError(f"Refusing catalog publication: less than 90% universe coverage for {day}")
    lost = prior - fresh - (identity_review_codes or set())
    if (previous or {}).get("market_data_date") == day and any(
        row["code"] in lost and row.get("quote_date") == day
        for row in previous["items"]
    ):
        raise RuntimeError(f"Refusing same-session loss of published closes for {day}")
    for row in items:
        if row["code"] not in fresh:
            # Keep identity and dividends searchable without publishing a stale quote.
            row.update(price=None, quote_date=None, yield_rate=None, yield_source=None,
                       status="failed", failure_reason=row.get("failure_reason") or f"No close for {day}")
            row.pop("income_advice", None)
            row.pop("previous_close", None)


def same_generation_payload(previous: dict[str, Any], candidate: dict[str, Any]) -> bool:
    """Compare all semantic fields, ignoring only publication identity/time.

    Generation links on advice rows must actually refer to the containing
    generation; malformed links never qualify for no-change retention.
    """
    if not isinstance(previous, dict) or not isinstance(candidate, dict):
        return False
    ignored = {"generation", "generated_at", "items"}
    if ({key: value for key, value in previous.items() if key not in ignored}
            != {key: value for key, value in candidate.items() if key not in ignored}):
        return False
    a, b = previous.get("items"), candidate.get("items")
    if not isinstance(a, list) or not isinstance(b, list) or len(a) != len(b):
        return False
    if not all(isinstance(doc.get(key), str) and doc[key] for doc in (previous, candidate)
               for key in ("generation", "generated_at")):
        return False

    def strip_row(row: Any, generation: str) -> dict[str, Any] | None:
        if not isinstance(row, dict):
            return None
        row = dict(row)
        if "source_catalog_generation" in row:
            if row.pop("source_catalog_generation") != generation:
                return None
        advice = row.get("income_advice")
        if isinstance(advice, dict):
            advice = dict(advice)
            if "source_catalog_generation" not in advice or advice.pop("source_catalog_generation") != generation:
                return None
            row["income_advice"] = advice
        return row

    for old, proposed in zip(a, b):
        old_row = strip_row(old, previous["generation"])
        proposed_row = strip_row(proposed, candidate["generation"])
        if old_row is None or proposed_row is None or old_row != proposed_row:
            return False
        # A missing generation link is not equivalent to a verified link.
        if ("source_catalog_generation" in old) != ("source_catalog_generation" in proposed):
            return False
    return True
