package com.kurogane.dividend.data

import com.kurogane.dividend.BuildConfig
import com.kurogane.dividend.notifications.TseTradingCalendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineDispatcher
import com.kurogane.dividend.model.PortfolioMath
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.io.IOException
import java.time.LocalDate

private val defaultMarketConnectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
private val sharedMarketRequests = MarketRequestSharing()
private const val NOTIFICATION_PRICE_BATCH_SIZE = 10

/** Explicit server invalidation is distinct from an omitted/not-yet-collected month. */
internal fun mergeMonthlyPriceCache(
    current: Map<String, CloudflareMonthlyPrice>,
    incoming: Map<String, CloudflareMonthlyPrice>,
    unverifiedMonths: Set<String>
): Map<String, CloudflareMonthlyPrice> = current.toMutableMap().apply {
    putAll(incoming)
    unverifiedMonths.forEach { remove(it) }
}

/** Public, read-only access to the app's Cloudflare D1/R2 data. No credentials belong in the APK. */
class CloudflareMarketRepository(
    baseUrl: String = BuildConfig.DIVIEW_D1_API_BASE_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    connectionFactory: (URL) -> HttpURLConnection = defaultMarketConnectionFactory
) {
    // Production repositories used by screens and WorkManager share in-flight I/O.
    // Injected transports remain isolated so tests/custom endpoints cannot cross-talk.
    private val transport = MarketHttpTransport(
        baseUrl, connectionFactory,
        if (connectionFactory === defaultMarketConnectionFactory) sharedMarketRequests else MarketRequestSharing()
    )
    @Volatile
    private var cachedSearchCatalogQuotes: CachedSearchCatalogQuotes? = null
    private val searchCatalogQuotesLock = Any()
    @Volatile private var legacyQuoteEndpoint = false
    private val searchResults = SearchResultCache()
    private val searchQuotes = SearchQuoteCache()

    fun cachedSearchMatches(query: String): List<CloudflareSearchHit> = searchResults.matching(query)

    suspend fun searchSecurities(query: String): List<CloudflareSearchHit> = withContext(ioDispatcher) {
        if (query.isBlank()) return@withContext emptyList()
        require(query.length <= 256) { "検索文字列が長すぎます" }
        val key = query.trim()
        searchResults.get(key)?.let { return@withContext it }
        val encoded = URLEncoder.encode(key, Charsets.UTF_8.name())
        val root = transport.getJson("/api/v1/security-search?q=$encoded")
        searchResults.observeGeneration(root.stringOrNull("generation")?.let {
            "$it|"+(root.stringOrNull("identity_review_revision") ?: "")
        })
        val hits = MarketQuoteJson.searchHits(root) ?: return@withContext emptyList()
        searchResults.put(key, hits)
        hits
    }

    suspend fun fetchSecurityCategories(codes: Collection<String>): Map<String, String?> = withContext(ioDispatcher) {
        val requested = codes.map(::normalizeJapaneseSecurityCode).distinct()
        require(requested.all { it.matches(Regex("[A-Z0-9]{4,5}")) }) { "銘柄コードが正しくありません" }
        if (requested.isEmpty()) return@withContext emptyMap()
        buildMap {
            for (batch in requested.chunked(200)) {
                val encoded = URLEncoder.encode(batch.joinToString(","), Charsets.UTF_8.name())
                val root = transport.getJson("/api/v1/security-categories?codes=$encoded")
                val categories = root.optJSONObject("categories")
                    ?: throw IOException("Cloudflareの銘柄カテゴリ一覧がありません")
                categories.keys().forEach { code ->
                    if (code !in batch) return@forEach
                    val category = if (categories.isNull(code)) null else categories.getString(code)
                    if (category != null && !category.matches(Regex("\\d{3}"))) {
                        throw IOException("Cloudflareの銘柄カテゴリが正しくありません")
                    }
                    put(code, category)
                }
            }
        }
    }

    fun cachedSearchQuotes(codes: Collection<String>): Map<String, CloudflareSearchQuote> = searchQuotes.get(codes)

    suspend fun fetchCachedSearchQuotes(codes: Collection<String>): Map<String, CloudflareSearchQuote> {
        val requested = codes.map { it.trim().uppercase(java.util.Locale.ROOT) }.filter(::isSecurityCode).distinct()
        val cached = searchQuotes.get(requested)
        val missing = requested.filterNot { it in cached }
        if (missing.isEmpty()) return cached
        val fresh = try {
            fetchSearchQuotes(missing)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (cached.isNotEmpty()) return cached
            throw error
        }
        searchQuotes.put(fresh)
        return cached + fresh
    }

    suspend fun fetchSearchQuotes(codes: Collection<String>, allowCatalogFallback: Boolean = true): Map<String, CloudflareSearchQuote> = withContext(ioDispatcher) {
        val requestedCodes = codes.map { it.trim().uppercase(java.util.Locale.ROOT) }
            .filter(::isSecurityCode)
            .distinct()
        if (requestedCodes.isEmpty()) return@withContext emptyMap()
        val encodedCodes = URLEncoder.encode(requestedCodes.joinToString(","), Charsets.UTF_8.name())
        val liveQuotes = try {
            MarketQuoteJson.parseSearchQuotes(transport.getJson("/api/v1/live-quotes?codes=$encodedCodes"), requestedCodes.toSet())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!allowCatalogFallback) throw error
            emptyMap()
        }
        val needsCatalogFallback = requestedCodes.any { code ->
            val quote = liveQuotes[code]
            quote?.price == null || quote.yieldRate == null
        }
        if (!needsCatalogFallback || !allowCatalogFallback) return@withContext liveQuotes

        val catalogQuotes = searchCatalogQuotes()
        buildMap {
            for (code in requestedCodes) {
                val live = liveQuotes[code]
                val catalog = catalogQuotes[code]
                val price = live?.price ?: catalog?.price
                val annualDividend = live?.annualDividendPerShare
                val yieldRate = live?.yieldRate ?: catalog?.yieldRate
                val yieldAsOf = live?.yieldAsOf ?: catalog?.yieldAsOf
                val isNoDividendConfirmed = live?.isNoDividendConfirmed == true
                val hasDividendStatus = live?.hasDividendStatus == true
                if (price != null || yieldRate != null || annualDividend != null) {
                    put(code, CloudflareSearchQuote(
                        price, yieldRate, annualDividend, isNoDividendConfirmed, hasDividendStatus,
                        live?.quoteDate ?: catalog?.quoteDate, yieldAsOf,
                        live?.yieldSource ?: catalog?.yieldSource
                    ))
                }
            }
        }
    }

    private fun searchCatalogQuotes(): Map<String, CloudflareSearchQuote> {
        val now = System.nanoTime() / NANOS_PER_MILLISECOND
        cachedSearchCatalogQuotes?.let { cached ->
            if (now - cached.loadedAtElapsedMillis in 0 until SEARCH_CATALOG_CACHE_MILLIS) {
                return cached.quotesByCode
            }
        }
        return synchronized(searchCatalogQuotesLock) {
            val lockedNow = System.nanoTime() / NANOS_PER_MILLISECOND
            cachedSearchCatalogQuotes?.let { cached ->
                if (lockedNow - cached.loadedAtElapsedMillis in 0 until SEARCH_CATALOG_CACHE_MILLIS) {
                    return@synchronized cached.quotesByCode
                }
            }
            cacheSearchCatalog(transport.getJson("/api/v1/search-catalog"), lockedNow)
        }
    }

    private fun cacheSearchCatalog(root: JSONObject, loadedAt: Long): Map<String, CloudflareSearchQuote> {
        searchResults.observeGeneration(root.stringOrNull("generation")?.let {
            "$it|"+(root.stringOrNull("identity_review_revision") ?: "")
        })
        val quotes = MarketQuoteJson.searchCatalogQuotes(root)
        // Empty responses must not leave an older dividend or price snapshot active.
        cachedSearchCatalogQuotes = quotes.takeIf { it.isNotEmpty() }
            ?.let { CachedSearchCatalogQuotes(loadedAt, it) }
        return quotes
    }

    private companion object {
        const val SEARCH_CATALOG_CACHE_MILLIS = 5L * 60L * 1_000L
        const val NANOS_PER_MILLISECOND = 1_000_000L
    }

    suspend fun getSecurity(code: String, allowCatalogFallback: Boolean = true,
                           includeHistoryBounds: Boolean = true): CloudflareSecurity? = withContext(ioDispatcher) {
        val normalized = PortfolioMath.normalizeCode(code)
        require(isSecurityCode(normalized)) { "銘柄コードが正しくありません" }
        val safeCode = URLEncoder.encode(normalized, Charsets.UTF_8.name())
        val historyQuery = if (includeHistoryBounds) "" else "?include_history_bounds=false"
        val root = try { transport.getJson("/api/v1/securities/$safeCode$historyQuery") }
            catch (error: MarketHttpException) { if (error.status == 404) return@withContext null else throw error }
        val listingStatus = root.stringOrNull("listing_status")
        val identityStatus = root.stringOrNull("identity_status")
        if (listingStatus == "inactive" || isIdentityQuarantined(identityStatus)) searchResults.forgetCode(normalized)
        // Explicitly unavailable current listings must not be resurrected from an older bulk quote cache.
        val catalogQuote = if (allowCatalogFallback && listingStatus != "inactive" && !isIdentityQuarantined(identityStatus) &&
            root.stringOrNull("quote_status") != "unavailable") runCatching { searchCatalogQuotes()[normalized] }.getOrNull() else null
        require(root.optString("code", normalized).equals(normalized, true)) { "Security response code mismatch" }
        MarketQuoteJson.security(root, normalized, catalogQuote, listingStatus, identityStatus)
    }

    suspend fun getStockAnalysis(code: String): CloudflareStockAnalysis? = withContext(ioDispatcher) {
        require(isSecurityCode(PortfolioMath.normalizeCode(code))) { "銘柄コードが正しくありません" }
        val safeCode = URLEncoder.encode(code.trim(), Charsets.UTF_8.name())
        val root = runCatchingCancellable { transport.getJson("/api/v1/analysis/$safeCode") }.getOrNull()
            ?: return@withContext null
        MarketQuoteJson.stockAnalysis(root)
    }

    /** Fetches the published end-of-day catalog. Prices are never refreshed live by the app. */
    suspend fun fetchPriceCatalogSnapshot(): CloudflarePriceCatalogSnapshot = withContext(ioDispatcher) {
        // Keep explicit catalog refreshes fresh, while making their response
        // available to subsequent search/detail fallback without another download.
        val root = synchronized(searchCatalogQuotesLock) {
            transport.getJson("/api/v1/search-catalog").also {
                cacheSearchCatalog(it, System.nanoTime() / NANOS_PER_MILLISECOND)
            }
        }
        MarketQuoteJson.priceCatalog(root)
    }

    /** Fetches requested notification quotes from existing YFinance v2 security records only. */
    suspend fun fetchTargetedPriceSnapshot(
        codes: Collection<String>,
        marketDataDate: LocalDate = TseTradingCalendar.latestCompletedSessionDate(),
        expectedRunId: String? = null,
        requireExactSession: Boolean = false,
    ): CloudflarePriceCatalogSnapshot = withContext(ioDispatcher) {
        val requestedCodes = codes.map(::normalizeJapaneseSecurityCode)
            .filter { it.matches(Regex("[A-Z0-9]{4,5}")) }
            .distinct()
        if (requestedCodes.isEmpty()) return@withContext CloudflarePriceCatalogSnapshot(emptyMap(), null)

        val requestedDate = marketDataDate.toString()
        var generation = expectedRunId
        var identityRevision: String? = null
        var identityRevisionObserved = false
        val identityCodes = linkedSetOf<String>()
        val quotes = linkedMapOf<String, CloudflareMarketQuote>()
        for (batch in requestedCodes.chunked(NOTIFICATION_PRICE_BATCH_SIZE)) {
            val requestBody = JSONObject()
                .put("codes", org.json.JSONArray(batch))
                .put("market_data_date", requestedDate)
            generation?.let { requestBody.put("run_id", it) }
            val response = try {
                // Some deployments predate POST support. Fall back only on an explicit
                // method rejection, never on rate limits or publication conflicts.
                val posted = if (legacyQuoteEndpoint) null else try {
                    transport.postJson("/api/v1/notification-prices", requestBody)
                } catch (error: MarketHttpException) {
                    if (error.status != 405) throw error
                    legacyQuoteEndpoint = true
                    null
                }
                posted ?: run {
                    val codesParam = URLEncoder.encode(batch.joinToString(","), Charsets.UTF_8.name())
                    val pin = generation?.let { "&run_id=$it" }.orEmpty()
                    transport.getJson("/api/v1/live-quotes?codes=$codesParam$pin", bypassHttpCache = true)
                }
            } catch (error: MarketHttpException) {
                val retryable = error.status == 408 || error.status == 425 || error.status == 429 || error.status in 500..599
                if (generation == null || !retryable) throw error
                return@withContext CloudflarePriceCatalogSnapshot(
                    quotes = quotes.filterKeys { it !in identityCodes },
                    marketDataDate = generation.take(10),
                    generation = generation,
                    isComplete = false,
                    retryAfterSeconds = error.retryAfterSeconds,
                    identityReviewRevision = identityRevision,
                    identityReviewCodes = identityCodes.toSet()
                )
            } catch (error: IOException) {
                if (generation == null) throw error
                return@withContext CloudflarePriceCatalogSnapshot(
                    quotes = quotes.filterKeys { it !in identityCodes },
                    marketDataDate = generation.take(10),
                    generation = generation,
                    isComplete = false,
                    identityReviewRevision = identityRevision,
                    identityReviewCodes = identityCodes.toSet()
                )
            }
            val (responseGeneration, responseMarketDate) = MarketQuoteJson.targetedHeader(response, requestedDate)
            if (generation != null && generation != responseGeneration) {
                throw IOException("Cloudflareの銘柄別価格応答でカタログ世代が一致しません")
            }
            generation = responseGeneration
            val responseIdentityRevision = response.stringOrNull("identity_review_revision")
            if (identityRevisionObserved && identityRevision != responseIdentityRevision)
                throw IOException("Issuer identity review revision changed during price refresh")
            identityRevision = responseIdentityRevision
            identityRevisionObserved = true
            response.optJSONArray("identity_review_codes")?.let { rows ->
                for (i in 0 until rows.length()) {
                    val code = rows.optString(i)
                    if (isSecurityCode(code)) identityCodes += code
                }
            }
            searchResults.observeGeneration("$generation|"+(identityRevision ?: ""))
            // Do not keep requesting additional batches if today's catalog is not published yet.
            if (requireExactSession && responseMarketDate != requestedDate) {
                return@withContext CloudflarePriceCatalogSnapshot(emptyMap(), responseMarketDate, generation,
                    identityReviewRevision = identityRevision, identityReviewCodes = identityCodes.toSet())
            }

            MarketQuoteJson.readTargetedQuotesInto(response, batch, responseMarketDate, quotes)
        }
        CloudflarePriceCatalogSnapshot(quotes.filterKeys { it !in identityCodes }, generation?.take(10), generation,
            identityReviewRevision = identityRevision, identityReviewCodes = identityCodes.toSet())
    }

    suspend fun fetchPriceQuotes(): Map<String, CloudflareMarketQuote> = fetchPriceCatalogSnapshot().quotes

    suspend fun fetchPriceCatalog(): Map<String, Double> = fetchPriceQuotes().mapValues { it.value.price }

    fun parseIncomeAdviceCatalog(rawJson: String): CloudflareIncomeAdviceCatalog =
        MarketQuoteJson.parseIncomeAdviceCatalog(rawJson)

    suspend fun fetchIncomeAdviceCatalog(): CloudflareIncomeAdviceCatalog = withContext(ioDispatcher) {
        val raw = transport.getJson("/api/v1/income-advice-candidates").toString()
        parseIncomeAdviceCatalog(raw)
    }

    /** Returns a page of R2-ranked stocks with current and five-year reference prices from the database. */
    suspend fun fetchPopularStocks(offset: Int, date: String, limit: Int = 1): CloudflarePopularStocksPage = withContext(ioDispatcher) {
        require(date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "日付はyyyy-MM-dd形式で指定してください" }
        LocalDate.parse(date)
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 20)
        val encodedDate = URLEncoder.encode(date, Charsets.UTF_8.name())
        val root = transport.getJson("/api/v1/popular-holdings?offset=$safeOffset&limit=$safeLimit&date=$encodedDate")
        MarketQuoteJson.popularStocks(root, date, safeOffset, safeLimit)
    }

    /** Returns month-end closes from R2 for up to 20 listed Japanese securities. */
    suspend fun fetchMonthlyPriceHistory(codes: List<String>, months: List<String>): List<CloudflareMonthlyPriceSeries> = withContext(Dispatchers.IO) {
        val normalizedCodes = codes.map(::normalizeJapaneseSecurityCode).distinct()
        require(normalizedCodes.isNotEmpty() && normalizedCodes.size <= 20 && normalizedCodes.all { it.matches(Regex("[A-Z0-9]{4,5}")) }) {
            "銘柄コードは日本株20銘柄以内で指定してください"
        }
        val monthKeys = months.distinct()
        require(monthKeys.isNotEmpty() && monthKeys.size <= 12 && monthKeys.all { it.matches(Regex("\\d{4}-(0[1-9]|1[0-2])")) }) {
            "対象月は12か月以内のyyyy-MM形式で指定してください"
        }
        val encodedCodes = URLEncoder.encode(normalizedCodes.joinToString(","), Charsets.UTF_8.name())
        val encodedMonths = URLEncoder.encode(monthKeys.joinToString(","), Charsets.UTF_8.name())
        val root = transport.getJson("/api/v1/monthly-price-history?codes=$encodedCodes&months=$encodedMonths")
        MarketHistoryJson.monthlyPrices(root, normalizedCodes, monthKeys)
    }

    /** Returns split and reverse-split events from the published yfinance R2 history. */
    suspend fun fetchShareSplitHistory(code: String, from: LocalDate, to: LocalDate): CloudflareShareSplitHistory = withContext(ioDispatcher) {
        val normalizedCode = normalizeJapaneseSecurityCode(code)
        require(normalizedCode.matches(Regex("[A-Z0-9]{4,5}")) && from <= to && to.year - from.year <= 9) {
            "銘柄コードまたは対象期間が正しくありません"
        }
        val safeCode = URLEncoder.encode(normalizedCode, Charsets.UTF_8.name())
        val encodedFrom = URLEncoder.encode(from.toString(), Charsets.UTF_8.name())
        val encodedTo = URLEncoder.encode(to.toString(), Charsets.UTF_8.name())
        val root = transport.getJson("/api/v1/share-split-history?code=$safeCode&from=$encodedFrom&to=$encodedTo")
        MarketHistoryJson.shareSplits(root, normalizedCode, from, to)
    }

    /** Returns dividend months observed in the last 365 days from the Cloudflare R2 history. */
    suspend fun fetchDividendMonths(
        symbols: List<String>,
        eventYear: Int? = null,
        eventYears: List<Int>? = null
    ): CloudflareDividendMonths = withContext(ioDispatcher) {
        val normalizedSymbols = symbols.map { it.trim().uppercase(java.util.Locale.ROOT) }.distinct()
        require(normalizedSymbols.isNotEmpty() && normalizedSymbols.size <= 50 &&
            normalizedSymbols.all { it.matches(Regex("[A-Z0-9.^_=-]{1,32}")) }) {
            "配当履歴の銘柄コードは1〜50件で指定してください"
        }
        require(eventYear == null || eventYears == null) { "配当履歴の年指定は1種類だけ指定してください" }
        require(eventYears == null || (eventYears.size in 1..10 && eventYears.distinct().size == eventYears.size &&
            eventYears.all { it in 1900..LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).year })) {
            "配当履歴の対象年は1〜10年で指定してください"
        }
        val encodedSymbols = URLEncoder.encode(normalizedSymbols.joinToString(","), Charsets.UTF_8.name())
        val eventYearQuery = when {
            eventYear != null -> "&event_year=$eventYear"
            eventYears != null -> "&event_years=${eventYears.joinToString(",")}"
            else -> ""
        }
        val root = transport.getJson("/api/v1/dividend-months?symbols=$encodedSymbols$eventYearQuery")
        MarketHistoryJson.dividendMonths(root, normalizedSymbols.toSet())
    }

    suspend fun financialDocument(code: String): JSONObject? = withContext(ioDispatcher) {
        val normalized = normalizeJapaneseSecurityCode(code)
        if (!normalized.matches(Regex("[A-Z0-9]{4,5}"))) return@withContext null
        try { transport.getJson("/api/v1/financial-data/$normalized") }
        catch (error: MarketHttpException) { if (error.status == 404) null else throw error }
    }

    suspend fun financialDataRevision(): String? = withContext(ioDispatcher) {
        try {
            transport.getJson("/api/v1/financial-data/revision", bypassHttpCache = true)
                .optString("revision")
                .takeIf { it.matches(Regex("[a-fA-F0-9-]{16,64}")) }
        } catch (error: MarketHttpException) {
            if (error.status == 404 || error.status == 503) null else throw error
        }
    }

}
object PriceRefreshPolicy {
    private const val MINIMUM_INTERVAL_MILLIS = 12L * 60L * 60L * 1_000L
    private val japanZone = java.time.ZoneId.of("Asia/Tokyo")

    fun shouldFetch(
        nowEpochMillis: Long,
        lastFetchEpochMillis: Long,
        lastFetchJapanDate: String?
    ): Boolean {
        val nowInJapan = java.time.Instant.ofEpochMilli(nowEpochMillis).atZone(japanZone)
        val todayInJapan = nowInJapan.toLocalDate().toString()
        if (lastFetchJapanDate == todayInJapan) return false
        if (isFutureJapanDate(nowEpochMillis, lastFetchJapanDate)) return false
        if (lastFetchEpochMillis > 0L) {
            return nowEpochMillis >= lastFetchEpochMillis &&
                nowEpochMillis - lastFetchEpochMillis >= MINIMUM_INTERVAL_MILLIS
        }
        // Older per-day caches did not persist a timestamp. If yesterday is the
        // last known fetch date, wait until noon so even a late-day fetch was
        // followed by at least twelve hours.
        if (runCatching { LocalDate.parse(lastFetchJapanDate) }.getOrNull() == nowInJapan.toLocalDate().minusDays(1) &&
            nowInJapan.toLocalTime() < java.time.LocalTime.NOON) return false
        return true
    }

    fun japanDate(epochMillis: Long): String =
        java.time.Instant.ofEpochMilli(epochMillis).atZone(japanZone).toLocalDate().toString()

    internal fun isFutureJapanDate(epochMillis: Long, cachedDate: String?): Boolean =
        runCatching { LocalDate.parse(cachedDate) }.getOrNull()?.isAfter(
            java.time.Instant.ofEpochMilli(epochMillis).atZone(japanZone).toLocalDate()) == true
}
