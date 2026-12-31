package com.kurogane.dividend.viewmodel

import android.content.SharedPreferences
import com.kurogane.dividend.data.PriceRefreshPolicy

/** Persisted attempt metadata; the ViewModel still owns request ordering and lifecycle gates. */
internal class MarketPriceRefreshJournal(private val preferences: SharedPreferences) {
    data class Attempt(val at: Long, val jstDate: String?, val status: String?)

    fun lastAttempt(): Attempt = Attempt(
        preferences.getLong(ATTEMPT_AT, preferences.getLong(RESPONSE_AT, 0L)),
        preferences.getString(ATTEMPT_JST_DATE, null) ?: preferences.getString(RESPONSE_JST_DATE, null),
        preferences.getString(STATUS, null)
    )

    // Receipt for the shared catalog response only; never a per-security quote timestamp.
    fun lastResponseAtForDisplay(): Long? = runCatching { preferences.getLong(RESPONSE_AT, 0L) }
        .getOrNull()?.takeIf { it > 0L }

    fun retryAfterAt(): Long = preferences.getLong(RETRY_AFTER_AT, 0L)
    fun lastAppliedRun(): String? = preferences.getString(APPLIED_RUN, null)
    fun lastCheckedRun(): String? = preferences.getString(CHECKED_RUN, lastAppliedRun())

    fun markRunning(at: Long) {
        preferences.edit().putAttempt(at, "running").apply()
    }

    fun markSuperseded() {
        preferences.edit().putString(STATUS, "superseded").apply()
    }

    /** Retain the existing atomic cache/attempt edit even for a partial response. */
    fun recordResponse(
        cacheEdit: SharedPreferences.Editor,
        at: Long,
        retryAfterAt: Long,
        error: Throwable?,
        checkedGeneration: String?,
        appliedAllTargets: Boolean
    ) {
        if (checkedGeneration != null) {
            cacheEdit.putString(CHECKED_RUN, checkedGeneration)
            if (appliedAllTargets) cacheEdit.putString(APPLIED_RUN, checkedGeneration)
        }
        cacheEdit
            .putLong(RESPONSE_AT, at)
            .putString(RESPONSE_JST_DATE, PriceRefreshPolicy.japanDate(at))
            .putAttempt(at, if (error == null) "ok" else "failed")
            .putLong(RETRY_AFTER_AT, retryAfterAt)
            .apply()
        if (error == null) preferences.edit().remove(ERROR).remove(RETRY_AFTER_AT).apply()
        else preferences.edit().putString(ERROR, error::class.java.simpleName).apply()
    }

    fun recordFailure(at: Long, retryAfterAt: Long, error: Throwable) {
        preferences.edit()
            .putAttempt(at, "failed")
            .putString(ERROR, error::class.java.simpleName)
            .putLong(RETRY_AFTER_AT, retryAfterAt)
            .apply()
    }

    private fun SharedPreferences.Editor.putAttempt(at: Long, status: String): SharedPreferences.Editor =
        putLong(ATTEMPT_AT, at)
            .putString(ATTEMPT_JST_DATE, PriceRefreshPolicy.japanDate(at))
            .putString(STATUS, status)

    companion object {
        private const val RESPONSE_AT = "last_price_fetch_at"
        private const val RESPONSE_JST_DATE = "last_price_fetch_jst_date"
        private const val ATTEMPT_AT = "last_price_fetch_attempt_at"
        private const val ATTEMPT_JST_DATE = "last_price_fetch_attempt_jst_date"
        private const val STATUS = "last_price_fetch_status"
        private const val RETRY_AFTER_AT = "last_price_fetch_retry_after_at"
        private const val ERROR = "last_price_fetch_error"
        private const val APPLIED_RUN = "applied_price_run_id"
        private const val CHECKED_RUN = "checked_price_run_id"
        private const val MAX_PRICE_RETRY_AFTER_SECONDS = 7L * 24L * 60L * 60L

        fun retryDeadline(retryAfterSeconds: Long?, now: () -> Long): Long =
            retryAfterSeconds?.coerceIn(1L, MAX_PRICE_RETRY_AFTER_SECONDS)
                ?.let { seconds -> now() + seconds * 1_000L } ?: 0L
    }
}
