package com.kurogane.dividend.data

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Foreground checks are event-driven; do not turn the failure cooldown into a polling timer. */
internal class ForegroundPriceRefreshPolicy {
    private var lastCheckElapsed: Long? = null
    private var lastCheckDate: String? = null
    private var retryAfterElapsed = 0L

    fun shouldCheck(now: Long, elapsed: Long, regularDue: Boolean): Boolean {
        val previousDate = lastCheckDate
        val date = PriceRefreshPolicy.japanDate(now)
        if (previousDate != null && date < previousDate) return false
        if (elapsed < retryAfterElapsed) return false
        val age = lastCheckElapsed?.let { elapsed - it } ?: Long.MAX_VALUE
        // Regular work has its own persisted daily/retry gate. Only generation probes
        // need the in-process coalescing window.
        return regularDue || previousDate != date || age >= PROBE_INTERVAL_MILLIS
    }

    fun recordCheck(now: Long, elapsed: Long) {
        lastCheckElapsed = elapsed
        lastCheckDate = PriceRefreshPolicy.japanDate(now)
    }

    fun recordRetryAfter(elapsed: Long, seconds: Long?) {
        if (seconds != null && seconds > 0) {
            retryAfterElapsed = maxOf(retryAfterElapsed, elapsed + seconds.coerceAtMost(7L * 24 * 60 * 60) * 1000)
        }
    }

    companion object {
        const val PROBE_INTERVAL_MILLIS = 15 * 60 * 1000L
        private const val DAILY_INTERVAL_MILLIS = 12 * 60 * 60 * 1000L
        private val JST = ZoneId.of("Asia/Tokyo")

        /** Midnight, or one additional wake once yesterday's successful cache ages to 12h. */
        fun nextCheckAt(now: Long, attemptedAt: Long, attemptedDate: String?, status: String?): Long {
            val today = Instant.ofEpochMilli(now).atZone(JST).toLocalDate()
            val midnight = today.plusDays(1).atStartOfDay(JST).toInstant().toEpochMilli()
            if (MarketFetchPolicy.isUnsuccessfulStatus(status)) return midnight
            if (attemptedDate == today.toString()) return midnight
            val eligibility = if (attemptedAt > 0L) {
                attemptedAt + DAILY_INTERVAL_MILLIS
            } else if (attemptedDate == today.minusDays(1).toString()) {
                today.atTime(LocalTime.NOON).atZone(JST).toInstant().toEpochMilli()
            } else return midnight
            return if (eligibility > now && eligibility < midnight) eligibility else midnight
        }
    }
}
