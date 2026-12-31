package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.model.WatchlistStock
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchlistFilteringTest {
    @Test
    fun emptyQueryPreservesAllStocksAndTheirOrder() {
        val stocks = listOf(stock("7203", "Toyota", "jp"), stock("AAPL", "Apple", "us"))

        assertEquals(stocks, filterWatchlistStocks(stocks, "", "all", emptyMap()))
    }

    @Test
    fun searchMatchesCodeNameAndSectorWithoutCaseSensitivity() {
        val stocks = listOf(
            stock("toy1", "Other", sector = "Retail"),
            stock("7203", "Toyota", sector = "Automotive"),
            stock("abc", "Other", sector = "TECH")
        )

        assertEquals(listOf(stocks[0]), filterWatchlistStocks(stocks, "TOY1", "all", emptyMap()))
        assertEquals(listOf(stocks[1]), filterWatchlistStocks(stocks, "toyota", "all", emptyMap()))
        assertEquals(listOf(stocks[2]), filterWatchlistStocks(stocks, "tech", "all", emptyMap()))
    }

    @Test
    fun categoryFiltersKeepOnlyJapaneseOrUsStocks() {
        val stocks = listOf(stock("7203", "Toyota", "jp"), stock("AAPL", "Apple", "us"))

        assertEquals(listOf(stocks[0]), filterWatchlistStocks(stocks, "", "jp", emptyMap()))
        assertEquals(listOf(stocks[1]), filterWatchlistStocks(stocks, "", "us", emptyMap()))
    }

    @Test
    fun readyFilterUsesCachedYieldThenCalculatedYieldAndIncludesThreshold() {
        val cached = stock("cached", "Cached", dps = 1.0, price = 100.0, targetYield = 4.0)
        val calculated = stock("calculated", "Calculated", dps = 5.0, price = 100.0, targetYield = 5.0)
        val belowThreshold = stock("below", "Below", dps = 5.0, price = 100.0, targetYield = 5.01)
        val noPrice = stock("no-price", "No price", dps = 5.0, price = 0.0, targetYield = 0.1)
        val invalidDividend = stock("invalid", "Invalid", dps = Double.NaN, targetYield = 0.1)
        val stocks = listOf(cached, calculated, belowThreshold, noPrice, invalidDividend)

        assertEquals(
            listOf(cached, calculated),
            filterWatchlistStocks(stocks, "", "ready", mapOf(cached.code to 4.0))
        )
    }

    @Test
    fun savedOrderSkipsHiddenCodesAndAppendsNewStocksInSourceOrder() {
        val stocks = listOf(stock("A", "A"), stock("B", "B", "us"), stock("C", "C"), stock("D", "D"))
        val visible = filterWatchlistStocks(stocks, "", "jp", emptyMap())
        val order = listOf("B", "C", "removed")
        assertEquals(visible, applyWatchlistOrder(visible, null))
        assertEquals(listOf("C", "A", "D"), applyWatchlistOrder(visible, order).map { it.code })
        assertEquals(listOf("B", "C", "A", "D"), applyWatchlistOrder(stocks, order).map { it.code })
    }

    @Test
    fun unknownZeroAndInvalidTargetAreNotReadyAndAreDistinguishedFromKnownBelowTarget() {
        val unknown = stock("unknown", "Unknown", dps = 0.0, price = 100.0)
        val invalidTarget = stock("invalid-target", "Invalid target", targetYield = 0.0)
        val below = stock("below", "Below", dps = 1.0)
        val zero = unknown.copy(code = "zero", name = "Zero", isNoDividendConfirmed = true)
        val stocks = listOf(unknown, invalidTarget, below, zero)
        assertEquals(emptyList<WatchlistStock>(), filterWatchlistStocks(stocks, "", "ready", emptyMap()))
        assertEquals(true, watchlistHasUnknownReadiness(stocks, "unknown"))
        assertEquals(true, watchlistHasUnknownReadiness(stocks, "invalid"))
        assertEquals(false, watchlistHasUnknownReadiness(stocks, "below"))
        assertEquals(false, watchlistHasUnknownReadiness(stocks, "zero"))
    }

    private fun stock(
        code: String,
        name: String,
        category: String = "jp",
        sector: String = "Other",
        dps: Double = 4.0,
        price: Double = 100.0,
        targetYield: Double = 4.0
    ) = WatchlistStock(
        code = code,
        name = name,
        market = "Market",
        sector = sector,
        category = category,
        price = price,
        dps = dps,
        currentYield = 0.0,
        targetYield = targetYield,
        targetPrice = 0.0,
        dailyChange = "—",
        isPositive = true,
        payoutMonths = emptyList(),
        payoutTiming = "",
        desc = ""
    )
}
