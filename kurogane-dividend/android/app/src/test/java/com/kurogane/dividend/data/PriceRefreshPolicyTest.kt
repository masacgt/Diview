package com.kurogane.dividend.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PriceRefreshPolicyTest {
    @Test
    fun futureLegacyDateWithoutTimestampCannotTriggerFetchAfterClockRollback() {
        val now = Instant.parse("2028-02-28T15:01:00Z").toEpochMilli() // leap day JST
        assertFalse(PriceRefreshPolicy.shouldFetch(now, 0L, "2028-03-01"))
        assertFalse(MarketFetchPolicy.shouldFetch(now, 0L, "2028-03-01", failed = true))
        val corrected = Instant.parse("2028-03-01T03:00:00Z").toEpochMilli()
        assertFalse(PriceRefreshPolicy.shouldFetch(corrected, 0L, "2028-03-01"))
        assertTrue(PriceRefreshPolicy.shouldFetch(Instant.parse("2028-03-02T03:00:00Z").toEpochMilli(), 0L, "2028-03-01"))
    }

    @Test
    fun futurePersistedEpochFailsClosedUntilClockCatchesUp() {
        val attempted = Instant.parse("2029-12-31T15:01:00Z").toEpochMilli()
        val rolledBack = attempted - 2 * 60 * 60 * 1000L
        assertFalse(PriceRefreshPolicy.shouldFetch(rolledBack, attempted, "2030-01-01"))
        assertFalse(MarketFetchPolicy.shouldFetch(rolledBack, attempted, "2030-01-01", failed = true))
        assertTrue(MarketFetchPolicy.shouldFetch(attempted + 30_000L, attempted, "2030-01-01", failed = true))
    }

    @Test
    fun firstRunFetches() {
        assertTrue(PriceRefreshPolicy.shouldFetch(Instant.parse("2026-10-04T15:00:00Z").toEpochMilli(), 0L, null))
    }

    @Test
    fun doesNotFetchTwiceOnTheSameJapanDateEvenAfterTwelveHours() {
        val lastFetch = Instant.parse("2026-10-03T15:00:00Z").toEpochMilli() // 00:00 JST
        val lastJapanDate = PriceRefreshPolicy.japanDate(lastFetch)
        val sameDayLater = Instant.parse("2026-10-04T04:00:00Z").toEpochMilli() // 13:00 JST
        assertFalse(PriceRefreshPolicy.shouldFetch(sameDayLater, lastFetch, lastJapanDate))
    }

    @Test
    fun waitsForTwelveHoursAfterJapanDateChanges() {
        val lastFetch = Instant.parse("2026-10-04T14:59:59Z").toEpochMilli() // 23:59:59 JST
        val justAfterMidnight = lastFetch + 1_000L
        assertFalse(
            PriceRefreshPolicy.shouldFetch(
                justAfterMidnight,
                lastFetch,
                PriceRefreshPolicy.japanDate(lastFetch)
            )
        )
    }

    @Test
    fun fetchesOnNewJapanDateOnceTwelveHoursHavePassed() {
        val lastFetch = Instant.parse("2026-10-04T14:59:59Z").toEpochMilli()
        val afterTwelveHours = lastFetch + 12L * 60L * 60L * 1_000L
        assertTrue(
            PriceRefreshPolicy.shouldFetch(
                afterTwelveHours,
                lastFetch,
                PriceRefreshPolicy.japanDate(lastFetch)
            )
        )
    }
}
