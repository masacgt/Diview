package com.kurogane.dividend.notifications

import com.kurogane.dividend.time.JapanMarketDate
import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.WatchlistStock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.ZoneId

enum class NotificationKind { PRICE, DIVIDEND, DIVIDEND_CHANGE }

data class NotificationSettings(
    val priceEnabled: Boolean = false,
    val dividendEnabled: Boolean = false,
    val revision: Long = 0L,
    val dividendChangeEnabled: Boolean = false
) {
    fun enabled(kind: NotificationKind): Boolean = when (kind) {
        NotificationKind.PRICE -> priceEnabled
        NotificationKind.DIVIDEND -> dividendEnabled
        NotificationKind.DIVIDEND_CHANGE -> dividendChangeEnabled
    }
}

data class DividendChangeEvent(
    val code: String,
    val name: String,
    val fiscalYear: Int,
    val previousDps: Double,
    val currentDps: Double,
    val deliverAtMillis: Long = 0L
) {
    val isIncrease: Boolean get() = currentDps > previousDps
}

data class PriceAlertState(
    val signature: String,
    val ready: Boolean,
    val notifiedDate: String? = null
)

data class PriceAlertHit(
    val stock: WatchlistStock,
    val price: Double,
    val yield: Double,
    val held: Boolean = false,
    val sourceLabel: String? = null,
    val processedBy: String? = null
)
data class PriceAlertPlan(
    val hits: List<PriceAlertHit>,
    val states: Map<String, PriceAlertState>,
    val eligibleCodes: Set<String>
)

data class PendingPriceAlert(
    val code: String,
    val name: String,
    val currency: String,
    val price: Double,
    val yield: Double,
    val targetYield: Double,
    val held: Boolean,
    val deliverAtMillis: Long,
    val sourceLabel: String? = null,
    val processedBy: String? = null
)

data class DividendRightsEvent(
    val id: String,
    val code: String,
    val name: String,
    val exDividendDate: LocalDate,
    val finalRightsDate: LocalDate?,
    val recordDate: LocalDate
)

data class PendingDividendRightsEvent(
    val event: DividendRightsEvent,
    val deliverAtMillis: Long
)

/** Notification decisions use fetched quotes, never the watchlist's cached currentYield. */
object NotificationPolicy {
    val japanZone: ZoneId = JapanMarketDate.zone
    val morning: LocalTime = LocalTime.of(8, 30)
    val evening: LocalTime = LocalTime.of(17, 30)

    fun nextDelay(now: ZonedDateTime, time: LocalTime): Duration {
        val japanNow = now.withZoneSameInstant(japanZone)
        var next = japanNow.toLocalDate().atTime(time).atZone(japanZone)
        if (!next.isAfter(japanNow)) next = next.plusDays(1)
        return Duration.between(japanNow, next)
    }

    /** Re-anchor a delayed periodic delivery to its own next JST checkpoint. */
    internal fun nextCheckpoint(now: ZonedDateTime, isMorning: Boolean): ZonedDateTime {
        val japanNow = now.withZoneSameInstant(japanZone)
        return japanNow.plus(nextDelay(japanNow, if (isMorning) morning else evening))
    }

    /** The next notification checkpoint, strictly after the moment an event was detected. */
    fun nextDeliveryAt(now: ZonedDateTime): ZonedDateTime {
        val japanNow = now.withZoneSameInstant(japanZone)
        listOf(morning, evening).forEach { time ->
            val candidate = japanNow.toLocalDate().atTime(time).atZone(japanZone)
            if (candidate.isAfter(japanNow)) return candidate
        }
        return japanNow.toLocalDate().plusDays(1).atTime(morning).atZone(japanZone)
    }

    /** A delayed background job must not wake the user overnight. */
    fun withinWindow(now: ZonedDateTime, isMorning: Boolean): Boolean {
        val time = now.withZoneSameInstant(japanZone).toLocalTime()
        return if (isMorning) time >= morning && time < morning.plusHours(1)
        else time >= evening && time < evening.plusHours(1)
    }

    fun priceAlerts(
        stocks: List<WatchlistStock>,
        quotes: Map<String, CachedNotificationPrice>,
        previous: Map<String, PriceAlertState>,
        date: LocalDate
    ): PriceAlertPlan = priceAlerts(stocks, emptyList(), quotes, previous, date)

    /** Holdings reuse the matching watchlist stock's target yield. */
    fun priceAlerts(
        stocks: List<WatchlistStock>,
        holdings: List<Holding>,
        quotes: Map<String, CachedNotificationPrice>,
        previous: Map<String, PriceAlertState>
    ): PriceAlertPlan = priceAlerts(stocks, holdings, quotes, previous, ZonedDateTime.now(japanZone))

    fun priceAlerts(
        stocks: List<WatchlistStock>,
        holdings: List<Holding>,
        quotes: Map<String, CachedNotificationPrice>,
        previous: Map<String, PriceAlertState>,
        now: ZonedDateTime
    ): PriceAlertPlan {
        val japanNow = now.withZoneSameInstant(japanZone)
        return priceAlerts(
            stocks,
            holdings,
            quotes,
            previous,
            japanNow.toLocalDate(),
            TseTradingCalendar.latestCompletedSessionDate(japanNow)
        )
    }

    fun priceAlerts(
        stocks: List<WatchlistStock>,
        holdings: List<Holding>,
        quotes: Map<String, CachedNotificationPrice>,
        previous: Map<String, PriceAlertState>,
        date: LocalDate
    ): PriceAlertPlan = priceAlerts(stocks, holdings, quotes, previous, date, date)

    private fun priceAlerts(
        stocks: List<WatchlistStock>,
        holdings: List<Holding>,
        quotes: Map<String, CachedNotificationPrice>,
        previous: Map<String, PriceAlertState>,
        notificationDate: LocalDate,
        completedSessionDate: LocalDate
    ): PriceAlertPlan {
        val hits = mutableListOf<PriceAlertHit>()
        val next = mutableMapOf<String, PriceAlertState>()
        val normalizedQuotes = quotes.entries
            .sortedBy { it.key == normalizeJapaneseSecurityCode(it.key) }
            .associate { normalizeJapaneseSecurityCode(it.key) to it.value }
        val normalizedPrevious = previous.entries
            .sortedBy { it.key == normalizeJapaneseSecurityCode(it.key) }
            .associate { normalizeJapaneseSecurityCode(it.key) to it.value }
        val eligibleCodes = mutableSetOf<String>()
        val currentDate = notificationDate.toString()
        val selection = priceAlertCandidates(stocks, holdings)
        // Missing/conflicting dividend data cannot re-arm an already sent alert.
        // Confirmed zero clears readiness but retains the same-day delivery marker.
        selection.blocked.forEach { (code, confirmedZero) ->
            normalizedPrevious[code]?.let { old ->
                next[code] = if (confirmedZero) old.copy(ready = false) else old
            }
        }
        selection.candidates.forEach { (code, stock, holding) ->
            val old = normalizedPrevious[code]
            val freshQuote = normalizedQuotes[code]
                ?.takeIf { TseTradingCalendar.isFreshQuote(it.quoteDate, completedSessionDate) }
            val price = freshQuote?.price
            if (price == null || !PortfolioMath.validMoney(price) || price <= 0) {
                if (old != null) next[code] = old
                return@forEach
            }
            eligibleCodes += code
            val signature = "${stock.targetYield}:${stock.dps}"
            val yield = PortfolioMath.yieldPercent(stock.dps, price)
            val ready = yield >= stock.targetYield
            val newlyReady = ready && (old?.ready != true || old.signature != signature)
            if (newlyReady && old?.notifiedDate == currentDate) {
                next[code] = old
                return@forEach
            }
            if (newlyReady) {
                hits += PriceAlertHit(
                    stock, price, yield,
                    held = holding != null,
                    sourceLabel = freshQuote?.sourceLabel,
                    processedBy = freshQuote?.processedBy
                )
            }
            next[code] = PriceAlertState(signature, ready, old?.notifiedDate)
        }
        return PriceAlertPlan(hits, next, eligibleCodes)
    }

    internal fun priceAlertCodes(stocks: List<WatchlistStock>, holdings: List<Holding>): List<String> =
        priceAlertCandidates(stocks, holdings).candidates.map { it.first }

    private data class PriceAlertSelection(
        val candidates: List<Triple<String, WatchlistStock, Holding?>>,
        val blocked: Map<String, Boolean> // true only when an explicit no-dividend marker is present
    )

    private fun priceAlertCandidates(stocks: List<WatchlistStock>, holdings: List<Holding>): PriceAlertSelection {
        val heldByCode = holdings.filter { it.shares > 0 && it.category == Category.JAPAN }
            .groupBy { normalizeJapaneseSecurityCode(it.code) }
        val blocked = mutableMapOf<String, Boolean>()
        val candidates = stocks.groupBy { normalizeJapaneseSecurityCode(it.code) }.mapNotNull { (code, rows) ->
            val configuredStock = rows.first()
            if (!configuredStock.category.equals("jp", ignoreCase = true) || !configuredStock.alertEnabled ||
                !PortfolioMath.validCode(code) || !configuredStock.targetYield.isFinite() ||
                configuredStock.targetYield !in 0.1..100.0) return@mapNotNull null
            val domesticRows = rows.filter { it.category.equals("jp", ignoreCase = true) }
            val owned = heldByCode[code].orEmpty()
            val confirmedZero = owned.any { it.isNoDividendConfirmed } || domesticRows.any { it.isNoDividendConfirmed }
            // The notification price endpoint supplies a close date, not a dated DPS.
            // Never use that price to certify a stale watchlist dividend, and never
            // let a positive cached amount override an explicit no-dividend marker.
            if (confirmedZero) {
                blocked[code] = true
                return@mapNotNull null
            }
            fun positive(value: Double) = PortfolioMath.validMoney(value) && value > 0.0
            val holding = owned.firstOrNull()
            val stock = if (holding != null) {
                // Holding is the existing preferred source (including manual edits).
                // An unknown or inconsistent duplicate cannot justify fallback to DPS
                // from an undated watchlist. Wait for the normal refresh instead.
                if (owned.any { !positive(it.dps) || it.dps != holding.dps || it.currency != holding.currency } ||
                    !PortfolioMath.hasValidMoneyBasis(Category.JAPAN, holding.currency)) {
                    blocked[code] = false
                    return@mapNotNull null
                }
                configuredStock.copy(dps = holding.dps, name = holding.name, currency = holding.currency)
            } else {
                // Preserve the legacy watch-only path, but not conflicting duplicate observations.
                if (domesticRows.any { !positive(it.dps) || it.dps != configuredStock.dps || it.currency != configuredStock.currency } ||
                    !PortfolioMath.hasValidMoneyBasis(Category.JAPAN, configuredStock.currency)) {
                    blocked[code] = false
                    return@mapNotNull null
                }
                configuredStock
            }
            Triple(code, stock, holding)
        }
        return PriceAlertSelection(candidates, blocked)
    }

    fun dividendHoldings(holdings: List<Holding>, date: LocalDate): List<Holding> = holdings.filter {
        it.shares > 0 && !it.isNoDividendConfirmed && PortfolioMath.validMoney(it.dps) && it.dps > 0 && date.monthValue in it.dividendMonths
    }.distinctBy { PortfolioMath.normalizeCode(it.code) }
}
