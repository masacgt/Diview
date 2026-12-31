package com.kurogane.dividend.data

import java.time.LocalDate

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
