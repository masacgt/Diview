package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.WatchlistStock

internal fun filterWatchlistStocks(
    stocks: List<WatchlistStock>,
    query: String,
    filter: String,
    currentYields: Map<String, Double>
): List<WatchlistStock> = stocks.filter { stock ->
    val currentYield = currentYields[stock.code]
        ?: PortfolioMath.yieldPercent(stock.dps, stock.price)
    val queryMatches = matchesWatchlistQuery(stock, query)
    val categoryMatches = when (filter) {
        "jp" -> stock.category == "jp"
        "us" -> stock.category == "us"
        "ready" -> watchlistIsReady(stock, currentYield)
        else -> true
    }
    categoryMatches && queryMatches
}

private fun matchesWatchlistQuery(stock: WatchlistStock, query: String): Boolean =
    query.isEmpty() || stock.code.contains(query, ignoreCase = true) ||
        stock.name.contains(query, ignoreCase = true) || stock.sector.contains(query, ignoreCase = true)

internal fun hasKnownWatchlistYield(stock: WatchlistStock): Boolean = when {
    stock.isNoDividendConfirmed -> true
    stock.dps.isFinite() && stock.dps > 0.0 && stock.price.isFinite() && stock.price > 0.0 ->
        PortfolioMath.validMoney(stock.dps) && PortfolioMath.validMoney(stock.price) &&
            (stock.dps / stock.price * 100.0).isFinite()
    else -> (stock.yfinanceYieldRate?.takeIf { it.isFinite() && it in 0.0..100.0 }
        ?: stock.irbankYieldRate?.takeIf { it.isFinite() && it in 0.0..100.0 && stock.irbankYieldDps == stock.dps })
        ?.let { it > 0.0 } == true
}

internal fun hasKnownReadiness(stock: WatchlistStock): Boolean =
    stock.targetYield.isFinite() && stock.targetYield > 0.0 && hasKnownWatchlistYield(stock)

internal fun watchlistIsReady(stock: WatchlistStock, currentYield: Double): Boolean =
    !stock.isNoDividendConfirmed && hasKnownReadiness(stock) && currentYield.isFinite() && currentYield >= stock.targetYield

internal fun watchlistHasUnknownReadiness(stocks: List<WatchlistStock>, query: String, reviewCodes: Set<String> = emptySet()): Boolean =
    stocks.any { matchesWatchlistQuery(it, query) &&
        (!hasKnownReadiness(it) || com.kurogane.dividend.data.normalizeJapaneseSecurityCode(it.code) in reviewCodes) }

internal fun hasWatchlistPrice(stock: WatchlistStock): Boolean = PortfolioMath.validMoney(stock.price) && stock.price > 0.0

internal fun hasWatchlistDps(stock: WatchlistStock): Boolean =
    stock.isNoDividendConfirmed || (PortfolioMath.validMoney(stock.dps) && stock.dps > 0.0)

internal fun canCompareWatchlistTargetPrice(stock: WatchlistStock, requiresReview: Boolean): Boolean =
    !requiresReview && hasWatchlistPrice(stock) && PortfolioMath.validMoney(stock.targetPrice) && stock.targetPrice > 0.0

internal data class WatchlistKnownValues(val yieldRate: Double?, val investment: Double?, val dividend: Double?)

internal fun watchlistKnownValues(stock: WatchlistStock, requiresReview: Boolean): WatchlistKnownValues {
    if (requiresReview) return WatchlistKnownValues(null, null, null)
    val shares = if (stock.category == "us") 1 else 100
    val factor = stock.currencyFactor.takeIf { it.isFinite() && it > 0.0 }
    return WatchlistKnownValues(
        yieldRate = if (stock.isNoDividendConfirmed) 0.0 else stock.liveYield.takeIf {
            hasKnownWatchlistYield(stock) && it.isFinite() && it >= 0.0
        },
        investment = if (hasWatchlistPrice(stock)) factor?.let { stock.price * shares * it }?.takeIf { it.isFinite() } else null,
        dividend = if (stock.isNoDividendConfirmed) 0.0 else if (hasWatchlistDps(stock)) {
            factor?.let { stock.dps * shares * it }?.takeIf { it.isFinite() }
        } else null
    )
}

internal class WatchlistKnownAggregate {
    var yieldCount = 0; private set
    var investmentCount = 0; private set
    var dividendCount = 0; private set
    private var yieldSum = 0.0
    private var investmentSum = 0.0
    private var dividendSum = 0.0
    val averageYield: Double? get() = if (yieldCount > 0) (yieldSum / yieldCount).takeIf { it.isFinite() } else null
    val totalInvestment: Double? get() = investmentSum.takeIf { investmentCount > 0 && it.isFinite() }
    val totalDividend: Double? get() = dividendSum.takeIf { dividendCount > 0 && it.isFinite() }
    fun add(values: WatchlistKnownValues) {
        values.yieldRate?.let { yieldSum += it; yieldCount++ }
        values.investment?.let { investmentSum += it; investmentCount++ }
        values.dividend?.let { dividendSum += it; dividendCount++ }
    }
}
