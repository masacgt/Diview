package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.R
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.edit
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.taxFreeSharesAfterQuantityEdit
import com.kurogane.dividend.model.MonthlyDividend
import com.kurogane.dividend.model.RoadmapStep
import com.kurogane.dividend.model.StepStatus
import com.kurogane.dividend.data.defaultWatchlistStocks
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.WatchlistProjectionCache
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import com.kurogane.dividend.data.isIdentityQuarantined
import com.kurogane.dividend.data.updateAnnualDividend
import com.kurogane.dividend.data.resolveAnnualDividend
import com.kurogane.dividend.data.CloudflareIncomeAdviceCatalog
import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.data.CloudflareUpcomingDividendEvent
import com.kurogane.dividend.data.CloudflareSecurity
import com.kurogane.dividend.data.CloudflareStockAnalysis
import com.kurogane.dividend.data.CloudflareSearchHit
import com.kurogane.dividend.data.CloudflareSearchQuote
import com.kurogane.dividend.data.CloudflareMonthlyPriceSeries
import com.kurogane.dividend.data.mergeMonthlyPriceCache
import com.kurogane.dividend.data.CloudflareDataRetrieval
import com.kurogane.dividend.data.CloudflareCompanyInfoRetrieval
import com.kurogane.dividend.data.CloudflareDividendHistoryRetrieval
import com.kurogane.dividend.data.CloudflareShareSplitEvent
import com.kurogane.dividend.data.CloudflareShareSplitHistory
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.PriceRefreshPolicy
import com.kurogane.dividend.data.MarketFetchPolicy
import com.kurogane.dividend.data.MarketCatalogRefreshGate
import com.kurogane.dividend.data.ForegroundPriceRefreshPolicy
import com.kurogane.dividend.notifications.NotificationPriceCache
import com.kurogane.dividend.notifications.NotificationPriceTargets
import com.kurogane.dividend.data.Tse33IndustryMaster
import com.kurogane.dividend.data.SecurityCategoryCache
import com.kurogane.dividend.data.assetManagementSectorLabel
import com.kurogane.dividend.data.JPXTickSizeMaster
import com.kurogane.dividend.data.CsvHoldingRow
import com.kurogane.dividend.data.DvmBackupPreview
import com.kurogane.dividend.data.RestorePortfolioState
import com.kurogane.dividend.data.RestoreStorageChangedException
import com.kurogane.dividend.data.AcquisitionJpyBasisConflictException
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.data.LocalAutoBackupStatus
import com.kurogane.dividend.data.PortfolioImporter
import com.kurogane.dividend.data.runCatchingCancellable
import com.kurogane.dividend.model.HoldingAllocation
import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.AcquisitionJpyBasis
import com.kurogane.dividend.model.reconcileAcquisitionJpyBasis
import com.kurogane.dividend.model.PortfolioMath.refreshPayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.kurogane.dividend.data.FinancialData
import com.kurogane.dividend.data.ExchangeRate
import com.kurogane.dividend.data.ExchangeRateRepository
import com.kurogane.dividend.data.JapaneseSecurityIdentity
import com.kurogane.dividend.notifications.NotificationKind
import com.kurogane.dividend.notifications.NotificationSettings
import com.kurogane.dividend.notifications.NotificationStore
import com.kurogane.dividend.notifications.NotificationScheduler
import com.kurogane.dividend.notifications.DiviewNotifications

private const val ANNUAL_DPS_CONTRACT_VERSION = 3
private const val IRBANK_YIELD_CONTRACT_VERSION = 1

/** Own the entire cache/attempt/request lifecycle, including cancellation cleanup. */
internal class FinancialFetchGate {
    private val locks = mutableMapOf<String, Mutex>()

    suspend fun <T> run(code: String, fetch: suspend () -> T): T {
        val lock = synchronized(locks) { locks.getOrPut(code) { Mutex() } }
        // Waiters cannot enter request/attempt cleanup until they own the lock.
        // Re-evaluate generation, cache and throttle after the prior owner finishes.
        return lock.withLock { fetch() }
    }
}

internal fun useFinancialDailyCache(force: Boolean, requiresContractRefresh: Boolean, sameDay: Boolean) =
    !force && !requiresContractRefresh && sameDay

data class AssetManagementListItem(
    val id: String,
    val code: String,
    val displayName: String,
    val sector: String,
    val category: Category,
    val dividendMonths: List<Int>,
    val missingExchangeRate: Boolean,
    val sortValue: Double,
    val sortMissing: Boolean = false
)

data class AssetManagementSummary(
    val totalAssets: Double = 0.0,
    val totalCost: Double = 0.0,
    val totalGain: Double = 0.0,
    val gainPercent: Double = 0.0,
    val annualDividend: Double = 0.0,
    val netAnnualDividend: Double = 0.0,
    val roadmapDividend: Long = 0L,
    val averageYield: Double = 0.0,
    val hasMissingValuation: Boolean = false,
    val hasMissingIncludedValuation: Boolean = false,
    val hasMissingDividend: Boolean = false,
    val hasMissingIncludedDividend: Boolean = false
)

data class AssetManagementUpcomingDividend(
    val month: Int = 12,
    val name: String? = null,
    val dividendType: String? = null,
    val shares: Int = 0,
    val amount: Long = 0L
)

data class WatchlistSortSelection(
    val criteria: String,
    val direction: String
)

class DividendViewModel @JvmOverloads constructor(
    application: Application,
    private val refreshOnStart: Boolean = true,
    private val marketRepository: CloudflareMarketRepository = CloudflareMarketRepository(),
    private val notificationScheduler: (Context, NotificationSettings) -> Unit = NotificationScheduler::sync,
    private val priceClock: () -> Long = System::currentTimeMillis,
    private val elapsedClock: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val financialClock: () -> Long = System::currentTimeMillis
) : AndroidViewModel(application) {

    private val displaySettings = DisplaySettings(
        application.getSharedPreferences("display_preferences", Context.MODE_PRIVATE),
        onSaveFailure = { _saveError.value = getApplication<Application>().getString(R.string.setting_save_failed) }
    )
    private val marketPreferences = application.getSharedPreferences("cloudflare_market_cache", Context.MODE_PRIVATE)
    private val _financialCalendarYear = MutableStateFlow(com.kurogane.dividend.data.FinancialRolloverPolicy.year(financialClock()))
    val financialCalendarYear = _financialCalendarYear.asStateFlow()
    private var foregroundFinancialJob: Job? = null
    private val securityCategoryMutex = Mutex()
    private val securityCategoryAttempts = mutableMapOf<String, Long>()
    private val _securityCategoryCache = MutableStateFlow(
        SecurityCategoryCache.decode(marketPreferences.getString("security_categories_v1", null))
    )
    val securityCategories = _securityCategoryCache.map { cache ->
        cache.entries.mapValues { it.value.category }
    }.stateIn(viewModelScope, SharingStarted.Eagerly,
        _securityCategoryCache.value.entries.mapValues { it.value.category })
    private val marketQuoteCacheLock = Any()
    private val marketQuoteCache = MarketQuoteCache(marketPreferences)
    private val priceRefreshJournal = MarketPriceRefreshJournal(marketPreferences)
    private val _publishedJapaneseQuotes = MutableStateFlow<Map<String, com.kurogane.dividend.model.PublishedJapaneseQuote>>(emptyMap())
    internal val publishedJapaneseQuotes = _publishedJapaneseQuotes.asStateFlow()
    private val marketCatalogRefreshGate = MarketCatalogRefreshGate()
    private val startupPriceRefreshCompleted = CompletableDeferred<Unit>()
    private val foregroundPriceRefreshPolicy = ForegroundPriceRefreshPolicy()
    private var foregroundPriceRefreshJob: Job? = null
    private var foregroundPriceActive = false
    private val incomeAdviceMutex = Mutex()
    private val _incomeAdviceCatalog = MutableStateFlow(loadCachedIncomeAdviceCatalog())
    val incomeAdviceCatalog: StateFlow<CloudflareIncomeAdviceCatalog?> = _incomeAdviceCatalog.asStateFlow()
    private val _incomeAdviceFetchFailed = MutableStateFlow(marketPreferences.contains("income_advice_fetch_error"))
    val incomeAdviceFetchFailed: StateFlow<Boolean> = _incomeAdviceFetchFailed.asStateFlow()
    val watchlistSortSelection: StateFlow<WatchlistSortSelection?> = displaySettings.watchlistSortSelection
    private val dividendMonthRefreshMutex = Mutex()
    private val assetDataRefreshMutex = Mutex()

    private fun fetchFailed(key: String): Boolean = marketPreferences.getBoolean("${key}_failed", false)

    private fun recordFetchOutcome(key: String, failed: Boolean) {
        marketPreferences.edit().putBoolean("${key}_failed", failed).apply()
    }

    private fun shouldFetchMarketData(now: Long, key: String, dateKey: String, fallbackDate: String? = null): Boolean =
        MarketFetchPolicy.shouldFetch(now, marketPreferences.getLong(key, 0L),
            marketPreferences.getString(dateKey, null) ?: fallbackDate, fetchFailed(key))

    fun hasMissingJapaneseHoldingPrices(): Boolean = _holdings.value.any {
        it.category == Category.JAPAN && it.shares > 0 && (!it.price.isFinite() || it.price <= 0.0)
    }

    /** Retry only missing Japanese quotes; do not restart financial or foreign-stock requests. */
    fun retryMissingJapaneseHoldingPrices(): Job = viewModelScope.launch {
        restoration.await()
        assetDataRefreshMutex.withLock {
            applyCachedPrices()
            val codes = _holdings.value.filter {
                it.category == Category.JAPAN && it.shares > 0 && (!it.price.isFinite() || it.price <= 0.0)
            }.map { normalizeJapaneseSecurityCode(it.code) }.distinct()
            for (batch in codes.chunked(8)) coroutineScope {
                batch.map { code -> async { runCatchingCancellable { fetchCloudflareSecurityIfDue(code) } } }.awaitAll()
            }
        }
    }

    fun refreshAssetManagementSecurityCategories(): Job = viewModelScope.launch {
        restoration.await()
        refreshHoldingSecurityCategories()
    }

    /** Use the same security, financial and event sources as Stock Detail, with their daily caches. */
    fun refreshAssetManagementData(): Job {
        return viewModelScope.launch {
            restoration.await()
            launch { refreshHoldingSecurityCategories() }
            assetDataRefreshMutex.withLock {
                val targets = _holdings.value.filter { it.category != Category.FUND && it.shares > 0 }
                    .distinctBy { normalizedSecurityCode(it.code) }
                val year = LocalDate.now(ZoneId.of("Asia/Tokyo")).year
                for (batch in targets.chunked(8)) {
                    coroutineScope {
                        batch.map { holding -> async {
                            val code = normalizedSecurityCode(holding.code)
                            coroutineScope {
                                listOf(
                                    async {
                                        if (holding.category == Category.JAPAN) {
                                            runCatchingCancellable {
                                                fetchCloudflareSecurityIfDue(code)
                                            }
                                        }
                                    },
                                    async { runCatchingCancellable { fetchFinancialData(code) } },
                                    async {
                                        // Fetch the current year even when the saved month list is populated.
                                        // This supplies the same observed/next-event forecast as Stock Detail.
                                        yahooSymbol(holding.category, code)?.let { symbol ->
                                            runCatchingCancellable { refreshDividendMonthsForSecurity(symbol, listOf(year)) }
                                        }
                                    }
                                ).awaitAll()
                            }
                            refreshRuntimeValues(code)
                        } }.awaitAll()
                    }
                }
            }
        }
    }
    private suspend fun refreshHoldingSecurityCategories() = refreshSecurityCategories {
        _holdings.value.filter {
            it.category == Category.JAPAN && it.sector == "東証33業種未分類"
        }.map { it.code }
    }

    suspend fun refreshDetailSecurityCategory(code: String) = refreshSecurityCategories { listOf(code) }

    private suspend fun refreshSecurityCategories(rawCodes: () -> Collection<String>) = withContext(Dispatchers.IO) {
        securityCategoryMutex.withLock {
            val generation = dataGeneration.get()
            val now = System.currentTimeMillis()
            val codes = rawCodes().map(::normalizeJapaneseSecurityCode).filter { it.matches(Regex("[A-Z0-9]{4,5}")) }
            val due = _securityCategoryCache.value.dueCodes(codes, now).filter { code ->
                securityCategoryAttempts[code]?.let { now - it in 0 until 30_000L } != true
            }
            if (due.isEmpty()) return@withLock
            due.forEach { securityCategoryAttempts[it] = now }
            runCatchingCancellable {
                val categories = marketRepository.fetchSecurityCategories(due)
                if (categories.isEmpty()) return@runCatchingCancellable
                synchronized(financialGenerationLock) {
                    if (generation == dataGeneration.get()) {
                        val cache = _securityCategoryCache.value.updated(categories, System.currentTimeMillis())
                        check(marketPreferences.edit().putString("security_categories_v1", cache.encode()).commit())
                        _securityCategoryCache.value = cache
                    }
                }
            }
        }
    }

    private val localImportStore = LocalImportStore(application) {
        if (_saveError.value == null) _saveError.value = application.getString(R.string.auto_backup_pending_warning)
    }
    private val _shareholderBenefits = MutableStateFlow<Map<String, List<ShareholderBenefit>>>(emptyMap())
    val shareholderBenefits: StateFlow<Map<String, List<ShareholderBenefit>>> = _shareholderBenefits.asStateFlow()
    private var shareholderBenefitsSaveJob: Job? = null
    private val _yieldExcludedCodes = MutableStateFlow<Set<String>>(emptySet())
    val yieldExcludedCodes: StateFlow<Set<String>> = _yieldExcludedCodes.asStateFlow()
    private var yieldExcludedSaveJob: Job? = null
    private val _stockClimateOverrides = MutableStateFlow<Map<String, StockClimate>>(emptyMap())
    val stockClimateOverrides: StateFlow<Map<String, StockClimate>> = _stockClimateOverrides.asStateFlow()
    private var stockClimateSaveJob: Job? = null
    private val _dividendHistoryOverrides = MutableStateFlow<Map<String, List<DividendHistoryOverride>>>(emptyMap())
    val dividendHistoryOverrides: StateFlow<Map<String, List<DividendHistoryOverride>>> = _dividendHistoryOverrides.asStateFlow()
    private val dividendHistoryOverrideSaveMutex = Mutex()
    private val notificationStore = NotificationStore(application)
    private val notificationMutex = Mutex()
    private val _notificationSettings = MutableStateFlow(notificationStore.settings())
    val notificationSettings: StateFlow<NotificationSettings> = _notificationSettings.asStateFlow()
    private var hasRestoredLocalHoldings = false
    private val saveMutex = Mutex()
    private val saveRequests = Channel<Unit>(Channel.CONFLATED)
    private val restoration = CompletableDeferred<Unit>()
    private val _localDataRestored = MutableStateFlow(false)
    val localDataRestored: StateFlow<Boolean> = _localDataRestored.asStateFlow()
    private val holdingsLoadFailure = MutableStateFlow(false)
    internal val holdingsRestoreFailed: StateFlow<Boolean> = holdingsLoadFailure.asStateFlow()
    // Read the underlying values together on the UI thread, not asynchronously collected screen snapshots.
    internal fun currentAssetHoldingsReadiness() = com.kurogane.dividend.model.AssetHoldingsReadiness(
        restored = _localDataRestored.value,
        loadFailed = holdingsLoadFailure.value,
        hasRegisteredHoldings = _holdings.value.isNotEmpty()
    )
    private var holdingsLoadFailed: Boolean
        get() = holdingsLoadFailure.value
        set(value) { holdingsLoadFailure.value = value }
    private val watchlistLoadFailure = MutableStateFlow(false)
    private var watchlistLoadFailed: Boolean
        get() = watchlistLoadFailure.value
        set(value) { watchlistLoadFailure.value = value }
    val localAutoBackupStatus: StateFlow<LocalAutoBackupStatus> = combine(
        localImportStore.observeLocalAutoBackupStatus(), _localDataRestored, holdingsLoadFailure, watchlistLoadFailure
    ) { status, restored, holdingsFailed, watchlistFailed ->
        if (!restored) LocalAutoBackupStatus()
        else status.copy(recoveryRequired = status.recoveryRequired || holdingsFailed || watchlistFailed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalAutoBackupStatus())
    private val _localAutoBackupRetrying = MutableStateFlow(false)
    val localAutoBackupRetrying: StateFlow<Boolean> = _localAutoBackupRetrying.asStateFlow()

    fun retryLocalAutoBackup() {
        if (!_localDataRestored.value || holdingsLoadFailed || watchlistLoadFailed) return
        val status = localImportStore.localAutoBackupStatus()
        if (!status.pending || status.recoveryRequired || !_localAutoBackupRetrying.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                saveMutex.withLock {
                    withContext(Dispatchers.IO) { localImportStore.retryPendingAutoBackupFromSettings() }
                }
            } finally {
                _localAutoBackupRetrying.value = false
            }
        }
    }
    private val _saveError = MutableStateFlow<String?>(null)
    val saveError: StateFlow<String?> = _saveError.asStateFlow()

    var assetScrollIndex = 0
    var assetScrollOffset = 0
    var annualScrollIndex = 0
    var annualScrollOffset = 0
    var annualAnalysisScrollPositions: List<Pair<Int, Int>> = List(3) { 0 to 0 }
    var roadmapScrollIndex = 0
    var roadmapScrollOffset = 0
    var roadmapStageFilter = 1
    var watchlistScrollIndex = 0
    var watchlistScrollOffset = 0

    val isPrivacyActive: StateFlow<Boolean> = displaySettings.isPrivacyActive
    val themeMode: StateFlow<String> = displaySettings.themeMode
    val isOledBlack: StateFlow<Boolean> = displaySettings.isOledBlack
    val selectedAccent: StateFlow<String> = displaySettings.selectedAccent
    val taxRateMode: StateFlow<String> = displaySettings.taxRateMode
    val maskAtStartup: StateFlow<Boolean> = displaySettings.maskAtStartup
    val calculationBasis = displaySettings.calculationBasis
    val roadmapTargetYield = displaySettings.roadmapTargetYield
    val growthSimulatorMonthlyContribution = displaySettings.growthSimulatorMonthlyContribution
    val growthSimulatorDividendYield = displaySettings.growthSimulatorDividendYield
    val compositionThreshold = displaySettings.compositionThreshold
    val compositionOtherEnabled = displaySettings.compositionOtherEnabled
    val compositionChartMode = displaySettings.compositionChartMode
    val roadmapShareTab = displaySettings.roadmapShareTab
    val roadmapShareMasked = displaySettings.roadmapShareMasked
    val usTaxDeduction = displaySettings.usTaxDeduction
    val biometricEnabled = displaySettings.biometricEnabled

    fun saveWatchlistSortSelection(criteria: String, direction: String): Boolean = displaySettings.saveWatchlistSortSelection(criteria, direction)

    fun setCalculationBasis(basis: String) = displaySettings.setCalculationBasis(basis)

    fun setRoadmapTargetYield(value: Double) = displaySettings.setRoadmapTargetYield(value)

    fun setGrowthSimulatorMonthlyContribution(value: Long) = displaySettings.setGrowthSimulatorMonthlyContribution(value)

    fun setGrowthSimulatorDividendYield(value: Double) = displaySettings.setGrowthSimulatorDividendYield(value)

    fun setCompositionThreshold(value: Int) = displaySettings.setCompositionThreshold(value)

    fun updateCompositionThreshold(value: Int) = displaySettings.updateCompositionThreshold(value)

    fun persistCompositionThreshold() = displaySettings.persistCompositionThreshold()

    fun setCompositionOtherEnabled(enabled: Boolean) = displaySettings.setCompositionOtherEnabled(enabled)

    fun setCompositionChartMode(mode: String): Boolean = displaySettings.setCompositionChartMode(mode)

    fun setRoadmapShareTab(value: Int) = displaySettings.setRoadmapShareTab(value)

    fun setRoadmapShareMasked(value: Boolean) = displaySettings.setRoadmapShareMasked(value)

    private val _exchangeRate = MutableStateFlow<ExchangeRate?>(null)
    val exchangeRate = _exchangeRate.asStateFlow()
    private val _exchangeRateError = MutableStateFlow<String?>(null)
    val exchangeRateError = _exchangeRateError.asStateFlow()
    private var identities: Map<String, JapaneseSecurityIdentity> = emptyMap()
    private val _financialData = MutableStateFlow<Map<String, FinancialData>>(emptyMap())
    val financialData = _financialData.asStateFlow()

    /** Existing successful local cache date, never a request/attempt timestamp. */
    internal fun financialCacheDateForDisplay(code: String): String? =
        runCatching { marketPreferences.getString("financial_date_${normalizeJapaneseSecurityCode(code)}", null) }.getOrNull()

    internal fun marketCatalogResponseAtForDisplay(): Long? = priceRefreshJournal.lastResponseAtForDisplay()
    private val financialRevisionMutex = Mutex()
    @Volatile private var financialRevisionCheckedAt = 0L
    @Volatile private var cachedFinancialRevision: String? = null
    private val _stockAnalysisData = MutableStateFlow<Map<String, CloudflareStockAnalysis>>(emptyMap())
    val stockAnalysisData = _stockAnalysisData.asStateFlow()
    private val _cloudflareSecurityData = MutableStateFlow<Map<String, CloudflareSecurity>>(emptyMap())
    val cloudflareSecurityData = _cloudflareSecurityData.asStateFlow()
    private val _dividendEventRevision = MutableStateFlow(0)
    val dividendEventRevision = _dividendEventRevision.asStateFlow()
    private val dividendEventStore = DividendEventStore(
        marketPreferences,
        onRevision = { _dividendEventRevision.update { it + 1 } },
        onUpcomingChanged = { refreshRuntimeValues(it) }
    )
    private val watchlistProjectionCache = WatchlistProjectionCache()
    private val financialFetches = FinancialFetchGate()
    private val financialGenerationLock = Any()
    private val financialSlots = Semaphore(4)
    private val cloudflareSecurityMutex = Mutex()
    private val cloudflareSecuritySlots = Semaphore(4)
    private val cloudflareSecurityLoading = mutableSetOf<String>()
    private val stockAnalysisSlots = Semaphore(4)
    private val monthlyPriceRefreshMutex = Mutex()
    private val shareSplitRefreshMutex = Mutex()
    private val dataGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    fun japaneseDisplayName(code: String, fallback: String): String =
        identities[Tse33IndustryMaster.normalizeCode(code)]?.name ?: when (code.uppercase(java.util.Locale.ROOT)) {
            "AAPL" -> "アップル"; "MSFT" -> "マイクロソフト"; "GOOGL", "GOOG" -> "アルファベット"
            "AMZN" -> "アマゾン・ドット・コム"; "NVDA" -> "エヌビディア"; "TSLA" -> "テスラ"
            "META" -> "メタ・プラットフォームズ"; "KO" -> "コカ・コーラ"; "V" -> "ビザ"
            "JNJ" -> "ジョンソン・エンド・ジョンソン"; "PG" -> "プロクター・アンド・ギャンブル"
            else -> fallback
        }

    private fun publishedDps(code: String, quote: Double?): Double? {
        val data = _financialData.value[normalizedSecurityCode(code)] ?: return quote
        if (!data.issuerIsKnownEquity) return quote
        return com.kurogane.dividend.model.AnnualDividendResolver.publishedAnnual(data) ?: quote
    }

    private fun runtimeHolding(
        holding: Holding,
        cachedPrices: Map<String, Double> = marketQuoteCache.readCachedPrices(),
        cachedDividendsPerShare: Map<String, Double> = marketQuoteCache.readCachedDividendsPerShare(),
        cachedNoDividendCodes: Set<String> = marketQuoteCache.readCachedNoDividendCodes(),
        cachedDividendStatusCodes: Set<String> = marketQuoteCache.readCachedDividendStatusCodes(),
        cachedYieldRates: Map<String, Double> = marketQuoteCache.readCachedYieldRates(),
        cachedYfinanceYieldRates: Map<String, Double> = marketQuoteCache.readCachedYfinanceYieldRates()
    ): Holding {
        val code = holding.code.uppercase(java.util.Locale.ROOT)
        val price = cachedPrices[code] ?: holding.price
        val quoteDps = publishedDps(code, cachedDividendsPerShare[code])
        val noDividendConfirmed = resolveNoDividendStatus(
            code, quoteDps, holding.isNoDividendConfirmed, cachedNoDividendCodes, cachedDividendStatusCodes
        )
        val dps = resolveAnnualDividend(quoteDps, noDividendConfirmed, code in cachedDividendStatusCodes) {
            if (_financialData.value[normalizedSecurityCode(holding.code)]?.dividendHistoryBasis ==
                "calendar_year_observed_distributions" || cachedCloudflareSecurity(code) != null) 0.0 else holding.dps
        }
        val yfinanceYieldRate = cachedYfinanceYieldRates[code]?.takeIf { it.isFinite() && it in 0.0..100.0 }
        val irbankYieldRate = cachedYieldRates[code]?.takeIf { quoteDps != null && dps == quoteDps }
        val current = holding.copy(
        name = japaneseDisplayName(holding.code, holding.name),
        sector = if (holding.category == Category.JAPAN) identities[Tse33IndustryMaster.normalizeCode(holding.code)]?.industry ?: "東証33業種未分類" else holding.sector,
        price = price,
        usdJpyRate = _exchangeRate.value?.usdJpy,
        usWithholdingEnabled = usTaxDeduction.value,
        financialProfile = _financialData.value[holding.code]?.profile,
        dps = dps,
        yieldRate = if (noDividendConfirmed) 0.0 else if (dps > 0.0 && price > 0.0) PortfolioMath.yieldPercent(dps, price) else yfinanceYieldRate ?: irbankYieldRate ?: 0.0,
        irbankYieldRate = irbankYieldRate,
        irbankYieldDps = quoteDps?.takeIf { irbankYieldRate != null },
        yfinanceYieldRate = yfinanceYieldRate,
        yoc = PortfolioMath.yieldPercent(dps, holding.acqPrice),
        isNoDividendConfirmed = noDividendConfirmed
        ).refreshPayout()
        return withDividendForecast(current)
    }

    private fun withDividendForecast(holding: Holding): Holding {
        val code = normalizedSecurityCode(holding.code)
        return com.kurogane.dividend.model.AnnualDividendResolver.applyForecast(
            holding,
            com.kurogane.dividend.model.AnnualDividendResolver.forecast(
                holding.category, _financialData.value[code], dividendEventsFor(code), upcomingDividendEventFor(code),
                hasPublishedDividend = holding.hasKnownAnnualDividend,
                isJreit = !holding.isNoDividendConfirmed && com.kurogane.dividend.model.isJreitProduct(holding.category,
                    _securityCategoryCache.value.entries[normalizeJapaneseSecurityCode(code)]?.category,
                    com.kurogane.dividend.data.JpxFundMarketMaster.market(getApplication(), code))
            )
        )
    }

    private fun normalizedSecurityCode(code: String): String =
        PortfolioMath.normalizeCode(code).removeSuffix(".T").uppercase(java.util.Locale.ROOT)

    private fun refreshRuntimeValues(onlyCode: String? = null) {
        val normalizedOnlyCode = onlyCode?.let(::normalizedSecurityCode)
        val cachedPrices = if (normalizedOnlyCode == null) marketQuoteCache.readCachedPrices() else emptyMap()
        val cachedDividendsPerShare = if (normalizedOnlyCode == null) {
            marketQuoteCache.readCachedDividendsPerShare()
        } else {
            marketQuoteCache.readCachedDividendPerShare(normalizedOnlyCode)?.let { mapOf(normalizedOnlyCode to it) }.orEmpty()
        }
        val cachedNoDividendCodes = marketQuoteCache.readCachedNoDividendCodes()
        val cachedDividendStatusCodes = marketQuoteCache.readCachedDividendStatusCodes()
        val cachedYieldRates = marketQuoteCache.readCachedYieldRates()
        val cachedYfinanceYieldRates = marketQuoteCache.readCachedYfinanceYieldRates()
        _holdings.update { list ->
            list.map { holding ->
                if (normalizedOnlyCode == null || normalizedSecurityCode(holding.code) == normalizedOnlyCode) {
                    runtimeHolding(holding, cachedPrices, cachedDividendsPerShare, cachedNoDividendCodes,
                        cachedDividendStatusCodes, cachedYieldRates, cachedYfinanceYieldRates)
                } else holding
            }
        }
        _watchlist.update { list -> list.map { stock ->
            if (normalizedOnlyCode != null && normalizedSecurityCode(stock.code) != normalizedOnlyCode) return@map stock
            val code = stock.code.uppercase(java.util.Locale.ROOT)
            val price = cachedPrices[code] ?: stock.price
            val quoteDps = publishedDps(code, cachedDividendsPerShare[code])
            val noDividendConfirmed = resolveNoDividendStatus(
                code, quoteDps, stock.isNoDividendConfirmed, cachedNoDividendCodes, cachedDividendStatusCodes
            )
            val dps = resolveAnnualDividend(quoteDps, noDividendConfirmed, code in cachedDividendStatusCodes) {
                _financialData.value[stock.code]?.dividends?.lastOrNull()?.dps ?: stock.dps
            }
            val yfinanceYieldRate = cachedYfinanceYieldRates[code]?.takeIf { it.isFinite() && it in 0.0..100.0 }
            val marketYieldRate = cachedYieldRates[code]?.takeIf { quoteDps != null && dps == quoteDps }
            stock.copy(
                name = japaneseDisplayName(stock.code, stock.name),
                sector = if (stock.category == "jp") identities[Tse33IndustryMaster.normalizeCode(stock.code)]?.industry ?: "東証33業種未分類" else stock.sector,
                price = price,
                usdJpyRate = _exchangeRate.value?.usdJpy,
                dps = dps,
                currentYield = if (noDividendConfirmed) 0.0 else if (dps > 0.0 && price > 0.0) PortfolioMath.yieldPercent(dps, price) else yfinanceYieldRate ?: marketYieldRate ?: 0.0,
                yfinanceYieldRate = yfinanceYieldRate,
                irbankYieldRate = marketYieldRate,
                irbankYieldDps = quoteDps?.takeIf { marketYieldRate != null },
                isNoDividendConfirmed = noDividendConfirmed,
                targetPrice = if (stock.targetYield.isFinite() && stock.targetYield > 0) dps / stock.targetYield * 100 else 0.0
            )
        } }
    }

    fun setUsTaxDeduction(enabled: Boolean) {
        displaySettings.setUsTaxDeduction(enabled)
        refreshRuntimeValues()
    }

    fun setBiometricEnabled(enabled: Boolean): Boolean = displaySettings.setBiometricEnabled(enabled)

    suspend fun refreshExchangeRate() {
        val now = System.currentTimeMillis()
        val attemptAtKey = "fx_fetch_attempt_at"
        val attemptDateKey = "fx_fetch_attempt_jst_date"
        if (!PriceRefreshPolicy.shouldFetch(
                now,
                marketPreferences.getLong(attemptAtKey, 0L),
                marketPreferences.getString(attemptDateKey, null)
            )) return
        marketPreferences.edit().putLong(attemptAtKey, now)
            .putString(attemptDateKey, PriceRefreshPolicy.japanDate(now)).apply()
        val generation = dataGeneration.get()
        runCatchingCancellable { ExchangeRateRepository().latest() }.onSuccess { rate ->
            if (generation != dataGeneration.get()) return@onSuccess
            _exchangeRate.value = rate
            _exchangeRateError.value = null
            marketPreferences.edit().putString("fx", JSONObject().put("base", "USD").put("quote", "JPY")
                .put("rate", rate.usdJpy).put("date", rate.date).toString()).apply()
            refreshRuntimeValues()
        }.onFailure {
            if (generation != dataGeneration.get()) return@onFailure
            _exchangeRateError.value = if (_exchangeRate.value == null) getApplication<android.app.Application>().getString(R.string.exchange_rate_error) else getApplication<android.app.Application>().getString(R.string.exchange_rate_error_2)
        }
    }

    suspend fun fetchFinancialData(code: String, force: Boolean = false): FinancialData? {
        val generation = dataGeneration.get()
        val normalized = normalizeJapaneseSecurityCode(code)
        if (!normalized.matches(Regex("[A-Z0-9]{4,5}"))) return null
        return financialFetches.run(normalized) {
            fetchOwnedFinancialData(normalized, force, generation)
        }
    }

    private suspend fun fetchOwnedFinancialData(normalized: String, force: Boolean, generation: Long): FinancialData? {
        if (generation != dataGeneration.get()) return null
        val today = PriceRefreshPolicy.japanDate(financialClock())
        val contractVersionKey = "financial_contract_version_$normalized"
        val contractAttemptVersionKey = "financial_contract_attempt_version_$normalized"
        val requiresContractRefresh = marketPreferences.getInt(contractVersionKey, 0) < FINANCIAL_PAYLOAD_VERSION
        val attemptKey = "financial_fetch_attempt_at_$normalized"
        val attemptDateKey = "financial_fetch_attempt_jst_$normalized"
        val failureKey = "financial_fetch_failure_$normalized"
        // A same-day cache can still be stale after an upstream publication.
        // Check the shared revision before applying the per-security throttle.
        val serverRevision = currentFinancialRevision()
        val serverRevisionKey = "financial_server_revision_$normalized"
        val serverRevisionAttemptKey = "financial_server_revision_attempt_$normalized"
        val previousServerRevision = marketPreferences.getString(serverRevisionKey, null)
        val revisionChanged = serverRevision != null && serverRevision != previousServerRevision
        val revisionAlreadyAttemptedToday = revisionChanged &&
            marketPreferences.getString(serverRevisionAttemptKey, null) == serverRevision &&
            marketPreferences.getString(attemptDateKey, null) == today
        val revisionRefreshDue = revisionChanged && !revisionAlreadyAttemptedToday
        val requiresRefresh = requiresContractRefresh || revisionRefreshDue
        val contractRefreshAttemptedToday = requiresContractRefresh
            && marketPreferences.getInt(contractAttemptVersionKey, 0) >= FINANCIAL_PAYLOAD_VERSION
            && marketPreferences.getString(attemptDateKey, null) == today
        val previousFailure = fetchFailed(attemptKey) || marketPreferences.contains(failureKey)
        val cachedOn = marketPreferences.getString("financial_date_$normalized", null)
        val heldDomestic = _holdings.value.any {
            it.category == Category.JAPAN && it.shares > 0 && normalizeJapaneseSecurityCode(it.code) == normalized
        }
        val rolloverDue = heldDomestic && !previousFailure && com.kurogane.dividend.data.FinancialRolloverPolicy.needsNewYearCheck(
            financialClock(), cachedOn, marketPreferences.getString(attemptDateKey, null)
        )
        if (!previousFailure && useFinancialDailyCache(force, requiresRefresh,
                marketPreferences.getString("financial_date_$normalized", null) == today)) {
            _financialData.value[normalized]?.let { return it }
            val cached = withContext(Dispatchers.IO) {
                runCatching {
                    marketPreferences.getString("financial_$normalized", null)
                        ?.let { FinancialData.parse(JSONObject(it), normalized) }
                }.getOrNull()
            }
            if (cached != null && generation == dataGeneration.get()) {
                _financialData.update { it + (normalized to cached) }
                return cached
            }
        }
        val now = financialClock()
        // Explicit retry bypasses both successful daily cache and attempt throttling.
        if (!force && !revisionRefreshDue && !rolloverDue && !MarketFetchPolicy.shouldFetch(
                now, marketPreferences.getLong(attemptKey, 0L),
                marketPreferences.getString(attemptDateKey, null)
                    ?: marketPreferences.getString("financial_date_$normalized", null), previousFailure
            ) && (previousFailure || !requiresContractRefresh || contractRefreshAttemptedToday)) {
            val cached = _financialData.value[normalized] ?: withContext(Dispatchers.IO) {
                runCatching {
                    marketPreferences.getString("financial_$normalized", null)
                        ?.let { FinancialData.parse(JSONObject(it), normalized) }
                }.getOrNull()
            }
            if (generation != dataGeneration.get()) return null
            if (cached != null) _financialData.update { it + (normalized to cached) }
            if (cached == null) {
                com.kurogane.dividend.data.CachedFetchFailure.decode(marketPreferences.getString(failureKey, null))
                    ?.let { throw it }
            }
            return cached
        }
        synchronized(financialGenerationLock) {
            if (generation != dataGeneration.get()) return null
            marketPreferences.edit()
                .putLong(attemptKey, now)
                .putString(attemptDateKey, PriceRefreshPolicy.japanDate(now))
                .putInt(contractAttemptVersionKey, FINANCIAL_PAYLOAD_VERSION)
                .also { editor ->
                    serverRevision?.let { revision ->
                        if (revisionRefreshDue) editor.putString(serverRevisionAttemptKey, revision)
                    }
                }
                .apply()
        }
        try {
            val document = financialSlots.withPermit { marketRepository.financialDocument(normalized) }
            if (document == null) {
                if (generation == dataGeneration.get()) {
                    marketPreferences.edit {
                        remove("financial_$normalized")
                        remove("financial_date_$normalized")
                        remove(failureKey)
                        if (serverRevision != null) putString(serverRevisionKey, serverRevision)
                    }
                    _financialData.update { it - normalized }
                    refreshRuntimeValues(normalized)
                }
                return null
            }
            val parsed = withContext(Dispatchers.Default) { FinancialData.parse(document, normalized) }
            if (generation != dataGeneration.get()) return null
            if (_notificationSettings.value.dividendChangeEnabled) {
                notificationStore.observeDividendHistory(normalized, _holdings.value.firstOrNull { it.code.equals(normalized, true) }?.name
                    ?: _watchlist.value.firstOrNull { it.code.equals(normalized, true) }?.name
                    ?: normalized, parsed.dividends.map { it.year to it.dps })
            }
            recordFetchOutcome(attemptKey, false)
            _financialData.update { it + (normalized to parsed) }
            marketPreferences.edit().putString("financial_$normalized", document.toString())
                .putString("financial_date_$normalized", today)
                .putInt(contractVersionKey, FINANCIAL_PAYLOAD_VERSION)
                .also { editor -> if (serverRevision != null) editor.putString(serverRevisionKey, serverRevision) }
                .remove(failureKey).apply()
            refreshRuntimeValues(normalized)
            saveRequests.trySend(Unit)
            return parsed
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            synchronized(financialGenerationLock) {
                // The per-code gate is still owned here. Reset and this check/removal
                // share a lock, so an old generation cannot remove a new attempt.
                if (generation == dataGeneration.get() && marketPreferences.getLong(attemptKey, 0L) == now) {
                    marketPreferences.edit {
                        remove(attemptKey)
                        remove(attemptDateKey)
                        remove(contractAttemptVersionKey)
                    }
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            if (generation == dataGeneration.get()) {
                marketPreferences.edit {
                    putBoolean("${attemptKey}_failed", true)
                    putString(failureKey, com.kurogane.dividend.data.CachedFetchFailure.encode(failure))
                }
                android.util.Log.w("CloudflareMarket", "Financial fetch failed (${failure.javaClass.simpleName})")
            }
            throw failure
        }
    }

    private suspend fun currentFinancialRevision(): String? {
        val now = financialClock()
        if (now - financialRevisionCheckedAt in 0..FINANCIAL_REVISION_CACHE_MILLIS) return cachedFinancialRevision
        return financialRevisionMutex.withLock {
            val checkedAt = financialClock()
            if (checkedAt - financialRevisionCheckedAt in 0..FINANCIAL_REVISION_CACHE_MILLIS) {
                return@withLock cachedFinancialRevision
            }
            val revision = try {
                marketRepository.financialDataRevision()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            cachedFinancialRevision = revision
            financialRevisionCheckedAt = checkedAt
            revision
        }
    }

    suspend fun fetchPortfolioFinancialData(force: Boolean = false) = coroutineScope {
        _holdings.value.filter { it.category == Category.JAPAN }.map { it.code }.distinct().map { code ->
            async { runCatchingCancellable { fetchFinancialData(code, force = force) } }
        }.awaitAll()
    }

    fun refreshAnalysisFinancialDataIfDue() {
        viewModelScope.launch {
            restoration.await()
            refreshFinancialDataIfDue()
            refreshStockAnalysisForHoldings()
        }
    }

    private suspend fun refreshStockAnalysisForHoldings() = coroutineScope {
        val codes = (
            _holdings.value.filter { it.category != Category.FUND }.map { it.code } +
                _watchlist.value.filter { it.category == "jp" || it.category == "us" }.map { it.code }
            ).distinctBy { it.uppercase(java.util.Locale.ROOT) }
        codes.map { code ->
            async { runCatchingCancellable { fetchStockAnalysis(code) } }
        }.awaitAll()
    }

    private suspend fun refreshFinancialDataIfDue(force: Boolean = false) = coroutineScope {
        (_holdings.value.filter { it.category == Category.JAPAN && it.shares > 0 }.map { it.code } +
            _watchlist.value.filter { it.category == "jp" }.map { it.code }).distinct().map { code ->
            async { runCatchingCancellable { fetchFinancialData(code, force = force) } }
        }.awaitAll()
    }

    private fun yahooSymbol(category: Category, code: String): String? {
        val normalized = normalizeJapaneseSecurityCode(code)
        return when (category) {
            Category.JAPAN -> "$normalized.T".takeIf { normalized.matches(Regex("[A-Z0-9]{4,5}")) }
            Category.US -> normalized.takeIf { it.matches(Regex("[A-Z0-9.^_=-]{1,32}")) }
            Category.FUND -> null
        }
    }

    private fun yahooSymbol(stock: WatchlistStock): String? = when (stock.category.lowercase(java.util.Locale.ROOT)) {
        "jp" -> yahooSymbol(Category.JAPAN, stock.code)
        "us" -> yahooSymbol(Category.US, stock.code)
        else -> null
    }

    private fun cachedDividendMonths(symbol: String): List<Int> = runCatching {
        val rows = marketPreferences.getString("dividend_months_$symbol", null)
            ?.let(::JSONArray) ?: return@runCatching emptyList()
        (0 until rows.length()).map { rows.optInt(it, -1) }.filter { it in 1..12 }.distinct().sorted()
    }.getOrDefault(emptyList())

    fun cachedDividendMonthsFor(category: Category, code: String): List<Int>? {
        val symbol = yahooSymbol(category, code) ?: return null
        val hasMonths = marketPreferences.contains("dividend_months_$symbol")
        val months = effectiveDividendMonths(symbol)
        return months.takeIf { hasMonths || it.isNotEmpty() }
    }

    private fun effectiveDividendMonths(symbol: String): List<Int> =
        com.kurogane.dividend.model.DividendMonthResolver.resolve(
            cachedDividendMonths(symbol), dividendEventStore.dividendEventsForSymbol(symbol), LocalDate.now(ZoneId.of("Asia/Tokyo"))
        )

    private fun storeDividendMonths(symbol: String, months: List<Int>, fetchedOnJapanDate: String?) {
        val rows = JSONArray()
        months.filter { it in 1..12 }.distinct().sorted().forEach(rows::put)
        val editor = marketPreferences.edit().putString("dividend_months_$symbol", rows.toString())
        if (fetchedOnJapanDate != null) editor.putString("dividend_months_fetched_jst_$symbol", fetchedOnJapanDate)
        editor.apply()
        _dividendEventRevision.update { it + 1 }
    }

    private fun storeObservedDividendMonths(symbol: String, months: List<Int>, status: String?) {
        val cached = cachedDividendMonths(symbol)
        val merged = com.kurogane.dividend.model.DividendMonthResolver.mergeObservedMonths(cached, months, status)
        if (merged != cached) storeDividendMonths(symbol, merged, null)
    }

    private fun applyDividendMonths(symbol: String, months: List<Int>) {
        _holdings.update { list ->
            list.map { holding ->
                if (yahooSymbol(holding.category, holding.code) == symbol) {
                    val displayMonths = if (holding.isNoDividendConfirmed) cachedDividendMonths(symbol) else months
                    withDividendForecast(holding.copy(dividendMonths = displayMonths).refreshPayout())
                } else holding
            }
        }
        _watchlist.update { list ->
            list.map { stock ->
                if (yahooSymbol(stock) == symbol) stock.copy(
                    payoutMonths = months,
                    payoutTiming = if (stock.isNoDividendConfirmed) "無配" else months.joinToString(" / ") { "${it}月" }.ifBlank { "配当月未取得" }
                ) else stock
            }
        }
        saveRequests.trySend(Unit)
    }

    private fun applyCachedDividendMonths() {
        _holdings.update { list -> list.map { holding ->
            val months = yahooSymbol(holding.category, holding.code)?.let { symbol ->
                if (holding.isNoDividendConfirmed) cachedDividendMonths(symbol) else effectiveDividendMonths(symbol)
            } ?: emptyList()
            withDividendForecast(holding.copy(dividendMonths = months).refreshPayout())
        } }
        _watchlist.update { list -> list.map { stock ->
            val months = yahooSymbol(stock)?.let { symbol ->
                effectiveDividendMonths(symbol)
            } ?: emptyList()
            stock.copy(payoutMonths = months,
                payoutTiming = if (stock.isNoDividendConfirmed) "無配" else months.joinToString(" / ") { "${it}月" }.ifBlank { "配当月未取得" })
        } }
    }

    private fun loadCachedIncomeAdviceCatalog(): CloudflareIncomeAdviceCatalog? = runCatching {
        marketPreferences.getString("income_advice_catalog", null)?.let(marketRepository::parseIncomeAdviceCatalog)
    }.getOrNull()

    private suspend fun refreshIncomeAdviceCatalogIfDue() = incomeAdviceMutex.withLock {
        val now = System.currentTimeMillis()
        val attemptAt = marketPreferences.getLong("income_advice_fetch_attempt_at", 0L)
        val attemptDate = marketPreferences.getString("income_advice_fetch_attempt_jst", null)
        if (!MarketFetchPolicy.shouldFetch(now, attemptAt, attemptDate, marketPreferences.contains("income_advice_fetch_error"))) {
            if (_incomeAdviceCatalog.value == null) {
                _incomeAdviceFetchFailed.value = true
                android.util.Log.w(
                    "CloudflareMarket",
                    "空白月解消候補は更新制限中で、表示できるキャッシュもありません"
                )
            }
            return@withLock
        }

        marketPreferences.edit()
            .putLong("income_advice_fetch_attempt_at", now)
            .putString("income_advice_fetch_attempt_jst", PriceRefreshPolicy.japanDate(now))
            .apply()
        runCatchingCancellable { marketRepository.fetchIncomeAdviceCatalog() }
            .onSuccess { catalog ->
                marketPreferences.edit()
                    .putString("income_advice_catalog", catalog.rawJson)
                    .putLong("income_advice_fetched_at", now)
                    .putString("income_advice_fetched_jst", PriceRefreshPolicy.japanDate(now))
                    .remove("income_advice_fetch_error")
                    .apply()
                _incomeAdviceCatalog.value = catalog
                _incomeAdviceFetchFailed.value = false
            }
            .onFailure { error ->
                _incomeAdviceFetchFailed.value = true
                marketPreferences.edit().putString("income_advice_fetch_error", error::class.java.simpleName).apply()
                android.util.Log.w("CloudflareMarket", "空白月解消候補の取得に失敗しました", error)
            }
    }

    fun dividendEventsFor(code: String): List<CloudflareDividendEvent> {
        val normalized = yahooSymbol(Category.JAPAN, code) ?: yahooSymbol(Category.US, code) ?: return emptyList()
        return dividendEventStore.dividendEventsForSymbol(normalized)
    }

    fun upcomingDividendEventFor(code: String): CloudflareUpcomingDividendEvent? {
        val normalized = yahooSymbol(Category.JAPAN, code) ?: yahooSymbol(Category.US, code) ?: return null
        return dividendEventStore.upcomingDividendEventForSymbol(normalized)
    }

    private fun dividendHistoryInCooldown(now: Long): Boolean =
        now < marketPreferences.getLong("dividend_history_retry_after_at", 0L)

    private fun recordDividendHistoryRetryAfter(error: Throwable?) {
        val seconds = (error as? com.kurogane.dividend.data.MarketHttpException)?.retryAfterSeconds
        val deadline = dividendHistoryRetryAfterAt(System.currentTimeMillis(), seconds) ?: return
        val stored = marketPreferences.getLong("dividend_history_retry_after_at", 0L)
        if (deadline > stored) marketPreferences.edit().putLong("dividend_history_retry_after_at", deadline).apply()
    }

    private suspend fun refreshDividendMonths(symbols: Collection<String>) = dividendMonthRefreshMutex.withLock {
        val today = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()
        val now = System.currentTimeMillis()
        if (dividendHistoryInCooldown(now)) return@withLock
        val dueSymbols = symbols.map { it.trim().uppercase(java.util.Locale.ROOT) }
            .distinct()
            .filter { symbol ->
                shouldFetchMarketData(now, "dividend_fetch_attempt_at_$symbol", "dividend_fetch_attempt_jst_$symbol",
                    marketPreferences.getString("dividend_events_fetched_jst_$symbol", null)
                        ?: marketPreferences.getString("dividend_months_fetched_jst_$symbol", null))
            }
        if (dueSymbols.isEmpty()) return@withLock
        for (batch in dueSymbols.chunked(50)) {
            if (dividendHistoryInCooldown(System.currentTimeMillis())) break
            val attemptEditor = marketPreferences.edit()
            batch.forEach { symbol ->
                attemptEditor.putLong("dividend_fetch_attempt_at_$symbol", now)
                    .putString("dividend_fetch_attempt_jst_$symbol", today)
            }
            attemptEditor.apply()
            val result = runCatchingCancellable { marketRepository.fetchDividendMonths(batch) }
            if (result.isFailure) {
                recordDividendHistoryRetryAfter(result.exceptionOrNull())
                batch.forEach { recordFetchOutcome("dividend_fetch_attempt_at_$it", true) }
                android.util.Log.w("CloudflareMarket", "配当月の取得に失敗しました", result.exceptionOrNull())
                continue
            }
            val history = result.getOrThrow()
            for (symbol in batch) {
                val months = history.monthsBySymbol[symbol]
                val status = history.historyStatusBySymbol[symbol]
                val verified = history.verifiedEventYearsBySymbol[symbol].orEmpty()
                val asOf = history.asOf
                val recentYears = setOf(asOf.year, asOf.minusDays(365).year)
                val complete = months != null && authoritativeHistoryStatus(status) && verified.containsAll(recentYears)
                recordFetchOutcome("dividend_fetch_attempt_at_$symbol", !complete)
                if (months == null || (status != null && !authoritativeHistoryStatus(status))) continue
                if (authoritativeHistoryStatus(status)) {
                    val events = history.eventsBySymbol[symbol].orEmpty()
                    dividendEventStore.storeDividendEvents(symbol, events, verified.intersect(recentYears), recentOnly = true)
                }
                if (complete) {
                    storeDividendMonths(symbol, months, today)
                    dividendEventStore.storeUpcomingDividendEvent(symbol, history.upcomingEventsBySymbol[symbol])
                    marketPreferences.edit().putString("dividend_events_fetched_jst_$symbol", today).apply()
                } else {
                    storeObservedDividendMonths(symbol, months, status)
                    if (authoritativeHistoryStatus(status)) {
                        history.upcomingEventsBySymbol[symbol]?.let { dividendEventStore.storeUpcomingDividendEvent(symbol, it) }
                    }
                }
                applyDividendMonths(symbol, effectiveDividendMonths(symbol))
            }
        }
    }

    private suspend fun refreshDividendHistoryIfDue() {
        if (!refreshOnStart || dividendHistoryRefreshStarted) return
        dividendHistoryRefreshStarted = true
        val symbols = (_holdings.value.mapNotNull { yahooSymbol(it.category, it.code) } +
            _watchlist.value.mapNotNull(::yahooSymbol)).distinct()
        refreshDividendMonths(symbols)
    }

    suspend fun refreshDividendMonthsForSecurity(
        category: Category,
        code: String,
        eventYears: List<Int>
    ): Boolean {
        if (!refreshOnStart) return true
        val symbol = yahooSymbol(category, code) ?: return category == Category.FUND
        return refreshDividendMonthsForSecurity(symbol, eventYears)
    }

    private suspend fun refreshDividendMonthsForSecurity(symbol: String, eventYears: List<Int>): Boolean =
        dividendMonthRefreshMutex.withLock {
            val normalized = symbol.trim().uppercase(java.util.Locale.ROOT)
            val years = eventYears.distinct().sorted()
            if (years.isEmpty() || years.size > 10) return@withLock false

            val today = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString()
            val now = System.currentTimeMillis()
            if (dividendHistoryInCooldown(now)) return@withLock false
            val recentAttemptKey = "dividend_fetch_attempt_at_$normalized"
            val recentAttemptDateKey = "dividend_fetch_attempt_jst_$normalized"
            val recentMonthDate = marketPreferences.getString("dividend_months_fetched_jst_$normalized", null)
            val recentEventsDate = marketPreferences.getString("dividend_events_fetched_jst_$normalized", null)
            val recentDataDue = PriceRefreshPolicy.shouldFetch(
                now,
                marketPreferences.getLong(recentAttemptKey, 0L),
                marketPreferences.getString(recentAttemptDateKey, null) ?: recentEventsDate ?: recentMonthDate
            ) && (recentMonthDate != today || recentEventsDate != today)
            val currentYear = LocalDate.parse(today).year
            val dueYears = years.filter { year ->
                val fetchedKey = "dividend_year_events_fetched_jst_${normalized}_$year"
                val attemptKey = "dividend_year_events_attempt_at_${normalized}_$year"
                marketPreferences.getString(fetchedKey, null) != today &&
                    now - marketPreferences.getLong(attemptKey, 0L) >= dividendHistoryRetryDelayMillis(year, currentYear)
            }
            val allYearsFetched = years.all { year ->
                marketPreferences.getString("dividend_year_events_fetched_jst_${normalized}_$year", null) == today
            }
            if (!recentDataDue && dueYears.isEmpty()) return@withLock allYearsFetched

            val attemptEditor = marketPreferences.edit()
                .putLong("dividend_fetch_attempt_at_$normalized", now)
                .putString("dividend_fetch_attempt_jst_$normalized", today)
            dueYears.forEach { year ->
                attemptEditor.putLong("dividend_year_events_attempt_at_${normalized}_$year", now)
            }
            attemptEditor.apply()

            val result = runCatchingCancellable {
                marketRepository.fetchDividendMonths(listOf(normalized), eventYears = dueYears.takeIf { it.isNotEmpty() })
            }
            if (result.isFailure) {
                recordDividendHistoryRetryAfter(result.exceptionOrNull())
                android.util.Log.w("CloudflareMarket", "銘柄詳細の配当履歴取得に失敗しました", result.exceptionOrNull())
                return@withLock false
            }

            val history = result.getOrThrow()
            val months = history.monthsBySymbol[normalized]
            if (months == null) {
                return@withLock false
            }
            // Acknowledgement is not evidence of coverage. Only explicitly verified
            // years may replace existing records or be marked fetched.
            var fetchedEvents = emptyList<CloudflareDividendEvent>()
            var fetchedYears = emptySet<Int>()
            val status = history.historyStatusBySymbol[normalized]
            val verified = history.verifiedEventYearsBySymbol[normalized].orEmpty()
            val asOf = history.asOf
            val recentYears = setOf(asOf.year, asOf.minusDays(365).year)
            val completeRecent = dueYears.isEmpty() && authoritativeHistoryStatus(status) &&
                verified.containsAll(recentYears)
            if (dueYears.isNotEmpty()) {
                val acknowledgedYears = history.requestedEventYearsBySymbol[normalized]?.toSet()
                if (acknowledgedYears == dueYears.toSet()) {
                    if (authoritativeHistoryStatus(status)) {
                        fetchedEvents = history.eventsBySymbol[normalized].orEmpty()
                        fetchedYears = verified.intersect(dueYears.toSet())
                    }
                } else if (status != null) {
                    // Legacy V2 Workers ignore event_years. Keep their single-year query
                    // compatible, but never assume omitted coverage or erase cached history.
                    val yearlyResults = buildList {
                        // Sequential compatibility requests stop on a rate-limit
                        // response instead of issuing the remaining years at once.
                        for (year in dueYears) {
                            if (dividendHistoryInCooldown(System.currentTimeMillis())) break
                            val result = runCatchingCancellable {
                                marketRepository.fetchDividendMonths(listOf(normalized), eventYear = year)
                            }
                            recordDividendHistoryRetryAfter(result.exceptionOrNull())
                            add(year to result)
                        }
                    }
                    val validResults = yearlyResults.mapNotNull { (year, result) ->
                        val row = result.getOrNull() ?: return@mapNotNull null
                        if (!authoritativeHistoryStatus(row.historyStatusBySymbol[normalized])) null else year to row
                    }
                    fetchedYears = validResults.filter { (year, row) ->
                        year in row.verifiedEventYearsBySymbol[normalized].orEmpty()
                    }.map { it.first }.toSet()
                    fetchedEvents = validResults.flatMap { (year, row) ->
                        row.eventsBySymbol[normalized].orEmpty().filter { it.date.year == year }
                    }
                }
                if (fetchedYears.isNotEmpty() || fetchedEvents.isNotEmpty()) {
                    dividendEventStore.storeDividendEvents(normalized, fetchedEvents, fetchedYears)
                }
            } else if (authoritativeHistoryStatus(status)) {
                fetchedEvents = history.eventsBySymbol[normalized].orEmpty()
                dividendEventStore.storeDividendEvents(normalized, fetchedEvents,
                    verified.intersect(recentYears), recentOnly = true)
            }
            if (completeRecent) {
                storeDividendMonths(normalized, months, today)
                dividendEventStore.storeUpcomingDividendEvent(normalized, history.upcomingEventsBySymbol[normalized])
            } else {
                // A legacy month-only response ignores requested years; a V2
                // partial historical response must cover the recent window before
                // its months can inform the recent-month display.
                if (status == null || dueYears.isEmpty() || dueYears.containsAll(recentYears)) {
                    storeObservedDividendMonths(normalized, months, status)
                }
                if (authoritativeHistoryStatus(status)) {
                    history.upcomingEventsBySymbol[normalized]?.let { dividendEventStore.storeUpcomingDividendEvent(normalized, it) }
                }
            }
            applyDividendMonths(normalized, effectiveDividendMonths(normalized))
            val successEditor = marketPreferences.edit()
            if (completeRecent) successEditor.putString("dividend_events_fetched_jst_$normalized", today)
            fetchedYears.forEach { year ->
                successEditor.putString("dividend_year_events_fetched_jst_${normalized}_$year", today)
            }
            successEditor.apply()
            val yearFetchFailed = dueYears.any { it !in fetchedYears }

            !yearFetchFailed && years.all { year ->
                marketPreferences.getString("dividend_year_events_fetched_jst_${normalized}_$year", null) == today
            }
        }

    private var dividendHistoryRefreshStarted = false

    private val _selectedMonth = MutableStateFlow<Int?>(null)
    val selectedMonth: StateFlow<Int?> = _selectedMonth.asStateFlow()

    private val _selectedCategory = MutableStateFlow<Category?>(null)
    val selectedCategory: StateFlow<Category?> = _selectedCategory.asStateFlow()

    private val _holdings = MutableStateFlow(emptyList<Holding>())
    val holdings: StateFlow<List<Holding>> = _holdings.asStateFlow()

    private val holdingsById = _holdings
        .map { current -> current.associateBy(Holding::id) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val assetManagementSummary: StateFlow<AssetManagementSummary> = combine(
        _holdings, taxRateMode, calculationBasis, _yieldExcludedCodes
    ) { current, taxMode, basis, excludedCodes ->
        val totalAssetsJpy = PortfolioMath.sumJpyAmounts(current.mapNotNull { it.valuationJpy })
        val totalCostJpy = PortfolioMath.sumJpyAmounts(current.mapNotNull { it.costJpy })
        val annualDividendJpy = PortfolioMath.sumJpyAmounts(current.mapNotNull { it.getEffectiveAnnualDividendJpy(taxMode) })
        val netAnnualDividendJpy = PortfolioMath.sumJpyAmounts(current.mapNotNull { it.getEffectiveAnnualDividendJpy("net") })
        val totalAssets = totalAssetsJpy.value
        val totalCost = totalCostJpy.value
        val annualDividend = annualDividendJpy.value
        val netAnnualDividend = netAnnualDividendJpy.value
        val roadmapDividend = annualDividend.toLong()
        val totalGain = totalAssets - totalCost
        AssetManagementSummary(
            totalAssets = totalAssets,
            totalCost = totalCost,
            totalGain = totalGain,
            gainPercent = if (totalCost > 0.0) totalGain / totalCost * 100.0 else 0.0,
            annualDividend = annualDividend,
            netAnnualDividend = netAnnualDividend,
            roadmapDividend = roadmapDividend,
            averageYield = PortfolioMath.portfolioYieldForHoldings(current, excludedCodes, taxMode, basis),
            hasMissingValuation = current.any { it.shares > 0 && it.valuationJpy == null },
            hasMissingIncludedValuation = current.any { it.shares > 0 && it.valuationJpy == null && PortfolioMath.normalizeCode(it.code) !in excludedCodes },
            hasMissingDividend = current.any { !it.hasKnownAnnualDividend || (it.shares > 0 && it.getEffectiveAnnualDividendJpy(taxMode) == null) },
            hasMissingIncludedDividend = current.any {
                (!it.hasKnownAnnualDividend || (it.shares > 0 && it.getEffectiveAnnualDividendJpy(taxMode) == null)) &&
                    PortfolioMath.normalizeCode(it.code) !in excludedCodes
            }
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, AssetManagementSummary())

    val assetManagementUpcomingDividend: StateFlow<AssetManagementUpcomingDividend> = _holdings
        .map { current ->
            val currentMonth = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1
            val valid = current.filter { it.dividendMonths.isNotEmpty() && it.shares > 0 }
            var next = valid.firstOrNull()
            var nextMonth = 12
            var minDiff = 999
            valid.forEach { holding ->
                holding.dividendMonths.forEach { month ->
                    var diff = month - currentMonth
                    if (diff < 0) diff += 12
                    if (diff < minDiff) {
                        minDiff = diff
                        next = holding
                        nextMonth = month
                    }
                }
            }
            val amount = next?.let { holding ->
                val monthsCount = if (holding.dividendMonths.isNotEmpty()) holding.dividendMonths.size else 2
                ((holding.shares * holding.dps * holding.currencyFactor) / monthsCount).toLong()
            } ?: 0L
            AssetManagementUpcomingDividend(
                month = nextMonth,
                name = next?.name,
                dividendType = next?.dividendType,
                shares = next?.shares ?: 0,
                amount = amount
            )
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, AssetManagementUpcomingDividend())

    fun assetManagementListItems(sortCriteria: String): Flow<List<AssetManagementListItem>> = combine(
        _holdings, taxRateMode, calculationBasis, _securityCategoryCache
    ) { current, taxRateMode, calculationBasis, categoryCache ->
            current.map { holding ->
                val sortValue = when (sortCriteria) {
                    "val" -> holding.totalValuation
                    "gain" -> holding.gainLossPercent
                    "div" -> if (calculationBasis == "cost") holding.liveYoc else holding.liveYield
                    "div_amt" -> holding.getEffectiveAnnualDividend(taxRateMode)
                    else -> 0.0
                }
                AssetManagementListItem(
                    id = holding.id,
                    code = holding.code,
                    displayName = japaneseDisplayName(holding.code, holding.name),
                    sector = assetManagementSectorLabel(holding.category, holding.sector,
                        categoryCache.entries[normalizeJapaneseSecurityCode(holding.code)]?.category),
                    category = holding.category,
                    dividendMonths = holding.dividendMonths,
                    missingExchangeRate = holding.currency == "$" && holding.usdJpyRate == null,
                    sortValue = sortValue,
                    sortMissing = when (sortCriteria) {
                        "val", "gain" -> holding.shares > 0 && holding.valuationJpy == null
                        "div" -> !holding.hasKnownAnnualDividend || (calculationBasis != "cost" && holding.price <= 0.0)
                        "div_amt" -> !holding.hasKnownAnnualDividend || (holding.shares > 0 && holding.getEffectiveAnnualDividendJpy(taxRateMode) == null)
                        else -> false
                    }
                )
            }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    fun holdingForId(id: String): Flow<Holding?> = holdingsById
        .map { it[id] }
        .distinctUntilChanged()

    fun holdingSnapshot(id: String): Holding? = holdingsById.value[id]
        ?: _holdings.value.firstOrNull { it.id == id }

    fun financialDataFor(code: String): Flow<FinancialData?> {
        val normalized = normalizeJapaneseSecurityCode(code)
        return _financialData.map { it[normalized] }.distinctUntilChanged()
    }

    fun financialDataSnapshot(code: String): FinancialData? {
        val normalized = normalizeJapaneseSecurityCode(code)
        return _financialData.value[normalized]
    }

    suspend fun awaitRestoration() { restoration.await() }

    private fun updatePortfolio(next: List<Holding>, forceNewHoldingData: Boolean = false, scheduleNewHoldingData: Boolean = true) {
        if (next == _holdings.value) return
        val newlyHeld = if (scheduleNewHoldingData) {
            val previouslyHeldCodes = _holdings.value.asSequence()
                .filter { it.shares > 0 }
                .map { normalizedSecurityCode(it.code) }
                .toSet()
            next.filter { it.shares > 0 && normalizedSecurityCode(it.code) !in previouslyHeldCodes }
                .distinctBy { normalizedSecurityCode(it.code) }
        } else emptyList()
        hasRestoredLocalHoldings = true
        val prices = marketQuoteCache.readCachedPrices()
        val dividends = marketQuoteCache.readCachedDividendsPerShare()
        _holdings.value = next.map { runtimeHolding(it, prices, dividends) }
        saveRequests.trySend(Unit)
        if (newlyHeld.isNotEmpty()) scheduleAddedHoldingDataFetch(newlyHeld, forceRefresh = forceNewHoldingData)
    }

    private fun scheduleAddedHoldingDataFetch(holdings: Collection<Holding>, forceRefresh: Boolean) {
        val targets = holdings.filter { it.shares > 0 }.distinctBy { normalizedSecurityCode(it.code) }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            launch { refreshHoldingSecurityCategories() }
            // Include the new holding in the normal quote refresh before per-security data is fetched.
            runCatchingCancellable { refreshMarketPricesIfDue() }
            val dividendSymbols = targets.mapNotNull { yahooSymbol(it.category, it.code) }
            if (dividendSymbols.isNotEmpty()) {
                runCatchingCancellable { refreshDividendMonths(dividendSymbols) }
            }
            for (batch in targets.chunked(8)) {
                coroutineScope {
                    batch.map { holding ->
                        async {
                            val code = normalizedSecurityCode(holding.code)
                            coroutineScope {
                                listOf(
                                    async {
                                        runCatchingCancellable {
                                            fetchCloudflareSecurityIfDue(code)
                                        }
                                    },
                                    async {
                                        if (holding.category == Category.JAPAN) {
                                            runCatchingCancellable { fetchFinancialData(code, force = forceRefresh) }
                                        }
                                    },
                                    async {
                                        if (holding.category == Category.JAPAN) {
                                            runCatchingCancellable { fetchStockAnalysis(code, force = forceRefresh) }
                                        }
                                    }
                                ).awaitAll()
                            }
                        }
                    }.awaitAll()
                }
            }
            val currentCalendarYear = LocalDate.now(ZoneId.of("Asia/Tokyo")).year
            val monthlyPriceGroups = targets.groupBy { holding ->
                val financial = financialDataSnapshot(holding.code)
                val chartForecastYear = financial?.takeIf {
                    it.forecastAnnualDividend != null &&
                        it.forecastFiscalYear?.let { year -> year >= currentCalendarYear } == true
                }?.forecastFiscalYear ?: currentCalendarYear
                (chartForecastYear - 7 until chartForecastYear).map { "$it-12" }
            }
            monthlyPriceGroups.forEach { (months, groupedHoldings) ->
                runCatchingCancellable {
                    loadMonthlyPriceHistory(groupedHoldings.map { normalizedSecurityCode(it.code) }, months)
                }.onFailure { error ->
                    android.util.Log.w("CloudflareMarket", "追加銘柄の年末株価履歴の取得に失敗しました", error)
                }
            }
        }
    }

    private suspend fun persistCurrentHoldings() = saveMutex.withLock {
        val snapshot = _holdings.value
        val watched = _watchlist.value
        withContext(Dispatchers.IO) {
            if (!holdingsLoadFailed) localImportStore.saveHoldings(snapshot)
            if (!watchlistLoadFailed) localImportStore.saveWatchlist(watched)
        }
        // Saving holdings must not erase an unrelated load or notification error.
    }

    fun clearSaveError() { _saveError.value = null }

    fun setShareholderBenefits(code: String, benefits: List<ShareholderBenefit>) {
        val next = _shareholderBenefits.value.toMutableMap().apply {
            if (benefits.isEmpty()) remove(code) else put(code, benefits)
        }
        _shareholderBenefits.value = next
        shareholderBenefitsSaveJob?.cancel()
        shareholderBenefitsSaveJob = viewModelScope.launch {
            delay(300)
            runCatching {
                withContext(Dispatchers.IO) { localImportStore.saveShareholderBenefits(_shareholderBenefits.value) }
            }.onFailure { _saveError.value = it.message ?: getApplication<Application>().getString(R.string.setting_save_failed) }
        }
    }

    fun setYieldExcluded(code: String, excluded: Boolean) {
        val normalized = PortfolioMath.normalizeCode(code)
        if (!PortfolioMath.validCode(normalized)) return
        _yieldExcludedCodes.value = if (excluded) _yieldExcludedCodes.value + normalized else _yieldExcludedCodes.value - normalized
        yieldExcludedSaveJob?.cancel()
        yieldExcludedSaveJob = viewModelScope.launch {
            restoration.await()
            runCatchingCancellable {
                saveMutex.withLock {
                    withContext(Dispatchers.IO) { localImportStore.saveYieldExcludedCodes(_yieldExcludedCodes.value) }
                }
            }.onFailure { _saveError.value = it.message ?: getApplication<Application>().getString(R.string.setting_save_failed) }
        }
    }

    fun setStockClimateOverride(code: String, climate: StockClimate?) {
        val next = _stockClimateOverrides.value.toMutableMap().apply {
            if (climate == null) remove(code) else put(code, climate)
        }
        _stockClimateOverrides.value = next
        stockClimateSaveJob?.cancel()
        stockClimateSaveJob = viewModelScope.launch {
            delay(300)
            runCatching {
                withContext(Dispatchers.IO) { localImportStore.saveStockClimateOverrides(_stockClimateOverrides.value) }
            }.onFailure { _saveError.value = it.message ?: getApplication<Application>().getString(R.string.setting_save_failed) }
        }
    }

    fun saveDividendHistoryOverrides(code: String, editedYears: Set<Int>, overrides: List<DividendHistoryOverride>) {
        val normalized = PortfolioMath.normalizeCode(code).removeSuffix(".T")
        if (!normalized.matches(Regex("[A-Z0-9]{4,5}"))) return
        val valid = overrides.distinctBy { it.year }.filter { row ->
            row.year in 1900..2100 && (row.hasStockPriceOverride || row.hasAnnualDividendOverride) &&
                (row.stockPrice == null || (row.stockPrice.isFinite() && row.stockPrice >= 0.0 && PortfolioMath.validMoney(row.stockPrice))) &&
                (row.annualDividend == null || (row.annualDividend.isFinite() && row.annualDividend >= 0.0 && PortfolioMath.validMoney(row.annualDividend)))
        }.sortedBy { it.year }
        _dividendHistoryOverrides.update { current ->
            current.toMutableMap().apply {
                val merged = mergeDividendHistoryOverrides(current[normalized].orEmpty(), editedYears, valid)
                if (merged.isEmpty()) remove(normalized) else put(normalized, merged)
            }
        }
        viewModelScope.launch {
            runCatching {
                dividendHistoryOverrideSaveMutex.withLock {
                    withContext(Dispatchers.IO) {
                        localImportStore.saveDividendHistoryOverrides(_dividendHistoryOverrides.value)
                    }
                }
            }.onFailure { _saveError.value = it.message ?: getApplication<Application>().getString(R.string.setting_save_failed) }
        }
    }

    /** CSV and legacy backup data remain on this device. */
    suspend fun importCsvRows(rows: List<CsvHoldingRow>, fields: Set<String>) {
        restoration.await()
        val industries = withContext(Dispatchers.IO) {
            runCatching { Tse33IndustryMaster.industries(getApplication()) }.getOrDefault(emptyMap())
        }
        val next = PortfolioImporter.importRows(_holdings.value, rows, fields, industries)
        finishPortfolioImport(next)
    }

    private val portfolioImport = PortfolioImportCoordinator(localImportStore)

    private fun restoreState() = RestorePortfolioState(_holdings.value, _watchlist.value, _shareholderBenefits.value,
        _yieldExcludedCodes.value, _stockClimateOverrides.value, _dividendHistoryOverrides.value)

    /** No writes, network requests or mutations while displaying the confirmation. */
    suspend fun previewDvmRestore(backups: List<DvmBackupPreview>, source: RestoreSource): PortfolioRestorePreview =
        withContext(Dispatchers.Main.immediate) {
            restoration.await()
            check(!holdingsLoadFailed && !watchlistLoadFailed) { "端末の既存データを読み込めません。復元前に確認してください。" }
            val before = restoreState()
            val token = withContext(Dispatchers.IO) { localImportStore.portfolioRestoreToken() }
            if (restoreState() != before) throw StaleRestorePreviewException()
            withContext(Dispatchers.Default) { portfolioImport.preview(backups, source, before, token) }
        }

    suspend fun applyDvmRestore(preview: PortfolioRestorePreview) = withContext(Dispatchers.Main.immediate) {
        restoration.await()
        if (preview.fxConflicts > 0) throw AcquisitionJpyBasisConflictException()
        // Let existing edits finish, instead of cancelling pending durable writes.
        shareholderBenefitsSaveJob?.join()
        stockClimateSaveJob?.join()
        yieldExcludedSaveJob?.join()
        val newlyHeld = saveMutex.withLock {
            dividendHistoryOverrideSaveMutex.withLock {
                if (!preview.isActive() || holdingsLoadFailed || watchlistLoadFailed || restoreState() != preview.before) throw StaleRestorePreviewException()
                // The old import path persisted runtime-normalized holdings. Preserve those identity/price semantics
                // so the recovery fingerprint survives an unchanged ViewModel restart.
                val prices = marketQuoteCache.readCachedPrices()
                val dividends = marketQuoteCache.readCachedDividendsPerShare()
                val noDividend = marketQuoteCache.readCachedNoDividendCodes()
                val dividendStatus = marketQuoteCache.readCachedDividendStatusCodes()
                val yields = marketQuoteCache.readCachedYieldRates()
                val yahooYields = marketQuoteCache.readCachedYfinanceYieldRates()
                val persistedNext = preview.next.copy(
                    holdings = preview.next.holdings.map { runtimeHolding(it, prices, dividends, noDividend, dividendStatus, yields, yahooYields) },
                    watchlist = preview.next.watchlist.map { it.copy(name = japaneseDisplayName(it.code, it.name), price = prices[it.code.uppercase(java.util.Locale.ROOT)] ?: it.price) }
                )
                val prepared = try { withContext(Dispatchers.IO) { portfolioImport.prepare(preview, persistedNext) } }
                    catch (_: RestoreStorageChangedException) { throw StaleRestorePreviewException() }
                // The final check and primary commit/publish run without a suspension on Main. Encryption
                // and merge preparation are off Main; the single small-in-normal-use atomic write is explicit.
                if (!preview.isActive() || restoreState() != preview.before || !localImportStore.commitPortfolioRestore(prepared)) throw StaleRestorePreviewException()
                val previousCodes = preview.before.holdings.filter { it.shares > 0 }.map { normalizedSecurityCode(it.code) }.toSet()
                invalidateDeletionUndo()
                publishRestoredState(persistedNext)
                persistedNext.holdings.filter { it.shares > 0 && normalizedSecurityCode(it.code) !in previousCodes }
            }
        }
        // Derived portable backup failures stay pending; the confirmed primary transaction remains committed.
        withContext(Dispatchers.IO) { localImportStore.retryPendingAutoBackup() }
        applyCachedDividendMonths()
        refreshRuntimeValues()
        if (newlyHeld.isNotEmpty()) scheduleAddedHoldingDataFetch(newlyHeld, forceRefresh = false)
        refreshAssetManagementData()
        Unit
    }

    private fun publishRestoredState(state: RestorePortfolioState) {
        holdingsLoadFailed = false
        watchlistLoadFailed = false
        hasRestoredLocalHoldings = true
        _holdings.value = state.holdings
        _watchlist.value = state.watchlist
        _shareholderBenefits.value = state.benefits
        _yieldExcludedCodes.value = state.excludedCodes
        _stockClimateOverrides.value = state.climates
        _dividendHistoryOverrides.value = state.history
    }

    /** Used by the explicitly confirmed recovery action only, never during preview/startup. */
    fun hasPreRestoreRecovery(): Boolean = localImportStore.hasPreRestoreRecovery()

    suspend fun recoverPreviousDvmRestore(): Boolean = withContext(Dispatchers.Main.immediate) {
        restoration.await()
        shareholderBenefitsSaveJob?.join()
        stockClimateSaveJob?.join()
        yieldExcludedSaveJob?.join()
        val restored = saveMutex.withLock {
            dividendHistoryOverrideSaveMutex.withLock recover@{
                // A pending UI edit might not have reached disk yet. Do not roll it back.
                if (!restoreState().sameEditableFields(readRestoredState())) return@recover false
                if (!localImportStore.recoverPreRestorePortfolio()) return@recover false
                invalidateDeletionUndo()
                publishRestoredState(readRestoredState())
                true
            }
        }
        if (restored) {
            withContext(Dispatchers.IO) { localImportStore.retryPendingAutoBackup() }
            applyCachedDividendMonths()
            refreshRuntimeValues()
        }
        restored
    }

    private fun readRestoredState() = RestorePortfolioState(
        localImportStore.loadHoldings().orEmpty(), localImportStore.loadWatchlist().orEmpty(),
        localImportStore.loadShareholderBenefits(), localImportStore.loadYieldExcludedCodes(),
        localImportStore.loadStockClimateOverrides(), localImportStore.loadDividendHistoryOverrides()
    )

    private fun RestorePortfolioState.sameEditableFields(other: RestorePortfolioState): Boolean {
        fun holdingFields(h: Holding) = listOf(h.id, h.code, h.name, h.market, h.category, h.currency, h.price, h.shares, h.acqPrice, h.dividendType, h.accountType, h.taxFreeShares, h.acquisitionJpyBasis)
        fun watchFields(w: WatchlistStock) = listOf(w.code, w.name, w.market, w.category, w.currency, w.price, w.targetYield, w.alertEnabled, w.defaultShares, w.desc, w.badge)
        return holdings.map(::holdingFields) == other.holdings.map(::holdingFields) &&
            watchlist.map(::watchFields) == other.watchlist.map(::watchFields) && benefits == other.benefits &&
            excludedCodes == other.excludedCodes && climates == other.climates && history == other.history
    }

    /** Legacy test/internal call: normal UI entrypoints use explicit preview then confirmation. */
    suspend fun importDvmBackups(backups: List<DvmBackupPreview>) {
        applyDvmRestore(previewDvmRestore(backups, RestoreSource("旧形式バックアップ")))
    }

    private suspend fun finishPortfolioImport(next: List<Holding>) {
        holdingsLoadFailed = false
        updatePortfolio(next)
        applyCachedDividendMonths()
        refreshRuntimeValues()
        persistCurrentHoldings()
        refreshAssetManagementData()
    }

    private val _watchlist = MutableStateFlow(defaultWatchlistStocks())
    val watchlist: StateFlow<List<WatchlistStock>> = _watchlist.asStateFlow()

    fun watchlistProjectionFor(stocks: List<WatchlistStock>) = watchlistProjectionCache.get(stocks)

    fun cachedCloudflareSearchMatches(query: String): List<CloudflareSearchHit> =
        marketRepository.cachedSearchMatches(query).map { hit ->
            hit.copy(name = if (hit.listingStatus == "active") hit.name else japaneseDisplayName(hit.code, hit.name))
        }

    suspend fun searchCloudflareSecurities(query: String): List<CloudflareSearchHit> {
        val hits = marketRepository.searchSecurities(query)
        val industries = withContext(Dispatchers.IO) { runCatching { Tse33IndustryMaster.industries(getApplication()) }.getOrDefault(emptyMap()) }
        return hits.map { hit ->
            hit.copy(
                name = if (hit.listingStatus == "active") hit.name else japaneseDisplayName(hit.code, hit.name),
                industry = industries[hit.code.take(4).uppercase(java.util.Locale.ROOT)]
            )
        }
    }

    fun cachedCloudflareSearchQuotes(codes: List<String>): Map<String, CloudflareSearchQuote> =
        marketRepository.cachedSearchQuotes(codes)

    suspend fun loadCloudflareSearchQuotes(codes: List<String>): Map<String, CloudflareSearchQuote> =
        marketRepository.fetchCachedSearchQuotes(codes)

    suspend fun registerCloudflareHolding(
        code: String,
        shares: Int,
        averageAcquisitionPrice: Double,
        accountType: String
    ): Boolean {
        restoration.await()
        if (shares <= 0 || !PortfolioMath.validMoney(averageAcquisitionPrice)) return false
        val security = runCatchingCancellable { resolveCloudflareSecurity(code) }.getOrNull() ?: return false
        val added = addOrUpdateHolding(code, shares, averageAcquisitionPrice, accountType, security)
        if (added) persistCurrentHoldings()
        return added
    }

    suspend fun registerCloudflareAllocations(code: String, allocations: List<HoldingAllocation>, replaceExisting: Boolean = false): Boolean {
        restoration.await()
        val security = resolveCloudflareSecurity(code) ?: return false
        return registerResolvedAllocations(code, allocations, security, replaceExisting)
    }

    suspend fun registerResolvedAllocations(code: String, allocations: List<HoldingAllocation>, security: CloudflareSecurity?, replaceExisting: Boolean = false): Boolean {
        restoration.await()
        if (security != null && (!security.code.equals(code, true) || isIdentityQuarantined(security.identityStatus))) return false
        val registered = saveMutex.withLock {
            // Publish only after a durable save. Once writing starts, finish the transaction even
            // if the sheet closes; otherwise a retry could add the same shares twice.
            withContext(kotlinx.coroutines.NonCancellable) {
                var saved: Holding? = null
                while (saved == null) {
                    val before = _holdings.value
                    val merged = allocatedHolding(code, allocations, security, before, replaceExisting) ?: return@withContext null
                    val updated = if (before.any { it.id == merged.id }) before.map { if (it.id == merged.id) merged else it } else before + merged
                    val prices = marketQuoteCache.readCachedPrices()
                    val dividends = marketQuoteCache.readCachedDividendsPerShare()
                    val next = updated.map { runtimeHolding(it, prices, dividends) }
                    withContext(Dispatchers.IO) { localImportStore.saveHoldings(next) }
                    // If a price refresh or another edit happened during IO, merge onto that
                    // newer snapshot and save it before publishing.
                    if (_holdings.compareAndSet(before, next)) saved = merged
                }
                saved
            }
        } ?: return false
        hasRestoredLocalHoldings = true
        refreshAllocationMonths(registered)
        scheduleAddedHoldingDataFetch(listOf(registered), forceRefresh = true)
        return true
    }

    private fun loadCachedCloudflareSecurityData(): Map<String, CloudflareSecurity> =
        marketPreferences.all.entries.asSequence()
            .filter { it.key.startsWith("cloudflare_security_snapshot_") }
            .mapNotNull { (key, value) ->
                val raw = value as? String ?: return@mapNotNull null
                val security = parseCloudflareSecuritySnapshot(raw) ?: return@mapNotNull null
                key.removePrefix("cloudflare_security_snapshot_") to security
            }.toMap()

    private fun parseCloudflareSecuritySnapshot(raw: String): CloudflareSecurity? = runCatching {
        val json = JSONObject(raw)
        fun JSONObject.stringOrNull(key: String): String? =
            if (!has(key) || isNull(key)) null else optString(key).takeIf(String::isNotBlank)
        fun JSONObject.doubleOrNull(key: String): Double? =
            if (!has(key) || isNull(key)) null else optDouble(key).takeIf(Double::isFinite)
        val retrievalJson = json.optJSONObject("data_retrieval")
        val historyJson = retrievalJson?.optJSONObject("dividend_history")
        val companyInfoJson = retrievalJson?.optJSONObject("company_info")
        val retrieval = retrievalJson?.let {
            CloudflareDataRetrieval(
                yfinanceTicker = it.stringOrNull("yfinance_ticker"),
                source = it.stringOrNull("source"),
                currency = it.stringOrNull("currency"),
                lastAttemptAt = it.stringOrNull("last_attempt_at"),
                processingStatus = it.stringOrNull("processing_status"),
                failureReason = it.stringOrNull("failure_reason"),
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
                dividendHistory = historyJson?.let { history ->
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
        CloudflareSecurity(
            code = json.getString("code"),
            name = json.getString("name"),
            annualDividendPerShare = json.doubleOrNull("annual_dividend_per_share"),
            marketPrice = json.doubleOrNull("market_price"),
            marketPreviousClose = json.doubleOrNull("market_previous_close"),
            marketPriceChange = json.doubleOrNull("market_price_change"),
            marketPriceChangePercent = json.doubleOrNull("market_price_change_percent"),
            marketPriceDate = json.stringOrNull("market_price_date"),
            marketPriceCurrency = json.stringOrNull("market_price_currency"),
            listingStatus = json.stringOrNull("listing_status"),
            listingCheckedAt = json.stringOrNull("listing_checked_at"),
            quoteStatus = json.stringOrNull("quote_status"),
            edinetCode = json.stringOrNull("edinet_code"),
            isin = json.stringOrNull("isin"),
            identityStatus = json.stringOrNull("identity_status"),
            industry = json.stringOrNull("industry"),
            marketYieldRate = json.doubleOrNull("market_yield_rate"),
            isNoDividendConfirmed = json.optBoolean("is_no_dividend_confirmed"),
            hasDividendStatus = json.optBoolean("has_dividend_status"),
            dataRetrieval = retrieval,
            marketYieldSource = json.stringOrNull("market_yield_source")
        )
    }.getOrNull()

    private fun cacheCloudflareSecuritySnapshot(security: CloudflareSecurity) {
        val normalized = PortfolioMath.normalizeCode(security.code).removeSuffix(".T")
        val history = security.dataRetrieval?.dividendHistory?.let { value ->
            JSONObject().apply {
                put("status", value.status ?: JSONObject.NULL)
                put("last_attempt_status", value.lastAttemptStatus ?: JSONObject.NULL)
                put("source", value.source ?: JSONObject.NULL)
                put("stored_history_status", value.storedHistoryStatus ?: JSONObject.NULL)
                put("stored_history_start", value.storedHistoryStart ?: JSONObject.NULL)
                put("stored_history_end", value.storedHistoryEnd ?: JSONObject.NULL)
                put("last_coverage_start", value.lastCoverageStart ?: JSONObject.NULL)
                put("last_coverage_end", value.lastCoverageEnd ?: JSONObject.NULL)
            }
        }
        val retrieval = security.dataRetrieval?.let { value ->
            JSONObject().apply {
                put("yfinance_ticker", value.yfinanceTicker ?: JSONObject.NULL)
                put("source", value.source ?: JSONObject.NULL)
                put("currency", value.currency ?: JSONObject.NULL)
                put("last_attempt_at", value.lastAttemptAt ?: JSONObject.NULL)
                put("processing_status", value.processingStatus ?: JSONObject.NULL)
                put("failure_reason", value.failureReason ?: JSONObject.NULL)
                put("company_info", value.companyInfo?.let { info ->
                    JSONObject().apply {
                        put("status", info.status ?: JSONObject.NULL)
                        put("last_fetched_session_date", info.lastFetchedSessionDate ?: JSONObject.NULL)
                        put("last_fetched_at", info.lastFetchedAt ?: JSONObject.NULL)
                        put("fetch_date_basis", info.fetchDateBasis ?: JSONObject.NULL)
                        put("last_attempt_session_date", info.lastAttemptSessionDate ?: JSONObject.NULL)
                        put("last_attempt_at", info.lastAttemptAt ?: JSONObject.NULL)
                        put("last_attempt_status", info.lastAttemptStatus ?: JSONObject.NULL)
                        put("refresh_pending", info.refreshPending)
                        put("failure_class", info.failureClass ?: JSONObject.NULL)
                        put("failure_reason", info.failureReason ?: JSONObject.NULL)
                    }
                } ?: JSONObject.NULL)
                put("dividend_history", history ?: JSONObject.NULL)
            }
        }
        val json = JSONObject().apply {
            put("code", security.code)
            put("name", security.name)
            put("annual_dividend_per_share", security.annualDividendPerShare ?: JSONObject.NULL)
            put("market_price", security.marketPrice ?: JSONObject.NULL)
            put("industry", security.industry ?: JSONObject.NULL)
            put("market_yield_rate", security.marketYieldRate ?: JSONObject.NULL)
            put("market_yield_source", security.marketYieldSource ?: JSONObject.NULL)
            put("market_previous_close", security.marketPreviousClose ?: JSONObject.NULL)
            put("market_price_change", security.marketPriceChange ?: JSONObject.NULL)
            put("market_price_change_percent", security.marketPriceChangePercent ?: JSONObject.NULL)
            put("market_price_date", security.marketPriceDate ?: JSONObject.NULL)
            put("market_price_currency", security.marketPriceCurrency ?: JSONObject.NULL)
            put("listing_status", security.listingStatus ?: JSONObject.NULL)
            put("listing_checked_at", security.listingCheckedAt ?: JSONObject.NULL)
            put("quote_status", security.quoteStatus ?: JSONObject.NULL)
            put("edinet_code", security.edinetCode ?: JSONObject.NULL)
            put("isin", security.isin ?: JSONObject.NULL)
            put("identity_status", security.identityStatus ?: JSONObject.NULL)
            put("is_no_dividend_confirmed", security.isNoDividendConfirmed)
            put("has_dividend_status", security.hasDividendStatus)
            put("data_retrieval", retrieval ?: JSONObject.NULL)
        }
        marketPreferences.edit()
            .putString("cloudflare_security_snapshot_$normalized", json.toString())
            .putString("cloudflare_security_fetched_jst_$normalized", PriceRefreshPolicy.japanDate(System.currentTimeMillis()))
            .putInt("cloudflare_security_dividend_contract_version_$normalized", IRBANK_DIVIDEND_CACHE_VERSION)
            .putInt("cloudflare_security_quote_change_contract_version_$normalized", QUOTE_CHANGE_CONTRACT_VERSION)
            .apply()
        _cloudflareSecurityData.update { it + (normalized to security) }
        cacheSecurityQuoteValues(security)
    }

    private fun cacheSecurityQuoteValues(security: CloudflareSecurity) {
        // Removal from the source universe is not evidence of zero prices or dividends.
        // Preserve the existing local observation; lifecycle metadata is cached separately.
        if (security.listingStatus == "inactive" || isIdentityQuarantined(security.identityStatus)) return
        val code = normalizedSecurityCode(security.code)
        val changed = synchronized(marketQuoteCacheLock) {
            val cachedPrices = marketQuoteCache.readCachedPrices()
            val cachedDividends = marketQuoteCache.readCachedDividendsPerShare()
            val cachedNoDividendCodes = marketQuoteCache.readCachedNoDividendCodes()
            val cachedDividendStatusCodes = marketQuoteCache.readCachedDividendStatusCodes()
            val cachedYieldRates = marketQuoteCache.readCachedYieldRates()
            val cachedYfinanceYieldRates = marketQuoteCache.readCachedYfinanceYieldRates()
            val prices = cachedPrices.toMutableMap()
            val dividends = cachedDividends.toMutableMap()
            val noDividendCodes = cachedNoDividendCodes.toMutableSet()
            val dividendStatusCodes = cachedDividendStatusCodes.toMutableSet()
            val yieldRates = cachedYieldRates.toMutableMap()
            val yfinanceYieldRates = cachedYfinanceYieldRates.toMutableMap()

            security.marketPrice?.takeIf { PortfolioMath.validMoney(it) && it > 0.0 }?.let { prices[code] = it }
            val annualDividend = security.annualDividendPerShare?.takeIf { PortfolioMath.validMoney(it) && it >= 0.0 }
            dividends.updateAnnualDividend(code, annualDividend, security.isNoDividendConfirmed, security.hasDividendStatus)
            if (security.hasDividendStatus) {
                dividendStatusCodes += code
                if (security.isNoDividendConfirmed) noDividendCodes += code else noDividendCodes -= code
            }
            val yieldRate = security.marketYieldRate?.takeIf { it.isFinite() && it in 0.0..100.0 }
            if (security.marketYieldSource == "yfinance_reported_dividendYield" && yieldRate != null) {
                yfinanceYieldRates[code] = yieldRate
                yieldRates.remove(code)
            } else {
                yfinanceYieldRates.remove(code)
                if (yieldRate != null) yieldRates[code] = yieldRate
                else if (security.hasDividendStatus) yieldRates.remove(code)
            }

            val didChange = prices != cachedPrices || dividends != cachedDividends ||
                noDividendCodes != cachedNoDividendCodes || dividendStatusCodes != cachedDividendStatusCodes ||
                yieldRates != cachedYieldRates || yfinanceYieldRates != cachedYfinanceYieldRates
            if (didChange) {
                marketQuoteCache.stageDividendValues(
                    marketQuoteCache.stagePrices(marketPreferences.edit(), prices),
                    dividends, noDividendCodes, dividendStatusCodes, yieldRates, yfinanceYieldRates
                ).apply()
                applyPrices(prices, dividends, noDividendCodes, dividendStatusCodes, yieldRates, yfinanceYieldRates)
            }
            didChange
        }
        if (changed) saveRequests.trySend(Unit)
    }

    private suspend fun fetchCloudflareSecurityIfDue(code: String): CloudflareSecurity? {
        val normalized = normalizeJapaneseSecurityCode(code)
        if (!normalized.matches(Regex("[A-Z0-9.\\-]{1,16}"))) return null
        val cacheKey = "cloudflare_security_snapshot_$normalized"
        val attemptKey = "cloudflare_security_fetch_attempt_at_$normalized"
        val attemptDateKey = "cloudflare_security_fetch_attempt_jst_$normalized"
        val dividendContractVersionKey = "cloudflare_security_dividend_contract_version_$normalized"
        val contractRefreshDateKey = "cloudflare_security_contract_refresh_jst_$normalized"
        val quoteChangeContractVersionKey = "cloudflare_security_quote_change_contract_version_$normalized"
        val quoteChangeContractRefreshDateKey = "cloudflare_security_quote_change_contract_refresh_jst_$normalized"
        var cached: CloudflareSecurity? = null
        val shouldFetch = cloudflareSecurityMutex.withLock {
            cached = _cloudflareSecurityData.value[normalized]
                ?: marketPreferences.getString(cacheKey, null)?.let(::parseCloudflareSecuritySnapshot)
            val now = System.currentTimeMillis()
            val today = PriceRefreshPolicy.japanDate(now)
            val missingHoldingPrice = _holdings.value.any {
                it.category == Category.JAPAN && it.shares > 0 && normalizeJapaneseSecurityCode(it.code) == normalized &&
                    (!it.price.isFinite() || it.price <= 0.0)
            } && marketQuoteCache.readCachedPrices()[normalized] == null
            val runChanged = priceRefreshJournal.lastAppliedRun() !=
                marketPreferences.getString("security_run_id_$normalized", null)
            val shouldRefresh = if (runChanged && !fetchFailed(attemptKey)) true else if (missingHoldingPrice) MarketFetchPolicy.shouldFetch(now,
                marketPreferences.getLong(attemptKey, 0L), marketPreferences.getString(attemptDateKey, null), true)
            else shouldFetchMarketData(now, attemptKey, attemptDateKey,
                marketPreferences.getString("cloudflare_security_fetched_jst_$normalized", null))
            if (!shouldRefresh || !cloudflareSecurityLoading.add(normalized)) {
                false
            } else {
                marketPreferences.edit().putLong(attemptKey, now)
                    .putString(attemptDateKey, today)
                    .putString(contractRefreshDateKey, today)
                    .putString(quoteChangeContractRefreshDateKey, today).apply()
                true
            }
        }
        if (!shouldFetch) return cached
        val requestedRun = priceRefreshJournal.lastAppliedRun()
        try {
            val fetched = runCatchingCancellable {
                cloudflareSecuritySlots.withPermit {
                    marketRepository.getSecurity(normalized, allowCatalogFallback = false, includeHistoryBounds = false)
                }
            }.onFailure {
                recordFetchOutcome(attemptKey, true)
                android.util.Log.w("CloudflareMarket", "銘柄情報の取得に失敗しました: $normalized", it)
            }.onSuccess { security ->
                val missingPrice = security?.marketPrice?.let { it.isFinite() && it > 0.0 } != true &&
                    _holdings.value.any { it.category == Category.JAPAN && it.shares > 0 &&
                        normalizeJapaneseSecurityCode(it.code) == normalized && (!it.price.isFinite() || it.price <= 0.0) } &&
                    marketQuoteCache.readCachedPrices()[normalized] == null
                recordFetchOutcome(attemptKey, missingPrice)
            }.getOrNull() ?: return cached
            val prior = cached
            val mismatch = prior?.identityStatus == "review_required" || fetched.identityStatus == "review_required" ||
                (prior?.edinetCode != null && fetched.edinetCode != null && prior.edinetCode != fetched.edinetCode) ||
                (prior?.isin != null && fetched.isin != null && prior.isin != fetched.isin)
            val pending = fetched.identityStatus == "pending"
            val enriched = if (mismatch || pending) {
                // Pending identity can later resolve, but may not replace the locally
                // known issuer or values while its linkage is being checked.
                (prior ?: fetched).copy(identityStatus = if (mismatch) "review_required" else "pending", quoteStatus = "unavailable",
                    marketPrice = null, marketPriceDate = null, annualDividendPerShare = null,
                    marketYieldRate = null, isNoDividendConfirmed = false, hasDividendStatus = false)
            } else withContext(Dispatchers.IO) {
                fetched.copy(
                    name = if (fetched.listingStatus == "active") fetched.name else japaneseDisplayName(fetched.code, fetched.name),
                    industry = runCatching {
                        Tse33IndustryMaster.industries(getApplication())[fetched.code.take(4).uppercase(java.util.Locale.ROOT)]
                    }.getOrNull()
                )
            }
            cacheCloudflareSecuritySnapshot(enriched)
            marketPreferences.edit().putString("security_run_id_$normalized", requestedRun).apply()
            return enriched
        } finally {
            cloudflareSecurityMutex.withLock { cloudflareSecurityLoading.remove(normalized) }
        }
    }

    fun cachedCloudflareSecurity(code: String): CloudflareSecurity? {
        val normalized = normalizeJapaneseSecurityCode(code)
        return _cloudflareSecurityData.value[normalized]
            ?: marketPreferences.getString("cloudflare_security_snapshot_$normalized", null)
                ?.let(::parseCloudflareSecuritySnapshot)
    }

    suspend fun resolveCloudflareSecurity(code: String): CloudflareSecurity? {
        val normalized = normalizeJapaneseSecurityCode(code)
        val cached = cachedCloudflareSecurity(normalized)
        val needsIrbankDividendMigration = marketPreferences.getInt(
            "cloudflare_security_dividend_contract_version_$normalized",
            0
        ) < IRBANK_DIVIDEND_CACHE_VERSION
        val needsQuoteChangeMigration = marketPreferences.getInt(
            "cloudflare_security_quote_change_contract_version_$normalized",
            0
        ) < QUOTE_CHANGE_CONTRACT_VERSION
        val runChanged = priceRefreshJournal.lastAppliedRun() !=
            marketPreferences.getString("security_run_id_$normalized", null)
        val security = if (runChanged || cached?.dataRetrieval?.companyInfo == null || needsIrbankDividendMigration || needsQuoteChangeMigration) {
            fetchCloudflareSecurityIfDue(normalized) ?: cached
        } else {
            cached
        } ?: return null
        if (isIdentityQuarantined(security.identityStatus)) return security
        if ((security.annualDividendPerShare ?: 0.0) <= 0.0) {
            runCatchingCancellable { fetchFinancialData(security.code) }
        }
        return security
    }

    suspend fun fetchStockAnalysis(code: String, force: Boolean = false): CloudflareStockAnalysis? {
        val normalized = normalizeJapaneseSecurityCode(code)
        if (!normalized.matches(Regex("[A-Z0-9]{4,5}"))) return null
        return financialFetches.run("analysis:$normalized") {
            val generation = dataGeneration.get()
            val now = System.currentTimeMillis()
            val attemptKey = "stock_analysis_fetch_attempt_at_$normalized"
            val attemptDateKey = "stock_analysis_fetch_attempt_jst_$normalized"
            val versionKey = "stock_analysis_contract_version_$normalized"
            if (!force && marketPreferences.getInt(versionKey, 0) >= STOCK_ANALYSIS_PAYLOAD_VERSION && !PriceRefreshPolicy.shouldFetch(
                    now,
                    marketPreferences.getLong(attemptKey, 0L),
                    marketPreferences.getString(attemptDateKey, null)
                )) {
                val cached = runCatching {
                    marketPreferences.getString("stock_analysis_$normalized", null)?.let { raw ->
                        val json = JSONObject(raw)
                        val values = json.keys().asSequence().associateWith { key ->
                            if (json.isNull(key)) null else json.optDouble(key).takeIf(Double::isFinite)
                        }
                        CloudflareStockAnalysis(values)
                    }
                }.getOrNull()
                if (cached != null) _stockAnalysisData.update { it + (normalized to cached) }
                return@run cached ?: _stockAnalysisData.value[normalized]
            }
            marketPreferences.edit().putLong(attemptKey, now)
                .putString(attemptDateKey, PriceRefreshPolicy.japanDate(now)).apply()
            var succeeded = false
            try {
                val result = stockAnalysisSlots.withPermit { marketRepository.getStockAnalysis(normalized) }
                if (result != null && generation == dataGeneration.get()) {
                    _stockAnalysisData.update { it + (normalized to result) }
                    val json = JSONObject().apply {
                        result.values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
                    }
                    marketPreferences.edit().putString("stock_analysis_$normalized", json.toString())
                        .putInt(versionKey, STOCK_ANALYSIS_PAYLOAD_VERSION).apply()
                    succeeded = true
                }
                if (generation == dataGeneration.get()) result ?: _stockAnalysisData.value[normalized] else null
            } finally {
                if (!succeeded && generation == dataGeneration.get()) {
                    marketPreferences.edit().remove(attemptKey).remove(attemptDateKey).apply()
                }
            }
        }
    }

    fun cachedMonthlyPriceHistory(codes: List<String>, months: List<String>): List<CloudflareMonthlyPriceSeries> {
        val requestedMonths = months.toSet()
        return codes.distinct().mapNotNull { code ->
            val unverified = readUnverifiedMonthlyPrices(code).intersect(requestedMonths)
            val prices = readCachedMonthlyPrices(code).values.filter { it.month in requestedMonths && it.month !in unverified }
            if (prices.isEmpty() && unverified.isEmpty()) null
            else CloudflareMonthlyPriceSeries(code, prices.sortedBy { it.month }, unverified)
        }
    }

    suspend fun loadShareSplitHistory(code: String, from: LocalDate, to: LocalDate, force: Boolean = false): CloudflareShareSplitHistory =
        shareSplitRefreshMutex.withLock {
        val normalizedCode = normalizeJapaneseSecurityCode(code)
        val cacheKey = "share_split_history_${normalizedCode}_${from}_$to"
        val attemptKey = "share_split_fetch_attempt_at_${normalizedCode}_${from}_$to"
        val attemptDateKey = "share_split_fetch_attempt_jst_${normalizedCode}_${from}_$to"
        fun readCached(): CloudflareShareSplitHistory? = runCatching {
            val cached = marketPreferences.getString(cacheKey, null)?.let(::JSONObject) ?: return@runCatching null
            val rows = cached.optJSONArray("events")
            val events = (0 until (rows?.length() ?: 0)).mapNotNull { index ->
                val row = rows?.optJSONObject(index) ?: return@mapNotNull null
                val date = runCatching { LocalDate.parse(row.optString("date")) }.getOrNull()
                    ?: return@mapNotNull null
                val ratio = row.optDouble("ratio", Double.NaN)
                if (!ratio.isFinite() || ratio <= 0.0) return@mapNotNull null
                CloudflareShareSplitEvent(date, ratio)
            }
            CloudflareShareSplitHistory(
                code = normalizedCode,
                historyStatus = cached.optString("history_status", "not_fetched"),
                events = events
            )
        }.getOrNull()

        val now = System.currentTimeMillis()
        if (!force && !shouldFetchMarketData(now, attemptKey, attemptDateKey)) {
            return@withLock readCached()
                ?: throw java.io.IOException("株式分割履歴を取得できませんでした")
        }
        marketPreferences.edit().putLong(attemptKey, now)
            .putString(attemptDateKey, PriceRefreshPolicy.japanDate(now)).apply()
        val fetched = try {
            marketRepository.fetchShareSplitHistory(normalizedCode, from, to)
                .also { recordFetchOutcome(attemptKey, false) }
        } catch (failure: Exception) {
            recordFetchOutcome(attemptKey, true)
            throw failure
        }
        val rows = JSONArray().apply {
            fetched.events.forEach { event ->
                put(JSONObject().put("date", event.date.toString()).put("ratio", event.ratio))
            }
        }
        marketPreferences.edit().putString(cacheKey, JSONObject()
            .put("history_status", fetched.historyStatus)
            .put("events", rows).toString()).apply()
        fetched
    }

    suspend fun loadMonthlyPriceHistory(codes: List<String>, months: List<String>): List<CloudflareMonthlyPriceSeries> =
        monthlyPriceRefreshMutex.withLock {
        val normalizedCodes = codes.map { code ->
            normalizeJapaneseSecurityCode(code)
        }.filter { it.matches(Regex("[A-Z0-9]{4,5}")) }.distinct()
        val requestedMonths = months.distinct().filter { it.matches(Regex("\\d{4}-(0[1-9]|1[0-2])")) }
        if (normalizedCodes.isEmpty() || requestedMonths.isEmpty()) return@withLock emptyList()

        val now = System.currentTimeMillis()
        val missingByCode = normalizedCodes.associateWith { code ->
            requestedMonths.filter { month ->
                // Split adjustments and corrections can revise an existing month.
                // Revalidate cached history under the same daily fetch policy.
                val key = "monthly_price_fetch_attempt_at_${code}_$month"
                val dateKey = "monthly_price_fetch_attempt_jst_${code}_$month"
                shouldFetchMarketData(now, key, dateKey)
            }
        }
        for (codeBatch in normalizedCodes.chunked(20)) {
            for (monthBatch in requestedMonths.chunked(12)) {
                val codesForBatch = codeBatch.filter { code ->
                    missingByCode[code].orEmpty().any { it in monthBatch }
                }
                val monthsForBatch = monthBatch.filter { month ->
                    codesForBatch.any { code -> month in missingByCode[code].orEmpty() }
                }
                if (codesForBatch.isNotEmpty()) {
                    val attemptEditor = marketPreferences.edit()
                    codesForBatch.forEach { code ->
                        monthBatch.filter { it in missingByCode[code].orEmpty() }.forEach { month ->
                            attemptEditor.putLong("monthly_price_fetch_attempt_at_${code}_$month", now)
                                .putString("monthly_price_fetch_attempt_jst_${code}_$month", PriceRefreshPolicy.japanDate(now))
                        }
                    }
                    attemptEditor.apply()
                    try {
                        marketRepository.fetchMonthlyPriceHistory(codesForBatch, monthsForBatch).forEach { series ->
                            saveCachedMonthlyPrices(series.code, series.prices.associateBy { it.month }, series.unverifiedMonths)
                        }
                        codesForBatch.forEach { code -> monthBatch.filter { it in missingByCode[code].orEmpty() }.forEach { month ->
                            recordFetchOutcome("monthly_price_fetch_attempt_at_${code}_$month", false)
                        } }
                    } catch (error: Exception) {
                        codesForBatch.forEach { code -> monthBatch.filter { it in missingByCode[code].orEmpty() }.forEach { month ->
                            recordFetchOutcome("monthly_price_fetch_attempt_at_${code}_$month", true)
                        } }
                        throw error
                    }
                }
            }
        }
        cachedMonthlyPriceHistory(normalizedCodes, requestedMonths)
    }

    private fun readCachedMonthlyPrices(code: String): Map<String, com.kurogane.dividend.data.CloudflareMonthlyPrice> = runCatching {
        val rows = JSONArray(marketPreferences.getString("monthly_prices_v2_$code", "[]") ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val month = row.optString("month")
            val date = row.optString("date")
            val close = row.optDouble("close", Double.NaN)
            val isReferenceMonth = !month.endsWith("-12")
            val verifiedReference = row.optBoolean("verified_reference_month")
            if (month.matches(Regex("\\d{4}-(0[1-9]|1[0-2])")) && date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && close.isFinite() && close > 0.0 &&
                (!isReferenceMonth || (verifiedReference && date.startsWith("$month-") && runCatching { LocalDate.parse(date) }.isSuccess)))
                com.kurogane.dividend.data.CloudflareMonthlyPrice(month, date, close, verifiedReferenceMonth = isReferenceMonth) else null
        }.associateBy { it.month }
    }.getOrDefault(emptyMap())

    private fun saveCachedMonthlyPrices(code: String, prices: Map<String, com.kurogane.dividend.data.CloudflareMonthlyPrice>,
                                        unverifiedMonths: Set<String> = emptySet()) {
        val current = readCachedMonthlyPrices(code)
        val priorUnverified = readUnverifiedMonthlyPrices(code)
        val unverified = (priorUnverified - prices.keys) + unverifiedMonths
        val merged = mergeMonthlyPriceCache(current, prices, unverified)
        if (merged == current && unverified == priorUnverified) return
        val rows = JSONArray().apply {
            merged.values.sortedBy { it.month }.forEach { put(JSONObject().put("month", it.month).put("date", it.date).put("close", it.close)
                .put("verified_reference_month", it.verifiedReferenceMonth)) }
        }
        marketPreferences.edit().putString("monthly_prices_v2_$code", rows.toString())
            .putStringSet("monthly_prices_unverified_v2_$code", unverified).apply()
    }

    private fun readUnverifiedMonthlyPrices(code: String): Set<String> =
        marketPreferences.getStringSet("monthly_prices_unverified_v2_$code", emptySet()).orEmpty().toSet()

    internal fun setForegroundPriceActive(active: Boolean) {
        foregroundPriceActive = active
    }

    /** Called by the activity only while resumed; an in-flight check may finish after pause. */
    internal fun refreshForegroundPrices(): Job {
        foregroundPriceRefreshJob?.takeIf { it.isActive }?.let { return it }
        return viewModelScope.launch {
            if (!refreshOnStart) return@launch
            restoration.await()
            startupPriceRefreshCompleted.await()
            marketCatalogRefreshGate.withLock {
                // Waiting for startup or a competing price refresh can outlive onPause.
                // Do not begin new foreground network work after leaving the activity.
                if (foregroundPriceActive) {
                    refreshMarketPricesWhileLocked(onStartup = true, pricesOnly = true, foreground = true)
                }
            }
        }.also { foregroundPriceRefreshJob = it }
    }

    /** Reuse existing financial gate/backoff, without reloading the watchlist or full catalog. */
    internal fun refreshForegroundFinancialYear(): Job {
        foregroundFinancialJob?.takeIf { it.isActive }?.let { return it }
        return viewModelScope.launch {
            _financialCalendarYear.value = com.kurogane.dividend.data.FinancialRolloverPolicy.year(financialClock())
            if (!refreshOnStart) return@launch
            restoration.await()
            if (!foregroundPriceActive) return@launch
            val now = financialClock()
            val codes = _holdings.value.filter { it.category == Category.JAPAN && it.shares > 0 }
                .map { normalizeJapaneseSecurityCode(it.code) }.distinct()
            val due = codes.filter { shouldCheckHeldFinancialYear(it, now) }
            for (batch in due.chunked(4)) coroutineScope {
                if (foregroundPriceActive) batch.map { code ->
                    async {
                        runCatchingCancellable {
                            val generation = dataGeneration.get()
                            financialFetches.run(code) {
                                // A competing normal refresh may finish while this task is
                                // queued behind its per-code lock. Recheck before any HTTP.
                                if (foregroundPriceActive && shouldCheckHeldFinancialYear(code, financialClock()))
                                    fetchOwnedFinancialData(code, false, generation)
                                else null
                            }
                        }
                    }
                }.awaitAll()
            }
        }.also { foregroundFinancialJob = it }
    }

    private fun shouldCheckHeldFinancialYear(code: String, now: Long): Boolean {
        if (!code.matches(Regex("[A-Z0-9]{4,5}")) ||
            _holdings.value.none { it.category == Category.JAPAN && it.shares > 0 &&
                normalizeJapaneseSecurityCode(it.code) == code }) return false
        val key = "financial_fetch_attempt_at_$code"
        val attemptDate = marketPreferences.getString("financial_fetch_attempt_jst_$code", null)
        val failed = fetchFailed(key) || marketPreferences.contains("financial_fetch_failure_$code")
        return com.kurogane.dividend.data.FinancialRolloverPolicy.needsNewYearCheck(
            now, marketPreferences.getString("financial_date_$code", null), attemptDate
        ) && (!failed || MarketFetchPolicy.shouldFetch(
            now, marketPreferences.getLong(key, 0L), attemptDate, true
        ))
    }

    internal fun nextForegroundPriceCheckAt(): Long {
        val now = priceClock()
        val attempt = priceRefreshJournal.lastAttempt()
        return ForegroundPriceRefreshPolicy.nextCheckAt(now, attempt.at, attempt.jstDate, attempt.status)
    }

    private suspend fun refreshMarketPricesIfDue(onStartup: Boolean = false, pricesOnly: Boolean = false) =
        marketCatalogRefreshGate.withLock {
            try {
                refreshMarketPricesWhileLocked(onStartup, pricesOnly)
            } finally {
                if (onStartup) {
                    foregroundPriceRefreshPolicy.recordCheck(priceClock(), elapsedClock())
                    startupPriceRefreshCompleted.complete(Unit)
                }
            }
        }

    private suspend fun refreshMarketPricesWhileLocked(onStartup: Boolean, pricesOnly: Boolean, foreground: Boolean = false) {
        val generation = dataGeneration.get()
        val now = priceClock()
        val attempt = priceRefreshJournal.lastAttempt()
        val lastFetchJstDate = attempt.jstDate
        val priceFetchFailed = MarketFetchPolicy.isUnsuccessfulStatus(attempt.status)
        val priceRetryAfterAt = priceRefreshJournal.retryAfterAt()
        val regularPriceRefreshDue = if (pricesOnly) MarketFetchPolicy.shouldFetchOnStartup(
            now, attempt.at, lastFetchJstDate, attempt.status, priceRetryAfterAt
        ) else MarketFetchPolicy.shouldFetch(now, attempt.at, lastFetchJstDate, priceFetchFailed, priceRetryAfterAt)
        if (foreground) {
            // Coalesce startup/resume/clock events while preserving the existing daily gate.
            if (lastFetchJstDate != null && lastFetchJstDate > PriceRefreshPolicy.japanDate(now)) return
            if (!foregroundPriceRefreshPolicy.shouldCheck(now, elapsedClock(), regularPriceRefreshDue)) return
            foregroundPriceRefreshPolicy.recordCheck(now, elapsedClock())
        }
        val needsIrbankYieldRefresh = !foreground &&
            marketPreferences.getInt("irbank_yield_contract_version", 0) < IRBANK_YIELD_CONTRACT_VERSION
        val notificationPriceCodes = NotificationPriceTargets.japaneseCodes(_holdings.value, _watchlist.value).toSet()
        val checkedRun = priceRefreshJournal.lastCheckedRun()
        // A same-day publication can supersede the cached run inside the normal cooldown.
        val probe = if (onStartup && !regularPriceRefreshDue && !priceFetchFailed && notificationPriceCodes.isNotEmpty()) {
            runCatchingCancellable {
                marketRepository.fetchTargetedPriceSnapshot(listOf(notificationPriceCodes.first()))
            }.onFailure {
                foregroundPriceRefreshPolicy.recordRetryAfter(elapsedClock(),
                    (it as? com.kurogane.dividend.data.MarketHttpException)?.retryAfterSeconds)
            }.onSuccess {
                foregroundPriceRefreshPolicy.recordRetryAfter(elapsedClock(), it.retryAfterSeconds)
            }.getOrNull()
        } else null
        if (foreground && probe != null && (!probe.isComplete || (probe.retryAfterSeconds ?: 0L) > 0L)) return
        if (generation != dataGeneration.get()) return
        val changedRun = probe?.generation?.let {
            it != checkedRun && (checkedRun == null || it.take(10) >= checkedRun.take(10))
        } == true
        val changedIdentityReview = probe?.identityReviewRevision?.let {
            it != marketPreferences.getString("checked_identity_review_revision", null)
        } == true
        val shouldFetchPrices = regularPriceRefreshDue || changedRun || changedIdentityReview
        if (pricesOnly && !shouldFetchPrices) return
        val needsAnnualDpsRefresh = marketPreferences.getInt("annual_dps_contract_version", 0) < ANNUAL_DPS_CONTRACT_VERSION
        val dpsAttemptKey = "annual_dps_contract_refresh_attempt_at"
        val dpsAttemptDateKey = "annual_dps_contract_refresh_attempt_jst"
        val shouldRefreshAnnualDps = needsAnnualDpsRefresh && shouldFetchMarketData(now, dpsAttemptKey, dpsAttemptDateKey)
        if (!shouldFetchPrices && !shouldRefreshAnnualDps) return
        if (shouldRefreshAnnualDps) {
            marketPreferences.edit()
                .putLong(dpsAttemptKey, now)
                .putString(dpsAttemptDateKey, PriceRefreshPolicy.japanDate(now))
                .apply()
        }

        val heldCodes = _holdings.value
            .filter { it.category == Category.JAPAN && it.shares > 0 }
            .map { normalizedSecurityCode(it.code) }
            .distinct()
        val refreshFullCatalogForContract = needsIrbankYieldRefresh
        val shouldFetchDailyPriceSnapshot = shouldFetchPrices && notificationPriceCodes.isNotEmpty()
        if (shouldFetchDailyPriceSnapshot) priceRefreshJournal.markRunning(now)
        val targetedPriceSnapshot = if (shouldFetchDailyPriceSnapshot) {
            runCatchingCancellable {
                val snapshot = if (probe != null && notificationPriceCodes.size == 1) probe
                    else marketRepository.fetchTargetedPriceSnapshot(notificationPriceCodes, expectedRunId = probe?.generation)
                if (checkedRun != null && snapshot.generation.orEmpty().take(10) < checkedRun.take(10)) {
                    throw java.io.IOException("価格データの公開日が保存済みのデータより古くなっています")
                }
                snapshot
            }
        } else null
        val identitySnapshot = targetedPriceSnapshot?.getOrNull() ?: probe
        identitySnapshot?.identityReviewCodes?.intersect(notificationPriceCodes)?.forEach { code ->
            val prior = cachedCloudflareSecurity(code)
            val name = prior?.name ?: _holdings.value.firstOrNull { normalizeJapaneseSecurityCode(it.code) == code }?.name ?: code
            val marker = (prior ?: CloudflareSecurity(code, name, null, null)).copy(
                identityStatus = "review_required", quoteStatus = "unavailable", marketPrice = null,
                marketPriceDate = null, annualDividendPerShare = null, marketYieldRate = null,
                isNoDividendConfirmed = false, hasDividendStatus = false
            )
            cacheCloudflareSecuritySnapshot(marker)
        }
        identitySnapshot?.takeIf { it.isComplete }?.identityReviewRevision?.let {
            marketPreferences.edit().putString("checked_identity_review_revision", it).apply()
        }
        val heldCodeSet = heldCodes.toSet()
        val reusedHeldQuotes = targetedPriceSnapshot?.getOrNull()?.quotes
            ?.filterKeys { it in heldCodeSet }
            ?.mapValues { (_, quote) ->
                CloudflareSearchQuote(
                    price = quote.price,
                    yieldRate = quote.yieldRate,
                    annualDividendPerShare = quote.annualDividendPerShare,
                    isNoDividendConfirmed = quote.isNoDividendConfirmed,
                    hasDividendStatus = quote.hasDividendStatus,
                    quoteDate = quote.quoteDate,
                    yieldAsOf = quote.yieldAsOf,
                    yieldSource = quote.yieldSource
                )
            }
            .orEmpty()
        val heldCodesNeedingFetch = if (targetedPriceSnapshot?.isSuccess == true) {
            // Notification snapshots are price-only; still fetch the dividend
            // contract for held securities without annual-DPS coverage.
            heldCodes.filter { code ->
                val quote = reusedHeldQuotes[code]
                quote?.annualDividendPerShare == null && quote?.isNoDividendConfirmed != true
            }
        } else {
            heldCodes
        }
        val additionalHeldQuotes = runCatchingCancellable {
            heldCodesNeedingFetch.chunked(50)
                .flatMap { codes -> marketRepository.fetchSearchQuotes(codes, allowCatalogFallback = false).entries }
                .associate { it.toPair() }
        }.onSuccess { recordFetchOutcome(dpsAttemptKey, false) }.getOrElse { error ->
            recordFetchOutcome(dpsAttemptKey, true)
            android.util.Log.w("CloudflareMarket", "保有銘柄の年間配当データ取得に失敗しました", error)
            emptyMap()
        }
        if (generation != dataGeneration.get()) return
        val heldQuotes = reusedHeldQuotes + additionalHeldQuotes
        val heldDpsCoverageComplete = heldCodes.all { code ->
            heldQuotes[code]?.let { it.annualDividendPerShare != null || it.isNoDividendConfirmed } == true
        }
        if (heldQuotes.isNotEmpty()) {
            val cachedDividendsPerShare = marketQuoteCache.readCachedDividendsPerShare().toMutableMap()
            val cachedNoDividendCodes = marketQuoteCache.readCachedNoDividendCodes().toMutableSet()
            val cachedDividendStatusCodes = marketQuoteCache.readCachedDividendStatusCodes().toMutableSet()
            val cachedYieldRates = marketQuoteCache.readCachedYieldRates().toMutableMap()
            val cachedYfinanceYieldRates = marketQuoteCache.readCachedYfinanceYieldRates().toMutableMap()
            heldQuotes.forEach { (code, quote) ->
                cachedDividendsPerShare.updateAnnualDividend(code, quote.annualDividendPerShare,
                    quote.isNoDividendConfirmed, quote.hasDividendStatus)
                if (quote.hasDividendStatus) {
                    cachedDividendStatusCodes += code
                    if (quote.isNoDividendConfirmed) cachedNoDividendCodes += code
                    else cachedNoDividendCodes -= code
                }
                if (quote.yieldSource == "yfinance_reported_dividendYield" && quote.yieldRate != null) {
                    cachedYfinanceYieldRates[code] = quote.yieldRate
                    cachedYieldRates.remove(code)
                } else {
                    cachedYfinanceYieldRates.remove(code)
                    if (quote.yieldRate != null) cachedYieldRates[code] = quote.yieldRate
                    else cachedYieldRates.remove(code)
                }
            }
            marketQuoteCache.stageDividendValues(
                marketPreferences.edit(), cachedDividendsPerShare, cachedNoDividendCodes,
                cachedDividendStatusCodes, cachedYieldRates, cachedYfinanceYieldRates
            ).apply()
            applyPrices(marketQuoteCache.readCachedPrices(), cachedDividendsPerShare, cachedNoDividendCodes,
                cachedDividendStatusCodes, cachedYieldRates, cachedYfinanceYieldRates)
            saveRequests.trySend(Unit)
        }
        if (heldDpsCoverageComplete) {
            marketPreferences.edit().putInt("annual_dps_contract_version", ANNUAL_DPS_CONTRACT_VERSION).apply()
        }
        if (!shouldFetchPrices) return
        if (notificationPriceCodes.isEmpty()) return

        var notificationFetchError: Throwable? = targetedPriceSnapshot?.exceptionOrNull()
        var notificationRetryAfterSeconds =
            (notificationFetchError as? com.kurogane.dividend.data.MarketHttpException)?.retryAfterSeconds
        targetedPriceSnapshot?.getOrNull()?.let { notificationSnapshot ->
            if (!notificationSnapshot.isComplete) {
                notificationFetchError = java.io.IOException("通知用の価格取得は一部未完了です")
                notificationRetryAfterSeconds = maxOf(
                    notificationRetryAfterSeconds ?: 0L,
                    notificationSnapshot.retryAfterSeconds ?: 0L
                ).takeIf { it > 0L }
            }
            if (generation != dataGeneration.get()) {
                priceRefreshJournal.markSuperseded()
                return
            }
            val targetedNotificationSnapshot = notificationSnapshot.copy(
                quotes = notificationSnapshot.quotes.filterKeys { it in notificationPriceCodes }
            )
            if (!NotificationPriceCache(getApplication()).mergeAndCommit(targetedNotificationSnapshot, now)) {
                notificationFetchError = java.io.IOException("通知用の価格キャッシュを保存できませんでした")
            }
        }
        val priceSnapshotResult = if (refreshFullCatalogForContract) {
            runCatchingCancellable { marketRepository.fetchPriceCatalogSnapshot() }
        } else {
            targetedPriceSnapshot ?: runCatchingCancellable { marketRepository.fetchTargetedPriceSnapshot(notificationPriceCodes) }
        }
        priceSnapshotResult
            .onSuccess { snapshot ->
                if (generation != dataGeneration.get()) {
                    priceRefreshJournal.markSuperseded()
                    return@onSuccess
                }
                if (!snapshot.isComplete) {
                    notificationFetchError = notificationFetchError ?: java.io.IOException("価格カタログ取得は一部未完了です")
                    notificationRetryAfterSeconds = maxOf(
                        notificationRetryAfterSeconds ?: 0L,
                        snapshot.retryAfterSeconds ?: 0L
                    ).takeIf { it > 0L }
                }
                val fetchedQuotes = snapshot.quotes
                val fetchedPrices = fetchedQuotes.filterValues { snapshot.marketDataDate != null && it.quoteDate == snapshot.marketDataDate }
                    .mapValues { (_, quote) -> quote.price }
                val cachedDividendsPerShare = marketQuoteCache.readCachedDividendsPerShare().toMutableMap()
                val cachedNoDividendCodes = marketQuoteCache.readCachedNoDividendCodes().toMutableSet()
                val cachedDividendStatusCodes = marketQuoteCache.readCachedDividendStatusCodes().toMutableSet()
                val cachedYieldRates = marketQuoteCache.readCachedYieldRates().toMutableMap()
                val cachedYfinanceYieldRates = marketQuoteCache.readCachedYfinanceYieldRates().toMutableMap()
                fetchedQuotes.forEach { (code, catalogQuote) ->
                    // The per-security current record may be newer than the catalog.
                    val currentQuote = heldQuotes[code]
                    val quote = if (currentQuote == null) catalogQuote else catalogQuote.copy(
                        annualDividendPerShare = currentQuote.annualDividendPerShare,
                        isNoDividendConfirmed = currentQuote.isNoDividendConfirmed,
                        hasDividendStatus = currentQuote.hasDividendStatus,
                        yieldRate = if (currentQuote.hasDividendStatus) currentQuote.yieldRate else currentQuote.yieldRate ?: catalogQuote.yieldRate,
                        yieldAsOf = if (currentQuote.hasDividendStatus) currentQuote.yieldAsOf else currentQuote.yieldAsOf ?: catalogQuote.yieldAsOf,
                        yieldSource = if (currentQuote.hasDividendStatus) currentQuote.yieldSource else currentQuote.yieldSource ?: catalogQuote.yieldSource
                    )
                    cachedDividendsPerShare.updateAnnualDividend(code, quote.annualDividendPerShare,
                        quote.isNoDividendConfirmed, quote.hasDividendStatus)
                    if (quote.hasDividendStatus) {
                        cachedDividendStatusCodes += code
                        if (quote.isNoDividendConfirmed) cachedNoDividendCodes += code
                        else cachedNoDividendCodes -= code
                    } else if (quote.annualDividendPerShare != null && quote.annualDividendPerShare > 0.0) {
                        cachedNoDividendCodes -= code
                    }
                    if (quote.yieldSource == "yfinance_reported_dividendYield" && quote.yieldRate != null) {
                        cachedYfinanceYieldRates[code] = quote.yieldRate
                        cachedYieldRates.remove(code)
                    } else {
                        cachedYfinanceYieldRates.remove(code)
                        if (quote.yieldRate != null) cachedYieldRates[code] = quote.yieldRate
                        else cachedYieldRates.remove(code)
                    }
                }
                val quoteCache = _publishedJapaneseQuotes.value.toMutableMap()
                val sameRunTargeted = targetedPriceSnapshot?.getOrNull()
                    ?.takeIf { it.generation != null && it.generation == snapshot.generation && it.marketDataDate == snapshot.marketDataDate }
                val checkedQuoteCodes = if (notificationFetchError == null && snapshot.isComplete && sameRunTargeted != null)
                    notificationPriceCodes else notificationPriceCodes.intersect(fetchedPrices.keys)
                checkedQuoteCodes.forEach { code ->
                    val quote = sameRunTargeted?.quotes?.get(code)
                        ?.takeIf { it.quoteDate == snapshot.marketDataDate && it.price == fetchedPrices[code] }
                    val observation = com.kurogane.dividend.model.PublishedJapaneseQuote.from(
                        code, snapshot.marketDataDate, fetchedPrices[code], quote?.previousClose, quote?.currency
                    )
                    if (observation == null) quoteCache.remove(code) else quoteCache[code] = observation
                }
                val mergedPrices = marketQuoteCache.readCachedPrices() + fetchedPrices
                foregroundPriceRefreshPolicy.recordRetryAfter(elapsedClock(), notificationRetryAfterSeconds)
                val retryAfterAt = MarketPriceRefreshJournal.retryDeadline(notificationRetryAfterSeconds, priceClock)
                val completedAt = priceClock()
                val priceEdit = marketQuoteCache.stagePrices(marketPreferences.edit(), mergedPrices)
                marketQuoteCache.stagePublishedJapaneseQuotes(priceEdit, quoteCache)
                val cacheEdit = marketQuoteCache.stageDividendValues(
                    priceEdit, cachedDividendsPerShare, cachedNoDividendCodes,
                    cachedDividendStatusCodes, cachedYieldRates, cachedYfinanceYieldRates
                )
                val checkedGeneration = snapshot.generation?.takeIf {
                    notificationFetchError == null && snapshot.isComplete &&
                        it == targetedPriceSnapshot?.getOrNull()?.generation
                }
                priceRefreshJournal.recordResponse(
                    cacheEdit, completedAt, retryAfterAt, notificationFetchError, checkedGeneration,
                    appliedAllTargets = checkedGeneration != null && notificationPriceCodes.all { it in fetchedPrices }
                )
                if (refreshFullCatalogForContract) {
                    marketPreferences.edit().putInt("irbank_yield_contract_version", IRBANK_YIELD_CONTRACT_VERSION).apply()
                }
                _publishedJapaneseQuotes.value = quoteCache.toMap()
                applyPrices(mergedPrices, cachedDividendsPerShare, cachedNoDividendCodes,
                    cachedDividendStatusCodes, cachedYieldRates, cachedYfinanceYieldRates)
                if (notificationFetchError != null) {
                    android.util.Log.w("CloudflareMarket", "通知用価格の取得または保存に失敗しました", notificationFetchError)
                }
            }
            .onFailure { error ->
                notificationRetryAfterSeconds = maxOf(
                    notificationRetryAfterSeconds ?: 0L,
                    (error as? com.kurogane.dividend.data.MarketHttpException)?.retryAfterSeconds ?: 0L
                ).takeIf { it > 0L }
                foregroundPriceRefreshPolicy.recordRetryAfter(elapsedClock(), notificationRetryAfterSeconds)
                val retryAfterAt = MarketPriceRefreshJournal.retryDeadline(notificationRetryAfterSeconds, priceClock)
                val completedAt = priceClock()
                priceRefreshJournal.recordFailure(completedAt, retryAfterAt, error)
                android.util.Log.w("CloudflareMarket", "価格一覧の取得に失敗しました", error)
            }
    }

    private fun resolveNoDividendStatus(
        code: String,
        quoteDps: Double?,
        existingStatus: Boolean,
        noDividendCodes: Set<String>,
        knownStatusCodes: Set<String>
    ): Boolean = when {
        quoteDps?.let { it > 0.0 } == true -> false
        // An unknown quote does not cancel an explicit zero from an active issuer forecast.
        com.kurogane.dividend.model.AnnualDividendResolver.issuerForecast(
            _financialData.value[normalizedSecurityCode(code)], LocalDate.now(ZoneId.of("Asia/Tokyo"))
        ) == 0.0 -> true
        code in knownStatusCodes -> code in noDividendCodes
        else -> existingStatus || code in noDividendCodes
    }

    private fun applyCachedPrices() = applyPrices(
        marketQuoteCache.readCachedPrices(), marketQuoteCache.readCachedDividendsPerShare(), marketQuoteCache.readCachedNoDividendCodes(),
        marketQuoteCache.readCachedDividendStatusCodes(), marketQuoteCache.readCachedYieldRates(), marketQuoteCache.readCachedYfinanceYieldRates()
    )

    private fun applyPrices(
        prices: Map<String, Double>,
        dividendsPerShare: Map<String, Double>,
        noDividendCodes: Set<String>,
        knownStatusCodes: Set<String>,
        yieldRates: Map<String, Double>,
        yfinanceYieldRates: Map<String, Double>
    ) {
        if (prices.isEmpty() && dividendsPerShare.isEmpty() && noDividendCodes.isEmpty()
            && knownStatusCodes.isEmpty() && yieldRates.isEmpty() && yfinanceYieldRates.isEmpty()) return
        _holdings.update { list -> list.map { holding ->
            runtimeHolding(holding, prices, dividendsPerShare, noDividendCodes,
                knownStatusCodes, yieldRates, yfinanceYieldRates)
        } }
        _watchlist.update { list -> list.map { stock ->
            val code = stock.code.uppercase(java.util.Locale.ROOT)
            val price = prices[code] ?: stock.price
            val quoteDps = publishedDps(code, dividendsPerShare[code])
            val noDividendConfirmed = resolveNoDividendStatus(
                code, quoteDps, stock.isNoDividendConfirmed, noDividendCodes, knownStatusCodes
            )
            val dps = resolveAnnualDividend(quoteDps, noDividendConfirmed, code in knownStatusCodes) {
                _financialData.value[stock.code]?.dividends?.lastOrNull()?.dps ?: stock.dps
            }
            val yfinanceYieldRate = yfinanceYieldRates[code]?.takeIf { it.isFinite() && it in 0.0..100.0 }
            val marketYieldRate = yieldRates[code]?.takeIf { quoteDps != null && dps == quoteDps }
            val currentYield = if (noDividendConfirmed) 0.0 else if (dps > 0.0 && price > 0.0) PortfolioMath.yieldPercent(dps, price) else yfinanceYieldRate ?: marketYieldRate ?: 0.0
            if (price == stock.price && dps == stock.dps && currentYield == stock.currentYield
                && yfinanceYieldRate == stock.yfinanceYieldRate
                && marketYieldRate == stock.irbankYieldRate
                && quoteDps?.takeIf { marketYieldRate != null } == stock.irbankYieldDps
                && noDividendConfirmed == stock.isNoDividendConfirmed) stock
            else stock.copy(
                    price = price,
                    dps = dps,
                    currentYield = currentYield,
                    yfinanceYieldRate = yfinanceYieldRate,
                    irbankYieldRate = marketYieldRate,
                    irbankYieldDps = quoteDps?.takeIf { marketYieldRate != null },
                    isNoDividendConfirmed = noDividendConfirmed,
                    targetPrice = if (stock.targetYield > 0) dps / (stock.targetYield / 100) else 0.0
                )
        } }
    }

    val monthlyDividends = listOf(
        MonthlyDividend(1, 2100, "0.2万"),
        MonthlyDividend(2, 3800, "0.4万"),
        MonthlyDividend(3, 12400, "1.2万"),
        MonthlyDividend(4, 1500, "0.2万"),
        MonthlyDividend(5, 4200, "0.4万"),
        MonthlyDividend(6, 38500, "3.8万"),
        MonthlyDividend(7, 2100, "0.2万"),
        MonthlyDividend(8, 3200, "0.3万"),
        MonthlyDividend(9, 9800, "1.0万"),
        MonthlyDividend(10, 1600, "0.2万"),
        MonthlyDividend(11, 4800, "0.5万"),
        MonthlyDividend(12, 42000, "4.2万")
    )

    fun togglePrivacy() = displaySettings.togglePrivacy()

    fun selectMonth(month: Int) {
        _selectedMonth.update { if (it == month) null else month }
    }

    fun selectCategory(cat: Category?) {
        _selectedCategory.value = cat
    }

    private val watchlistEditor = WatchlistEditor(
        stocks = _watchlist,
        canEdit = { restoration.isCompleted && canEditWatchlist() },
        usdJpy = { _exchangeRate.value?.usdJpy },
        requestSave = { saveRequests.trySend(Unit) },
        applyCachedDividendMonths = ::applyCachedDividendMonths
    )

    fun updateTargetYield(code: String, delta: Double) = watchlistEditor.updateTargetYield(code, delta)

    fun toggleWatchlistStock(code: String) = watchlistEditor.toggleWatchlistStock(code)

    fun removeWatchlistStock(code: String): WatchlistStock? = watchlistEditor.removeWatchlistStock(code)

    fun restoreWatchlistStock(stock: WatchlistStock): Boolean = watchlistEditor.restoreWatchlistStock(stock)

    fun toggleWatchlistMembership(holding: Holding) = watchlistEditor.toggleWatchlistMembership(holding)

    fun addHoldingToWatchlist(holding: Holding) = watchlistEditor.addHoldingToWatchlist(holding)

    suspend fun registerWatchlistStock(code: String): Boolean {
        restoration.await()
        if (!canEditWatchlist()) return false
        val normalized = PortfolioMath.normalizeCode(code)
        if (!PortfolioMath.validCode(normalized)) return false
        if (_watchlist.value.none { it.code.equals(normalized, true) }) {
            val owned = _holdings.value.firstOrNull { it.code.equals(normalized, true) }
            val security = if (owned == null) resolveCloudflareSecurity(normalized) else null
            val holding = com.kurogane.dividend.model.StockDetailResolver.resolve(
                normalized, _holdings.value, _watchlist.value, security
            ) ?: return false
            addHoldingToWatchlist(holding)
        }
        persistCurrentHoldings()
        return true
    }

    private fun canEditWatchlist(): Boolean {
        if (watchlistLoadFailed) _saveError.value = getApplication<android.app.Application>().getString(R.string.watchlist_restore_required)
        return !watchlistLoadFailed
    }

    fun updateHolding(
        code: String,
        shares: Int,
        acqPrice: Double,
        currentPrice: Double? = null,
        taxFreeShares: Int? = null,
        expectedQuantity: Pair<Int, Int>? = null
    ): Boolean {
        if (!restoration.isCompleted || holdingsLoadFailed) return false
        if (shares < 0 || !PortfolioMath.validMoney(acqPrice) ||
            (currentPrice != null && !PortfolioMath.validMoney(currentPrice))) return false
        val existing = _holdings.value.singleOrNull { it.code.equals(code, true) } ?: return false
        if (!PortfolioMath.hasValidMoneyBasis(existing.category, existing.currency)) return false
        if (expectedQuantity != null && expectedQuantity != (existing.shares to existing.effectiveTaxFreeShares)) return false
        val free = existing.taxFreeSharesAfterQuantityEdit(shares, taxFreeShares) ?: return false
        updatePortfolio(_holdings.value.map { holding ->
            if (holding.id != existing.id) holding else {
                holding.copy(shares = shares, acqPrice = acqPrice, price = currentPrice ?: holding.price,
                    taxFreeShares = free
                ).reconcileAcquisitionJpyBasis().refreshPayout()
            }
        })
        return true
    }

    /** Local-only edit: compare acquisition identity and prior record, not transient quotes. */
    fun updateAcquisitionJpyBasis(expected: Holding, totalJpy: Double?): Boolean {
        if (!restoration.isCompleted || holdingsLoadFailed) return false
        val current = _holdings.value.singleOrNull { it.id == expected.id } ?: return false
        if (current.code != expected.code || current.category != expected.category ||
            current.currency != expected.currency || current.shares != expected.shares ||
            current.acqPrice != expected.acqPrice || current.effectiveTaxFreeShares != expected.effectiveTaxFreeShares ||
            current.acquisitionJpyBasis != expected.acquisitionJpyBasis) return false
        if (current.category != Category.US || current.currency != "$" || current.shares <= 0) return false
        val basis = if (totalJpy == null) null else AcquisitionJpyBasis.record(current, totalJpy) ?: return false
        updatePortfolio(_holdings.value.map { if (it.id == current.id) it.copy(acquisitionJpyBasis = basis) else it })
        return true
    }

    private val deletionUndoQueue = DeletionUndoQueue(nowMillis = { android.os.SystemClock.elapsedRealtime() })
    val pendingDeletionUndo = deletionUndoQueue.entries
    private val _deletionUndoRestorations = kotlinx.coroutines.flow.MutableSharedFlow<DeletedPortfolioItem>(extraBufferCapacity = 8)
    val deletionUndoRestorations = _deletionUndoRestorations.asSharedFlow()
    private var undoExpiryJob: Job? = null
    @Volatile private var deletionUndoResetting = false

    private fun enqueueDeletionUndo(item: DeletedPortfolioItem) {
        deletionUndoQueue.offer(item)
        if (undoExpiryJob?.isActive != true) undoExpiryJob = viewModelScope.launch {
            while (true) {
                val wait = deletionUndoQueue.nextExpiryMillis() ?: break
                delay(wait.coerceAtLeast(1L))
                deletionUndoQueue.expire()
            }
        }
    }

    private fun invalidateDeletionUndo() {
        deletionUndoQueue.clear()
        undoExpiryJob?.cancel()
        undoExpiryJob = null
    }

    fun deletionUndoRemainingMillis(token: Long): Long = deletionUndoQueue.remainingMillis(token)
    fun dismissDeletionUndo(token: Long) = deletionUndoQueue.dismiss(token)
    fun expireDeletionUndo() = deletionUndoQueue.expire()

    /** The confirmation captured the user-controlled fields. Use the latest exact record as the undo snapshot. */
    fun deleteHoldingWithUndo(expected: Holding): Holding? {
        if (deletionUndoResetting || !restoration.isCompleted || holdingsLoadFailed) return null
        val before = _holdings.value
        val index = before.indexOfFirst { it.id == expected.id }
        val actual = before.getOrNull(index) ?: return null
        if (!actual.matchesDeletionConfirmation(expected)) {
            _saveError.value = "保有情報が変更されました。削除する銘柄をもう一度確認してください。"
            return null
        }
        if (!removeHolding(actual.id)) return null
        enqueueDeletionUndo(DeletedPortfolioItem.Held(actual, index))
        return actual
    }

    fun deleteWatchlistWithUndo(code: String, visibleNextCode: String? = null): WatchlistStock? {
        if (deletionUndoResetting || !restoration.isCompleted || watchlistLoadFailed) return null
        val index = _watchlist.value.indexOfFirst { it.code.equals(code, true) }
        val removed = removeWatchlistStock(code) ?: return null
        enqueueDeletionUndo(DeletedPortfolioItem.Watched(removed, index.coerceAtLeast(0), visibleNextCode))
        return removed
    }

    fun undoDeletion(token: Long): Boolean {
        val item = deletionUndoQueue.consume(token) ?: return false
        val restored = !deletionUndoResetting && when (item) {
            is DeletedPortfolioItem.Held -> restoreHoldingAt(item.holding, item.originalIndex, scheduleNewHoldingData = false)
            is DeletedPortfolioItem.Watched -> watchlistEditor.restoreWatchlistStock(item.stock, item.originalIndex)
        }
        if (restored) _deletionUndoRestorations.tryEmit(item)
        else _saveError.value = "銘柄の状態が変更されたため、元に戻せませんでした。既存のデータは変更していません。"
        return restored
    }

    fun removeHolding(id: String): Boolean {
        if (!restoration.isCompleted || holdingsLoadFailed) return false
        val current = _holdings.value
        if (current.none { it.id == id }) return false
        updatePortfolio(current.filterNot { it.id == id })
        return true
    }

    fun restoreHolding(holding: Holding): Boolean = restoreHoldingAt(holding, null)

    private fun restoreHoldingAt(holding: Holding, originalIndex: Int?, scheduleNewHoldingData: Boolean = true): Boolean {
        if (!restoration.isCompleted || holdingsLoadFailed || deletionUndoResetting) return false
        if (!PortfolioMath.hasValidMoneyBasis(holding.category, holding.currency) ||
            !listOf(holding.price, holding.acqPrice, holding.dps).all(PortfolioMath::validMoney)) return false
        if (_holdings.value.any { it.id == holding.id || it.code.equals(holding.code, true) ||
                (it.category == Category.JAPAN && holding.category == Category.JAPAN && normalizedSecurityCode(it.code) == normalizedSecurityCode(holding.code)) }) return false
        val current = _holdings.value
        updatePortfolio(current.toMutableList().apply { add(originalIndex?.coerceIn(0, size) ?: size, holding) }, scheduleNewHoldingData = scheduleNewHoldingData)
        return true
    }

    fun addHolding(code: String, shares: Int, acqPrice: Double) {
        if (_holdings.value.none { it.code.equals(code, true) })
            addOrUpdateHolding(code, shares, acqPrice, "特定口座")
    }

    fun addOrUpdateHolding(code: String, shares: Int, acqPrice: Double, accountType: String,
                           cloudflareSecurity: CloudflareSecurity? = null): Boolean =
        addAllocations(code, listOf(HoldingAllocation(shares, acqPrice, accountType)), cloudflareSecurity)

    private fun addAllocations(code: String, allocations: List<HoldingAllocation>, security: CloudflareSecurity?): Boolean {
        val before = _holdings.value
        val merged = allocatedHolding(code, allocations, security, before) ?: return false
        val alreadyHeld = before.any { it.code.equals(merged.code, true) && it.shares > 0 }
        updatePortfolio(
            if (before.any { it.id == merged.id }) before.map { if (it.id == merged.id) merged else it } else before + merged,
            forceNewHoldingData = true
        )
        refreshAllocationMonths(merged)
        if (alreadyHeld) scheduleAddedHoldingDataFetch(listOf(merged), forceRefresh = true)
        return true
    }

    private fun refreshAllocationMonths(merged: Holding) {
        applyCachedDividendMonths()
    }

    private val holdingAllocator = HoldingAllocator({ _watchlist.value }, marketQuoteCache::readCachedPrices)

    private fun allocatedHolding(code: String, allocations: List<HoldingAllocation>, security: CloudflareSecurity?, holdings: List<Holding>, replaceExisting: Boolean = false): Holding? {
        if (!restoration.isCompleted || holdingsLoadFailed || isIdentityQuarantined(security?.identityStatus) ||
            isIdentityQuarantined(cachedCloudflareSecurity(code)?.identityStatus)) return null
        return holdingAllocator.allocate(code, allocations, security, holdings, replaceExisting)
    }

    fun addHoldingAllocations(code: String, allocations: List<HoldingAllocation>): Boolean = addAllocations(code, allocations, null)

    fun setThemeMode(mode: String) = displaySettings.setThemeMode(mode)

    fun setIsOledBlack(active: Boolean) = displaySettings.setIsOledBlack(active)

    fun setSelectedAccent(accent: String) = displaySettings.setSelectedAccent(accent)

    fun setTaxRateMode(mode: String) = displaySettings.setTaxRateMode(mode)

    fun setMaskAtStartup(mask: Boolean) = displaySettings.setMaskAtStartup(mask)

    fun setNotificationEnabled(kind: NotificationKind, enabled: Boolean) {
        viewModelScope.launch {
            notificationMutex.withLock {
                runCatchingCancellable {
                    restoration.await()
                    // Worker must see the latest stock alert flags before it can run.
                    if (enabled) persistCurrentHoldings()
                    if (enabled && kind == NotificationKind.DIVIDEND_CHANGE) {
                        _financialData.value.values.forEach { data ->
                            notificationStore.seedDividendChangeBaseline(data.code, data.dividends.map { it.year to it.dps })
                        }
                    }
                    val settings = withContext(Dispatchers.IO) { notificationStore.setEnabled(kind, enabled) }
                    _notificationSettings.value = settings
                    notificationScheduler(getApplication(), settings)
                    if (!enabled && kind == NotificationKind.DIVIDEND_CHANGE) notificationStore.clearPendingDividendChanges()
                    if (!enabled) DiviewNotifications(getApplication()).cancel(kind)
                    if (enabled && kind == NotificationKind.DIVIDEND_CHANGE) {
                        launch { refreshFinancialDataIfDue(force = true) }
                    }
                    if (enabled && kind == NotificationKind.DIVIDEND) {
                        NotificationScheduler.enqueueDividendRightsRefresh(getApplication())
                    }
                }.onFailure { _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message) }
            }
        }
    }

    suspend fun resetLocalData() {
        restoration.await()
        deletionUndoResetting = true
        invalidateDeletionUndo()
        try {
        yieldExcludedSaveJob?.cancel()
        synchronized(financialGenerationLock) { dataGeneration.incrementAndGet() }
        notificationMutex.withLock {
        saveMutex.withLock {
            withContext(Dispatchers.IO) {
                _notificationSettings.value = notificationStore.clear()
                notificationScheduler(getApplication(), _notificationSettings.value)
                DiviewNotifications(getApplication()).clear()
                localImportStore.clear()
                localImportStore.saveHoldings(emptyList())
                localImportStore.saveWatchlist(emptyList())
                check(marketPreferences.edit().clear().commit()) { "価格キャッシュを初期化できませんでした" }
                dividendEventStore.clearHistoryCache()
                check(displaySettings.clearPersistedSettingsForReset()) { "設定を初期化できませんでした" }
            }
            displaySettings.resetWatchlistSort()
            _holdings.value = emptyList()
            _watchlist.value = emptyList()
            securityCategoryMutex.withLock {
                // A request that began during reset may have observed the new generation.
                // Once holdings are empty and this lock is held, no lookup can repopulate it.
                withContext(Dispatchers.IO) {
                    check(marketPreferences.edit().remove("security_categories_v1").commit())
                }
                _securityCategoryCache.value = SecurityCategoryCache()
                securityCategoryAttempts.clear()
            }
            _dividendEventRevision.update { it + 1 }
            shareholderBenefitsSaveJob?.cancel()
            _shareholderBenefits.value = emptyMap()
            stockClimateSaveJob?.cancel()
            _stockClimateOverrides.value = emptyMap()
            _yieldExcludedCodes.value = emptySet()
            _dividendHistoryOverrides.value = emptyMap()
            hasRestoredLocalHoldings = true
            holdingsLoadFailed = false
            watchlistLoadFailed = false
            displaySettings.restoreDisplayDefaults()
            _financialData.value = emptyMap()
            _publishedJapaneseQuotes.value = emptyMap()
            _exchangeRate.value = null
            _exchangeRateError.value = null
            _saveError.value = null
        }
        }
        } finally {
            invalidateDeletionUndo()
            deletionUndoResetting = false
        }
    }

    init {
        viewModelScope.launch {
            val (heldResult, watchedResult) = withContext(Dispatchers.IO) {
                JPXTickSizeMaster.load(getApplication())
                hasRestoredLocalHoldings = localImportStore.hasHoldings()
                _shareholderBenefits.value = runCatching { localImportStore.loadShareholderBenefits() }.getOrDefault(emptyMap())
                _stockClimateOverrides.value = runCatching { localImportStore.loadStockClimateOverrides() }.getOrDefault(emptyMap())
                _yieldExcludedCodes.value = runCatching { localImportStore.loadYieldExcludedCodes() }.getOrDefault(emptySet())
                _dividendHistoryOverrides.value = runCatching { localImportStore.loadDividendHistoryOverrides() }.getOrDefault(emptyMap())
                _cloudflareSecurityData.value = loadCachedCloudflareSecurityData()
                _publishedJapaneseQuotes.value = marketQuoteCache.readPublishedJapaneseQuotes()
                runCatching { localImportStore.loadHoldings() } to runCatching { localImportStore.loadWatchlist() }
            }
            heldResult.onSuccess { restored ->
                _holdings.value = (restored ?: _holdings.value).filterNot { it.id in SAMPLE_HOLDING_IDS || it.id.startsWith("r2-") }.map { it.copy(dividendMonths = emptyList()).refreshPayout() }
            }.onFailure {
                holdingsLoadFailed = true
                _holdings.value = emptyList()
                _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message_2)
            }
            watchedResult.onSuccess { restored ->
                _watchlist.value = (restored ?: _watchlist.value).map {
                    it.copy(payoutMonths = emptyList(), payoutTiming = if (it.isNoDividendConfirmed) "無配" else "配当月未取得")
                }
            }.onFailure {
                watchlistLoadFailed = true
                _watchlist.value = emptyList()
                _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message_3)
            }
            withContext(Dispatchers.IO) {
                identities = Tse33IndustryMaster.identities(getApplication())
                _exchangeRate.value = runCatching { marketPreferences.getString("fx", null)?.let { ExchangeRate.parse(JSONObject(it)) } }.getOrNull()
                val cached = (_holdings.value.map { it.code } + _watchlist.value.filter { it.category == "jp" }.map { it.code })
                    .distinct().mapNotNull { code ->
                    runCatching { marketPreferences.getString("financial_$code", null)?.let { FinancialData.parse(JSONObject(it), code) } }.getOrNull()
                }
                _financialData.value = cached.associateBy { it.code }
            }
            if (_notificationSettings.value.dividendChangeEnabled) {
                _financialData.value.values.forEach { data ->
                    notificationStore.seedDividendChangeBaseline(data.code, data.dividends.map { it.year to it.dps })
                }
            }
            applyCachedDividendMonths()
            refreshRuntimeValues()
            // Readiness includes the first durable save. Otherwise a late startup
            // write can replace a backup or other edit made immediately after startup.
            runCatchingCancellable { persistCurrentHoldings() }.onFailure {
                _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message_4)
            }
            _localDataRestored.value = true
            restoration.complete(Unit)
            for (ignored in saveRequests) {
                runCatchingCancellable { persistCurrentHoldings() }.onFailure {
                    _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message_4)
                }
            }
        }
    }

    init {
        viewModelScope.launch {
            restoration.await()
            applyCachedPrices()
            if (refreshOnStart) {
                runCatching { notificationScheduler(getApplication(), _notificationSettings.value) }.onFailure {
                    _saveError.value = getApplication<android.app.Application>().getString(R.string.dividend_view_model_message_5)
                }
                val now = System.currentTimeMillis()
                val startupRefreshDue = PriceRefreshPolicy.shouldFetch(now,
                    marketPreferences.getLong("startup_fetch_attempt_at", 0L),
                    marketPreferences.getString("startup_fetch_attempt_jst", null))
                if (!startupRefreshDue) {
                    // A same-day app update can invalidate the payload without changing price freshness.
                    launch {
                        val codes = (_holdings.value.filter { it.category == Category.JAPAN && it.shares > 0 }.map { it.code } +
                            _watchlist.value.filter { it.category == "jp" }.map { it.code })
                            .map { normalizeJapaneseSecurityCode(it) }.distinct()
                            .filter { marketPreferences.getInt("financial_contract_version_$it", 0) < FINANCIAL_PAYLOAD_VERSION }
                        for (batch in codes.chunked(4)) coroutineScope {
                            batch.map { code -> async { runCatchingCancellable { fetchFinancialData(code) } } }.awaitAll()
                        }
                    }
                    launch { refreshMarketPricesIfDue(onStartup = true, pricesOnly = true) }
                    return@launch
                }
                // Persist before launching children so another startup cannot repeat this batch.
                marketPreferences.edit().putLong("startup_fetch_attempt_at", now)
                    .putString("startup_fetch_attempt_jst", PriceRefreshPolicy.japanDate(now)).apply()
                refreshAssetManagementData()
                launch { refreshDividendHistoryIfDue() }
                if (_watchlist.value.isNotEmpty()) launch { refreshIncomeAdviceCatalogIfDue() }
                if (_holdings.value.any { it.category == Category.US && it.shares > 0 } ||
                    _watchlist.value.any { it.category == "us" }) launch { refreshExchangeRate() }
                if (_notificationSettings.value.dividendEnabled) {
                    NotificationScheduler.enqueueDividendRightsRefresh(getApplication())
                }
                launch { refreshMarketPricesIfDue(onStartup = true) }
                launch { refreshFinancialDataIfDue() }
            }
        }
    }

    private companion object {
        const val IRBANK_DIVIDEND_CACHE_VERSION = 3
        const val QUOTE_CHANGE_CONTRACT_VERSION = 1
        const val FINANCIAL_PAYLOAD_VERSION = 9
        const val FINANCIAL_REVISION_CACHE_MILLIS = 60_000L
        const val STOCK_ANALYSIS_PAYLOAD_VERSION = 3
        val SAMPLE_HOLDING_IDS = setOf("h-7203", "h-2914", "h-8306", "h-8316", "h-8058", "h-9432", "h-9433", "h-8766", "h-8031", "h-4502", "h-apple", "h-emaxis")
    }
}
