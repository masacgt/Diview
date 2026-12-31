package com.kurogane.dividend.notifications

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.DayOfWeek

class TseTradingCalendarTest {
    @Test fun threeYearModeledCalendarAndJan2030RolloverAreDeterministicAcrossTimeZones() {
        // Modeled XTKS weekday closures from the 2026-12 calendar fixture.
        // Not a guarantee against a later official schedule change.
        val closed = """
            2027-01-01 2027-01-11 2027-02-11 2027-02-23 2027-03-22 2027-04-29
            2027-05-03 2027-05-04 2027-05-05 2027-07-19 2027-08-11 2027-09-20
            2027-09-23 2027-10-11 2027-11-03 2027-11-23 2027-12-31
            2028-01-03 2028-01-10 2028-02-11 2028-02-23 2028-03-20 2028-05-03
            2028-05-04 2028-05-05 2028-07-17 2028-08-11 2028-09-18 2028-09-22
            2028-10-09 2028-11-03 2028-11-23
            2029-01-01 2029-01-02 2029-01-03 2029-01-08 2029-02-12 2029-02-23
            2029-03-20 2029-04-30 2029-05-03 2029-05-04 2029-07-16 2029-09-17
            2029-09-24 2029-10-08 2029-11-23 2029-12-31
            2030-01-01 2030-01-02 2030-01-03
        """.trim().split(Regex("\\s+")).toSet()
        val tokyo = ZoneId.of("Asia/Tokyo")
        val eastern = ZoneId.of("America/New_York")
        var date = LocalDate.parse("2027-01-01")
        var lastCompleted = LocalDate.parse("2026-12-30")
        var days = 0
        while (date <= LocalDate.parse("2030-01-10")) {
            val before = date.atTime(15, 59).atZone(tokyo)
            val after = before.plusMinutes(1)
            assertEquals("before close $date", lastCompleted, TseTradingCalendar.latestCompletedSessionDate(before))
            val modeledOpen = date.dayOfWeek !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) && date.toString() !in closed
            assertEquals("trading day $date", modeledOpen, TseTradingCalendar.isTradingSession(date))
            if (modeledOpen) lastCompleted = date
            assertEquals("after close $date", lastCompleted, TseTradingCalendar.latestCompletedSessionDate(after))
            assertEquals("same instant in US Eastern $date", lastCompleted,
                TseTradingCalendar.latestCompletedSessionDate(after.withZoneSameInstant(eastern)))
            date = date.plusDays(1)
            days++
        }
        assertEquals(1106, days)
    }

    @Test fun latestCompletedSessionWaitsUntilDailyClose() {
        val beforeClose = ZonedDateTime.parse("2026-11-19T15:59:00+09:00[Asia/Tokyo]")
        val afterClose = ZonedDateTime.parse("2026-11-19T16:00:00+09:00[Asia/Tokyo]")

        assertEquals(LocalDate.parse("2026-11-18"), TseTradingCalendar.latestCompletedSessionDate(beforeClose))
        assertEquals(LocalDate.parse("2026-11-19"), TseTradingCalendar.latestCompletedSessionDate(afterClose))
    }

    @Test fun latestCompletedSessionSkipsWeekendsAndPublicHolidays() {
        val saturday = ZonedDateTime.parse("2026-11-21T18:00:00+09:00[Asia/Tokyo]")
        val holidayTuesday = ZonedDateTime.parse("2026-11-24T15:00:00+09:00[Asia/Tokyo]")

        assertEquals(LocalDate.parse("2026-11-20"), TseTradingCalendar.latestCompletedSessionDate(saturday))
        assertEquals(LocalDate.parse("2026-11-20"), TseTradingCalendar.latestCompletedSessionDate(holidayTuesday))
    }

    @Test fun latestCompletedSessionUsesJapanLocalTime() {
        val utc = ZonedDateTime.parse("2026-11-19T07:01:00Z")

        assertEquals(LocalDate.parse("2026-11-19"), TseTradingCalendar.latestCompletedSessionDate(utc))
    }
}
