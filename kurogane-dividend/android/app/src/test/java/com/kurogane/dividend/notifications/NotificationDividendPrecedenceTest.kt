package com.kurogane.dividend.notifications

import com.kurogane.dividend.data.CloudflareMarketQuote
import com.kurogane.dividend.data.CloudflarePriceCatalogSnapshot
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class NotificationDividendPrecedenceTest {
    private val date = LocalDate.of(2026, 10, 5)
    private val stock = WatchlistStock("7203", "Test", "", "", "jp", 1000.0,
        dps = 40.0, currentYield = 4.0, targetYield = 4.0, targetPrice = 1000.0,
        dailyChange = "", isPositive = true, payoutMonths = listOf(10), payoutTiming = "",
        desc = "", alertEnabled = true)
    private val holding = Holding("h", "7203", "Test", "", "", Category.JAPAN, 1000.0,
        shares = 100, acqPrice = 900.0, dps = 40.0, yieldRate = 4.0, yoc = 4.0,
        nextPayoutTiming = "", nextPayoutAmount = "", dividendMonths = listOf(10),
        dividendType = "", accountType = "NISA", dailyChange = "", isPositive = true)
    private val old = PriceAlertState("4.0:40.0", true, date.toString())
    private fun plan(holdings: List<Holding>, stocks: List<WatchlistStock> = listOf(stock),
        states: Map<String, PriceAlertState> = emptyMap(), priceDate: LocalDate = date,
        day: LocalDate = date) = NotificationPolicy.priceAlerts(stocks, holdings,
            mapOf("72030" to CachedNotificationPrice(1000.0, priceDate.toString())), states, day)

    @Test fun heldConfirmedZeroVetoesStalePositiveAndRetainsDedupMarker() {
        val zero = holding.copy(code = "7203.T", dps = 0.0, isNoDividendConfirmed = true)
        val blocked = plan(listOf(zero), states = mapOf("72030" to old))
        assertTrue(blocked.hits.isEmpty())
        assertTrue(blocked.eligibleCodes.isEmpty())
        assertEquals(old.copy(ready = false), blocked.states["7203"])
        assertTrue(NotificationPolicy.priceAlertCodes(listOf(stock), listOf(zero)).isEmpty())
        // A real resumed dividend can rearm on another day, but not twice today.
        assertTrue(plan(listOf(holding), states = blocked.states).hits.isEmpty())
        assertEquals(1, plan(listOf(holding), states = blocked.states,
            priceDate = date.plusDays(1), day = date.plusDays(1)).hits.size)
    }

    @Test fun unknownHoldingIsNotZeroAndFreshPriceDoesNotProveDps() {
        val unknown = holding.copy(dps = 0.0, isNoDividendConfirmed = false)
        for (value in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            for (priceDate in listOf(date, date.minusWeeks(2))) {
                val result = plan(listOf(unknown.copy(dps = value)), states = mapOf("7203" to old), priceDate = priceDate)
                assertTrue(result.hits.isEmpty())
                assertTrue(result.eligibleCodes.isEmpty())
                assertEquals(old, result.states["7203"])
            }
        }
        assertTrue(plan(listOf(holding), states = mapOf("7203" to old)).hits.isEmpty())
    }

    @Test fun explicitWatchlistZeroVetoesPositiveHoldingAndMalformedPositiveZeroFlag() {
        val zero = stock.copy(dps = 0.0, isNoDividendConfirmed = true)
        assertTrue(plan(listOf(holding), listOf(zero)).hits.isEmpty())
        assertTrue(plan(emptyList(), listOf(stock.copy(isNoDividendConfirmed = true))).hits.isEmpty())
        assertTrue(plan(listOf(holding.copy(isNoDividendConfirmed = true))).hits.isEmpty())
        assertTrue(NotificationPolicy.dividendHoldings(listOf(holding.copy(isNoDividendConfirmed = true)), date).isEmpty())
    }

    @Test fun watchOnlyLegacyPositiveAndHeldPositiveRemainEligible() {
        val watchOnly = plan(emptyList())
        assertEquals(4.0, watchOnly.hits.single().yield, 0.0)
        assertFalse(watchOnly.hits.single().held)
        val held = plan(listOf(holding.copy(dps = 50.0)))
        assertEquals(5.0, held.hits.single().yield, 0.0)
        assertTrue(held.hits.single().held)
        assertTrue(plan(emptyList(), priceDate = date.minusWeeks(2)).hits.isEmpty())
        // Non-held and unrelated positions must not hide the watch-only alert.
        assertEquals(1, plan(listOf(holding.copy(shares = 0, isNoDividendConfirmed = true),
            holding.copy(code = "8306", isNoDividendConfirmed = true),
            holding.copy(category = Category.US, isNoDividendConfirmed = true))).hits.size)
    }

    @Test fun normalizedDuplicatesCannotOverrideConfirmedZeroOrConflictingData() {
        val owned = holding.copy(code = "72030")
        val zero = holding.copy(code = "7203.T", dps = 0.0, isNoDividendConfirmed = true)
        for (rows in listOf(listOf(owned, zero), listOf(zero, owned),
                listOf(owned, holding.copy(dps = 41.0)), listOf(owned, holding.copy(dps = 0.0)))) {
            assertTrue(plan(rows).hits.isEmpty())
            assertTrue(NotificationPolicy.priceAlertCodes(listOf(stock), rows).isEmpty())
        }
        assertEquals(1, plan(listOf(owned, holding), listOf(stock, stock.copy(code = "7203.T"))).hits.size)
        assertTrue(plan(emptyList(), listOf(stock, stock.copy(code = "72030", isNoDividendConfirmed = true))).hits.isEmpty())
        assertTrue(plan(emptyList(), listOf(stock, stock.copy(code = "72030", dps = 50.0))).hits.isEmpty())
    }

    @Test fun blockedCodesDoNotRequestOrRetryMarketData() = runBlocking {
        var fetches = 0
        var saves = 0
        val refresh = PriceNotificationRefresh({ emptyMap() }, { _, _ -> fetches++; error("must not fetch") },
            { saves++; false })
        val codes = NotificationPolicy.priceAlertCodes(listOf(stock), listOf(holding.copy(dps = 0.0)))
        repeat(2) {
            val result = refresh.run(codes, date, true) { true }
            assertFalse(result.retry)
        }
        assertEquals(0, fetches)
        assertEquals(0, saves)
    }

    @Test fun existingRetryFetchesOnlyOtherEligibleCodeOncePerAttempt() = runBlocking {
        val other = stock.copy(code = "8306")
        val blocked = holding.copy(dps = 0.0, isNoDividendConfirmed = true)
        val codes = NotificationPolicy.priceAlertCodes(listOf(stock, other), listOf(blocked))
        assertEquals(listOf("8306"), codes)
        var fetches = 0
        var saves = 0
        var cache = emptyMap<String, CachedNotificationPrice>()
        val refresh = PriceNotificationRefresh({ cache }, { requested, expectedDate ->
            assertEquals(listOf("8306"), requested)
            assertEquals(date, expectedDate)
            if (++fetches == 1) throw IOException("synthetic transient failure")
            CloudflarePriceCatalogSnapshot(mapOf("8306" to CloudflareMarketQuote(1000.0, null,
                quoteDate = date.toString())), date.toString())
        }, { snapshot ->
            saves++
            cache = snapshot.quotes.mapValues { CachedNotificationPrice(it.value.price, it.value.quoteDate!!) }
            true
        })
        assertTrue(refresh.run(codes, date, true) { true }.retry)
        val recovered = refresh.run(codes, date, true) { true }
        assertFalse(recovered.retry)
        assertEquals(setOf("8306"), recovered.quotes.keys)
        assertFalse(refresh.run(codes, date, true) { true }.retry)
        assertEquals(2, fetches)
        assertEquals(1, saves)
    }
}
