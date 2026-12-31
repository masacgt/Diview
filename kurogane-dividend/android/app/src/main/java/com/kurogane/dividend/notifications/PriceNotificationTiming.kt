package com.kurogane.dividend.notifications

import java.time.LocalTime
import java.time.ZonedDateTime

/** End-of-day quotes normally publish after the 18:37 JST collection begins. */
internal object PriceNotificationTiming {
    val evening = LocalTime.of(19, 45)
    private val eveningCutoff = LocalTime.of(22, 30)
    const val MAX_RETRIES = 2

    private fun start(morning: Boolean): LocalTime = if (morning) NotificationPolicy.morning else evening

    fun withinWindow(now: ZonedDateTime, morning: Boolean): Boolean {
        val japan = now.withZoneSameInstant(NotificationPolicy.japanZone)
        if (morning) return NotificationPolicy.withinWindow(japan, true)
        return TseTradingCalendar.isTradingSession(japan.toLocalDate()) &&
            japan.toLocalTime() >= evening && japan.toLocalTime() < eveningCutoff
    }

    /**
     * The first morning after a trading day also recovers Friday closes on Saturday.
     * On further closed days, already cached closes remain usable without another poll.
     */
    fun mayFetch(now: ZonedDateTime, morning: Boolean): Boolean {
        val date = now.withZoneSameInstant(NotificationPolicy.japanZone).toLocalDate()
        return withinWindow(now, morning) &&
            (TseTradingCalendar.isTradingSession(date) || (morning && TseTradingCalendar.isTradingSession(date.minusDays(1))))
    }

    fun nextRun(now: ZonedDateTime, morning: Boolean): ZonedDateTime {
        val japan = now.withZoneSameInstant(NotificationPolicy.japanZone)
        var next = japan.toLocalDate().atTime(start(morning)).atZone(japan.zone)
        if (!next.isAfter(japan)) next = next.plusDays(1)
        while (!morning && !TseTradingCalendar.isTradingSession(next.toLocalDate())) next = next.plusDays(1)
        return next
    }

    // Typical evening attempts: 19:45, 20:30, then 22:00 after the 21:17 recovery run.
    fun backoffMinutes(morning: Boolean): Long = if (morning) 10 else 45

    fun canRetry(now: ZonedDateTime, morning: Boolean, runAttemptCount: Int, retryAfterSeconds: Long): Boolean {
        if (runAttemptCount !in 0 until MAX_RETRIES) return false
        val delayMinutes = backoffMinutes(morning) * (1L shl runAttemptCount)
        return retryAfterSeconds <= delayMinutes * 60 &&
            withinWindow(now, morning) && withinWindow(now.plusMinutes(delayMinutes), morning)
    }
}
