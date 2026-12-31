package com.kurogane.dividend.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Use existing per-symbol attempt dates. No new persisted keys or schema. */
internal object FinancialRolloverPolicy {
    fun year(now: Long): Int = Instant.ofEpochMilli(now).atZone(ZoneId.of("Asia/Tokyo")).year

    fun needsNewYearCheck(now: Long, cachedDate: String?, attemptedDate: String?): Boolean {
        val actualYear = year(now)
        val priorYear = cachedDate?.let { runCatching { LocalDate.parse(it).year }.getOrNull() } ?: return false
        val attemptedYear = attemptedDate?.let { runCatching { LocalDate.parse(it).year }.getOrNull() }
        return priorYear < actualYear && (attemptedYear == null || attemptedYear < actualYear)
    }
}
