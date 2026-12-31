package com.kurogane.dividend.data

import com.kurogane.dividend.model.PortfolioMath
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate

internal object MarketQuoteJson {
    fun searchHits(root: JSONObject): List<CloudflareSearchHit>? {
        val rows = root.optJSONArray("items") ?: return null
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
            val name = row.optString("name").trim()
            if (!isSecurityCode(code) || name.isEmpty()) {
                null
            } else {
                CloudflareSearchHit(
                    code = code,
                    name = name,
                    cachedPrice = row.numberOrNull("price")?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 },
                    annualDividendPerShare = row.annualDividendPerShareOrNull(),
                    marketYieldRate = row.numberOrNull("yield_rate")?.takeIf { it in 0.0..100.0 },
                    isNoDividendConfirmed = row.hasConfirmedNoDividend(),
                    yieldSource = row.stringOrNull("yield_source"),
                    listingStatus = row.stringOrNull("listing_status"),
                    quoteDate = row.stringOrNull("quote_date")
                )
            }
        }
    }

    fun searchCatalogQuotes(root: JSONObject): Map<String, CloudflareSearchQuote> {
        val rows = root.optJSONArray("items")
            ?: throw IOException("Cloudflareの銘柄カタログにitemsがありません")
        return buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
                if (!isSecurityCode(code)) continue
                val quote = parseSearchQuote(row) ?: continue
                put(code, quote)
            }
        }
    }

    fun parseSearchQuotes(root: JSONObject, allowedCodes: Set<String>): Map<String, CloudflareSearchQuote> {
        val rows = root.optJSONArray("items") ?: throw IOException("Cloudflareの価格一覧にitemsがありません")
        return buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
                if (code !in allowedCodes) continue
                val quote = parseSearchQuote(row) ?: continue
                put(code, quote)
            }
        }
    }

    private fun parseSearchQuote(row: JSONObject): CloudflareSearchQuote? {
        val price = row.numberOrNull("price")?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 }
        val annualDividend = row.annualDividendPerShareOrNull()
        val yieldSource = row.stringOrNull("yield_source")
        val yieldRate = when {
            yieldSource == "yfinance_reported_dividendYield" -> row.numberOrNull("yield_rate")?.takeIf { it in 0.0..100.0 }
            row.hasConfirmedNoDividend() -> 0.0
            row.hasTrailingTwelveMonthPeriod() || row.hasUnknownDividendStatus() -> null
            else -> row.numberOrNull("yield_rate")?.takeIf { it in 0.0..100.0 }
        }
        val noDividend = row.hasConfirmedNoDividend()
        val quoteDate = row.optString("quote_date").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
        val yieldAsOf = row.optString("yield_as_of").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
        return CloudflareSearchQuote(
            price, yieldRate, annualDividend, noDividend, row.hasDividendStatus(), quoteDate, yieldAsOf,
            yieldSource
        )
            .takeIf { it.price != null || it.yieldRate != null || it.annualDividendPerShare != null || it.hasDividendStatus }
    }

    fun security(root: JSONObject, normalized: String, catalogQuote: CloudflareSearchQuote?,
                 listingStatus: String?, identityStatus: String?): CloudflareSecurity? {
        val dividend = root.optJSONObject("dividend")
        // Current annual DPS and yield are provided from the IRBANK v2 dividend index.
        // Calendar-year observed distributions remain a separate history series.
        val irbankDividend = dividend?.takeIf {
            it.has("yield_basis") || it.has("trailing_12_month_per_share") || it.optJSONObject("field_status") != null
        }
        if (isIdentityQuarantined(identityStatus)) return CloudflareSecurity(
            code = normalized, name = root.optString("name").ifBlank { normalized },
            annualDividendPerShare = null, marketPrice = null,
            listingStatus = listingStatus, listingCheckedAt = root.stringOrNull("listing_checked_at"),
            quoteStatus = "unavailable", edinetCode = root.stringOrNull("edinet_code"),
            isin = root.stringOrNull("isin"), identityStatus = identityStatus
        )
        val marketQuote = root.optJSONObject("market_price")
        val detailCurrency = marketQuote?.stringOrNull("currency")?.trim()
            ?.uppercase(java.util.Locale.ROOT)?.takeIf(String::isNotEmpty)
        val japaneseCode = normalizeJapaneseSecurityCode(normalized).matches(Regex("[0-9][A-Z0-9]{3,4}"))
        val detailCurrencyValid = !japaneseCode || detailCurrency == null || detailCurrency == "JPY"
        val detailPrice = (marketQuote?.numberOrNull("close") ?: root.numberOrNull("market_price"))
            ?.takeIf { detailCurrencyValid && PortfolioMath.validMoney(it) && it > 0.0 }
        val detailQuoteDate = marketQuote?.optString("date")
            ?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
            ?: root.optString("quote_date").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
        val catalogPriceIsNewer = catalogQuote?.price != null &&
            (detailPrice == null || (catalogQuote.quoteDate != null &&
                (detailQuoteDate == null || catalogQuote.quoteDate > detailQuoteDate)))
        val retrievalJson = root.optJSONObject("data_retrieval")
        val dividendHistoryJson = retrievalJson?.optJSONObject("dividend_history")
        val companyInfoJson = retrievalJson?.optJSONObject("company_info")
        return CloudflareSecurity(
            code = root.optString("code", normalized).ifBlank { normalized }.also {
                require(it.equals(normalized, true)) { "応答の銘柄コードが一致しません" }
            },
            name = root.optString("name").takeIf(String::isNotBlank) ?: return null,
            annualDividendPerShare = if (root.hasConfirmedNoDividend()) 0.0
                else if (root.hasUnknownDividendStatus()) null
                else (irbankDividend?.numberOrNull("annual_dps_adjusted")
                    ?: irbankDividend?.numberOrNull("annual_dps"))?.takeIf(PortfolioMath::validMoney)
                    ?: catalogQuote?.takeIf { !root.hasDividendStatus() && it.hasDividendStatus }?.annualDividendPerShare,
            marketPrice = (if (catalogPriceIsNewer) catalogQuote?.price else detailPrice)
                ?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 }
                ?: catalogQuote?.price,
            marketPreviousClose = marketQuote?.numberOrNull("previous_close")
                ?.takeIf { detailPrice != null && !catalogPriceIsNewer && PortfolioMath.validMoney(it) && it > 0.0 },
            marketPriceChange = marketQuote?.numberOrNull("change")
                ?.takeIf { detailPrice != null && !catalogPriceIsNewer },
            marketPriceChangePercent = marketQuote?.numberOrNull("change_percent")
                ?.takeIf { detailPrice != null && !catalogPriceIsNewer },
            marketPriceDate = if (catalogPriceIsNewer) catalogQuote?.quoteDate else detailQuoteDate?.takeIf { detailPrice != null },
            marketPriceCurrency = detailCurrency?.takeIf { detailPrice != null && !catalogPriceIsNewer },
            marketYieldRate = if (root.hasUnknownDividendStatus()
                && root.stringOrNull("market_yield_source") != "yfinance_reported_dividendYield") null else
                root.numberOrNull("market_yield_rate")
                    ?.takeIf { it in 0.0..100.0 }
                    ?: catalogQuote?.takeIf {
                        !root.hasDividendStatus() || it.yieldSource == "yfinance_reported_dividendYield"
                    }?.yieldRate,
            marketYieldSource = root.stringOrNull("market_yield_source") ?: catalogQuote?.yieldSource,
            listingStatus = listingStatus,
            listingCheckedAt = root.stringOrNull("listing_checked_at"),
            quoteStatus = root.stringOrNull("quote_status"),
            edinetCode = root.stringOrNull("edinet_code"),
            isin = root.stringOrNull("isin"),
            identityStatus = identityStatus,
            isNoDividendConfirmed = if (root.hasDividendStatus()) root.hasConfirmedNoDividend()
                else catalogQuote?.isNoDividendConfirmed == true,
            hasDividendStatus = root.hasDividendStatus() || catalogQuote?.hasDividendStatus == true,
            dataRetrieval = retrievalJson?.let { retrieval ->
                CloudflareDataRetrieval(
                    yfinanceTicker = retrieval.stringOrNull("yfinance_ticker"),
                    source = retrieval.stringOrNull("source"),
                    currency = retrieval.stringOrNull("currency"),
                    lastAttemptAt = retrieval.stringOrNull("last_attempt_at"),
                    processingStatus = retrieval.stringOrNull("processing_status"),
                    failureReason = retrieval.stringOrNull("failure_reason"),
                    companyInfo = companyInfoJson?.let { info ->
                        CloudflareCompanyInfoRetrieval(
                            status = info.stringOrNull("status"),
                            lastFetchedSessionDate = info.stringOrNull("last_fetched_session_date"),
                            lastFetchedAt = info.stringOrNull("last_fetched_at"),
                            fetchDateBasis = info.stringOrNull("fetch_date_basis"),
                            lastAttemptSessionDate = info.stringOrNull("last_attempt_session_date"),
                            lastAttemptAt = info.stringOrNull("last_attempt_at"),
                            lastAttemptStatus = info.stringOrNull("last_attempt_status"),
                            refreshPending = info.optBoolean("refresh_pending"),
                            failureClass = info.stringOrNull("failure_class"),
                            failureReason = info.stringOrNull("failure_reason")
                        )
                    },
                    dividendHistory = dividendHistoryJson?.let { history ->
                        CloudflareDividendHistoryRetrieval(
                            status = history.stringOrNull("status"),
                            lastAttemptStatus = history.stringOrNull("last_attempt_status"),
                            source = history.stringOrNull("source"),
                            storedHistoryStatus = history.stringOrNull("stored_history_status"),
                            storedHistoryStart = history.stringOrNull("stored_history_start"),
                            storedHistoryEnd = history.stringOrNull("stored_history_end"),
                            lastCoverageStart = history.stringOrNull("last_coverage_start"),
                            lastCoverageEnd = history.stringOrNull("last_coverage_end")
                        )
                    }
                )
            }
        )
    }

    fun priceCatalog(root: JSONObject): CloudflarePriceCatalogSnapshot {
        val rows = root.optJSONArray("items") ?: error("Cloudflareの銘柄カタログにitemsがありません")
        val catalogDate = root.optString("market_data_date").takeIf(String::isNotBlank)
        val quotes = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
                val quoteDate = row.optString("quote_date").takeIf(String::isNotBlank)
                if (catalogDate != null && quoteDate != null && quoteDate > catalogDate) continue
                val price = row.numberOrNull("price")
                if (isSecurityCode(code) && price != null && PortfolioMath.validMoney(price) && price > 0.0) {
                    val annualDividend = row.annualDividendPerShareOrNull()
                    val yieldRate = row.numberOrNull("yield_rate")?.takeIf { it in 0.0..100.0 }
                    val yieldAsOf = row.optString("yield_as_of")
                        .takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
                    put(code, CloudflareMarketQuote(
                        price,
                        annualDividend,
                        row.hasConfirmedNoDividend(),
                        row.hasDividendStatus(),
                        yieldRate,
                        yieldAsOf,
                        row.stringOrNull("yield_source"),
                        quoteDate?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
                    ))
                }
            }
        }.toMutableMap()
        return CloudflarePriceCatalogSnapshot(quotes, catalogDate,
            root.optString("generation").takeIf(String::isNotBlank))
    }

    data class TargetedHeader(val generation: String, val marketDate: String)

    fun targetedHeader(response: JSONObject, requestedDate: String): TargetedHeader {
        val responseGeneration = response.optString("run_id").trim()
        val responseMarketDate = response.optString("market_data_date").trim()
        val validGeneration = responseGeneration.matches(Regex("\\d{4}-\\d{2}-\\d{2}(?:-[0-9a-f]{32})?"))
            && isIsoDate(responseGeneration.take(10))
        if (!response.optBoolean("complete", false) || !validGeneration || !isIsoDate(responseMarketDate)
            || responseMarketDate > requestedDate || responseGeneration.take(10) != responseMarketDate) {
            throw IOException("Cloudflareの銘柄別価格応答に有効な世代情報がありません")
        }
        return TargetedHeader(responseGeneration, responseMarketDate)
    }

    fun readTargetedQuotesInto(
        response: JSONObject,
        batch: Collection<String>,
        responseMarketDate: String,
        quotes: MutableMap<String, CloudflareMarketQuote>,
    ) {
        val items = response.optJSONArray("items")
            ?: throw IOException("Cloudflareの銘柄別価格応答にitemsがありません")
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val code = normalizeJapaneseSecurityCode(item.optString("code"))
            if (code !in batch) continue
            val quote = parseSearchQuote(item) ?: continue
            val price = quote.price?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 } ?: continue
            val quoteDate = quote.quoteDate?.takeIf(::isIsoDate) ?: continue
            if (quoteDate > responseMarketDate) continue
            val attribution = item.optJSONObject("attribution")
            quotes[code] = CloudflareMarketQuote(
                price = price,
                annualDividendPerShare = quote.annualDividendPerShare,
                isNoDividendConfirmed = quote.isNoDividendConfirmed,
                hasDividendStatus = quote.hasDividendStatus,
                yieldRate = quote.yieldRate,
                yieldAsOf = quote.yieldAsOf,
                yieldSource = quote.yieldSource,
                quoteDate = quoteDate,
                sourceLabel = attribution?.stringOrNull("source_label"),
                licenseNote = attribution?.stringOrNull("license_note"),
                processedBy = attribution?.stringOrNull("processed_by"),
                previousClose = item.numberOrNull("previous_close"),
                currency = item.stringOrNull("currency")
            )
        }
    }

    private fun isIsoDate(value: String): Boolean = runCatching {
        LocalDate.parse(value).toString() == value
    }.getOrDefault(false)

    fun parseIncomeAdviceCatalog(rawJson: String): CloudflareIncomeAdviceCatalog {
        val root = JSONObject(rawJson)
        val generation = root.optString("generation").takeIf(String::isNotBlank)
            ?: error("候補一覧の世代情報がありません")
        val generatedAt = root.optString("generated_at").takeIf(String::isNotBlank)
            ?: error("候補一覧の生成日時がありません")
        val rows = root.optJSONArray("items") ?: error("候補一覧にitemsがありません")
        val candidates = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
            val name = row.optString("name").trim()
            val currency = row.optString("currency").trim().uppercase(java.util.Locale.ROOT)
            val annualDps = row.numberOrNull("annual_dividend_per_share")
            val monthlyEstimate = row.numberOrNull("monthly_estimate_per_100_shares")
            val score = row.optInt("score", -1)
            if (!isSecurityCode(code) || name.isBlank() || currency != "JPY" ||
                annualDps == null || annualDps <= 0.0 || monthlyEstimate == null || monthlyEstimate < 0.0 || score !in 0..100) {
                return@mapNotNull null
            }
            val monthRows = row.optJSONArray("observed_months") ?: return@mapNotNull null
            val months = (0 until monthRows.length()).map { monthRows.optInt(it, -1) }
                .filter { it in 1..12 }.distinct().sorted()
            if (months.isEmpty()) return@mapNotNull null
            CloudflareIncomeAdviceCandidate(
                code = code,
                name = name,
                currency = currency,
                annualDividendPerShare = annualDps,
                annualDividendBasis = row.optString("annual_dividend_basis", "unknown"),
                observedMonths = months,
                monthlyEstimatePer100Shares = monthlyEstimate,
                score = score
            )
        }
        return CloudflareIncomeAdviceCatalog(generation, generatedAt, candidates, rawJson)
    }

    fun popularStocks(root: JSONObject, date: String, safeOffset: Int, safeLimit: Int): CloudflarePopularStocksPage {
        val rows = root.optJSONArray("items")
        val items = if (rows == null) emptyList() else (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val code = row.optString("code").trim().uppercase()
            val name = row.optString("name").trim()
            val currentPrice = row.numberOrNull("current_price") ?: return@mapNotNull null
            val acquisitionPrice = row.numberOrNull("acquisition_price") ?: return@mapNotNull null
            val tradingValue = row.numberOrNull("estimated_average_trading_value_20d") ?: return@mapNotNull null
            if (!isSecurityCode(code) || name.isBlank() || !PortfolioMath.validMoney(currentPrice) || !PortfolioMath.validMoney(acquisitionPrice) || currentPrice <= 0.0 || acquisitionPrice <= 0.0 || tradingValue <= 0.0) return@mapNotNull null
            val annualDividend = row.annualDividendPerShareOrNull()
            val dividendYield = annualDividend?.let { dividend ->
                (dividend / currentPrice * 100.0).takeIf { it.isFinite() && it in 0.0..100.0 }
            }
            CloudflarePopularStock(
                code = code,
                name = name,
                sector = row.optString("sector").takeIf(String::isNotBlank),
                currentPrice = currentPrice,
                acquisitionPrice = acquisitionPrice,
                acquisitionDate = row.optString("acquisition_date").ifBlank { date },
                annualDividendPerShare = annualDividend,
                dividendYield = dividendYield,
                tradingValue20d = tradingValue,
                isNoDividendConfirmed = row.hasConfirmedNoDividend()
            )
        }
        return CloudflarePopularStocksPage(
            items = items,
            nextOffset = root.optInt("next_offset", safeOffset + safeLimit),
            totalCount = root.optInt("total_count", safeOffset + safeLimit)
        )
    }

    fun stockAnalysis(root: JSONObject): CloudflareStockAnalysis? {
        val sourceValues = root.optJSONObject("values") ?: return null
        val keys = listOf(
            "per", "pbr", "payout_ratio", "equity_ratio", "operating_margin",
            "fcf_margin", "dividend_growth_years"
        )
        return CloudflareStockAnalysis(
            values = keys.associateWith { sourceValues.numberOrNull(it) }
        )
    }
}
