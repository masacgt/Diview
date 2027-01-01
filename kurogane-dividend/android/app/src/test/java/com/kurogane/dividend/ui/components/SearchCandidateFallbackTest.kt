package com.kurogane.dividend.ui.components

import com.kurogane.dividend.data.CloudflareSearchQuote
import org.junit.Assert.*
import org.junit.Test

class SearchCandidateFallbackTest {
    private val old = CandidateStock("7203", "Test", "Market", "¥2,600", "4.50%", "jp", true)

    @Test fun legacySampleIsNotTreatedAsCurrentQuote() {
        val result = candidateWithCachedQuote(old, null)
        assertEquals("株価未取得", result.price)
        assertEquals("未取得", result.yieldRate)
        assertFalse(result.isHigh)
        assertFalse(result.isNoDividendConfirmed)
    }

    @Test fun actualCachedQuoteUsesItsDividendAndPrice() {
        val result = candidateWithCachedQuote(old, CloudflareSearchQuote(2000.0, null, 80.0))
        assertEquals("4.00%", result.yieldRate)
        assertTrue(result.isHigh)
        assertNotEquals(old.price, result.price)
    }

    @Test fun invalidQuoteIsUnknownNotZeroAndConfirmedNoDividendStaysKnown() {
        val invalid = candidateWithCachedQuote(old, CloudflareSearchQuote(Double.NaN, null, -1.0))
        assertEquals("株価未取得", invalid.price)
        assertEquals("未取得", invalid.yieldRate)
        val zero = candidateWithCachedQuote(old, CloudflareSearchQuote(2000.0, null, isNoDividendConfirmed = true))
        assertTrue(zero.isNoDividendConfirmed)
        assertFalse(zero.isHigh)
        assertTrue(zero.yieldRate.startsWith("0.00%"))
    }
}
