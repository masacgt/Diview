package com.kurogane.dividend.notifications

import com.kurogane.dividend.data.CloudflareMarketQuote
import com.kurogane.dividend.data.CloudflarePriceCatalogSnapshot
import com.kurogane.dividend.data.MarketHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PriceNotificationRefreshTest {
    private val session = LocalDate.of(2026, 12, 30)
    private val previous = session.minusDays(1)
    private val stored = mutableMapOf("7203" to CachedNotificationPrice(2500.0, session.toString()),
        "8306" to CachedNotificationPrice(1500.0, previous.toString()))
    private var saves = 0
    private fun service(fetch: suspend (List<String>, LocalDate) -> CloudflarePriceCatalogSnapshot) =
        PriceNotificationRefresh({ stored.toMap() }, fetch, { result ->
            saves++
            result.quotes.forEach { (code, quote) ->
                stored[code] = CachedNotificationPrice(quote.price, quote.quoteDate!!)
            }
            true
        })

    @Test fun currentCacheAndEmptyTargetsNeverFetch() = runBlocking {
        val refresh = service { _, _ -> error("Not expected to fetch") }
        assertFalse(refresh.run(listOf("7203"), session, true) { true }.retry)
        assertFalse(refresh.run(emptyList(), session, true) { true }.retry)
        assertFalse(refresh.run(listOf("8306"), session, false) { true }.retry)
        assertEquals(0, saves)
    }

    @Test fun onlyMissingCodesAreFetchedAndPreviousPublicationIsNotUsedOrPersisted() = runBlocking {
        var requested = 0
        val refresh = service { codes, date ->
            requested++
            assertEquals(listOf("8306"), codes)
            assertEquals(session, date)
            CloudflarePriceCatalogSnapshot(
                mapOf("8306" to CloudflareMarketQuote(1600.0, null, quoteDate = previous.toString())),
                previous.toString(),
            )
        }
        val result = refresh.run(listOf("8306", "7203", "8306"), session, true) { true }
        assertEquals(1, requested)
        assertEquals(setOf("7203"), result.quotes.keys)
        assertTrue(result.retry)
        assertEquals(0, saves)
        assertEquals(1500.0, stored.getValue("8306").price, 0.0)
    }

    @Test fun successfulCodesPersistAcrossPartialFailureAndAreNotRetried() = runBlocking {
        var attempts = 0
        val refresh = service { codes, _ ->
            attempts++
            assertEquals(if (attempts == 1) listOf("8306", "9432") else listOf("9432"), codes)
            val validCode = codes.first()
            CloudflarePriceCatalogSnapshot(
                mapOf(validCode to CloudflareMarketQuote(2_000.0, null, quoteDate = session.toString())),
                session.toString(),
            )
        }
        val first = refresh.run(listOf("8306", "9432"), session, true) { true }
        assertTrue(first.retry)
        assertEquals(setOf("7203", "8306"), first.quotes.keys)
        val second = refresh.run(listOf("8306", "9432"), session, true) { true }
        assertFalse(second.retry)
        assertEquals(setOf("7203", "8306", "9432"), second.quotes.keys)
        assertEquals(2, saves)
    }

    @Test fun marketDateAloneIsNotEnoughWhenIndividualQuoteIsOld() = runBlocking {
        val refresh = service { _, _ ->
            CloudflarePriceCatalogSnapshot(
                mapOf("8306" to CloudflareMarketQuote(2_000.0, null, quoteDate = previous.toString()),
                    "9432" to CloudflareMarketQuote(180.0, null, quoteDate = session.toString())),
                session.toString(),
            )
        }
        assertTrue(refresh.run(listOf("8306"), session, true) { true }.retry)
        assertEquals(0, saves)
    }

    @Test fun failureKeepsCacheAndHonorsRetryClassification() = runBlocking {
        val throttled = service { _, _ -> throw MarketHttpException(429, 120L) }
            .run(listOf("8306"), session, true) { true }
        assertTrue(throttled.retry)
        assertEquals(120L, throttled.retryAfterSeconds)
        assertEquals(setOf("7203"), throttled.quotes.keys)
        assertFalse(service { _, _ -> throw MarketHttpException(403) }
            .run(listOf("8306"), session, true) { true }.retry)
        assertEquals(0, saves)
    }

    @Test fun disabledDuringFetchDoesNotSaveOrRetry() = runBlocking {
        var allowed = true
        val refresh = service { _, _ ->
            allowed = false
            CloudflarePriceCatalogSnapshot(
                mapOf("8306" to CloudflareMarketQuote(2_000.0, null, quoteDate = session.toString())),
                session.toString(),
            )
        }
        assertFalse(refresh.run(listOf("8306"), session, true) { allowed }.retry)
        assertEquals(0, saves)
    }

    @Test fun cancellationIsNotConvertedToRetry() = runBlocking {
        val refresh = service { _, _ -> throw CancellationException("stop") }
        try {
            refresh.run(listOf("8306"), session, true) { true }
            fail("Expected cancellation")
        } catch (_: CancellationException) {}
        assertEquals(0, saves)
    }
}
