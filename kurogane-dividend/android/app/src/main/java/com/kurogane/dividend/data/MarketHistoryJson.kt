package com.kurogane.dividend.data

import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate

internal object MarketHistoryJson {
    fun monthlyPrices(root: JSONObject, normalizedCodes: List<String>, monthKeys: List<String>): List<CloudflareMonthlyPriceSeries> {
        val rows = root.optJSONArray("items") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT).removeSuffix(".T")
            if (code !in normalizedCodes) return@mapNotNull null
            val prices = row.optJSONArray("prices") ?: return@mapNotNull null
            val unverifiedMonths = mutableSetOf<String>()
            val monthlyPrices = (0 until prices.length()).mapNotNull { priceIndex ->
                val point = prices.optJSONObject(priceIndex) ?: return@mapNotNull null
                val month = point.optString("month")
                val date = point.optString("date")
                if (month in monthKeys && date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && date.startsWith("$month-") &&
                    point.optString("verification_status") == "unverified") {
                    unverifiedMonths.add(month)
                    return@mapNotNull null
                }
                val close = point.numberOrNull("close") ?: return@mapNotNull null
                if (month !in monthKeys || !date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) || close <= 0.0 || !close.isFinite()) {
                    return@mapNotNull null
                }
                val isReferenceMonth = !month.endsWith("-12")
                if (isReferenceMonth && (point.optString("verification_status") != "verified" ||
                    !date.startsWith("$month-") || runCatching { LocalDate.parse(date) }.isFailure)) return@mapNotNull null
                CloudflareMonthlyPrice(month, date, close, verifiedReferenceMonth = isReferenceMonth)
            }
            CloudflareMonthlyPriceSeries(code, monthlyPrices.filterNot { it.month in unverifiedMonths }, unverifiedMonths)
        }
    }

    fun shareSplits(root: JSONObject, normalizedCode: String, from: LocalDate, to: LocalDate): CloudflareShareSplitHistory {
        val responseCode = root.optString("code").trim().uppercase(java.util.Locale.ROOT).removeSuffix(".T")
        require(responseCode == normalizedCode) { "株式分割履歴の銘柄コードが一致しません" }
        val rows = root.optJSONArray("events")
        val events = (0 until (rows?.length() ?: 0)).mapNotNull { index ->
            val row = rows?.optJSONObject(index) ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(row.optString("date")) }.getOrNull() ?: return@mapNotNull null
            val ratio = row.optDouble("ratio", Double.NaN)
            if (date !in from..to || !ratio.isFinite() || ratio <= 0.0 || kotlin.math.abs(ratio - 1.0) < 1e-9) {
                return@mapNotNull null
            }
            CloudflareShareSplitEvent(date, ratio)
        }.sortedBy { it.date }
        return CloudflareShareSplitHistory(
            code = normalizedCode,
            historyStatus = root.optString("history_status", "not_fetched"),
            events = events
        )
    }

    fun dividendMonths(root: JSONObject, requested: Set<String>): CloudflareDividendMonths {
        val asOf = runCatching { LocalDate.parse(root.optString("as_of")) }
            .getOrElse { throw IOException("Cloudflareの配当履歴日付が正しくありません", it) }
        val rows = root.optJSONArray("items") ?: throw IOException("Cloudflareの配当履歴にitemsがありません")
        val eventsBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                val events = row.optJSONArray("events") ?: continue
                put(symbol, (0 until events.length()).mapNotNull { eventIndex ->
                    val event = events.optJSONObject(eventIndex) ?: return@mapNotNull null
                    val date = runCatching { LocalDate.parse(event.optString("date")) }.getOrNull()
                        ?: return@mapNotNull null
                    val amount = event.numberOrNull("amount")?.takeIf { it > 0.0 }
                        ?: return@mapNotNull null
                    val finalRightsDate = runCatching { LocalDate.parse(event.optString("final_rights_date")) }.getOrNull()
                    val recordDate = runCatching { LocalDate.parse(event.optString("record_date")) }.getOrNull()
                    val paymentStartDate = runCatching { LocalDate.parse(event.optString("payment_start_date")) }.getOrNull()
                    CloudflareDividendEvent(date, amount, finalRightsDate, recordDate, paymentStartDate)
                }.distinctBy { it.date to it.amountPerShare }.sortedBy { it.date })
            }
        }
        val upcomingEventsBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                val event = row.optJSONObject("upcoming_event") ?: continue
                val exDividendDate = runCatching { LocalDate.parse(event.optString("ex_dividend_date")) }.getOrNull()
                    ?: continue
                val finalRightsDate = runCatching { LocalDate.parse(event.optString("final_rights_date")) }.getOrNull()
                val recordDate = runCatching { LocalDate.parse(event.optString("record_date")) }.getOrNull()
                val paymentStartDate = runCatching { LocalDate.parse(event.optString("payment_start_date")) }.getOrNull()
                put(symbol, CloudflareUpcomingDividendEvent(
                    exDividendDate, finalRightsDate, recordDate, paymentStartDate,
                    estimatedFromHistory = event.optBoolean("estimated_from_history", false)
                ))
            }
        }
        val historyStatusBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                // The original month-only endpoint had no status field. Keep
                // absence distinct from an explicit unknown/failed response.
                if (row.has("history_status")) {
                    put(symbol, row.optString("history_status", "not_fetched").ifBlank { "not_fetched" })
                }
            }
        }
        val requestedEventYearsBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                val years = row.optJSONArray("requested_event_years") ?: continue
                put(symbol, (0 until years.length()).mapNotNull { years.optInt(it, -1).takeIf { year -> year >= 1900 } })
            }
        }
        val verifiedEventYearsBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                val years = row.optJSONArray("verified_event_years") ?: continue
                // Missing or malformed event rows cannot establish authoritative emptiness.
                val rawEvents = row.optJSONArray("events") ?: continue
                val parsedEvents = eventsBySymbol[symbol] ?: continue
                if (rawEvents.length() != parsedEvents.size ||
                    parsedEvents.groupBy { it.date }.any { (_, records) -> records.size > 1 }) continue
                put(symbol, (0 until years.length()).mapNotNull { years.optInt(it, -1).takeIf { year -> year >= 1900 } }.toSet())
            }
        }
        val monthsBySymbol = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(java.util.Locale.ROOT)
                if (symbol !in requested) continue
                val months = row.optJSONArray("months") ?: continue
                val validMonths = (0 until months.length())
                    .map { months.optInt(it, -1) }
                    .filter { it in 1..12 }
                    .distinct()
                    .sorted()
                put(symbol, validMonths)
            }
        }
        return CloudflareDividendMonths(
            asOf, monthsBySymbol, eventsBySymbol, upcomingEventsBySymbol,
            historyStatusBySymbol, requestedEventYearsBySymbol, verifiedEventYearsBySymbol
        )
    }
}
