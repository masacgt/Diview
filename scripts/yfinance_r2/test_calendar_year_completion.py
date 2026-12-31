from datetime import date
from unittest import TestCase

from calendar_year_completion import annual_completion_metrics, completed_target, year_sessions


def record(year, amount):
    return {"calendar_year": year, "calendar_year_distribution_per_share": amount,
            "record_basis": "prior_confirmed", "source": "fixture"}


def coverage(start, end, **extra):
    return {"status": "success", "coverage_start": start.isoformat(), "coverage_end": end.isoformat(), **extra}


GOOD = {"dividends": "available", "splits": "empty"}


class CalendarYearCompletionTests(TestCase):
    def result(self, year, *, session=None, today=None, prior=None, current=None,
               previous=None, events=None, status=GOOD, prior_status=GOOD, allow_new_records=True, splits=None):
        session = session or date(year + 1, 1, 7)
        return annual_completion_metrics(
            events if events is not None else [{"date": f"{year}-06-30", "amount": 20}],
            previous if previous is not None else {"annual_records": [record(year - 1, 10)]},
            session=session, today=today or session, retrieval=current, prior_retrieval=prior,
            action_status=status, prior_action_status=prior_status,
            updated_at="fixture", allow_new_records=allow_new_records, splits=splits,
        )

    def test_calendar_clock_is_distinct_from_last_quote_session_across_years(self):
        for year in (2026, 2027, 2028):
            with self.subTest(year=year):
                first,last=year_sessions(year)
                before=self.result(year, session=last, today=last,current=coverage(first,last))
                self.assertEqual(before["completed_calendar_year"]["year"], year-1)
                after=self.result(year, session=last, today=date(year+1,1,1),current=coverage(first,last))
                self.assertEqual(after["completed_calendar_year"],{"year":year,"status":"available"})
                self.assertEqual(after["annual_records"][-1]["calendar_year_distribution_per_share"],20)
                self.assertEqual(after["consecutive_increase_years"],1)
                self.assertEqual(completed_target(last,date(year+1,1,1)), year)

    def test_first_normal_session_combines_overlapping_successful_history(self):
        for year in (2026,2027,2028):
            with self.subTest(year=year):
                first,last=year_sessions(year)
                next_first,_=year_sessions(year+1)
                prior=coverage(first,date(year,12,20))
                current=coverage(date(year,1,15),next_first)
                result=self.result(year,session=next_first,prior=prior,current=current)
                self.assertEqual(result["completed_calendar_year"]["status"],"available")
                self.assertEqual(result["annual_records"][-1]["calendar_year_distribution_per_share"],20)

    def test_missing_coverage_leaves_positive_partial_observation_without_fake_final_row(self):
        result=self.result(2026,current=coverage(date(2026,2,1),date(2027,1,7)))
        self.assertEqual(result["annual_records"],[record(2025,10)])
        self.assertEqual(result["completed_calendar_year"],{"year":2026,"status":"pending","observed_distribution_per_share":20})
        self.assertEqual(result["status"],"stale")

    def test_unverified_zero_is_not_filled_and_verified_zero_is_explicit(self):
        partial=self.result(2026,events=[],current=coverage(date(2026,2,1),date(2027,1,7)))
        self.assertEqual(partial["annual_records"],[record(2025,10)])
        first,last=year_sessions(2026)
        whole=self.result(2026,events=[],current=coverage(first,last))
        self.assertEqual(whole["completed_calendar_year"]["status"],"available")
        self.assertEqual(whole["annual_records"][-1]["calendar_year_distribution_per_share"],0)
        self.assertEqual(whole["annual_records"][-1]["record_basis"],"no_observed_distribution_verified_full_year")

    def test_failed_or_conflicting_split_history_cannot_finalize(self):
        first,last=year_sessions(2026)
        for status in ({"dividends":"failed","splits":"empty"},{"dividends":"available","splits":"failed"}):
            result=self.result(2026,current=coverage(first,last),status=status)
            self.assertEqual(result["completed_calendar_year"]["status"],"pending")
            self.assertEqual(result["annual_records"],[record(2025,10)])
        conflict=self.result(2026,current=coverage(first,last),events=[{"date":"2026-06-30","amount":20},{"date":"2026-06-30","amount":40}])
        self.assertEqual(conflict["completed_calendar_year"]["status"],"pending")

    def test_previous_verified_row_survives_failed_attempt_and_manual_reaggregate(self):
        previous={"annual_records":[record(2025,10),record(2026,20)],"completed_calendar_year":{"year":2026,"status":"available"}}
        failed=self.result(2026,previous=previous,status={"dividends":"failed","splits":"failed"},events=[])
        self.assertEqual(failed["annual_records"],previous["annual_records"])
        self.assertEqual(failed["completed_calendar_year"]["status"],"available")
        manual=self.result(2027,previous=previous,events=[],allow_new_records=False)
        self.assertEqual(manual["annual_records"],previous["annual_records"])
        self.assertEqual(manual["completed_calendar_year"],{"year":2027,"status":"pending"})

    def test_prior_full_history_range_cannot_erase_old_records_from_recent_partitions(self):
        first,last=year_sessions(2026)
        previous={"annual_records":[record(2020,15),record(2025,10)]}
        result=self.result(2026,previous=previous,prior=coverage(date(2020,1,1),last),current=coverage(first,last))
        self.assertEqual(result["annual_records"][:2],previous["annual_records"])
        self.assertEqual(result["annual_records"][-1]["calendar_year_distribution_per_share"],20)

    def test_leap_day_gap_and_legacy_record_are_not_complete_evidence(self):
        first,last=year_sessions(2028)
        result=self.result(2028,prior=coverage(first,date(2028,2,28)),current=coverage(date(2028,3,1),last),
                           previous={"annual_records":[record(2027,10),record(2028,15)]})
        self.assertEqual(result["completed_calendar_year"]["status"],"unverified")
        self.assertEqual(result["annual_records"][-1],record(2028,15))

    def test_provider_count_blocks_false_zero_when_stored_partition_missing(self):
        first,last=year_sessions(2026)
        history=coverage(first,last,dividend_event_count=1,split_event_count=0)
        result=self.result(2026,events=[],splits=[],current=history)
        self.assertEqual(result["completed_calendar_year"]["status"],"pending")
        self.assertEqual(result["annual_records"],[record(2025,10)])
        result=self.result(2026,splits=[],current=history)
        self.assertEqual(result["completed_calendar_year"]["status"],"available")
        missing_split=self.result(2026,splits=[],current=coverage(first,last,dividend_event_count=1,split_event_count=1))
        self.assertEqual(missing_split["completed_calendar_year"]["status"],"pending")

    def test_long_history_before_calendar_support_does_not_fail_quote_collection(self):
        first,last=year_sessions(2026)
        old=record(1970,5)
        result=self.result(2026,previous={"annual_records":[old,record(2025,10)]},
            events=[{"date":"1970-06-30","amount":5},{"date":"2026-06-30","amount":20}],
            current=coverage(date(1970,1,1),last,full_history_refreshed=True))
        self.assertEqual(result["annual_records"][0],old)
        self.assertEqual(result["completed_calendar_year"]["status"],"available")
