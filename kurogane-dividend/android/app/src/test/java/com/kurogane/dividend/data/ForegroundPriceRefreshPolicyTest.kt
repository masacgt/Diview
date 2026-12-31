package com.kurogane.dividend.data

import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ForegroundPriceRefreshPolicyTest {
    private fun t(value: String) = ZonedDateTime.parse(value + "+09:00[Asia/Tokyo]").toInstant().toEpochMilli()

    @Test fun startupAndRapidResumesDoNotRepeatPublicationProbe() {
        val policy = ForegroundPriceRefreshPolicy()
        val now = t("2026-12-31T15:00:00")
        policy.recordCheck(now, 1000L)
        assertFalse(policy.shouldCheck(now, 1000L, false))
        assertFalse(policy.shouldCheck(now + 60_000, 61_000, false))
        assertTrue(policy.shouldCheck(now + 900_000, 901_000, false))
        policy.recordCheck(now + 900_000, 901_000)
        assertFalse(policy.shouldCheck(now + 900_000, 901_000, false))
    }

    @Test fun midnightAndTwelveHourEligibilityUseJstIncludingYearBoundary() {
        val policy = ForegroundPriceRefreshPolicy()
        val last = t("2026-12-31T20:00:00")
        val midnight = t("2027-01-01T00:00:00")
        val eligible = t("2027-01-01T08:00:00")
        policy.recordCheck(midnight - 1000, 1000)
        assertTrue(policy.shouldCheck(midnight, 2000, false))
        assertFalse(PriceRefreshPolicy.shouldFetch(midnight, last, "2026-12-31"))
        assertEquals(midnight, ForegroundPriceRefreshPolicy.nextCheckAt(last, last, "2026-12-31", "ok"))
        assertEquals(eligible, ForegroundPriceRefreshPolicy.nextCheckAt(midnight, last, "2026-12-31", "ok"))
        assertTrue(PriceRefreshPolicy.shouldFetch(eligible, last, "2026-12-31"))
        assertTrue(policy.shouldCheck(eligible, 2000, true))
        assertEquals(t("2027-01-02T00:00:00"), ForegroundPriceRefreshPolicy.nextCheckAt(eligible, eligible, "2027-01-01", "ok"))
    }

    @Test fun legacyDateOnlyCacheWaitsUntilNoonAndSameDayNeverRegularRefreshes() {
        val midnight = t("2027-01-01T00:00:00")
        val noon = t("2027-01-01T12:00:00")
        assertEquals(noon, ForegroundPriceRefreshPolicy.nextCheckAt(midnight, 0, "2026-12-31", null))
        assertFalse(PriceRefreshPolicy.shouldFetch(noon - 1, 0, "2026-12-31"))
        assertTrue(PriceRefreshPolicy.shouldFetch(noon, 0, "2026-12-31"))
        assertFalse(PriceRefreshPolicy.shouldFetch(noon, midnight, "2027-01-01"))
    }

    @Test fun failedAttemptsNeverCreateShortRetryTimerAndRespectProbeRetryAfter() {
        val policy = ForegroundPriceRefreshPolicy()
        val now = t("2026-12-31T23:59:00")
        policy.recordCheck(now, 1000)
        policy.recordRetryAfter(1000, 120)
        assertFalse(policy.shouldCheck(now + 60_000, 61_000, true))
        assertFalse(policy.shouldCheck(now + 3_600_000, 61_000, true)) // wall-clock jump does not bypass Retry-After
        assertTrue(policy.shouldCheck(now + 120_000, 121_000, true))
        assertEquals(t("2027-01-01T00:00:00"), ForegroundPriceRefreshPolicy.nextCheckAt(now, now, "2026-12-31", "failed"))
        assertFalse(MarketFetchPolicy.shouldFetch(now + 119_999, now, "2026-12-31", true, now + 120_000))
        assertTrue(MarketFetchPolicy.shouldFetch(now + 120_000, now, "2026-12-31", true, now + 120_000))
    }

    @Test fun backwardWallClockDoesNotIssueOldDateRequest() {
        val policy = ForegroundPriceRefreshPolicy()
        val now = t("2027-01-01T00:01:00")
        policy.recordCheck(now, 1000)
        assertFalse(policy.shouldCheck(now - 120_000, 1_000_000, true))
    }
}
