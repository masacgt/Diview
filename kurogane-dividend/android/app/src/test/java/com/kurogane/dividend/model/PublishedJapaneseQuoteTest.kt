package com.kurogane.dividend.model

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class PublishedJapaneseQuoteTest {
    @Test fun changeAndPercentAreFromTheSameRawClosePair() {
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val recorded = PublishedJapaneseQuote.from("7203.T", "2026-12-15", 3429.0, 3450.0, "JPY")!!
            assertEquals("7203", recorded.code)
            assertEquals("−21 (-0.61%)", recorded.movement())
            assertFalse(recorded.isPositive)
            assertEquals("+21 (+0.61%)",
                PublishedJapaneseQuote.from("7203", "2026-12-16", 3450.0, 3429.0, "JPY")?.movement())
        } finally {
            Locale.setDefault(locale)
        }
    }

    @Test fun invalidQuoteAndUnpairedPreviousCloseDoNotProduceMovement() {
        assertNull(PublishedJapaneseQuote.from("AAPL", "2026-12-15", 3429.0, 3450.0, "JPY"))
        assertNull(PublishedJapaneseQuote.from("7203", "2026-02-31", 3429.0, 3450.0, "JPY"))
        assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", Double.NaN, 3450.0, "JPY"))
        listOf(0.0, Double.POSITIVE_INFINITY, Double.NaN, null).forEach { previous ->
            assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", 3429.0, previous, "JPY")?.movement())
        }
        listOf("USD", "", null).forEach { currency ->
            assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", 3429.0, 3450.0, currency)?.movement())
        }
        assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", Double.MAX_VALUE, Double.MIN_VALUE, "JPY")?.movement())
        assertEquals("+0 (+0.00%)",
            PublishedJapaneseQuote.from("7203", "2026-12-16", 3429.0, 3429.0, "JPY")?.movement())
    }
    @Test fun explicitNonYenOrUnboundedCloseCannotBecomeJapanesePrice() {
        listOf("USD", "EUR", "UNKNOWN").forEach { currency ->
            assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", 3429.0, 3450.0, currency))
        }
        assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", 1.0e12 + 1, 3450.0, "JPY"))
        // Catalog-only observations do not have currency or paired previous close;
        // their historical legacy close remains usable, but movement is unavailable.
        val legacy = PublishedJapaneseQuote.from("7203", "2026-12-15", 3429.0, 3450.0, null)!!
        assertEquals(3429.0, legacy.close, 0.0)
        assertNull(legacy.movement())
        assertNull(PublishedJapaneseQuote.from("7203", "2026-12-15", 3429.0, 1.0e12 + 1, "JPY")!!.movement())
    }
}
