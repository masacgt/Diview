package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.data.defaultWatchlistStocks
import com.kurogane.dividend.model.HoldingAllocation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class PortfolioEditingTest {
    @Test fun editGuardAndDuplicateRestoreDoNotQueueWrites() {
        val stock = defaultWatchlistStocks().last()
        val stocks = MutableStateFlow(listOf(stock))
        var enabled = false
        var saves = 0
        val editor = WatchlistEditor(stocks, { enabled }, { null }, { saves++ }, {})
        editor.updateTargetYield(stock.code, 0.05)
        assertNull(editor.removeWatchlistStock(stock.code))
        assertEquals(listOf(stock), stocks.value)
        assertEquals(0, saves)
        enabled = true
        assertEquals(stock, editor.removeWatchlistStock(stock.code.lowercase()))
        assertTrue(stocks.value.isEmpty())
        assertTrue(editor.restoreWatchlistStock(stock))
        assertFalse(editor.restoreWatchlistStock(stock.copy(code = stock.code.lowercase())))
        assertEquals(listOf(stock), stocks.value)
        assertEquals(2, saves)
    }

    @Test fun allocationPreservesCachedPriceAndSupportsReplaceAndAppend() {
        val allocator = HoldingAllocator(::defaultWatchlistStocks, { mapOf("7203" to 3210.0) })
        val rows = listOf(HoldingAllocation(10, 100.0, "NISA"))
        val first = requireNotNull(allocator.allocate("7203", rows, null, emptyList(), false))
        assertEquals(3210.0, first.price, 0.0)
        assertEquals(20, allocator.allocate("7203", rows, null, listOf(first), false)?.shares)
        assertEquals(10, allocator.allocate("7203", rows, null, listOf(first), true)?.shares)
        assertNull(allocator.allocate("7203", emptyList(), null, listOf(first), true))
    }
}
