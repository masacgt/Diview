package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.data.CloudflareUpcomingDividendEvent
import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId
import android.content.SharedPreferences

internal class DividendEventStore(
    private val marketPreferences: SharedPreferences,
    private val onRevision: () -> Unit,
    private val onUpcomingChanged: (String) -> Unit
) {
    private val dividendEventCacheLock = Any()
    private val dividendEventCache = mutableMapOf<String, List<CloudflareDividendEvent>>()
    private val upcomingDividendEventCache = mutableMapOf<String, CloudflareUpcomingDividendEvent?>()

    fun clearHistoryCache() {
        synchronized(dividendEventCacheLock) { dividendEventCache.clear() }
    }

    fun dividendEventsForSymbol(normalized: String): List<CloudflareDividendEvent> {
        synchronized(dividendEventCacheLock) { dividendEventCache[normalized] }?.let { return it }

        val parsed: List<CloudflareDividendEvent> = runCatching {
            val rows = marketPreferences.getString("dividend_events_$normalized", null)?.let(::JSONArray)
                ?: return@runCatching emptyList()
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val date = runCatching { LocalDate.parse(row.optString("date")) }.getOrNull() ?: return@mapNotNull null
                val amount = row.optDouble("amount", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
                val finalRightsDate = runCatching { LocalDate.parse(row.optString("final_rights_date")) }.getOrNull()
                val recordDate = runCatching { LocalDate.parse(row.optString("record_date")) }.getOrNull()
                val paymentStartDate = runCatching { LocalDate.parse(row.optString("payment_start_date")) }.getOrNull()
                CloudflareDividendEvent(date, amount, finalRightsDate, recordDate, paymentStartDate)
            }.sortedBy { it.date }
        }.getOrDefault(emptyList())

        return synchronized(dividendEventCacheLock) {
            dividendEventCache.getOrPut(normalized) { parsed }
        }
    }

    fun upcomingDividendEventForSymbol(normalized: String): CloudflareUpcomingDividendEvent? {
        synchronized(dividendEventCacheLock) {
            if (upcomingDividendEventCache.containsKey(normalized)) return upcomingDividendEventCache[normalized]
        }
        val parsed = runCatching {
            val row = marketPreferences.getString("upcoming_dividend_event_$normalized", null)
                ?.takeIf { it.isNotBlank() }?.let(::JSONObject) ?: return@runCatching null
            val exDividendDate = LocalDate.parse(row.optString("ex_dividend_date"))
            val finalRightsDate = runCatching { LocalDate.parse(row.optString("final_rights_date")) }.getOrNull()
            val recordDate = runCatching { LocalDate.parse(row.optString("record_date")) }.getOrNull()
            val paymentStartDate = runCatching { LocalDate.parse(row.optString("payment_start_date")) }.getOrNull()
            CloudflareUpcomingDividendEvent(
                exDividendDate, finalRightsDate, recordDate, paymentStartDate,
                estimatedFromHistory = row.optBoolean("estimated_from_history", false)
            )
        }.getOrNull()
        return synchronized(dividendEventCacheLock) {
            upcomingDividendEventCache.getOrPut(normalized) { parsed }
        }
    }

    fun storeUpcomingDividendEvent(
        symbol: String,
        event: CloudflareUpcomingDividendEvent?
    ) {
        val normalized = symbol.uppercase(java.util.Locale.ROOT)
        if (event == null) {
            marketPreferences.edit().putString("upcoming_dividend_event_$normalized", "").apply()
        } else {
            marketPreferences.edit().putString("upcoming_dividend_event_$normalized", JSONObject()
                .put("ex_dividend_date", event.exDividendDate.toString())
                .put("final_rights_date", event.finalRightsDate?.toString().orEmpty())
                .put("record_date", event.recordDate?.toString().orEmpty())
                .put("payment_start_date", event.paymentStartDate?.toString().orEmpty())
                .put("estimated_from_history", event.estimatedFromHistory).toString()).apply()
        }
        synchronized(dividendEventCacheLock) {
            upcomingDividendEventCache[normalized] = event
        }
        onRevision()
        onUpcomingChanged(normalized.removeSuffix(".T"))
    }

    fun storeDividendEvents(
        symbol: String,
        events: List<CloudflareDividendEvent>,
        replaceYears: Set<Int>? = null
    ) {
        val normalized = symbol.uppercase(java.util.Locale.ROOT)
        val existing = dividendEventsForSymbol(normalized)
        val recentCutoff = LocalDate.now(ZoneId.of("Asia/Tokyo")).minusDays(365)
        val retained = if (replaceYears == null) {
            existing.filter { it.date < recentCutoff }
        } else {
            existing.filter { it.date.year !in replaceYears }
        }
        val mergedEvents = (retained + events)
            .distinctBy { it.date to it.amountPerShare }
            .sortedBy { it.date }
        val rows = JSONArray()
        mergedEvents.forEach { event ->
            rows.put(JSONObject()
                .put("date", event.date.toString())
                .put("amount", event.amountPerShare)
                .put("final_rights_date", event.finalRightsDate?.toString())
                .put("record_date", event.recordDate?.toString())
                .put("payment_start_date", event.paymentStartDate?.toString()))
        }
        marketPreferences.edit().putString("dividend_events_$normalized", rows.toString()).apply()
        synchronized(dividendEventCacheLock) {
            dividendEventCache[normalized] = mergedEvents
        }
        onRevision()
    }

}
