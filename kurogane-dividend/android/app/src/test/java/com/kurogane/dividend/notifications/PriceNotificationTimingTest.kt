package com.kurogane.dividend.notifications

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class PriceNotificationTimingTest {
    private fun at(day: String, time: String) = ZonedDateTime.parse("${day}T$time:00+09:00[Asia/Tokyo]")

    @Test fun eveningWaitsForPublicationAndNeverNotifiesThroughTheNight() {
        val day = "2026-12-30"
        assertFalse(PriceNotificationTiming.withinWindow(at(day, "17:30"), false))
        assertFalse(PriceNotificationTiming.withinWindow(at(day, "19:44"), false))
        assertTrue(PriceNotificationTiming.withinWindow(at(day, "19:45"), false))
        assertTrue(PriceNotificationTiming.withinWindow(at(day, "22:29"), false))
        assertFalse(PriceNotificationTiming.withinWindow(at(day, "22:30"), false))
        assertTrue(NotificationPolicy.withinWindow(at(day, "17:30"), false)) // Other notification kinds are unchanged.
    }

    @Test fun eveningRecoversAfterSecondPublicationAndRetriesAreBounded() {
        val day = "2026-12-30"
        assertTrue(PriceNotificationTiming.canRetry(at(day, "19:45"), false, 0, 0))
        assertTrue(PriceNotificationTiming.canRetry(at(day, "20:30"), false, 1, 0))
        assertFalse(PriceNotificationTiming.canRetry(at(day, "22:00"), false, 2, 0))
        assertFalse(PriceNotificationTiming.canRetry(at(day, "21:00"), false, 1, 0))
        assertFalse(PriceNotificationTiming.canRetry(at(day, "19:45"), false, 0, 2_701))
    }

    @Test fun regularTimeIsReanchoredAfterLateCompletionAndSkipsMarketHolidays() {
        val late = at("2026-12-30", "22:12")
        // TSE closes Dec 31–Jan 3; the next regular evening starts at 19:45, not 22:12.
        assertEquals(at("2027-01-04", "19:45"), PriceNotificationTiming.nextRun(late, false))
        assertEquals(at("2026-12-31", "08:30"), PriceNotificationTiming.nextRun(late, true))
        assertFalse(PriceNotificationTiming.withinWindow(at("2026-12-31", "19:45"), false))
    }

    @Test fun morningStillStartsAt0830AndCanRecoverOnFirstHolidayButNotPollEveryHoliday() {
        val firstHoliday = at("2026-12-31", "08:30")
        assertTrue(PriceNotificationTiming.withinWindow(firstHoliday, true))
        assertTrue(PriceNotificationTiming.mayFetch(firstHoliday, true))
        assertFalse(PriceNotificationTiming.mayFetch(at("2027-01-01", "08:30"), true))
        assertTrue(PriceNotificationTiming.canRetry(firstHoliday, true, 0, 0))
        assertTrue(PriceNotificationTiming.canRetry(firstHoliday.plusMinutes(10), true, 1, 0))
        assertFalse(PriceNotificationTiming.canRetry(firstHoliday.plusMinutes(45), true, 1, 0))
    }
}
