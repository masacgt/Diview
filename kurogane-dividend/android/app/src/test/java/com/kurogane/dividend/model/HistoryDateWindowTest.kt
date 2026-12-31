package com.kurogane.dividend.model

import org.junit.Assert.*
import org.junit.Test
import java.time.YearMonth
import java.time.ZonedDateTime

class HistoryDateWindowTest {
    @Test fun defaultFollowsNewYearButManualSelectionRemainsUntilOutOfRange() {
        assertEquals(2026, selectedHistoryYear(null, (2019..2026).toList(), 2026))
        assertEquals(2027, selectedHistoryYear(null, (2020..2027).toList(), 2027))
        assertEquals(2024, selectedHistoryYear(2024, (2020..2027).toList(), 2027))
        assertEquals(2027, selectedHistoryYear(2019, (2020..2027).toList(), 2027))
        assertEquals(2026, selectedHistoryYear(null, (2020..2027).toList(), 2026))
    }
    @Test fun completedMonthChangesAfterLastTradingSessionAndDoesNotInventJanuary() {
        fun months(time: String) = completedReferenceMonths(ZonedDateTime.parse(time))
        assertEquals(YearMonth.of(2026, 11), months("2026-12-30T15:00:00+09:00[Asia/Tokyo]").last())
        assertEquals(YearMonth.of(2026, 12), months("2026-12-30T16:01:00+09:00[Asia/Tokyo]").last())
        val january = months("2027-01-01T00:01:00+09:00[Asia/Tokyo]")
        assertEquals(12, january.size)
        assertEquals(YearMonth.of(2026, 1), january.first())
        assertEquals(YearMonth.of(2026, 12), january.last())
        assertEquals(YearMonth.of(2028, 2), months("2028-02-29T16:01:00+09:00[Asia/Tokyo]").last())
    }
}
