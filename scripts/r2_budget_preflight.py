"""Offline, read-only R2 Class A/B planning. Never starts or stops collection."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone, timedelta
import json
from pathlib import Path
from typing import Any

DIVIEW_A_TARGET = 300_000
MAX_SNAPSHOT_AGE = timedelta(hours=6)
COUNTERS = ("class_a", "class_b")


def count_pair(value: Any, label: str) -> dict[str, int]:
    if not isinstance(value, dict) or set(value) != set(COUNTERS):
        raise ValueError(f"{label} requires exactly class_a and class_b")
    if any(type(value[k]) is not int or value[k] < 0 for k in COUNTERS):
        raise ValueError(f"{label} counters must be non-negative integers")
    return dict(value)


def timestamp(value: Any, label: str) -> datetime:
    if not isinstance(value, str):
        raise ValueError(f"{label} requires an ISO timestamp")
    result = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if result.tzinfo is None:
        raise ValueError(f"{label} must include a timezone")
    return result.astimezone(timezone.utc)


def add(*pairs: dict[str, int]) -> dict[str, int]:
    return {k: sum(pair[k] for pair in pairs) for k in COUNTERS}


def preflight(snapshot: dict, plan: dict, now: datetime) -> dict:
    """Known estimates are explicitly reserved; they are not a metered hard cap."""
    if now.tzinfo is None:
        raise ValueError("now must include a timezone")
    now = now.astimezone(timezone.utc)
    kind = plan.get("job_kind")
    if kind not in ("required", "optional"):
        raise ValueError("job_kind must be required or optional")
    start = timestamp(snapshot.get("billing_period_start"), "billing_period_start")
    end = timestamp(snapshot.get("billing_period_end"), "billing_period_end")
    observed = timestamp(snapshot.get("observed_at"), "observed_at")
    if not timedelta(days=27) <= end - start <= timedelta(days=32):
        raise ValueError("explicit monthly billing period required")
    account = count_pair(snapshot.get("account_usage"), "account_usage")
    diview = count_pair(snapshot.get("diview_usage"), "diview_usage")
    allowance = count_pair(snapshot.get("account_allowance"), "account_allowance")
    if any(allowance[k] <= 0 or diview[k] > account[k] for k in COUNTERS):
        raise ValueError("allowance must be positive and Diview usage cannot exceed account usage")
    # Each estimate is an upper-bound request count including attempted retries.
    # Reservations are remaining, unmetered work, not a second copy of observed usage.
    job = count_pair(plan.get("job_upper_bound"), "job_upper_bound")
    pending_diview = count_pair(plan.get("pending_diview"), "pending_diview")
    pending_other = count_pair(plan.get("pending_other"), "pending_other")
    required_remaining = count_pair(plan.get("remaining_required_diview"), "remaining_required_diview")
    other_reserve = count_pair(plan.get("remaining_other_reserve"), "remaining_other_reserve")
    projected_diview = add(diview, pending_diview, job, required_remaining)
    projected_account = add(account, pending_diview, pending_other, job, required_remaining, other_reserve)
    soft = {k: allowance[k] * 70 // 100 for k in COUNTERS}
    protected = {
        "class_a": allowance["class_a"] * 85 // 100,
        "class_b": allowance["class_b"] * 80 // 100,
    }
    valid_snapshot = start <= observed <= now < end and now - observed <= MAX_SNAPSHOT_AGE
    over_target = projected_diview["class_a"] >= DIVIEW_A_TARGET
    soft_exceeded = any(projected_account[k] >= soft[k] for k in COUNTERS)
    protection_exceeded = any(projected_account[k] >= protected[k] for k in COUNTERS)
    free_exceeded = any(projected_account[k] >= allowance[k] for k in COUNTERS)
    reasons = []
    if not valid_snapshot:
        reasons.append("usage_snapshot_missing_current_period_or_stale_or_future")
    if over_target:
        reasons.append("diview_class_a_month_target_reached")
    if soft_exceeded:
        reasons.append("account_soft_threshold_reached")
    if protection_exceeded:
        reasons.append("account_protective_threshold_reached")
    if free_exceeded:
        reasons.append("account_free_allowance_projected_exhausted")

    if kind == "optional":
        decision = "defer_optional" if reasons else "allow_optional"
    elif not valid_snapshot or protection_exceeded:
        decision = "review_required"
    else:
        decision = "continue_required_with_warning" if reasons else "continue_required"

    return {
        "decision": decision,
        "optional_execution_allowed": kind == "optional" and decision == "allow_optional",
        "is_hard_billing_cap": False,
        "job_kind": kind,
        "reasons": reasons,
        "snapshot_fresh": valid_snapshot,
        "projected_account": projected_account,
        "projected_diview": projected_diview,
        "account_soft_threshold": soft,
        "account_protective_threshold": protected,
        "account_free_allowance": allowance,
        "diview_class_a_month_target": DIVIEW_A_TARGET,
    }


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--snapshot", required=True, type=Path)
    parser.add_argument("--plan", required=True, type=Path)
    parser.add_argument("--enforce-optional", action="store_true",
                        help="Exit 3 to defer optional work; never automatically stop required work.")
    args = parser.parse_args(argv)
    try:
        snapshot = json.loads(args.snapshot.read_text(encoding="utf-8"))
        plan = json.loads(args.plan.read_text(encoding="utf-8"))
        if not isinstance(snapshot, dict) or not isinstance(plan, dict):
            raise ValueError("snapshot and plan must be JSON objects")
        result = preflight(snapshot, plan, datetime.now(timezone.utc))
    except (OSError, ValueError, TypeError, OverflowError):
        # Do not expose input details (files may accidentally contain secrets).
        print(json.dumps({"decision": "invalid_input_review", "optional_execution_allowed": False,
                          "is_hard_billing_cap": False}))
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    if args.enforce_optional and result["decision"] == "defer_optional":
        return 3
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
