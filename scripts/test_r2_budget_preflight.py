from copy import deepcopy
from datetime import datetime, timedelta, timezone
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from r2_budget_preflight import main, preflight


def pair(a=0, b=0):
    return {"class_a": a, "class_b": b}


class R2BudgetTests(unittest.TestCase):
    def setUp(self):
        self.now = datetime(2027, 1, 15, 12, tzinfo=timezone.utc)
        self.snapshot = {
            "billing_period_start": "2027-01-01T00:00:00Z",
            "billing_period_end": "2027-02-01T00:00:00Z",
            "observed_at": self.now.isoformat(),
            "account_usage": pair(200_000, 2_000_000),
            "diview_usage": pair(180_000, 1_800_000),
            "account_allowance": pair(1_000_000, 10_000_000),
        }
        self.plan = {
            "job_kind": "optional", "job_upper_bound": pair(10_000, 50_000),
            "pending_diview": pair(2_000, 3_000), "pending_other": pair(5_000, 7_000),
            "remaining_required_diview": pair(60_000, 200_000),
            "remaining_other_reserve": pair(30_000, 500_000),
        }

    def result(self):
        return preflight(self.snapshot, self.plan, self.now)

    def test_normal_projection_includes_pending_and_each_reserve_once(self):
        result = self.result()
        self.assertEqual(result["decision"], "allow_optional")
        self.assertEqual(result["projected_account"], pair(307_000, 2_760_000))
        self.assertEqual(result["projected_diview"], pair(252_000, 2_053_000))
        self.assertFalse(result["is_hard_billing_cap"])

    def test_target_exact_boundary_defers_optional(self):
        self.snapshot["diview_usage"]["class_a"] = 228_000
        self.snapshot["account_usage"]["class_a"] = 230_000
        self.assertEqual(self.result()["decision"], "defer_optional")

    def test_same_target_never_automatically_halts_required(self):
        self.snapshot["diview_usage"]["class_a"] = 228_000
        self.snapshot["account_usage"]["class_a"] = 230_000
        self.plan["job_kind"] = "required"
        self.assertEqual(self.result()["decision"], "continue_required_with_warning")

    def test_account_other_usage_can_reach_protection_even_if_diview_below_goal(self):
        self.snapshot["account_usage"]["class_a"] = 800_000
        self.assertEqual(self.result()["decision"], "defer_optional")
        self.plan["job_kind"] = "required"
        self.assertEqual(self.result()["decision"], "review_required")

    def test_class_b_is_independently_bounded(self):
        self.snapshot["account_usage"]["class_b"] = 7_500_000
        self.plan["job_kind"] = "required"
        self.assertEqual(self.result()["decision"], "review_required")

    def test_account_soft_boundary(self):
        self.snapshot["account_usage"]["class_a"] = 593_000
        self.assertEqual(self.result()["projected_account"]["class_a"], 700_000)
        self.assertEqual(self.result()["decision"], "defer_optional")

    def test_stale_future_and_previous_period(self):
        for observed in (self.now - timedelta(hours=6, seconds=1),
                         self.now + timedelta(seconds=1)):
            self.snapshot["observed_at"] = observed.isoformat()
            self.assertEqual(self.result()["decision"], "defer_optional")
            self.assertFalse(self.result()["snapshot_fresh"])
        self.snapshot["observed_at"] = "2027-01-31T23:59:00Z"
        self.now = datetime(2027, 2, 1, 1, tzinfo=timezone.utc)
        self.assertFalse(self.result()["snapshot_fresh"])
        self.plan["job_kind"] = "required"
        self.assertEqual(self.result()["decision"], "review_required")

    def test_malformed_negative_boolean_float_unknown_not_zero(self):
        for invalid in (None, -1, True, 1.5):
            self.plan["job_upper_bound"]["class_a"] = invalid
            with self.assertRaises(ValueError):
                self.result()

    def test_missing_reservation_and_inconsistent_totals_rejected(self):
        saved = deepcopy(self.plan)
        del self.plan["pending_other"]
        with self.assertRaises(ValueError):
            self.result()
        self.plan = saved
        self.snapshot["diview_usage"]["class_a"] = 200_001
        with self.assertRaises(ValueError):
            self.result()

    def test_cli_advisory_and_optional_enforcement_invalid_input(self):
        # Actual CLI reads local JSON only. An expired snapshot always requests review.
        self.snapshot["observed_at"] = "2000-01-01T00:00:00Z"
        with tempfile.TemporaryDirectory() as directory:
            snapshot = Path(directory) / "snapshot.json"
            plan = Path(directory) / "plan.json"
            snapshot.write_text(json.dumps(self.snapshot))
            plan.write_text(json.dumps(self.plan))
            args = ["--snapshot", str(snapshot), "--plan", str(plan)]
            with patch("sys.stdout", new_callable=io.StringIO) as output:
                self.assertEqual(main(args + ["--enforce-optional"]), 3)
                self.assertFalse(json.loads(output.getvalue())["optional_execution_allowed"])
            self.plan["job_kind"] = "required"
            plan.write_text(json.dumps(self.plan))
            with patch("sys.stdout", new_callable=io.StringIO) as output:
                self.assertEqual(main(args + ["--enforce-optional"]), 0)
                self.assertEqual(json.loads(output.getvalue())["decision"], "review_required")
            plan.write_text("not valid")
            with patch("sys.stdout", new_callable=io.StringIO) as output:
                self.assertEqual(main(args), 2)
                self.assertEqual(json.loads(output.getvalue())["decision"], "invalid_input_review")
