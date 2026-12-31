package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.PublishedJapaneseQuote
import org.json.JSONObject
import org.json.JSONArray
import android.content.SharedPreferences

internal class MarketQuoteCache(private val marketPreferences: SharedPreferences) {
    private val parsedPrices = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedDividends = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedYields = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedYfinanceYields = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedNoDividendCodes = com.kurogane.dividend.data.ParsedPreferenceCache<Set<String>>()
    private val parsedDividendStatusCodes = com.kurogane.dividend.data.ParsedPreferenceCache<Set<String>>()

    fun readPublishedJapaneseQuotes(): Map<String, PublishedJapaneseQuote> = runCatching {
        val json = JSONObject(marketPreferences.getString(PUBLISHED_JAPANESE_QUOTES, "{}") ?: "{}")
        json.keys().asSequence().mapNotNull { code ->
            val row = json.optJSONObject(code) ?: return@mapNotNull null
            PublishedJapaneseQuote.from(
                code, row.optString("date"), row.optDouble("close"), row.optDouble("previous_close"),
                if (row.isNull("currency")) null else row.optString("currency")
            )?.let { it.code to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun readCachedPrices(): Map<String, Double> = parsedPrices.read(marketPreferences.getString(PRICES, null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val price = json.optDouble(code, Double.NaN)
                if (PortfolioMath.validMoney(price) && price > 0.0) put(code.uppercase(java.util.Locale.ROOT), price)
            }
        }
    }

    fun readCachedDividendsPerShare(): Map<String, Double> = parsedDividends.read(marketPreferences.getString(DIVIDENDS_PER_SHARE, null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val dps = json.optDouble(code, Double.NaN)
                if (dps.isFinite() && dps >= 0.0 && PortfolioMath.validMoney(dps)) put(code.uppercase(java.util.Locale.ROOT), dps)
            }
        }
    }

    fun readCachedYieldRates(): Map<String, Double> = parsedYields.read(marketPreferences.getString(YIELD_RATES, null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val rate = json.optDouble(code, Double.NaN)
                if (rate.isFinite() && rate in 0.0..100.0) put(code.uppercase(java.util.Locale.ROOT), rate)
            }
        }
    }

    fun readCachedYfinanceYieldRates(): Map<String, Double> = parsedYfinanceYields.read(marketPreferences.getString(YFINANCE_YIELD_RATES, null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val rate = json.optDouble(code, Double.NaN)
                if (rate.isFinite() && rate in 0.0..100.0) put(code.uppercase(java.util.Locale.ROOT), rate)
            }
        }
    }

    fun readCachedDividendPerShare(code: String): Double? =
        readCachedDividendsPerShare()[code.uppercase(java.util.Locale.ROOT)]

    fun readCachedNoDividendCodes(): Set<String> = parsedNoDividendCodes.read(marketPreferences.getString(NO_DIVIDEND_CODES, null)) { raw -> runCatching {
        val rows = JSONArray(raw ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            rows.optString(index).trim().uppercase(java.util.Locale.ROOT)
                .takeIf { it.matches(CACHED_SECURITY_CODE) }
        }.toSet()
    }.getOrDefault(emptySet()) }

    fun readCachedDividendStatusCodes(): Set<String> = parsedDividendStatusCodes.read(marketPreferences.getString(DIVIDEND_STATUS_CODES, null)) { raw -> runCatching {
        val rows = JSONArray(raw ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            rows.optString(index).trim().uppercase(java.util.Locale.ROOT)
                .takeIf { it.matches(CACHED_SECURITY_CODE) }
        }.toSet()
    }.getOrDefault(emptySet()) }

    // Stage writes into the caller's transaction so quote data and attempt metadata
    // can be applied together without changing write timing or adding preference I/O.
    fun stagePrices(
        editor: SharedPreferences.Editor,
        prices: Map<String, Double>
    ): SharedPreferences.Editor = editor.putString(PRICES, numberMapJson(prices))

    fun stagePublishedJapaneseQuotes(
        editor: SharedPreferences.Editor,
        quotes: Map<String, PublishedJapaneseQuote>
    ): SharedPreferences.Editor = editor.putString(PUBLISHED_JAPANESE_QUOTES, JSONObject().apply {
        quotes.forEach { (code, quote) ->
            put(code, JSONObject().put("date", quote.date.toString()).put("close", quote.close)
                .put("previous_close", quote.previousClose ?: JSONObject.NULL)
                .put("currency", if (quote.previousClose != null) "JPY" else JSONObject.NULL))
        }
    }.toString())

    fun stageDividendValues(
        editor: SharedPreferences.Editor,
        dividends: Map<String, Double>,
        noDividendCodes: Set<String>,
        dividendStatusCodes: Set<String>,
        yieldRates: Map<String, Double>,
        yfinanceYieldRates: Map<String, Double>
    ): SharedPreferences.Editor = editor
        .putString(DIVIDENDS_PER_SHARE, numberMapJson(dividends))
        .putString(NO_DIVIDEND_CODES, codeSetJson(noDividendCodes))
        .putString(DIVIDEND_STATUS_CODES, codeSetJson(dividendStatusCodes))
        .putString(YIELD_RATES, numberMapJson(yieldRates))
        .putString(YFINANCE_YIELD_RATES, numberMapJson(yfinanceYieldRates))

    private fun numberMapJson(values: Map<String, Double>): String =
        JSONObject().apply { values.forEach { (key, value) -> put(key, value) } }.toString()

    private fun codeSetJson(values: Set<String>): String =
        JSONArray().apply { values.sorted().forEach { put(it) } }.toString()

    private companion object {
        const val PRICES = "prices"
        const val PUBLISHED_JAPANESE_QUOTES = "published_jp_quotes_v1"
        const val DIVIDENDS_PER_SHARE = "dividend_per_share"
        const val NO_DIVIDEND_CODES = "confirmed_no_dividend_codes"
        const val DIVIDEND_STATUS_CODES = "known_dividend_status_codes"
        const val YIELD_RATES = "market_yield_rates"
        const val YFINANCE_YIELD_RATES = "yfinance_yield_rates"
        val CACHED_SECURITY_CODE = Regex("[A-Z0-9.\\-]{1,16}")
    }
}
