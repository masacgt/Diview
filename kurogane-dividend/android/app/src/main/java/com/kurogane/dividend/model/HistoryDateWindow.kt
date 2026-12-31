package com.kurogane.dividend.model

import com.kurogane.dividend.notifications.TseTradingCalendar
import java.time.YearMonth
import java.time.ZonedDateTime

/** A null manual selection follows the current calendar year; explicit valid choices stay. */
internal fun selectedHistoryYear(manualYear: Int?, visibleYears: List<Int>, defaultYear: Int): Int? =
    manualYear?.takeIf { it in visibleYears }
        ?: defaultYear.takeIf { it in visibleYears }
        ?: visibleYears.lastOrNull()

/** Reference valuations use completed month ends, never a prior month's quote under a new label. */
internal fun completedReferenceMonths(now: ZonedDateTime): List<YearMonth> {
    val session = TseTradingCalendar.latestCompletedSessionDate(now)
    var next = session.plusDays(1)
    while (!TseTradingCalendar.isTradingSession(next)) next = next.plusDays(1)
    val completed = YearMonth.from(session).let {
        if (YearMonth.from(next) == it) it.minusMonths(1) else it
    }
    return (11 downTo 0).map { completed.minusMonths(it.toLong()) }
}
