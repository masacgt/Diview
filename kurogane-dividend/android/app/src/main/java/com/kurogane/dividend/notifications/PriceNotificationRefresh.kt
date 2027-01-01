package com.kurogane.dividend.notifications

import com.kurogane.dividend.data.CloudflarePriceCatalogSnapshot
import com.kurogane.dividend.data.MarketHttpException
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.time.LocalDate

/** Read only the missing alert quotes, and never use a prior close for this checkpoint. */
internal class PriceNotificationRefresh(
    private val readCache: () -> Map<String, CachedNotificationPrice>,
    private val fetch: suspend (List<String>, LocalDate) -> CloudflarePriceCatalogSnapshot,
    private val save: (CloudflarePriceCatalogSnapshot) -> Boolean,
) {
    data class Outcome(
        val quotes: Map<String, CachedNotificationPrice>,
        val retry: Boolean = false,
        val retryAfterSeconds: Long = 0,
        val diagnosticResult: NotificationCheckResult = NotificationCheckResult.DATA_CHECKED,
    )

    suspend fun run(
        codes: List<String>,
        sessionDate: LocalDate,
        mayFetch: Boolean,
        canContinue: () -> Boolean,
    ): Outcome {
        val requestedDate = sessionDate.toString()
        fun currentQuotes() = readCache().filterValues { it.quoteDate == requestedDate }

        val original = currentQuotes()
        val missing = codes.distinct().filterNot(original::containsKey)
        if (missing.isEmpty()) return Outcome(original)
        if (!mayFetch || !canContinue()) return Outcome(original, diagnosticResult = NotificationCheckResult.DATA_PARTIAL)

        val snapshot = try {
            fetch(missing, sessionDate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            val http = error as? MarketHttpException
            val retryable = http == null || http.status == 408 || http.status == 425 ||
                http.status == 429 || http.status in 500..599
            return Outcome(currentQuotes(), retryable, http?.retryAfterSeconds ?: 0, NotificationCheckResult.FAILED)
        }
        if (!canContinue()) return Outcome(currentQuotes(), diagnosticResult = NotificationCheckResult.NOT_AVAILABLE)
        if (snapshot.marketDataDate != requestedDate) {
            return Outcome(currentQuotes(), retry = true, retryAfterSeconds = snapshot.retryAfterSeconds ?: 0,
                diagnosticResult = NotificationCheckResult.WAITING_FOR_DATA)
        }

        val freshlyPublished = snapshot.quotes.filter { (code, quote) ->
            code in missing && quote.quoteDate == requestedDate
        }
        if (freshlyPublished.isNotEmpty() && !save(snapshot.copy(quotes = freshlyPublished))) {
            return Outcome(currentQuotes(), retry = true, diagnosticResult = NotificationCheckResult.FAILED)
        }
        val current = currentQuotes()
        val incomplete = missing.any { it !in current }
        return Outcome(current, incomplete, snapshot.retryAfterSeconds ?: 0,
            if (incomplete) NotificationCheckResult.DATA_PARTIAL else NotificationCheckResult.DATA_CHECKED)
    }
}
