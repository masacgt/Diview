package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.data.DividendHistoryOverride
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DividendHistoryPreservationTest {
    private fun override(year: Int, price: Double?) =
        DividendHistoryOverride(year, price, null, true, false)
    private fun event(year: Int, amount: Double) =
        CloudflareDividendEvent(LocalDate.of(year, 3, 31), amount)

    @Test fun rolloverKeepsHiddenYearAndVisibleResetOnlyClearsScope() {
        val old = listOf(override(2019, 100.0), override(2021, 200.0))
        val updated = mergeDividendHistoryOverrides(old, (2020..2027).toSet(), listOf(override(2027, null)))
        assertEquals(listOf(override(2019, 100.0), override(2027, null)), updated)
        assertEquals(old, mergeDividendHistoryOverrides(old, emptySet(), emptyList()))
        assertEquals(listOf(old.first()), mergeDividendHistoryOverrides(old, (2020..2027).toSet(), emptyList()))
    }

    @Test fun unresolvedHistoryCannotEraseAndConfirmedEmptyCan() {
        for (status in listOf(null, "failed", "unavailable", "review_required", "review_required_conflicting_same_date_values", "partial")) {
            assertFalse(authoritativeHistoryStatus(status))
        }
        assertTrue(authoritativeHistoryStatus("available"))
        assertTrue(authoritativeHistoryStatus("empty"))
        val old = listOf(event(2020, 1.0), event(2026, 5.0))
        assertEquals(old, mergeFetchedDividendEvents(old, emptyList(), emptySet()))
        assertEquals(listOf(old.first()), mergeFetchedDividendEvents(old, emptyList(), setOf(2026)))
        assertEquals(old, mergeFetchedDividendEvents(old, listOf(event(2026, 999.0)), emptySet()))
        assertEquals(old + event(2027, 8.0), mergeFetchedDividendEvents(old, listOf(event(2027, 8.0)), emptySet()))
        assertEquals(listOf(old.first(), event(2026, 9.0)), mergeFetchedDividendEvents(old, listOf(event(2026, 9.0)), setOf(2026)))
    }

    @Test fun recentWindowDoesNotRemoveEarlierEventsInSameVerifiedYear() {
        val old = listOf(event(2025, 2.0), event(2026, 3.0))
        assertEquals(listOf(old.first()), mergeFetchedDividendEvents(
            old, emptyList(), setOf(2025, 2026), LocalDate.of(2025, 12, 31)))
    }
    @Test fun currentYearRetriesStayResponsiveWithoutRefetchingPriorYearsRepeatedly() {
        assertEquals(30_000L, dividendHistoryRetryDelayMillis(2026, 2026))
        assertEquals(900_000L, dividendHistoryRetryDelayMillis(2025, 2026))
        assertEquals(900_000L, dividendHistoryRetryDelayMillis(2026, 2027))
        assertEquals(30_000L, dividendHistoryRetryDelayMillis(2027, 2027))
    }
    @Test fun dividendRetryAfterCanExtendCurrentOrHistoricalCooldownSafely() {
        val now = 1_800_000_000_000L
        assertNull(dividendHistoryRetryAfterAt(now, null))
        assertNull(dividendHistoryRetryAfterAt(now, 0))
        assertEquals(now + 120_000, dividendHistoryRetryAfterAt(now, 120))
        assertEquals(now + 7L * 24 * 60 * 60 * 1000, dividendHistoryRetryAfterAt(now, Long.MAX_VALUE))
    }
}
