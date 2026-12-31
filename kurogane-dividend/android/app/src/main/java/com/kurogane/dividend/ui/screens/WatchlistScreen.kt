package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import com.kurogane.dividend.ui.components.MarketFreshnessStrip
import com.kurogane.dividend.model.MarketFreshness
import com.kurogane.dividend.model.FreshnessPosition
import com.kurogane.dividend.ui.components.DiviewSnackbarHost
import com.kurogane.dividend.ui.components.DiviewSnackbarTone
import com.kurogane.dividend.ui.components.showDiviewSnackbar
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import java.util.Locale
import java.util.WeakHashMap
import com.kurogane.dividend.ui.components.rememberNotificationAccess
import com.kurogane.dividend.notifications.NotificationKind
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class WatchlistDerivedMetrics(
    val currentYields: Map<String, Double>,
    val averageYield: Double?,
    val currentUnitInvestment: Double?,
    val potentialDiv: Double?,
    val yieldCount: Int,
    val investmentCount: Int,
    val dividendCount: Int,
    val readyCount: Int,
    val japaneseCount: Int,
    val usCount: Int,
    val badgeWidthCandidates: List<String>
)

private class WatchlistDerivedMetricsCache {
    private class StockMetrics(
        private val dps: Double,
        private val price: Double,
        private val targetYield: Double,
        private val currencyFactor: Double,
        private val category: String,
        val currentYield: Double,
        private val readinessKnown: Boolean,
        private val yieldKnown: Boolean,
        private val noDividendConfirmed: Boolean,
        val knownValues: WatchlistKnownValues,
        val isReady: Boolean,
        val japanese: Boolean,
        val us: Boolean,
        val standardBadgeWidthCandidate: String?,
        val dynamicBadgeWidthCandidate: String?
    ) {
        fun matches(stock: WatchlistStock): Boolean =
            dps == stock.dps &&
                price == stock.price &&
                targetYield == stock.targetYield &&
                currencyFactor == stock.currencyFactor &&
                category == stock.category &&
                readinessKnown == hasKnownReadiness(stock) && currentYield == stock.liveYield &&
                yieldKnown == hasKnownWatchlistYield(stock) && noDividendConfirmed == stock.isNoDividendConfirmed
    }

    private var sourceStocks: List<WatchlistStock>? = null
    private var sourceReviewCodes: Set<String> = emptySet()
    private var sourceResources: android.content.res.Resources? = null
    private var cachedMetrics: WatchlistDerivedMetrics? = null
    private var stockMetricsByCode: Map<String, StockMetrics> = emptyMap()

    private fun createStockMetrics(
        stock: WatchlistStock,
        resources: android.content.res.Resources
    ): StockMetrics {
        val currentYield = stock.liveYield
        var standardBadgeWidthCandidate: String? = null
        var dynamicBadgeWidthCandidate: String? = null
        when {
            !hasKnownReadiness(stock) -> standardBadgeWidthCandidate = resources.getString(R.string.watchlist_readiness_unavailable)
            watchlistIsReady(stock, currentYield) ->
                standardBadgeWidthCandidate = resources.getString(R.string.watchlist_badge)
            currentYield >= stock.targetYield - 0.25 ->
                standardBadgeWidthCandidate = resources.getString(R.string.watchlist_badge_3)
            currentYield >= 4.0 -> {
                val dynamicBadge = resources.getString(
                    R.string.watchlist_badge_2,
                    String.format(Locale.JAPAN, "%.2f", currentYield)
                )
                dynamicBadgeWidthCandidate = dynamicBadge.map { character ->
                    if (character in '0'..'9') '8' else character
                }.joinToString("")
            }
            else -> standardBadgeWidthCandidate = resources.getString(R.string.watchlist_badge_4)
        }
        return StockMetrics(
            dps = stock.dps,
            price = stock.price,
            targetYield = stock.targetYield,
            currencyFactor = stock.currencyFactor,
            category = stock.category,
            currentYield = currentYield,
            readinessKnown = hasKnownReadiness(stock),
            yieldKnown = hasKnownWatchlistYield(stock),
            noDividendConfirmed = stock.isNoDividendConfirmed,
            knownValues = watchlistKnownValues(stock, false),
            isReady = watchlistIsReady(stock, currentYield),
            japanese = stock.category == "jp",
            us = stock.category == "us",
            standardBadgeWidthCandidate = standardBadgeWidthCandidate,
            dynamicBadgeWidthCandidate = dynamicBadgeWidthCandidate
        )
    }

    @Synchronized
    fun get(
        stocks: List<WatchlistStock>,
        resources: android.content.res.Resources,
        reviewCodes: Set<String>
    ): WatchlistDerivedMetrics {
        if (sourceStocks === stocks && sourceResources === resources && sourceReviewCodes == reviewCodes) {
            return checkNotNull(cachedMetrics)
        }

        val nextStockMetrics = HashMap<String, StockMetrics>(stocks.size)
        val currentYields = HashMap<String, Double>(stocks.size)
        val badgeTexts = linkedSetOf<String>()
        val aggregate = WatchlistKnownAggregate()
        var readyCount = 0
        var japaneseCount = 0
        var usCount = 0
        var widestDynamicBadge: String? = null
        var widestDynamicLength = -1
        var widestDynamicYield = Double.NEGATIVE_INFINITY
        val canReuseStockMetrics = sourceResources === resources

        stocks.forEach { stock ->
            val stockMetrics = stockMetricsByCode[stock.code]
                ?.takeIf { canReuseStockMetrics && it.matches(stock) }
                ?: createStockMetrics(stock, resources)
            nextStockMetrics[stock.code] = stockMetrics
            currentYields[stock.code] = stockMetrics.currentYield
            val requiresReview = com.kurogane.dividend.data.normalizeJapaneseSecurityCode(stock.code) in reviewCodes
            if (!requiresReview) {
                aggregate.add(stockMetrics.knownValues)
                if (stockMetrics.isReady) readyCount++
            }
            if (stockMetrics.japanese) japaneseCount++
            if (stockMetrics.us) usCount++
            stockMetrics.standardBadgeWidthCandidate?.let(badgeTexts::add)
            stockMetrics.dynamicBadgeWidthCandidate?.let { candidate ->
                if (candidate.length > widestDynamicLength ||
                    (candidate.length == widestDynamicLength && stockMetrics.currentYield > widestDynamicYield)
                ) {
                    widestDynamicBadge = candidate
                    widestDynamicLength = candidate.length
                    widestDynamicYield = stockMetrics.currentYield
                }
            }
        }
        widestDynamicBadge?.let(badgeTexts::add)

        val metrics = WatchlistDerivedMetrics(
            currentYields = currentYields,
            averageYield = aggregate.averageYield,
            currentUnitInvestment = aggregate.totalInvestment,
            potentialDiv = aggregate.totalDividend,
            yieldCount = aggregate.yieldCount,
            investmentCount = aggregate.investmentCount,
            dividendCount = aggregate.dividendCount,
            readyCount = readyCount,
            japaneseCount = japaneseCount,
            usCount = usCount,
            badgeWidthCandidates = badgeTexts.sorted()
        )
        sourceStocks = stocks
        sourceReviewCodes = reviewCodes
        sourceResources = resources
        cachedMetrics = metrics
        stockMetricsByCode = nextStockMetrics
        return metrics
    }
}

private data class WatchlistMetricsSnapshot(
    val stocks: List<WatchlistStock>,
    val reviewCodes: Set<String>,
    val metrics: WatchlistDerivedMetrics
)

private data class WatchlistProjectionSnapshot(
    val stocks: List<WatchlistStock>,
    val projection: com.kurogane.dividend.model.WatchlistProjection
)

private val EmptyWatchlistDerivedMetrics = WatchlistDerivedMetrics(
    currentYields = emptyMap(),
    averageYield = null,
    currentUnitInvestment = null,
    potentialDiv = null,
    yieldCount = 0,
    investmentCount = 0,
    dividendCount = 0,
    readyCount = 0,
    japaneseCount = 0,
    usCount = 0,
    badgeWidthCandidates = emptyList()
)

private object WatchlistDerivedMetricsCacheStore {
    private val caches = WeakHashMap<DividendViewModel, WatchlistDerivedMetricsCache>()

    @Synchronized
    fun forViewModel(viewModel: DividendViewModel): WatchlistDerivedMetricsCache =
        caches.getOrPut(viewModel) { WatchlistDerivedMetricsCache() }
}

private fun sortWatchlist(
    stocks: List<WatchlistStock>,
    criteria: String,
    direction: String,
    currentYields: Map<String, Double>
): List<WatchlistStock> = stocks.sortedWith { a, b ->
    val yieldA = currentYields[a.code]
        ?: com.kurogane.dividend.model.PortfolioMath.yieldPercent(a.dps, a.price)
    val yieldB = currentYields[b.code]
        ?: com.kurogane.dividend.model.PortfolioMath.yieldPercent(b.dps, b.price)
    val rateA = yieldA / a.targetYield
    val rateB = yieldB / b.targetYield

    val comparison = when (criteria) {
        "ach" -> rateA.compareTo(rateB)
        "yield" -> yieldA.compareTo(yieldB)
        "price" -> a.price.compareTo(b.price)
        else -> a.code.compareTo(b.code)
    }

    if (direction == "desc") -comparison else comparison
}

internal fun applyWatchlistOrder(
    stocks: List<WatchlistStock>,
    orderCodes: List<String>?
): List<WatchlistStock> {
    if (orderCodes == null) return stocks

    val stocksByCode = stocks.associateBy { it.code }
    val orderedCodeSet = orderCodes.toHashSet()
    return buildList(stocks.size) {
        orderCodes.forEach { code -> stocksByCode[code]?.let(::add) }
        stocks.forEach { stock -> if (stock.code !in orderedCodeSet) add(stock) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun WatchlistScreen(
    viewModel: DividendViewModel,
    onNavigateToDetail: (String) -> Unit = {},
    onOpenAddHolding: (String) -> Unit = {},
    scrollToTopRequest: Int = 0,
    rootHandlesDeletionUndo: Boolean = false
) {
    val feedbackView = LocalView.current
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val watchlist by viewModel.watchlist.collectAsStateWithLifecycle()
    val listingData by viewModel.cloudflareSecurityData.collectAsStateWithLifecycle()
    val reviewCodes = listingData.filterValues { com.kurogane.dividend.data.isIdentityQuarantined(it.identityStatus) || it.listingStatus == "inactive" }.keys
    val dividendFinancials by viewModel.financialData.collectAsStateWithLifecycle()
    val publishedQuotes by viewModel.publishedJapaneseQuotes.collectAsStateWithLifecycle()
    val incomeAdviceCatalog by viewModel.incomeAdviceCatalog.collectAsStateWithLifecycle()
    val incomeAdviceFetchFailed by viewModel.incomeAdviceFetchFailed.collectAsStateWithLifecycle()
    val savedSortSelection by viewModel.watchlistSortSelection.collectAsStateWithLifecycle()
    val localDataRestored by viewModel.localDataRestored.collectAsStateWithLifecycle()
    val watchlistMetricsCache = WatchlistDerivedMetricsCacheStore.forViewModel(viewModel)
    var watchlistMetricsSnapshot by remember(viewModel) { mutableStateOf<WatchlistMetricsSnapshot?>(null) }
    LaunchedEffect(watchlist, resources, reviewCodes) {
        val sourceStocks = watchlist
        val metrics = withContext(Dispatchers.Default) {
            watchlistMetricsCache.get(sourceStocks, resources, reviewCodes)
        }
        if (viewModel.watchlist.value === sourceStocks) {
            watchlistMetricsSnapshot = WatchlistMetricsSnapshot(
                stocks = sourceStocks,
                reviewCodes = reviewCodes,
                metrics = metrics
            )
        }
    }
    val watchlistCodes = remember(watchlist) { watchlist.map { it.code } }
    val displayedWatchlistMetrics = watchlistMetricsSnapshot
        ?.takeIf { it.stocks === watchlist && it.reviewCodes == reviewCodes }
    val hasWatchlistMetrics = displayedWatchlistMetrics != null
    val watchlistMetrics = displayedWatchlistMetrics
        ?.metrics
        ?: EmptyWatchlistDerivedMetrics
    val snackbarHostState = remember { SnackbarHostState() }
    if (!rootHandlesDeletionUndo) com.kurogane.dividend.ui.components.DeletionUndoPresenter(viewModel, snackbarHostState)
    val screenScope = rememberCoroutineScope()
    var alertSnackbarJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun showAlertSnackbar(message: String) {
        alertSnackbarJob?.cancel()
        if (snackbarHostState.currentSnackbarData?.visuals?.actionLabel != "元に戻す") snackbarHostState.currentSnackbarData?.dismiss()
        alertSnackbarJob = screenScope.launch {
            snackbarHostState.showDiviewSnackbar(message, tone = DiviewSnackbarTone.Success)
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationAccess = rememberNotificationAccess { action ->
        val code = action.substringAfter(':', "")
        if (viewModel.watchlist.value.any { it.code == code && !it.alertEnabled }) {
            viewModel.toggleWatchlistStock(code)
            showAlertSnackbar(resources.getString(R.string.watchlist_alert_registered))
        }
        viewModel.setNotificationEnabled(NotificationKind.PRICE, true)
    }
    val currencyFormat = NumberFormat.getNumberInstance(Locale.JAPAN)
    var revealedWatchlistCode by remember { mutableStateOf<String?>(null) }
    var exitingWatchlistStocks by remember { mutableStateOf<List<WatchlistStock>>(emptyList()) }
    var exitingNextWatchlistCodes by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var showAddWatchlist by remember { mutableStateOf(false) }
    var isAddingWatchlist by remember { mutableStateOf(false) }

    fun addWatchlist(code: String, onAdded: () -> Unit = {}) {
        if (isAddingWatchlist) return
        isAddingWatchlist = true
        screenScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            try {
                val result = com.kurogane.dividend.data.runCatchingCancellable { viewModel.registerWatchlistStock(code) }
                if (result.getOrDefault(false)) {
                    showAddWatchlist = false
                    onAdded()
                    android.widget.Toast.makeText(context, R.string.watchlist_added, android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(context, result.exceptionOrNull()?.let {
                        com.kurogane.dividend.ui.networkErrorMessage(resources, it)
                    } ?: resources.getString(R.string.watchlist_add_failed), android.widget.Toast.LENGTH_LONG).show()
                }
            } finally { isAddingWatchlist = false }
        }
    }

    com.kurogane.dividend.ui.components.SearchSheet(
        visible = showAddWatchlist,
        onDismiss = { if (!isAddingWatchlist) showAddWatchlist = false },
        onSelectStock = { addWatchlist(it) },
        onSearch = viewModel::searchCloudflareSecurities,
        onCachedSearch = viewModel::cachedCloudflareSearchMatches,
        onCachedQuotes = viewModel::cachedCloudflareSearchQuotes,
        onLoadQuotes = viewModel::loadCloudflareSearchQuotes
    )
    val deleteActionWidth = 112.dp
    val deleteActionVisibleWidth = 80.dp
    val deleteActionVisibleWidthPx = with(LocalDensity.current) { deleteActionVisibleWidth.toPx() }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = viewModel.watchlistScrollIndex,
        initialFirstVisibleItemScrollOffset = viewModel.watchlistScrollOffset
    )
    ConsumeScrollToTopRequest(scrollToTopRequest) { listState.scrollToTopIn200ms() }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                viewModel.watchlistScrollIndex = index
                viewModel.watchlistScrollOffset = offset
            }
    }

    // Dynamic Watchlist Calculations
    val averageYield = watchlistMetrics.averageYield
    val currentUnitInvestment = watchlistMetrics.currentUnitInvestment
    val potentialDiv = watchlistMetrics.potentialDiv

    fun yen(value: Double) = "¥${currencyFormat.format(value.toLong())}"
    fun percent(value: Double) = String.format(Locale.JAPAN, "%.1f%%", value)
    var filterState by rememberSaveable { mutableStateOf("all") } // "all", "jp", "us", "ready"
    var showProjectionInfo by remember { mutableStateOf(false) }
    var showSortBottomSheet by remember { mutableStateOf(false) }
    var showSortInfo by remember { mutableStateOf(false) }
    val sortCriteria = savedSortSelection?.criteria ?: "ach"
    val sortDirection = savedSortSelection?.direction ?: "desc"
    var draftSortCriteria by remember { mutableStateOf("ach") }
    var draftSortDirection by remember { mutableStateOf("desc") }
    var appliedOrderCodes by rememberSaveable(viewModel) { mutableStateOf<List<String>?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    // Bottom Sheet States for ex-dividend matrix and payout calendar
    var showMatrixBottomSheet by remember { mutableStateOf(false) }
    val matrixSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showGraphBottomSheet by remember { mutableStateOf(false) }
    var selectedProjectionQuarterIndex by remember { mutableStateOf<Int?>(null) }
    var showCalendarInfo by remember { mutableStateOf(false) }
    var showHeatmapInfo by remember { mutableStateOf(false) }
    val graphSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    var showPayoutRiskBottomSheet by remember { mutableStateOf(false) }
    val payoutRiskSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var watchlistProjectionSnapshot by remember(viewModel) { mutableStateOf<WatchlistProjectionSnapshot?>(null) }
    val shouldPrepareProjection = showProjectionInfo || showMatrixBottomSheet || showGraphBottomSheet || showPayoutRiskBottomSheet
    LaunchedEffect(watchlist, shouldPrepareProjection) {
        if (!shouldPrepareProjection) return@LaunchedEffect
        val sourceStocks = watchlist
        val projection = withContext(Dispatchers.Default) {
            viewModel.watchlistProjectionFor(sourceStocks)
        }
        if (viewModel.watchlist.value === sourceStocks) {
            watchlistProjectionSnapshot = WatchlistProjectionSnapshot(sourceStocks, projection)
        }
    }
    val hasWatchlistProjection = watchlistProjectionSnapshot?.stocks === watchlist
    val projection = watchlistProjectionSnapshot
        ?.takeIf { it.stocks === watchlist }
        ?.projection
        ?: remember { com.kurogane.dividend.model.WatchlistProjection(emptyList()) }
    val projectionNote = resources.getString(R.string.watchlist_projection_note, projection.unallocatedCount) +
        if (projection.missingExchangeRate) resources.getString(R.string.watchlist_projection_fx_missing) else ""
    val incomeAdviceCandidates = remember(incomeAdviceCatalog, projection.emptyMonths, watchlistCodes) {
        com.kurogane.dividend.model.rankIncomeAdviceCandidates(
            candidates = incomeAdviceCatalog?.candidates.orEmpty(),
            emptyMonths = projection.emptyMonths,
            watchlistCodes = watchlistCodes.toSet()
        )
    }

    // Preserve the current Watchlist order unless the user has selected a sort.
    // Wait for local restoration so seeded fallback cards cannot determine it.
    val appliedCodes = if (savedSortSelection == null) null else appliedOrderCodes
    LaunchedEffect(watchlistCodes, localDataRestored, savedSortSelection, appliedCodes) {
        if (!localDataRestored) return@LaunchedEffect
        val sourceStocks = watchlist
        val existingOrder = appliedCodes
        val selection = savedSortSelection
        val nextOrder = withContext(Dispatchers.Default) {
            when {
                selection == null || sourceStocks.isEmpty() -> null
                existingOrder == null -> sortWatchlist(
                    sourceStocks,
                    selection.criteria,
                    selection.direction,
                    emptyMap()
                ).map { it.code }
                else -> {
                    val currentCodes = sourceStocks.mapTo(mutableSetOf()) { it.code }
                    existingOrder.filter { it in currentCodes } +
                        sourceStocks.map { it.code }.filterNot { it in existingOrder }
                }
            }
        }
        if (viewModel.watchlist.value === sourceStocks) appliedOrderCodes = nextOrder
    }

    val effectiveOrderCodes = remember(watchlist, appliedCodes, savedSortSelection) {
        appliedCodes ?: savedSortSelection?.let { selection ->
            sortWatchlist(watchlist, selection.criteria, selection.direction, emptyMap()).map { it.code }
        }
    }
    val filteredList = remember(watchlist, searchQuery, filterState, watchlistMetrics, reviewCodes) {
        filterWatchlistStocks(
            stocks = if (filterState == "ready") watchlist.filterNot { com.kurogane.dividend.data.normalizeJapaneseSecurityCode(it.code) in reviewCodes } else watchlist,
            query = searchQuery,
            filter = filterState,
            currentYields = watchlistMetrics.currentYields
        )
    }
    val sortedList = remember(filteredList, effectiveOrderCodes) {
        applyWatchlistOrder(filteredList, effectiveOrderCodes)
    }
    val activeWatchlistStocks = remember(sortedList, exitingWatchlistStocks) {
        sortedList.filterNot { stock -> exitingWatchlistStocks.any { it.code == stock.code } }
    }
    val animatedWatchlistStocks = remember(activeWatchlistStocks, exitingWatchlistStocks, exitingNextWatchlistCodes) {
        buildList {
            val insertions = exitingWatchlistStocks.associate { exiting ->
                exiting.code to exitingNextWatchlistCodes[exiting.code]
            }
            var insertedNextCodes = emptySet<String>()
            activeWatchlistStocks.forEach { candidate ->
                val exiting = exitingWatchlistStocks.firstOrNull { insertions[it.code] == candidate.code }
                if (exiting != null) {
                    add(exiting)
                    add(candidate)
                    insertedNextCodes = insertedNextCodes + candidate.code
                } else if (candidate.code !in insertedNextCodes) {
                    add(candidate)
                }
            }
            addAll(exitingWatchlistStocks.filter { exiting ->
                activeWatchlistStocks.none { candidate -> insertions[exiting.code] == candidate.code }
            })
        }
    }

    fun deleteWatchlistStock(stock: WatchlistStock) {
        revealedWatchlistCode = null
        val indexBeforeDeletion = sortedList.indexOfFirst { it.code == stock.code }
        val nextStockCode = sortedList.getOrNull(indexBeforeDeletion + 1)?.code
        val removed = viewModel.deleteWatchlistWithUndo(stock.code, nextStockCode) ?: return
        exitingNextWatchlistCodes = exitingNextWatchlistCodes + (removed.code to nextStockCode)
        exitingWatchlistStocks = exitingWatchlistStocks + removed
        screenScope.launch {
            kotlinx.coroutines.delay(420)
            exitingWatchlistStocks = exitingWatchlistStocks.filterNot { it.code == removed.code }
            exitingNextWatchlistCodes = exitingNextWatchlistCodes - removed.code
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.deletionUndoRestorations.collect { item ->
            if (item is com.kurogane.dividend.viewmodel.DeletedPortfolioItem.Watched) {
                exitingWatchlistStocks = exitingWatchlistStocks.filterNot { it.code.equals(item.stock.code, true) }
                exitingNextWatchlistCodes = exitingNextWatchlistCodes - item.stock.code
                appliedOrderCodes?.let { currentOrder ->
                    val restoredOrder = currentOrder.filterNot { it.equals(item.stock.code, true) }.toMutableList()
                    val insertionIndex = item.visibleNextCode?.let(restoredOrder::indexOf)?.takeIf { it >= 0 } ?: restoredOrder.size
                    restoredOrder.add(insertionIndex, item.stock.code)
                    appliedOrderCodes = restoredOrder
                }
            }
        }
    }

    val badgeTextFor: (WatchlistStock) -> String = { stock ->
        val currentYield = watchlistMetrics.currentYields[stock.code]
            ?: stock.liveYield
        when {
            !hasKnownReadiness(stock) -> resources.getString(R.string.watchlist_readiness_unavailable)
            watchlistIsReady(stock, currentYield) -> resources.getString(R.string.watchlist_badge)
            currentYield >= stock.targetYield - 0.25 -> resources.getString(R.string.watchlist_badge_3)
            currentYield >= 4.0 -> resources.getString(
                R.string.watchlist_badge_2,
                String.format(Locale.JAPAN, "%.2f", currentYield)
            )
            else -> resources.getString(R.string.watchlist_badge_4)
        }
    }
    val badgeTextMeasurer = rememberTextMeasurer()
    val badgeTextStyle = LocalTextStyle.current.copy(fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
    val badgeWidthCandidates = watchlistMetrics.badgeWidthCandidates
    val widestBadgeTextPx = remember(badgeWidthCandidates, resources, badgeTextMeasurer, badgeTextStyle) {
        badgeWidthCandidates.maxOfOrNull { text ->
            badgeTextMeasurer.measure(AnnotatedString(text), style = badgeTextStyle, maxLines = 1).size.width
        } ?: 0
    }
    val badgeWidth = with(LocalDensity.current) { widestBadgeTextPx.toDp() } + 34.dp

    val readyCount = watchlistMetrics.readyCount

    Scaffold(
        containerColor = BackgroundDark,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { DiviewSnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Card
            item {
                val freshnessNow = java.time.ZonedDateTime.now(com.kurogane.dividend.time.JapanMarketDate.zone)
                val freshnessResponse = viewModel.marketCatalogResponseAtForDisplay()
                val freshness = remember(watchlist, publishedQuotes, listingData, dividendFinancials, freshnessResponse, freshnessNow.hour, freshnessNow.toLocalDate()) {
                    MarketFreshness.portfolio(watchlist.filter { it.category == "jp" }.map { FreshnessPosition(it.code, it.price) },
                        watchlist.count { it.category != "jp" }, publishedQuotes, listingData, dividendFinancials, freshnessNow, catalogResponseAtMillis = freshnessResponse)
                }
                MarketFreshnessStrip(freshness, "watchlist_market_freshness")
                val holdings by viewModel.holdings.collectAsStateWithLifecycle()
                val heldCodes = remember(holdings.map { it.code }) { holdings.mapTo(mutableSetOf()) { it.code } }
                val heldCount = remember(watchlistCodes, heldCodes) {
                    watchlistCodes.count { it in heldCodes }
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderBlue)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = SurfaceContainerHigh,
                                border = BorderStroke(0.5.dp, BorderBlue)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(PrimaryEmerald)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        stringResource(
                                            R.string.watchlist_text,
                                            if (hasWatchlistMetrics) readyCount.toString() else "—"
                                        ),
                                        color = PrimaryEmerald,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.dense
                                    )
                                    Text(stringResource(R.string.watchlist_text_2 , watchlist.size), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.watchlist_text_4), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (currentUnitInvestment != null) Text(stringResource(R.string.annual_dividend_text_70), fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold, color = OnSurface)
                                Text(
                                    if (hasWatchlistMetrics) currentUnitInvestment?.let { currencyFormat.format(it.toLong()) } ?: "未取得" else "—",
                                    fontSize = AppTextSize.metric,
                                    fontWeight = FontWeight.Bold,
                                    color = OnSurface,
                                    fontFamily = AppNumericFontFamily
                                )
                            }
                            if (hasWatchlistMetrics) Text(stringResource(R.string.watchlist_metric_coverage, watchlistMetrics.investmentCount, watchlist.size), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        val compactSummaryMetricCards = LocalDensity.current.fontScale >= 1.8f
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth().then(
                                if (compactSummaryMetricCards) Modifier else Modifier.height(IntrinsicSize.Min)
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .then(
                                        if (compactSummaryMetricCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(BackgroundDark.copy(alpha = 0.7f))
                                    .border(0.5.dp, BorderBlue, RoundedCornerShape(12.dp))
                                    .padding(10.dp)
                            ) {
                                Column {
                                    Text(stringResource(R.string.watchlist_text_5), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            if (hasWatchlistMetrics) averageYield?.let { String.format(java.util.Locale.JAPAN, "%.2f", it) } ?: "未取得" else "—",
                                            fontSize = AppTextSize.metric,
                                            fontWeight = FontWeight.Bold,
                                            color = if (averageYield != null) PrimaryEmerald else OnSurfaceVariant,
                                            fontFamily = AppNumericFontFamily
                                        )
                                        if (averageYield != null) Text(stringResource(R.string.annual_dividend_text_4), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = PrimaryEmerald)
                                    }
                                    if (hasWatchlistMetrics) Text(stringResource(R.string.watchlist_metric_coverage, watchlistMetrics.yieldCount, watchlist.size), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .then(
                                        if (compactSummaryMetricCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(BackgroundDark.copy(alpha = 0.7f))
                                    .border(0.5.dp, BorderBlue, RoundedCornerShape(12.dp))
                                    .padding(10.dp)
                            ) {
                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(stringResource(R.string.watchlist_text_7), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Box {
                                            IconButton(
                                                onClick = { showProjectionInfo = true },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Info,
                                                    contentDescription = stringResource(R.string.watchlist_projection_info_content_description),
                                                    tint = OnSurfaceVariant,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showProjectionInfo,
                                                onDismissRequest = { showProjectionInfo = false },
                                                modifier = Modifier.widthIn(max = 300.dp),
                                                shape = RoundedCornerShape(16.dp),
                                                containerColor = SurfaceContainerLow,
                                                tonalElevation = 0.dp,
                                                shadowElevation = 12.dp
                                            ) {
                                                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Surface(
                                                            shape = CircleShape,
                                                            color = PrimaryEmerald.copy(alpha = 0.14f),
                                                            modifier = Modifier.size(30.dp)
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Icon(
                                                                    Icons.Default.Info,
                                                                    contentDescription = null,
                                                                    tint = PrimaryEmerald,
                                                                    modifier = Modifier.size(17.dp)
                                                                )
                                                            }
                                                        }
                                                        Spacer(Modifier.width(10.dp))
                                                        Text(
                                                            stringResource(R.string.watchlist_projection_info_title),
                                                            color = OnSurface,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = AppTextSize.body
                                                        )
                                                    }
                                                    Spacer(Modifier.height(12.dp))
                                                    HorizontalDivider(color = BorderColor, thickness = 0.75.dp)
                                                    Spacer(Modifier.height(12.dp))
                                                    Text(
                                                        stringResource(R.string.watchlist_text_9, heldCount),
                                                        color = OnSurfaceVariant,
                                                        fontSize = AppTextSize.caption,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                    Spacer(Modifier.height(8.dp))
                                                    Text(
                                                        projectionNote,
                                                        color = OnSurfaceVariant,
                                                        fontSize = AppTextSize.caption,
                                                        lineHeight = 20.sp
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (potentialDiv != null) Text(stringResource(R.string.annual_dividend_text_70), fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold, color = OnSurface)
                                        Text(
                                            if (hasWatchlistMetrics) potentialDiv?.let { currencyFormat.format(it.toLong()) } ?: "未取得" else "—",
                                            fontSize = AppTextSize.metric,
                                            fontWeight = FontWeight.Bold,
                                            color = OnSurface,
                                            fontFamily = AppNumericFontFamily
                                        )
                                        if (potentialDiv != null) Text(stringResource(R.string.watchlist_text_8), fontSize = AppTextSize.dense, color = OnSurfaceVariant)
                                    }
                                    if (hasWatchlistMetrics) Text(stringResource(R.string.watchlist_metric_coverage, watchlistMetrics.dividendCount, watchlist.size), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }
                        }
                    }
                }
            }

            // Batch Simulation of Watchlist Stocks Card (Image 1)
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderBlue)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(PrimaryEmerald.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Calculate, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            val batchSimulationTitle = stringResource(R.string.watchlist_text_10)
                            val compactBatchSimulationTitle = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.7f
                            Text(
                                text = if (compactBatchSimulationTitle) "一括シミュレーション" else batchSimulationTitle,
                                modifier = if (compactBatchSimulationTitle) {
                                    Modifier.semantics { contentDescription = batchSimulationTitle }
                                } else Modifier,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = OnSurface,
                                    fontSize = AppTextSize.body
                                ),
                                maxLines = 1
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { showMatrixBottomSheet = true },
                                colors = ButtonDefaults.buttonColors(containerColor = BackgroundDark),
                                border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.Default.CalendarToday, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.watchlist_bulk_ex_dividend_month_button), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { showGraphBottomSheet = true },
                                colors = ButtonDefaults.buttonColors(containerColor = BackgroundDark),
                                border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.Default.BarChart, contentDescription = null, tint = SkyBlue, modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.watchlist_bulk_monthly_estimate_button), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { showPayoutRiskBottomSheet = true },
                                colors = ButtonDefaults.buttonColors(containerColor = BackgroundDark),
                                border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.Default.Shield, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(13.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.watchlist_payout_diagnosis_button), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Filters & Sorting Panel (Matching Web layout exactly)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Filter Chips Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val filters = listOf(
                            Pair("all", resources.getString(R.string.watchlist_label_9, (watchlist.size).toString())),
                            Pair("jp", resources.getString(R.string.watchlist_label_10, if (hasWatchlistMetrics) watchlistMetrics.japaneseCount.toString() else "—")),
                            Pair("us", resources.getString(R.string.watchlist_label_11, if (hasWatchlistMetrics) watchlistMetrics.usCount.toString() else "—")),
                            Pair("ready", resources.getString(R.string.watchlist_label_12, if (hasWatchlistMetrics) readyCount.toString() else "—"))
                        )
                        filters.forEach { (id, label) ->
                            val isSelected = filterState == id
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(if (isSelected) PrimaryEmerald else SurfaceContainerLow)
                                    .clickable { filterState = id }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    label,
                                    color = if (isSelected) OnPrimary else SoftGray,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Sorting Button and Add Holding Button Row
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val currentLabel = when (sortCriteria) {
                            "ach" -> resources.getString(R.string.watchlist_label_15)
                            "yield" -> resources.getString(R.string.watchlist_label_16)
                            "price" -> resources.getString(R.string.watchlist_label_17)
                            else -> resources.getString(R.string.watchlist_label_18)
                        }
                        val currentDirLabel = if (sortDirection == "desc") resources.getString(R.string.watchlist_label_19) else resources.getString(R.string.watchlist_label_20)

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(SurfaceContainerLow)
                                .clickable {
                                    draftSortCriteria = sortCriteria
                                    draftSortDirection = sortDirection
                                    showSortBottomSheet = true
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.SwapVert,
                                contentDescription = null,
                                tint = PrimaryEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                if (savedSortSelection == null) "登録順" else stringResource(R.string.watchlist_1_s_2_s , currentLabel, currentDirLabel),
                                color = SoftGray,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = SoftGray,
                                modifier = Modifier.size(14.dp)
                            )
                        }

                        // Add stock button (matches layout header)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(SurfaceContainerLow)
                                .border(0.5.dp, PrimaryEmerald.copy(alpha = 0.3f), RoundedCornerShape(20.dp))
                                .clickable { showAddWatchlist = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                tint = PrimaryEmerald,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                stringResource(R.string.watchlist_text_13),
                                color = PrimaryEmerald,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Search Field
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.watchlist_text_14), color = SoftGray, fontSize = AppTextSize.dense) },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = SoftGray, modifier = Modifier.size(16.dp))
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_a11y), tint = SoftGray, modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FocusRingColor,
                        unfocusedBorderColor = ControlOutline,
                        focusedContainerColor = SurfaceContainerLow,
                        unfocusedContainerColor = SurfaceContainerLow,
                        focusedTextColor = OnSurface,
                        unfocusedTextColor = OnSurface
                    )
                )
            }

            if (animatedWatchlistStocks.isEmpty()) item(key = "watchlist_empty_status") {
                val status = when {
                    !localDataRestored -> R.string.list_state_loading
                    watchlist.isEmpty() -> R.string.watchlist_unregistered
                    filterState == "ready" && watchlistHasUnknownReadiness(watchlist, searchQuery, reviewCodes) ->
                        R.string.watchlist_readiness_unknown
                    else -> R.string.watchlist_filtered_empty
                }
                com.kurogane.dividend.ui.components.StatusMessage(
                    message = stringResource(status),
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    actionLabel = when (status) {
                        R.string.watchlist_unregistered -> stringResource(R.string.watchlist_text_13)
                        R.string.watchlist_filtered_empty, R.string.watchlist_readiness_unknown -> stringResource(R.string.list_state_clear_filter)
                        else -> null
                    },
                    onAction = {
                        if (status == R.string.watchlist_unregistered) showAddWatchlist = true
                        else { filterState = "all"; searchQuery = "" }
                    }
                )
            }

            // Stock Cards
            items(items = animatedWatchlistStocks, key = { it.code }) { stock ->
                val isExiting = exitingWatchlistStocks.any { it.code == stock.code }
                val exitOffset by animateIntOffsetAsState(
                    targetValue = if (isExiting) IntOffset(-listState.layoutInfo.viewportSize.width, 0) else IntOffset.Zero,
                    animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                    label = "watchlist-exit-${stock.code}"
                )
                val exitAlpha by animateFloatAsState(
                    targetValue = if (isExiting) 0f else 1f,
                    animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
                    label = "watchlist-exit-alpha-${stock.code}"
                )
                val currentYield = watchlistMetrics.currentYields[stock.code]
                    ?: stock.liveYield
                val requiresReview = com.kurogane.dividend.data.normalizeJapaneseSecurityCode(stock.code) in reviewCodes
                val currentYieldLabel = if (requiresReview) "過去の参考利回り" else stringResource(R.string.stock_detail_text_4)
                val currentYieldDisplay = if (!hasKnownWatchlistYield(stock)) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(
                    currentYield,
                    stock.isNoDividendConfirmed
                )
                val useCompactYieldValue = LocalDensity.current.fontScale >= 1.8f
                val isReached = !requiresReview && watchlistIsReady(stock, currentYield)
                val isClose = !requiresReview && hasKnownReadiness(stock) && !isReached && (currentYield >= (stock.targetYield - 0.25))
                val readinessAvailable = !requiresReview && hasKnownReadiness(stock) && currentYield.isFinite()
                val yieldAchievement = if (readinessAvailable) (currentYield / stock.targetYield * 100.0).coerceIn(0.0, 100.0) else 0.0
                val targetPriceGap = kotlin.math.abs(stock.price - stock.targetPrice)
                val targetPriceGapText = when {
                    requiresReview -> "要確認"
                    !canCompareWatchlistTargetPrice(stock, false) -> "未取得"
                    stock.price > stock.targetPrice -> resources.getString(R.string.watchlist_label_21, (stock.currency).toString(), com.kurogane.dividend.model.formatFinancialAmountDisplay(targetPriceGap))
                    stock.price < stock.targetPrice -> resources.getString(R.string.watchlist_label_22, (stock.currency).toString(), com.kurogane.dividend.model.formatFinancialAmountDisplay(targetPriceGap))
                    else -> resources.getString(R.string.watchlist_label_23)
                }
                
                val dynamicBadge = if (requiresReview) "要確認" else badgeTextFor(stock)

                val badgeColor = if (requiresReview) OnSurfaceVariant else if (isReached) {
                    StatusSuccess
                } else if (isClose) {
                    StatusWarning
                } else if (hasKnownReadiness(stock) && currentYield >= 4.0) {
                    ChartPurple
                } else {
                    OnSurfaceVariant // Slate
                }

                val swipeOffset = remember(stock.code) { Animatable(0f) }
                LaunchedEffect(revealedWatchlistCode, stock.code) {
                    if (revealedWatchlistCode != stock.code) swipeOffset.animateTo(0f)
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("watchlist_card_${stock.code}")
                        .animateItemPlacement(animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing))
                ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset { exitOffset }
                        .graphicsLayer { alpha = exitAlpha }
                        .clip(RoundedCornerShape(16.dp))
                ) {
                    Row(modifier = Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
                        Box(
                            modifier = Modifier.width(deleteActionWidth).fillMaxHeight(),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Surface(
                                onClick = { deleteWatchlistStock(stock) },
                                modifier = Modifier.width(deleteActionWidth).fillMaxHeight(),
                                shape = RoundedCornerShape(0.dp),
                                color = ErrorRed
                            ) {
                                Column(
                                    modifier = Modifier.offset(x = (deleteActionWidth - deleteActionVisibleWidth) / 2),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = Color.White)
                                    Text("削除", color = Color.White, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    Card(
                        onClick = { onNavigateToDetail(stock.code) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .offset { IntOffset(swipeOffset.value.toInt(), 0) }
                            .pointerInput(stock.code, deleteActionVisibleWidthPx) {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        if (revealedWatchlistCode != stock.code) {
                                            revealedWatchlistCode = null
                                            screenScope.launch { swipeOffset.snapTo(0f) }
                                        }
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        screenScope.launch {
                                            swipeOffset.snapTo((swipeOffset.value + dragAmount).coerceIn(-deleteActionVisibleWidthPx, 0f))
                                        }
                                    },
                                    onDragEnd = {
                                        val shouldReveal = swipeOffset.value <= -deleteActionVisibleWidthPx / 2f
                                        screenScope.launch {
                                            swipeOffset.animateTo(if (shouldReveal) -deleteActionVisibleWidthPx else 0f)
                                            revealedWatchlistCode = if (shouldReveal) stock.code else null
                                        }
                                    },
                                    onDragCancel = {
                                        screenScope.launch { swipeOffset.animateTo(0f) }
                                        if (revealedWatchlistCode == stock.code) revealedWatchlistCode = null
                                    }
                                )
                            },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                        border = if (isReached) {
                            BorderStroke(1.5.dp, PrimaryEmerald)
                        } else {
                            BorderStroke(1.dp, BorderBlue)
                        }
                    ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        if (requiresReview) Text("保存済みの過去価格・配当情報。現在の買付判断には利用できません。",
                            color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                        Surface(
                            shape = CircleShape,
                            color = badgeColor.copy(alpha = 0.15f),
                            border = BorderStroke(0.5.dp, BorderBlue),
                            modifier = Modifier.padding(end = 6.dp).width(badgeWidth)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (isReached) Icons.Default.Verified else Icons.Default.Info,
                                    contentDescription = null,
                                    tint = badgeColor,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    dynamicBadge,
                                    color = badgeColor,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                        Button(
                            onClick = { onOpenAddHolding(stock.code) },
                            modifier = Modifier.widthIn(min = 82.dp).height(32.dp),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald, contentColor = OnPrimary),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Icon(Icons.Default.AddCircle, contentDescription = null, modifier = Modifier.size(13.dp), tint = OnPrimary)
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(stringResource(R.string.watchlist_text_18), fontSize = AppTextSize.chartLabel, fontWeight = FontWeight.Bold, color = OnPrimary, maxLines = 1, softWrap = false)
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Button(
                            onClick = {
                                if (stock.alertEnabled) {
                                    viewModel.toggleWatchlistStock(stock.code)
                                    showAlertSnackbar(resources.getString(R.string.watchlist_alert_removed))
                                }
                                else notificationAccess.request("price:${stock.code}")
                            },
                            modifier = Modifier
                                .widthIn(min = 72.dp)
                                .height(32.dp)
                                .semantics {
                                    stateDescription = resources.getString(
                                        if (stock.alertEnabled) R.string.watchlist_alert_enabled
                                        else R.string.watchlist_alert_disabled
                                    )
                                },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Transparent,
                                contentColor = OnSurface,
                                disabledContainerColor = Color.Transparent,
                                disabledContentColor = OnSurfaceVariant
                            ),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            border = BorderStroke(0.5.dp, BorderBlue)
                        ) {
                            if (stock.alertEnabled) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsActive,
                                    contentDescription = null,
                                    tint = OnSurface,
                                    modifier = Modifier.size(13.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.NotificationsNone,
                                    contentDescription = null,
                                    tint = OnSurface,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                stringResource(R.string.watchlist_alert_short),
                                color = if (stock.alertEnabled) PrimaryEmerald else OnSurfaceVariant,
                                fontSize = AppTextSize.chartLabel,
                                fontWeight = if (stock.alertEnabled) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        }
                        }

                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = if (isReached) PrimaryEmerald else SurfaceContainerHighest
                                ) {
                                    Text(
                                        stock.code,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isReached) OnPrimary else OnSurface,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    stock.name,
                                    modifier = Modifier.weight(1f),
                                    fontWeight = FontWeight.Bold,
                                    color = OnSurface,
                                    fontSize = AppTextSize.body,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (requiresReview) "要確認" else if (!hasWatchlistPrice(stock)) "未取得" else stringResource(R.string.add_holding_1_s_2_s_2 , stock.currency, com.kurogane.dividend.model.formatStockPriceDisplay(stock.price, stock.code)),
                                    fontWeight = FontWeight.Bold,
                                    color = OnSurface,
                                    fontSize = AppTextSize.body,
                                    fontFamily = AppNumericFontFamily
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                val published = publishedQuotes[com.kurogane.dividend.data.normalizeJapaneseSecurityCode(stock.code)]
                                    ?.takeIf { stock.category == "jp" && it.close == stock.price }
                                val movement = if (requiresReview || !hasWatchlistPrice(stock)) "—" else if (stock.category == "jp") published?.movement() ?: "—" else stock.dailyChange
                                Text(
                                    movement,
                                    fontWeight = FontWeight.Bold,
                                    color = if (movement == "—") OnSurfaceVariant
                                        else if (published?.isPositive ?: stock.isPositive) StatusSuccess else ErrorRed,
                                    fontSize = AppTextSize.dense,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(5.dp))

                        // Stepper Box
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = BackgroundDark.copy(alpha = 0.85f),
                            border = BorderStroke(0.5.dp, BorderBlue),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(currentYieldLabel, color = OnSurfaceVariant, fontSize = AppTextSize.dense, maxLines = 1)
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            currentYieldDisplay,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isReached) PrimaryEmerald else OnSurface,
                                            fontSize = if (useCompactYieldValue) AppTextSize.dense else AppTextSize.body,
                                            fontFamily = AppNumericFontFamily,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = stringResource(R.string.watchlist_a11y),
                                            tint = OnSurfaceVariant,
                                            modifier = Modifier.padding(start = 5.dp).size(15.dp)
                                        )
                                    }

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(SurfaceContainer)
                                            .padding(horizontal = 6.dp, vertical = 0.dp)
                                    ) {
                                        Text(stringResource(R.string.watchlist_text_15), color = OnSurfaceVariant, fontSize = AppTextSize.supporting, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
                                        Spacer(modifier = Modifier.width(4.dp))
                                        TargetYieldAdjustButton(
                                            icon = Icons.Default.Remove,
                                            contentDescription = stringResource(R.string.watchlist_a11y_2),
                                            feedbackView = feedbackView,
                                            onAdjust = { viewModel.updateTargetYield(stock.code, -0.05) }
                                        )
                                        Text(
                                            stringResource(R.string.settings_1_s , String.format(Locale.JAPAN, "%.2f", stock.targetYield)),
                                            color = PrimaryEmerald,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = AppTextSize.body,
                                            fontFamily = AppNumericFontFamily,
                                            modifier = Modifier.padding(horizontal = 4.dp)
                                        )
                                        TargetYieldAdjustButton(
                                            icon = Icons.Default.Add,
                                            contentDescription = stringResource(R.string.watchlist_a11y_3),
                                            feedbackView = feedbackView,
                                            onAdjust = { viewModel.updateTargetYield(stock.code, 0.05) }
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(4.dp))

                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        if (readinessAvailable) stringResource(R.string.roadmap_text_9 , String.format(Locale.JAPAN, "%.1f", yieldAchievement)) else stringResource(R.string.watchlist_readiness_unavailable),
                                        color = OnSurface,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        if (requiresReview) "要確認" else if (!readinessAvailable) resources.getString(R.string.watchlist_readiness_unavailable) else if (isReached) resources.getString(R.string.watchlist_label_5) else resources.getString(R.string.watchlist_label_6, (String.format(Locale.JAPAN, "%.2f", stock.targetYield - currentYield)).toString()),
                                        color = OnSurfaceVariant,
                                        fontSize = AppTextSize.dense,
                                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                    )
                                }

                                Spacer(modifier = Modifier.height(3.dp))

                                if (readinessAvailable) LinearProgressIndicator(
                                    progress = { (yieldAchievement / 100.0).toFloat() },
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                    color = if (isReached) PrimaryEmerald else PrimaryEmeraldContainer,
                                    trackColor = SurfaceContainerHighest
                                )

                                Spacer(modifier = Modifier.height(3.dp))

                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Paid, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            if (!canCompareWatchlistTargetPrice(stock, requiresReview)) stringResource(R.string.watchlist_target_unavailable, targetPriceGapText) else stringResource(R.string.watchlist_text_16 , stock.currency, com.kurogane.dividend.model.formatStockPriceDisplay(stock.targetPrice, stock.code), targetPriceGapText),
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.dense,
                                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = PrimaryEmerald.copy(alpha = 0.12f),
                                        border = BorderStroke(0.5.dp, PrimaryEmerald.copy(alpha = 0.35f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(Icons.Default.Savings, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(12.dp))
                                            Text(
                                                if (requiresReview) stringResource(R.string.watchlist_dps_unavailable, "要確認")
                                                else if (!hasWatchlistDps(stock)) stringResource(R.string.watchlist_dps_unavailable, "未取得")
                                                else (if (dividendFinancials[stock.code]?.annualReference != null) "参考 " else "") +
                                                    stringResource(R.string.watchlist_text_17 , stock.currency, com.kurogane.dividend.model.formatFinancialAmountDisplay(if (stock.isNoDividendConfirmed) 0.0 else stock.dps)),
                                                color = PrimaryEmerald,
                                                fontSize = AppTextSize.dense,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))
                    }
                    }
                }
                }
            }

            // Big Green Button: Add New Stock to Watchlist
            item {
                Button(
                    onClick = {
                        showAddWatchlist = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = OnPrimary, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.watchlist_text_20),
                        color = OnPrimary,
                        fontSize = AppTextSize.caption,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(80.dp))
            }
        }
    }

    if (showSortBottomSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showSortInfo = false
                showSortBottomSheet = false
            },
            containerColor = CardDark,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Title Header
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = null,
                            tint = PrimaryEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.watchlist_text_21),
                            color = OnSurface,
                            fontSize = AppTextSize.body,
                            fontWeight = FontWeight.Bold
                        )
                        Box {
                            IconButton(
                                onClick = { showSortInfo = true },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = stringResource(R.string.watchlist_sort_info_content_description),
                                    tint = OnSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showSortInfo,
                                onDismissRequest = { showSortInfo = false },
                                modifier = Modifier.widthIn(max = 300.dp),
                                shape = RoundedCornerShape(16.dp),
                                containerColor = SurfaceContainerLow,
                                tonalElevation = 0.dp,
                                shadowElevation = 12.dp
                            ) {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = CircleShape,
                                            color = PrimaryEmerald.copy(alpha = 0.14f),
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Default.Info,
                                                    contentDescription = null,
                                                    tint = PrimaryEmerald,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            stringResource(R.string.watchlist_text_21),
                                            color = OnSurface,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = AppTextSize.body
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    HorizontalDivider(color = BorderColor, thickness = 0.75.dp)
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        stringResource(R.string.watchlist_text_22),
                                        color = OnSurfaceVariant,
                                        fontSize = AppTextSize.caption,
                                        lineHeight = 20.sp
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            showSortInfo = false
                            showSortBottomSheet = false
                        },
                        modifier = Modifier.minimumInteractiveComponentSize().size(24.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.close),
                            tint = SoftGray,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // Direction Switcher
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.watchlist_text_23),
                        color = SoftGray,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(BackgroundDark)
                            .padding(4.dp)
                    ) {
                        val directions = listOf(
                            Pair("desc", resources.getString(R.string.watchlist_label_13)),
                            Pair("asc", resources.getString(R.string.watchlist_label_14))
                        )
                        directions.forEach { (dir, label) ->
                            val isSelected = draftSortDirection == dir
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) PrimaryEmerald else Color.Transparent)
                                    .clickable { draftSortDirection = dir }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (dir == "desc") Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                                        contentDescription = null,
                                        tint = if (isSelected) OnPrimary else SoftGray,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        label,
                                        color = if (isSelected) OnPrimary else SoftGray,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                // Criteria Options
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.watchlist_text_24),
                        color = SoftGray,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    val criteriaOptions = listOf(
                        Triple(stringResource(R.string.watchlist_ach), stringResource(R.string.watchlist_label), Icons.Default.Bolt),
                        Triple(stringResource(R.string.watchlist_yield), stringResource(R.string.watchlist_label_2), Icons.AutoMirrored.Filled.TrendingUp),
                        Triple(stringResource(R.string.watchlist_price), stringResource(R.string.watchlist_label_3), Icons.Default.AttachMoney),
                        Triple(stringResource(R.string.watchlist_code), stringResource(R.string.watchlist_label_4), Icons.Default.Bookmark)
                    )
                    
                    criteriaOptions.forEach { (crit, label, icon) ->
                        val isSelected = draftSortCriteria == crit
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) SurfaceContainerHigh else BackgroundDark)
                                .border(
                                    width = if (isSelected) 1.dp else 0.dp,
                                    color = if (isSelected) PrimaryEmerald.copy(alpha = 0.5f) else Color.Transparent,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { draftSortCriteria = crit }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    icon,
                                    contentDescription = null,
                                    tint = if (isSelected) PrimaryEmerald else SoftGray,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    label,
                                    color = if (isSelected) OnSurface else SoftGray,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = PrimaryEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }

                // Action apply buttons
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            showSortInfo = false
                            showSortBottomSheet = false
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Text(
                            stringResource(R.string.cancel),
                            color = OnSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = AppTextSize.caption
                        )
                    }
                    Button(
                        onClick = {
                            val sourceStocks = watchlist
                            val sourceFilteredStocks = filteredList
                            val criteria = draftSortCriteria
                            val direction = draftSortDirection
                            val currentYields = watchlistMetrics.currentYields
                            screenScope.launch {
                                val newlySortedCodes = withContext(Dispatchers.Default) {
                                    sortWatchlist(sourceFilteredStocks, criteria, direction, currentYields).map { it.code }
                                }
                                if (viewModel.watchlist.value !== sourceStocks) return@launch
                                val previousAppliedOrder = appliedOrderCodes
                                if (localDataRestored) {
                                    val visibleCodes = newlySortedCodes.toHashSet()
                                    val previousOrder = appliedOrderCodes ?: sourceStocks.map { it.code }
                                    appliedOrderCodes = newlySortedCodes + previousOrder.filterNot { it in visibleCodes }
                                } else {
                                    // Let restoration apply this selection to the durable Watchlist,
                                    // rather than carrying an order derived from startup placeholders.
                                    appliedOrderCodes = null
                                }
                                if (!viewModel.saveWatchlistSortSelection(criteria, direction)) {
                                    appliedOrderCodes = previousAppliedOrder
                                    return@launch
                                }
                                showSortInfo = false
                                showSortBottomSheet = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Text(
                            stringResource(R.string.apply),
                            color = OnPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = AppTextSize.caption
                        )
                    }
                }
            }
        }
    }

    if (showMatrixBottomSheet && hasWatchlistProjection) {
        WatchlistDividendMatrixSheet(
            sheetState = matrixSheetState,
            watchlist = watchlist,
            projection = projection,
            projectionNote = projectionNote,
            showHeatmapInfo = showHeatmapInfo,
            onShowHeatmapInfo = { showHeatmapInfo = it },
            dividendEventRevision = viewModel.dividendEventRevision,
            dividendEventsFor = viewModel::dividendEventsFor,
            yen = ::yen,
            percent = ::percent,
            onDismiss = { showMatrixBottomSheet = false }
        )
    }
    if (showGraphBottomSheet && hasWatchlistProjection) {
        WatchlistDividendCalendarSheet(
            sheetState = graphSheetState,
            watchlist = watchlist,
            projection = projection,
            projectionNote = projectionNote,
            selectedProjectionQuarterIndex = selectedProjectionQuarterIndex,
            onToggleProjectionQuarter = { index ->
                selectedProjectionQuarterIndex = if (selectedProjectionQuarterIndex == index) null else index
            },
            showCalendarInfo = showCalendarInfo,
            onShowCalendarInfo = { showCalendarInfo = it },
            incomeAdviceCandidates = incomeAdviceCandidates,
            hasIncomeAdviceCatalog = incomeAdviceCatalog != null,
            incomeAdviceFetchFailed = incomeAdviceFetchFailed,
            resources = resources,
            isAddingWatchlist = isAddingWatchlist,
            onNavigateToDetail = onNavigateToDetail,
            onAddWatchlist = ::addWatchlist,
            yen = ::yen,
            onDismiss = { showGraphBottomSheet = false }
        )
    }
    if (showPayoutRiskBottomSheet && hasWatchlistProjection) {
        WatchlistPayoutRiskSheet(
            sheetState = payoutRiskSheetState,
            watchlist = watchlist,
            financialDataFlow = viewModel.financialData,
            onNavigateToDetail = onNavigateToDetail,
            onDismiss = { showPayoutRiskBottomSheet = false }
        )
    }
}

@Composable
private fun TargetYieldAdjustButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    feedbackView: android.view.View,
    onAdjust: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var repeatedDuringPress by remember { mutableStateOf(false) }
    val latestOnAdjust by rememberUpdatedState(onAdjust)

    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press) repeatedDuringPress = false
        }
    }
    LaunchedEffect(isPressed) {
        if (!isPressed) return@LaunchedEffect
        delay(450)
        repeatedDuringPress = true
        while (true) {
            feedbackView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            latestOnAdjust()
            delay(100)
        }
    }

    IconButton(
        onClick = {
            if (!repeatedDuringPress) {
                feedbackView.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                latestOnAdjust()
            }
        },
        modifier = Modifier.minimumInteractiveComponentSize().size(46.8.dp),
        interactionSource = interactionSource
    ) {
        Icon(icon, contentDescription = contentDescription, tint = OnSurface, modifier = Modifier.size(15.6.dp))
    }
}

private fun Modifier.scale(scale: Float): Modifier = this
