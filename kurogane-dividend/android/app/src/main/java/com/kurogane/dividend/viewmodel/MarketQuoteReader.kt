package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.PortfolioMath
import org.json.JSONObject
import org.json.JSONArray
import android.content.SharedPreferences

internal class MarketQuoteReader(private val marketPreferences: SharedPreferences) {
    private val parsedPrices = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedDividends = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedYields = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedYfinanceYields = com.kurogane.dividend.data.ParsedPreferenceCache<Map<String, Double>>()
    private val parsedNoDividendCodes = com.kurogane.dividend.data.ParsedPreferenceCache<Set<String>>()
    private val parsedDividendStatusCodes = com.kurogane.dividend.data.ParsedPreferenceCache<Set<String>>()

    fun readPublishedJapaneseQuotes(): Map<String, com.kurogane.dividend.model.PublishedJapaneseQuote> = runCatching {
        val json = JSONObject(marketPreferences.getString("published_jp_quotes_v1", "{}") ?: "{}")
        json.keys().asSequence().mapNotNull { code ->
            val row = json.optJSONObject(code) ?: return@mapNotNull null
            com.kurogane.dividend.model.PublishedJapaneseQuote.from(
                code, row.optString("date"), row.optDouble("close"), row.optDouble("previous_close"),
                row.optString("currency")
            )?.let { it.code to it }
        }.toMap()
    }.getOrDefault(emptyMap())

    fun readCachedPrices(): Map<String, Double> = parsedPrices.read(marketPreferences.getString("prices", null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val price = json.optDouble(code, Double.NaN)
                if (PortfolioMath.validMoney(price) && price > 0.0) put(code.uppercase(java.util.Locale.ROOT), price)
            }
        }
    }

    fun readCachedDividendsPerShare(): Map<String, Double> = parsedDividends.read(marketPreferences.getString("dividend_per_share", null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val dps = json.optDouble(code, Double.NaN)
                if (dps.isFinite() && dps >= 0.0 && PortfolioMath.validMoney(dps)) put(code.uppercase(java.util.Locale.ROOT), dps)
            }
        }
    }

    fun readCachedYieldRates(): Map<String, Double> = parsedYields.read(marketPreferences.getString("market_yield_rates", null)) { raw ->
        val json = runCatching { JSONObject(raw ?: "{}") }.getOrNull()
            ?: return@read emptyMap()
        buildMap {
            json.keys().forEach { code ->
                val rate = json.optDouble(code, Double.NaN)
                if (rate.isFinite() && rate in 0.0..100.0) put(code.uppercase(java.util.Locale.ROOT), rate)
            }
        }
    }

    fun readCachedYfinanceYieldRates(): Map<String, Double> = parsedYfinanceYields.read(marketPreferences.getString("yfinance_yield_rates", null)) { raw ->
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

    fun readCachedNoDividendCodes(): Set<String> = parsedNoDividendCodes.read(marketPreferences.getString("confirmed_no_dividend_codes", null)) { raw -> runCatching {
        val rows = JSONArray(raw ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            rows.optString(index).trim().uppercase(java.util.Locale.ROOT)
                .takeIf { it.matches(CACHED_SECURITY_CODE) }
        }.toSet()
    }.getOrDefault(emptySet()) }

    fun readCachedDividendStatusCodes(): Set<String> = parsedDividendStatusCodes.read(marketPreferences.getString("known_dividend_status_codes", null)) { raw -> runCatching {
        val rows = JSONArray(raw ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            rows.optString(index).trim().uppercase(java.util.Locale.ROOT)
                .takeIf { it.matches(CACHED_SECURITY_CODE) }
        }.toSet()
    }.getOrDefault(emptySet()) }

    fun resolveNoDividendStatus(
        code: String,
        quoteDps: Double?,
        existingStatus: Boolean,
        noDividendCodes: Set<String>,
        knownStatusCodes: Set<String>
    ): Boolean = when {
        quoteDps?.let { it > 0.0 } == true -> false
        code in knownStatusCodes -> code in noDividendCodes
        else -> existingStatus || code in noDividendCodes
    }

    private companion object {
        val CACHED_SECURITY_CODE = Regex("[A-Z0-9.\\-]{1,16}")
    }
}
