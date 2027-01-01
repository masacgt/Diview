"""Exact offline R2 trace for the exhausted/missing-current recovery loop."""
from collections import Counter
from contextlib import ExitStack, redirect_stderr, redirect_stdout
from datetime import date
import io
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from test_three_year_endurance import EnduranceFixture, MemoryR2, MANIFEST, SCHEDULE, sync


class TracedMemoryR2(MemoryR2):
    def __init__(self):
        super().__init__()
        self.trace = []

    def get_object(self, *, Bucket, Key, **kwargs):
        self.trace.append(("GET", Key))
        return super().get_object(Bucket=Bucket, Key=Key, **kwargs)

    def put_object(self, *, Bucket, Key, Body, **kwargs):
        self.trace.append(("PUT", Key))
        return super().put_object(Bucket=Bucket, Key=Key, Body=Body, **kwargs)

    def delete_object(self, *, Bucket, Key, **kwargs):
        self.trace.append(("DELETE", Key))
        return super().delete_object(Bucket=Bucket, Key=Key, **kwargs)

    def paginate(self, *, Bucket, Prefix):
        self.trace.append(("LIST", Prefix))
        return super().paginate(Bucket=Bucket, Prefix=Prefix)


class SameSessionRecoveryOperationsTests(TestCase):
    def test_terminal_checkpoint_holiday_skip_and_next_session(self):
        with TemporaryDirectory() as directory, ExitStack() as stack:
            fixture = EnduranceFixture(Path(directory))
            fixture.r2 = TracedMemoryR2()
            fixture.install(stack)
            failed_code = "1020"
            message = f"Completed security has no publishable current record: {failed_code}"
            failed_attempts = []

            def missing(client, bucket, code, symbol, session_date, **kwargs):
                if code == failed_code:
                    failed_attempts.append(kwargs["attempt_count"])
                    raise RuntimeError(message)
                return fixture.collect(client, bucket, code, symbol, session_date, **kwargs)

            with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                fixture.master_refresh(date(2026, 12, 29))
                fixture.master_refresh(date(2026, 12, 30))
                with patch.object(sync, "collect_symbol", side_effect=missing):
                    for day, hour, minute in [(date(2026, 12, 30), 18, 37),
                                             (date(2026, 12, 30), 21, 17),
                                             (date(2026, 12, 31), 0, 47),
                                             (date(2026, 12, 31), 7, 47)]:
                        fixture.run_slot(day, hour, minute)
                self.assertEqual(failed_attempts, [1, 2, 3, 4])
                checkpoint = sync.object_key("securities", f"{failed_code}.T", "sync.json")
                state = fixture.r2.document(checkpoint)
                state.update(status="partial", last_success_session_date="2026-12-30",
                             retry_session_date="2026-12-30", attempt_count_today=4)
                # Reproduce stored prior mismatch and stale retry flag; these
                # are fixture seeding, not production operation counts.
                fixture.r2.objects[checkpoint] = sync.collector.json_payload(state)
                schedule = fixture.r2.document(SCHEDULE)
                schedule["retry_pending"] = True
                fixture.r2.objects[SCHEDULE] = sync.collector.json_payload(schedule)
                catalog = fixture.r2.committed()
                manifests = fixture.r2.objects[MANIFEST]
                revision = fixture.r2.objects[sync.REVISION_KEY]
                prior_provider_calls = fixture.calls.copy()
                traces = {}

                fixture.r2.trace.clear()
                fixture.run_slot(date(2026, 12, 31), 18, 37)
                self.assertEqual(fixture.r2.committed(), catalog)
                self.assertEqual(fixture.r2.objects[MANIFEST], manifests)
                self.assertEqual(fixture.r2.objects[sync.REVISION_KEY], revision)
                self.assertEqual(fixture.calls, prior_provider_calls)
                self.assertFalse(fixture.r2.document(SCHEDULE)["retry_pending"])
                self.assertEqual([x for x in fixture.r2.trace if x[0] != "GET"], [("PUT", SCHEDULE)])
                traces["terminal"] = Counter(op for op, _ in fixture.r2.trace)

                fixture.r2.trace.clear()
                fixture.run_slot(date(2026, 12, 31), 21, 17)
                self.assertEqual(fixture.r2.trace, [("GET", SCHEDULE)])
                traces["holiday"] = Counter(op for op, _ in fixture.r2.trace)

                fixture.r2.trace.clear()
                self.assertEqual(sync.run(publish=True, max_workers=1, dry_run=False,
                                         target_session=date(2026, 12, 30)), 1)
                self.assertEqual(fixture.r2.committed(), catalog)
                self.assertEqual(fixture.calls, prior_provider_calls)
                self.assertFalse(any(op != "GET" for op, _ in fixture.r2.trace))
                traces["explicit_repeat"] = Counter(op for op, _ in fixture.r2.trace)

                fixture.master_refresh(date(2027, 1, 4))
                fixture.r2.trace.clear()
                fixture.run_slot(date(2027, 1, 4), 18, 37)
                self.assertEqual(fixture.calls[(date(2027, 1, 4), failed_code)], 1)
                self.assertEqual(fixture.r2.committed()["market_data_date"], "2027-01-04")
                row = next(row for row in fixture.r2.committed()["items"] if row["code"] == failed_code)
                self.assertEqual(row["quote_date"], "2027-01-04")
                self.assertGreater(row["price"], 0)
                traces["next_session"] = Counter(op for op, _ in fixture.r2.trace)

            # Exact operation counts for this fixed fixture, not a real billing estimate.
            print("same-session recovery fixture R2 operations:", {key: dict(value) for key, value in traces.items()})
            self.assertEqual(traces["terminal"], {"GET": 41, "PUT": 1})
            self.assertEqual(traces["holiday"], {"GET": 1})
            self.assertEqual(traces["explicit_repeat"], {"GET": 39})
            self.assertEqual(traces["next_session"], {"GET": 88, "PUT": 72})
