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
import java.net.URI
import java.io.IOException
import java.time.LocalDate

private val defaultMarketConnectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
private val sharedMarketRequests = MarketRequestSharing()
private const val NOTIFICATION_PRICE_BATCH_SIZE = 10

data class CloudflareSearchHit(
    val code: String,
    val name: String,
    val cachedPrice: Double? = null,
    val annualDividendPerShare: Double? = null,
    val industry: String? = null,
    val marketYieldRate: Double? = null,
    val isNoDividendConfirmed: Boolean = false,
    val yieldSource: String? = null,
    val listingStatus: String? = null,
    val quoteDate: String? = null
)

data class CloudflareSearchQuote(
    val price: Double?,
    val yieldRate: Double?,
    val annualDividendPerShare: Double? = null,
    val isNoDividendConfirmed: Boolean = false,
    val hasDividendStatus: Boolean = false,
    val quoteDate: String? = null,
    val yieldAsOf: String? = null,
    val yieldSource: String? = null
)

internal class SearchResultCache(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMillis: Long = 24 * 60 * 60 * 1_000L,
    private val maxEntries: Int = 100
) {
    private data class Entry(val loadedAt: Long, val hits: List<CloudflareSearchHit>)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    private var generation: String? = null

    @Synchronized fun observeGeneration(value: String?) {
        if (value.isNullOrBlank()) return
        if (generation != value) entries.clear()
        generation = value
    }

    @Synchronized fun forgetCode(code: String) {
        entries.entries.removeAll { entry -> entry.value.hits.any { it.code == code } }
    }

    @Synchronized fun get(query: String): List<CloudflareSearchHit>? {
        val entry = entries[query] ?: return null
        if (nowMillis() - entry.loadedAt !in 0 until ttlMillis) {
            entries.remove(query)
            return null
        }
        return entry.hits
    }

    @Synchronized fun matching(query: String): List<CloudflareSearchHit> {
        val needle = java.text.Normalizer.normalize(query.trim(), java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT)
        if (needle.isEmpty()) return emptyList()
        val now = nowMillis()
        val iterator = entries.entries.iterator()
        val matches = linkedMapOf<String, CloudflareSearchHit>()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (now - entry.loadedAt !in 0 until ttlMillis) {
                iterator.remove()
                continue
            }
            entry.hits.forEach { hit ->
                val code = java.text.Normalizer.normalize(hit.code, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
                val name = java.text.Normalizer.normalize(hit.name, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT)
                if (code.contains(needle) || name.contains(needle)) matches.putIfAbsent(hit.code, hit)
            }
        }
        return matches.values.take(30)
    }

    @Synchronized fun put(query: String, hits: List<CloudflareSearchHit>) {
        // Search identity can be retained longer than market values. Quotes are refreshed separately.
        entries[query] = Entry(nowMillis(), hits.map { hit ->
            hit.copy(cachedPrice = null, annualDividendPerShare = null, marketYieldRate = null,
                isNoDividendConfirmed = false, yieldSource = null, quoteDate = null)
        })
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}

internal class SearchQuoteCache(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMillis: Long = 24 * 60 * 60 * 1_000L,
    private val maxEntries: Int = 1_000
) {
    private data class Entry(val loadedAt: Long, val quote: CloudflareSearchQuote)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    @Synchronized fun get(codes: Collection<String>): Map<String, CloudflareSearchQuote> {
        val now = nowMillis()
        return buildMap {
            codes.forEach { raw ->
                val code = raw.trim().uppercase(java.util.Locale.ROOT)
                val entry = this@SearchQuoteCache.entries[code] ?: return@forEach
                if (now - entry.loadedAt !in 0 until ttlMillis) this@SearchQuoteCache.entries.remove(code)
                else put(code, entry.quote)
            }
        }
    }

    @Synchronized fun put(quotes: Map<String, CloudflareSearchQuote>) {
        val now = nowMillis()
        quotes.forEach { (raw, quote) ->
            val code = raw.trim().uppercase(java.util.Locale.ROOT)
            if (code.isNotEmpty()) entries[code] = Entry(now, quote)
        }
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
}

private data class CachedSearchCatalogQuotes(
    val loadedAtElapsedMillis: Long,
    val quotesByCode: Map<String, CloudflareSearchQuote>
)

data class CloudflareSecurity(
    val code: String,
    val name: String,
    val annualDividendPerShare: Double?,
    val marketPrice: Double?,
    val industry: String? = null,
    val marketYieldRate: Double? = null,
    val isNoDividendConfirmed: Boolean = false,
    val hasDividendStatus: Boolean = false,
    val dataRetrieval: CloudflareDataRetrieval? = null,
    val marketYieldSource: String? = null,
    val marketPreviousClose: Double? = null,
    val marketPriceChange: Double? = null,
    val marketPriceChangePercent: Double? = null,
    val marketPriceDate: String? = null,
    val marketPriceCurrency: String? = null,
    val listingStatus: String? = null,
    val listingCheckedAt: String? = null,
    val quoteStatus: String? = null,
    val edinetCode: String? = null,
    val isin: String? = null,
    val identityStatus: String? = null
)

data class CloudflareDataRetrieval(
    val yfinanceTicker: String?,
    val source: String?,
    val currency: String?,
    val lastAttemptAt: String?,
    val processingStatus: String?,
    val failureReason: String?,
    val dividendHistory: CloudflareDividendHistoryRetrieval?,
    val companyInfo: CloudflareCompanyInfoRetrieval? = null
)

data class CloudflareCompanyInfoRetrieval(
    val status: String?,
    val lastFetchedSessionDate: String?,
    val lastFetchedAt: String?,
    val fetchDateBasis: String?,
    val lastAttemptSessionDate: String?,
    val lastAttemptAt: String?,
    val lastAttemptStatus: String?,
    val refreshPending: Boolean,
    val failureClass: String?,
    val failureReason: String?
)

data class CloudflareDividendHistoryRetrieval(
    val status: String?,
    val lastAttemptStatus: String?,
    val source: String?,
    val storedHistoryStatus: String?,
    val storedHistoryStart: String?,
    val storedHistoryEnd: String?,
    val lastCoverageStart: String?,
    val lastCoverageEnd: String?
)

data class CloudflareStockAnalysis(
    val values: Map<String, Double?>
)

data class CloudflareMarketQuote(
    val price: Double,
    val annualDividendPerShare: Double?,
    val isNoDividendConfirmed: Boolean = false,
    val hasDividendStatus: Boolean = false,
    val yieldRate: Double? = null,
    val yieldAsOf: String? = null,
    val yieldSource: String? = null,
    val quoteDate: String? = null,
    val sourceLabel: String? = null,
    val licenseNote: String? = null,
    val processedBy: String? = null,
    val previousClose: Double? = null,
    val currency: String? = null
)

data class CloudflarePriceCatalogSnapshot(
    val quotes: Map<String, CloudflareMarketQuote>,
    val marketDataDate: String?,
    val generation: String? = null,
    val isComplete: Boolean = true,
    val retryAfterSeconds: Long? = null,
    val identityReviewRevision: String? = null,
    val identityReviewCodes: Set<String> = emptySet()
)

data class CloudflareIncomeAdviceCandidate(
    val code: String,
    val name: String,
    val currency: String,
    val annualDividendPerShare: Double,
    val annualDividendBasis: String,
    val observedMonths: List<Int>,
    val monthlyEstimatePer100Shares: Double,
    val score: Int
)

data class CloudflareIncomeAdviceCatalog(
    val generation: String,
    val generatedAt: String,
    val candidates: List<CloudflareIncomeAdviceCandidate>,
    val rawJson: String
)

data class CloudflarePopularStock(
    val code: String,
    val name: String,
    val sector: String?,
    val currentPrice: Double,
    val acquisitionPrice: Double,
    val acquisitionDate: String,
    val annualDividendPerShare: Double?,
    val dividendYield: Double?,
    val tradingValue20d: Double,
    val isNoDividendConfirmed: Boolean = false
)

data class CloudflarePopularStocksPage(
    val items: List<CloudflarePopularStock>,
    val nextOffset: Int,
    val totalCount: Int
)

data class CloudflareMonthlyPrice(
    val month: String,
    val date: String,
    val close: Double,
    val verifiedReferenceMonth: Boolean = false
)

data class CloudflareMonthlyPriceSeries(
    val code: String,
    val prices: List<CloudflareMonthlyPrice>,
    val unverifiedMonths: Set<String> = emptySet()
)

/** Explicit server invalidation is distinct from an omitted/not-yet-collected month. */
internal fun mergeMonthlyPriceCache(
    current: Map<String, CloudflareMonthlyPrice>,
    incoming: Map<String, CloudflareMonthlyPrice>,
    unverifiedMonths: Set<String>
): Map<String, CloudflareMonthlyPrice> = current.toMutableMap().apply {
    putAll(incoming)
    unverifiedMonths.forEach { remove(it) }
}

data class CloudflareShareSplitEvent(
    val date: LocalDate,
    val ratio: Double
)

data class CloudflareShareSplitHistory(
    val code: String,
    val historyStatus: String,
    val events: List<CloudflareShareSplitEvent>
)

data class CloudflareDividendMonths(
    val asOf: LocalDate,
    val monthsBySymbol: Map<String, List<Int>>,
    val eventsBySymbol: Map<String, List<CloudflareDividendEvent>> = emptyMap(),
    val upcomingEventsBySymbol: Map<String, CloudflareUpcomingDividendEvent> = emptyMap(),
    val historyStatusBySymbol: Map<String, String> = emptyMap(),
    val requestedEventYearsBySymbol: Map<String, List<Int>> = emptyMap(),
    val verifiedEventYearsBySymbol: Map<String, Set<Int>> = emptyMap()
)

data class CloudflareDividendEvent(
    val date: LocalDate,
    val amountPerShare: Double,
    val finalRightsDate: LocalDate? = null,
    val recordDate: LocalDate? = null,
    val paymentStartDate: LocalDate? = null
)

data class CloudflareUpcomingDividendEvent(
    val exDividendDate: LocalDate,
    val finalRightsDate: LocalDate? = null,
    val recordDate: LocalDate? = null,
    val paymentStartDate: LocalDate? = null,
    val estimatedFromHistory: Boolean = false
)

/** Public, read-only access to the app's Cloudflare D1/R2 data. No credentials belong in the APK. */
class CloudflareMarketRepository(
    private val baseUrl: String = BuildConfig.DIVIEW_D1_API_BASE_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectionFactory: (URL) -> HttpURLConnection = defaultMarketConnectionFactory
) {
    // Production repositories used by screens and WorkManager share in-flight I/O.
    // Injected transports remain isolated so tests/custom endpoints cannot cross-talk.
    private val requests = if (connectionFactory === defaultMarketConnectionFactory) sharedMarketRequests else MarketRequestSharing()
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
        val root = getJson("/api/v1/security-search?q=$encoded")
        searchResults.observeGeneration(root.stringOrNull("generation")?.let {
            "$it|"+(root.stringOrNull("identity_review_revision") ?: "")
        })
        val rows = root.optJSONArray("items") ?: return@withContext emptyList()
        val hits = (0 until rows.length()).mapNotNull { index ->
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
                val root = getJson("/api/v1/security-categories?codes=$encoded")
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
            parseSearchQuotes(getJson("/api/v1/live-quotes?codes=$encodedCodes"), requestedCodes.toSet())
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
            cacheSearchCatalog(getJson("/api/v1/search-catalog"), lockedNow)
        }
    }

    private fun cacheSearchCatalog(root: JSONObject, loadedAt: Long): Map<String, CloudflareSearchQuote> {
        searchResults.observeGeneration(root.stringOrNull("generation")?.let {
            "$it|"+(root.stringOrNull("identity_review_revision") ?: "")
        })
        val rows = root.optJSONArray("items")
            ?: throw IOException("Cloudflareの銘柄カタログにitemsがありません")
        val quotes = buildMap {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val code = row.optString("code").trim().uppercase(java.util.Locale.ROOT)
                if (!isSecurityCode(code)) continue
                val quote = parseSearchQuote(row) ?: continue
                put(code, quote)
            }
        }
        // Empty responses must not leave an older dividend or price snapshot active.
        cachedSearchCatalogQuotes = quotes.takeIf { it.isNotEmpty() }
            ?.let { CachedSearchCatalogQuotes(loadedAt, it) }
        return quotes
    }

    private fun parseSearchQuotes(root: JSONObject, allowedCodes: Set<String>): Map<String, CloudflareSearchQuote> {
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
        val root = try { getJson("/api/v1/securities/$safeCode$historyQuery") }
            catch (error: MarketHttpException) { if (error.status == 404) return@withContext null else throw error }
        val dividend = root.optJSONObject("dividend")
        // Current annual DPS and yield are provided from the IRBANK v2 dividend index.
        // Calendar-year observed distributions remain a separate history series.
        val irbankDividend = dividend?.takeIf {
            it.has("yield_basis") || it.has("trailing_12_month_per_share") || it.optJSONObject("field_status") != null
        }
        val listingStatus = root.stringOrNull("listing_status")
        val identityStatus = root.stringOrNull("identity_status")
        if (listingStatus == "inactive" || isIdentityQuarantined(identityStatus)) searchResults.forgetCode(normalized)
        // Explicitly unavailable current listings must not be resurrected from an older bulk quote cache.
        val catalogQuote = if (allowCatalogFallback && listingStatus != "inactive" && !isIdentityQuarantined(identityStatus) &&
            root.stringOrNull("quote_status") != "unavailable") runCatching { searchCatalogQuotes()[normalized] }.getOrNull() else null
        require(root.optString("code", normalized).equals(normalized, true)) { "Security response code mismatch" }
        if (isIdentityQuarantined(identityStatus)) return@withContext CloudflareSecurity(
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
        CloudflareSecurity(
            code = root.optString("code", normalized).ifBlank { normalized }.also {
                require(it.equals(normalized, true)) { "応答の銘柄コードが一致しません" }
            },
            name = root.optString("name").takeIf(String::isNotBlank) ?: return@withContext null,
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

    suspend fun getStockAnalysis(code: String): CloudflareStockAnalysis? = withContext(ioDispatcher) {
        require(isSecurityCode(PortfolioMath.normalizeCode(code))) { "銘柄コードが正しくありません" }
        val safeCode = URLEncoder.encode(code.trim(), Charsets.UTF_8.name())
        val root = runCatchingCancellable { getJson("/api/v1/analysis/$safeCode") }.getOrNull()
            ?: return@withContext null
        val sourceValues = root.optJSONObject("values") ?: return@withContext null
        val keys = listOf(
            "per", "pbr", "payout_ratio", "equity_ratio", "operating_margin",
            "fcf_margin", "dividend_growth_years"
        )
        CloudflareStockAnalysis(
            values = keys.associateWith { sourceValues.numberOrNull(it) }
        )
    }

    /** Fetches the published end-of-day catalog. Prices are never refreshed live by the app. */
    suspend fun fetchPriceCatalogSnapshot(): CloudflarePriceCatalogSnapshot = withContext(ioDispatcher) {
        // Keep explicit catalog refreshes fresh, while making their response
        // available to subsequent search/detail fallback without another download.
        val root = synchronized(searchCatalogQuotesLock) {
            getJson("/api/v1/search-catalog").also {
                cacheSearchCatalog(it, System.nanoTime() / NANOS_PER_MILLISECOND)
            }
        }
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
        CloudflarePriceCatalogSnapshot(quotes, catalogDate,
            root.optString("generation").takeIf(String::isNotBlank))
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
                    postJson("/api/v1/notification-prices", requestBody)
                } catch (error: MarketHttpException) {
                    if (error.status != 405) throw error
                    legacyQuoteEndpoint = true
                    null
                }
                posted ?: run {
                    val codesParam = URLEncoder.encode(batch.joinToString(","), Charsets.UTF_8.name())
                    val pin = generation?.let { "&run_id=$it" }.orEmpty()
                    getJson("/api/v1/live-quotes?codes=$codesParam$pin", bypassHttpCache = true)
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
            val responseGeneration = response.optString("run_id").trim()
            val responseMarketDate = response.optString("market_data_date").trim()
            val validGeneration = responseGeneration.matches(Regex("\\d{4}-\\d{2}-\\d{2}(?:-[0-9a-f]{32})?"))
                && isIsoDate(responseGeneration.take(10))
            if (!response.optBoolean("complete", false) || !validGeneration || !isIsoDate(responseMarketDate)
                || responseMarketDate > requestedDate || responseGeneration.take(10) != responseMarketDate) {
                throw IOException("Cloudflareの銘柄別価格応答に有効な世代情報がありません")
            }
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
        CloudflarePriceCatalogSnapshot(quotes.filterKeys { it !in identityCodes }, generation?.take(10), generation,
            identityReviewRevision = identityRevision, identityReviewCodes = identityCodes.toSet())
    }

    private fun isIsoDate(value: String): Boolean = runCatching {
        LocalDate.parse(value).toString() == value
    }.getOrDefault(false)

    suspend fun fetchPriceQuotes(): Map<String, CloudflareMarketQuote> = fetchPriceCatalogSnapshot().quotes

    suspend fun fetchPriceCatalog(): Map<String, Double> = fetchPriceQuotes().mapValues { it.value.price }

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

    suspend fun fetchIncomeAdviceCatalog(): CloudflareIncomeAdviceCatalog = withContext(ioDispatcher) {
        val raw = getJson("/api/v1/income-advice-candidates").toString()
        parseIncomeAdviceCatalog(raw)
    }

    /** Returns a page of R2-ranked stocks with current and five-year reference prices from the database. */
    suspend fun fetchPopularStocks(offset: Int, date: String, limit: Int = 1): CloudflarePopularStocksPage = withContext(ioDispatcher) {
        require(date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "日付はyyyy-MM-dd形式で指定してください" }
        LocalDate.parse(date)
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 20)
        val encodedDate = URLEncoder.encode(date, Charsets.UTF_8.name())
        val root = getJson("/api/v1/popular-holdings?offset=$safeOffset&limit=$safeLimit&date=$encodedDate")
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
        CloudflarePopularStocksPage(
            items = items,
            nextOffset = root.optInt("next_offset", safeOffset + safeLimit),
            totalCount = root.optInt("total_count", safeOffset + safeLimit)
        )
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
        val root = getJson("/api/v1/monthly-price-history?codes=$encodedCodes&months=$encodedMonths")
        val rows = root.optJSONArray("items") ?: return@withContext emptyList()
        (0 until rows.length()).mapNotNull { index ->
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

    /** Returns split and reverse-split events from the published yfinance R2 history. */
    suspend fun fetchShareSplitHistory(code: String, from: LocalDate, to: LocalDate): CloudflareShareSplitHistory = withContext(ioDispatcher) {
        val normalizedCode = normalizeJapaneseSecurityCode(code)
        require(normalizedCode.matches(Regex("[A-Z0-9]{4,5}")) && from <= to && to.year - from.year <= 9) {
            "銘柄コードまたは対象期間が正しくありません"
        }
        val safeCode = URLEncoder.encode(normalizedCode, Charsets.UTF_8.name())
        val encodedFrom = URLEncoder.encode(from.toString(), Charsets.UTF_8.name())
        val encodedTo = URLEncoder.encode(to.toString(), Charsets.UTF_8.name())
        val root = getJson("/api/v1/share-split-history?code=$safeCode&from=$encodedFrom&to=$encodedTo")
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
        CloudflareShareSplitHistory(
            code = normalizedCode,
            historyStatus = root.optString("history_status", "not_fetched"),
            events = events
        )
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
        val root = getJson("/api/v1/dividend-months?symbols=$encodedSymbols$eventYearQuery")
        val asOf = runCatching { LocalDate.parse(root.optString("as_of")) }
            .getOrElse { throw IOException("Cloudflareの配当履歴日付が正しくありません", it) }
        val rows = root.optJSONArray("items") ?: throw IOException("Cloudflareの配当履歴にitemsがありません")
        val requested = normalizedSymbols.toSet()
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
        CloudflareDividendMonths(
            asOf, monthsBySymbol, eventsBySymbol, upcomingEventsBySymbol,
            historyStatusBySymbol, requestedEventYearsBySymbol, verifiedEventYearsBySymbol
        )
    }

    suspend fun financialDocument(code: String): JSONObject? = withContext(ioDispatcher) {
        val normalized = normalizeJapaneseSecurityCode(code)
        if (!normalized.matches(Regex("[A-Z0-9]{4,5}"))) return@withContext null
        try { getJson("/api/v1/financial-data/$normalized") }
        catch (error: MarketHttpException) { if (error.status == 404) null else throw error }
    }

    suspend fun financialDataRevision(): String? = withContext(ioDispatcher) {
        try {
            getJson("/api/v1/financial-data/revision", bypassHttpCache = true)
                .optString("revision")
                .takeIf { it.matches(Regex("[a-fA-F0-9-]{16,64}")) }
        } catch (error: MarketHttpException) {
            if (error.status == 404 || error.status == 503) null else throw error
        }
    }

    private fun getJson(path: String, bypassHttpCache: Boolean = false): JSONObject {
        val base = URI(baseUrl)
        require(base.scheme == "https" && !base.host.isNullOrBlank() && base.userInfo == null && base.query == null && base.fragment == null) { "Cloudflare API URLは認証情報を含まないHTTPSで設定してください" }
        val key = "${baseUrl.trimEnd('/')}$path|bypass=$bypassHttpCache"
        // Parse separately for each caller; JSONObject is mutable.
        return JSONObject(requests.read(key) { readJsonBody(path, bypassHttpCache) })
    }

    private fun postJson(path: String, body: JSONObject): JSONObject {
        val base = URI(baseUrl)
        require(base.scheme == "https" && !base.host.isNullOrBlank() && base.userInfo == null && base.query == null && base.fragment == null) {
            "Cloudflare API URLは認証情報を含まないHTTPSで設定してください"
        }
        val connection = connectionFactory(URL(baseUrl.trimEnd('/') + path))
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.doOutput = true
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val retryAfterSeconds = connection.getHeaderField("Retry-After")
                    ?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                throw MarketHttpException(status, retryAfterSeconds)
            }
            val response = connection.inputStream.use { it.readBoundedBytes(8 * 1024 * 1024).toString(Charsets.UTF_8) }
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun readJsonBody(path: String, bypassHttpCache: Boolean): String {
        val connection = connectionFactory(URL(baseUrl.trimEnd('/') + path))
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            if (bypassHttpCache) {
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store")
                connection.setRequestProperty("Pragma", "no-cache")
            }
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw MarketHttpException(status)
            val body = connection.inputStream.use { it.readBoundedBytes(8 * 1024 * 1024).toString(Charsets.UTF_8) }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONObject.numberOrNull(key: String): Double? =
        if (isNull(key) || !has(key)) null else optDouble(key).takeIf { it.isFinite() }

    private fun isSecurityCode(code: String) = code.matches(Regex("[A-Z0-9.\\-]{1,16}"))

}

private fun JSONObject.hasConfirmedNoDividend(): Boolean =
    optString("dividend_status").equals("no_dividend", ignoreCase = true) || optBoolean("is_no_dividend", false)

private fun JSONObject.stringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf(String::isNotBlank)

private fun JSONObject.hasUnknownDividendStatus(): Boolean =
    optString("dividend_status").equals("unknown", ignoreCase = true)

private fun JSONObject.annualDividendPerShareOrNull(): Double? {
    if (hasConfirmedNoDividend()) return 0.0
    if (hasTrailingTwelveMonthPeriod()) return null
    if (hasUnknownDividendStatus() && !hasConfirmedNoDividend()) return null
    val amount = if (!has("annual_dividend_per_share") || isNull("annual_dividend_per_share")) null
        else optDouble("annual_dividend_per_share").takeIf(Double::isFinite)
    return amount
        ?.takeIf { it >= 0.0 && PortfolioMath.validMoney(it) }
}

private fun JSONObject.hasTrailingTwelveMonthPeriod(): Boolean =
    optString("dividend_period") == "trailing_12_months"

private fun JSONObject.hasDividendStatus(): Boolean = has("dividend_status") || has("is_no_dividend")

class MarketHttpException(
    val status: Int,
    val retryAfterSeconds: Long? = null
) : IOException("Cloudflare API HTTP $status")

/** Refreshes at most once per Japan-local date and never more often than every twelve hours. */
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
