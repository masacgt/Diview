package com.kurogane.dividend.data

import org.junit.Assert.*
import org.junit.Test

class DefaultWatchlistDataTest {
    @Test fun preservesInitialOrderAndMarketDefaults() {
        val stocks = defaultWatchlistStocks()
        val codes = "7203 2914 8306 8316 8411 8058 8031 8766 9432 9433 9434 1605 1928 1925 2503 2502 4502 4503 7751 7267 5108 5401 6301 6326 6501 6758 6752 6902 6981 4452 4063 8267 7974 8801 9020 AAPL"
        assertEquals(codes.split(" "), stocks.map { it.code })
        assertEquals(3.0, stocks.first().targetYield, 0.0)
        assertEquals("$", stocks.last().currency)
        assertEquals(200.0, stocks.last().targetPrice, 0.0)
        assertNotSame(stocks, defaultWatchlistStocks())
    }
}
