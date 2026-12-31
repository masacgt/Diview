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

internal fun hasKnownWatchlistYield(stock: WatchlistStock): Boolean =
    stock.isNoDividendConfirmed ||
            (stock.dps.isFinite() && stock.dps > 0.0 && stock.price.isFinite() && stock.price > 0.0) ||
            stock.yfinanceYieldRate?.let { it.isFinite() && it in 0.0..100.0 } == true ||
            stock.irbankYieldRate?.let { it.isFinite() && it in 0.0..100.0 && stock.irbankYieldDps == stock.dps } == true

internal fun hasKnownReadiness(stock: WatchlistStock): Boolean =
    stock.targetYield.isFinite() && stock.targetYield > 0.0 && hasKnownWatchlistYield(stock)

internal fun watchlistIsReady(stock: WatchlistStock, currentYield: Double): Boolean =
    !stock.isNoDividendConfirmed && hasKnownReadiness(stock) && currentYield.isFinite() && currentYield >= stock.targetYield

internal fun watchlistHasUnknownReadiness(stocks: List<WatchlistStock>, query: String): Boolean =
    stocks.any { matchesWatchlistQuery(it, query) && !hasKnownReadiness(it) }
