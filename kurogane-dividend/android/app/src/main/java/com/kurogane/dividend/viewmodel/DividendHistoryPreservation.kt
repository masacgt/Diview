package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.CloudflareDividendEvent

/** A save/reset in the editor is scoped to its displayed years, not all history. */
internal fun mergeDividendHistoryOverrides(
    existing: List<DividendHistoryOverride>, editedYears: Set<Int>, edited: List<DividendHistoryOverride>
): List<DividendHistoryOverride> =
    (existing.filter { it.year !in editedYears } + edited.filter { it.year in editedYears })
        .distinctBy { it.year }.sortedBy { it.year }

internal fun authoritativeHistoryStatus(status: String?) = status == "available" || status == "empty"

internal fun mergeFetchedDividendEvents(
    existing: List<CloudflareDividendEvent>,
    incoming: List<CloudflareDividendEvent>,
    verifiedYears: Set<Int>,
    recentCutoff: java.time.LocalDate? = null
): List<CloudflareDividendEvent> {
    fun replaceable(date: java.time.LocalDate) = date.year in verifiedYears &&
        (recentCutoff == null || !date.isBefore(recentCutoff))
    val conflictingYears = incoming.groupBy { it.date }.filterValues { rows ->
        rows.map { it.amountPerShare }.distinct().size > 1
    }.keys.map { it.year }.toSet()
    val retained = existing.filterNot { replaceable(it.date) && it.date.year !in conflictingYears }
    val retainedDates = retained.map { it.date }.toSet()
    return (retained + incoming.filter { it.date.year !in conflictingYears && (replaceable(it.date) || it.date !in retainedDates) })
        .distinctBy { it.date to it.amountPerShare }.sortedBy { it.date }
}

/** Annual chart retries must be bounded without delaying current-year forecast
 * refreshes on explicit asset refresh or a newly available upstream result. */
internal fun dividendHistoryRetryDelayMillis(year: Int, currentYear: Int): Long =
    if (year == currentYear) 30_000L else 15 * 60_000L

/** Match existing price refresh safety bounds while honoring server cooldown. */
internal fun dividendHistoryRetryAfterAt(now: Long, retryAfterSeconds: Long?): Long? =
    retryAfterSeconds?.takeIf { it > 0L }?.let { seconds ->
        now + (seconds.coerceAtMost(7L * 24 * 60 * 60) * 1000).coerceAtMost(Long.MAX_VALUE - now)
    }
