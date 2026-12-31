package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import com.kurogane.dividend.ui.components.MarketFreshnessStrip
import com.kurogane.dividend.model.MarketFreshness
import com.kurogane.dividend.model.FreshnessPosition
import com.kurogane.dividend.ui.components.DiviewSnackbarHost
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kurogane.dividend.data.MarketFetchPolicy
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.model.AssetEmptyState
import com.kurogane.dividend.model.assetEmptyState
import com.kurogane.dividend.ui.components.FirstUseGuideDialog
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import java.text.NumberFormat
import java.util.Locale

// Local High-Fidelity Color Theme matching React Web App CSS
val SpaceNavy: Color @Composable get() = BackgroundDark
val CardDark: Color @Composable get() = SurfaceContainerLow
val CardDarkLighter: Color @Composable get() = SurfaceContainer
val NeonGreen: Color @Composable get() = PrimaryEmeraldContainer
val NeonGreenLight: Color @Composable get() = PrimaryEmerald
val SoftGray: Color @Composable get() = OnSurfaceVariant
val BorderBlue: Color @Composable get() = BorderColor

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun AssetManagementScreen(
    viewModel: DividendViewModel,
    onNavigateToDetail: (String) -> Unit = {},
    onOpenAddHolding: (String) -> Unit = {},
    onOpenHoldingRegistration: (String) -> Unit = onOpenAddHolding,
    sharedSnackbarHostState: SnackbarHostState? = null
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    var holdingsRestored by remember(viewModel) { mutableStateOf(false) }
    val holdingsSnapshot by viewModel.holdings.collectAsStateWithLifecycle()
    val holdingsRestoreFailed by viewModel.holdingsRestoreFailed.collectAsStateWithLifecycle()
    var showFirstUseGuide by remember { mutableStateOf(false) }
    if (showFirstUseGuide) {
        FirstUseGuideDialog(
            onDismiss = { showFirstUseGuide = false },
            onRegister = { onOpenAddHolding("") }
        )
    }
    var editingAcquisitionJpy by remember { mutableStateOf<Holding?>(null) }
    editingAcquisitionJpy?.let { expected ->
        com.kurogane.dividend.ui.components.AcquisitionJpyBasisDialog(
            expected, onSave = { viewModel.updateAcquisitionJpyBasis(expected, it) },
            onDismiss = { editingAcquisitionJpy = null }
        )
    }
    val listingData by viewModel.cloudflareSecurityData.collectAsStateWithLifecycle()
    val freshnessQuotes by viewModel.publishedJapaneseQuotes.collectAsStateWithLifecycle()
    val freshnessFinancials by viewModel.financialData.collectAsStateWithLifecycle()
    val reviewCodes = listingData.filterValues { com.kurogane.dividend.data.isIdentityQuarantined(it.identityStatus) || it.listingStatus == "inactive" }.keys
    val hasOldHoldingPrices = holdingsSnapshot.any { com.kurogane.dividend.data.normalizeJapaneseSecurityCode(it.code) in reviewCodes }
    val hasMissingJapaneseHoldingPrices = remember(viewModel, holdingsSnapshot) {
        viewModel.hasMissingJapaneseHoldingPrices()
    }
    var hasAnimatedTotalAssets by remember(viewModel) { mutableStateOf(false) }
    val animateTotalAssets = holdingsRestored && !hasAnimatedTotalAssets
    LaunchedEffect(viewModel) {
        viewModel.awaitRestoration()
        holdingsRestored = true
    }
    LaunchedEffect(viewModel, holdingsRestored) {
        if (holdingsRestored) viewModel.refreshAssetManagementSecurityCategories()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner, holdingsRestored, hasMissingJapaneseHoldingPrices) {
        if (holdingsRestored && hasMissingJapaneseHoldingPrices) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (currentCoroutineContext().isActive && viewModel.hasMissingJapaneseHoldingPrices()) {
                    viewModel.retryMissingJapaneseHoldingPrices().join()
                    if (viewModel.hasMissingJapaneseHoldingPrices()) {
                        delay(MarketFetchPolicy.FAILURE_RETRY_MILLIS)
                    }
                }
            }
        }
    }
    LaunchedEffect(holdingsRestored) {
        if (holdingsRestored) {
            kotlinx.coroutines.delay(400)
            hasAnimatedTotalAssets = true
        }
    }
    val isPrivacyActive by viewModel.isPrivacyActive.collectAsStateWithLifecycle()
    val calculationBasis by viewModel.calculationBasis.collectAsStateWithLifecycle()
    val selectedMonth by viewModel.selectedMonth.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()

    // Sorting state
    var sortCriteria by rememberSaveable { mutableStateOf("val") } // "val", "gain", "div", "div_amt", "code"
    var sortDirection by rememberSaveable { mutableStateOf("desc") } // "desc", "asc"
    var showSortModal by remember { mutableStateOf(false) }
    var draftSortCriteria by remember { mutableStateOf("val") }
    var draftSortDirection by remember { mutableStateOf("desc") }

    // Dialog / Modal State
    var showAddAssetModal by remember { mutableStateOf(false) }
    var stockCode by remember { mutableStateOf("") }
    var shareCount by remember { mutableStateOf("") }
    var acqPrice by remember { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var quickEditHolding by remember { mutableStateOf<Holding?>(null) }
    var revealedHoldingId by remember { mutableStateOf<String?>(null) }
    var holdingToConfirmDeletion by remember { mutableStateOf<Holding?>(null) }
    var exitingHoldings by remember { mutableStateOf<List<Holding>>(emptyList()) }
    var exitingNextHoldingIds by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var restoringHoldingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingRestoreScrollHoldingId by remember { mutableStateOf<String?>(null) }
    val localSnackbarHostState = remember { SnackbarHostState() }
    val snackbarHostState = sharedSnackbarHostState ?: localSnackbarHostState
    if (sharedSnackbarHostState == null) com.kurogane.dividend.ui.components.DeletionUndoPresenter(viewModel, snackbarHostState)
    val screenScope = rememberCoroutineScope()
    val deleteActionWidth = 112.dp
    val deleteActionVisibleWidth = 80.dp
    val deleteActionVisibleWidthPx = with(LocalDensity.current) { deleteActionVisibleWidth.toPx() }

    val javaCurrencyFormat = remember { NumberFormat.getNumberInstance(Locale.JAPAN) }
    val listItemsFlow = remember(viewModel, sortCriteria) {
        viewModel.assetManagementListItems(sortCriteria)
    }
    val listItemsSnapshot by listItemsFlow.collectAsStateWithLifecycle(initialValue = null)
    val listItems = listItemsSnapshot.orEmpty()
    val listItemsById = remember(listItems) { listItems.associateBy { it.id } }
    val categoryCounts = remember(listItems) { listItems.groupingBy { it.category }.eachCount() }
    val hasMissingExchangeRate = remember(listItems) { listItems.any { it.missingExchangeRate } }

    val filteredHoldings = remember(listItems, selectedMonth, selectedCategory, searchQuery) {
        listItems.filter { holding ->
            val monthMatch = selectedMonth == null || holding.dividendMonths.contains(selectedMonth)
            val catMatch = selectedCategory == null || holding.category == selectedCategory
            val queryMatch = searchQuery.isEmpty() ||
                    holding.code.contains(searchQuery, ignoreCase = true) ||
                    holding.displayName.contains(searchQuery, ignoreCase = true) ||
                    holding.sector.contains(searchQuery, ignoreCase = true)
            monthMatch && catMatch && queryMatch
        }
    }

    val displayedHoldings = remember(filteredHoldings, sortCriteria, sortDirection) {
        filteredHoldings.sortedWith { a, b ->
            if (a.sortMissing != b.sortMissing) return@sortedWith if (a.sortMissing) 1 else -1
            val comp = if (sortCriteria == "code") a.code.compareTo(b.code) else a.sortValue.compareTo(b.sortValue)
            if (sortDirection == "desc") -comp else comp
        }
    }
    val activeHoldings = remember(displayedHoldings, exitingHoldings) {
        displayedHoldings.filterNot { candidate -> exitingHoldings.any { it.id == candidate.id } }
    }
    val animatedHoldingIds = remember(activeHoldings, exitingHoldings, exitingNextHoldingIds) {
        buildList {
            val insertions = exitingHoldings.associate { exiting ->
                exiting.id to exitingNextHoldingIds[exiting.id]
            }
            var insertedNextIds = emptySet<String>()
            activeHoldings.forEach { candidate ->
                val exiting = exitingHoldings.firstOrNull { insertions[it.id] == candidate.id }
                if (exiting != null) {
                    add(exiting.id)
                    add(candidate.id)
                    insertedNextIds = insertedNextIds + candidate.id
                } else if (candidate.id !in insertedNextIds) {
                    add(candidate.id)
                }
            }
            addAll(exitingHoldings.filter { exiting -> activeHoldings.none { candidate -> insertions[exiting.id] == candidate.id } }.map { it.id })
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.deletionUndoRestorations.collect { item ->
            if (item is com.kurogane.dividend.viewmodel.DeletedPortfolioItem.Held) {
                val holding = item.holding
                // Undo is now available immediately, including before the 420ms exit animation completes.
                exitingHoldings = exitingHoldings.filterNot { it.id == holding.id }
                exitingNextHoldingIds = exitingNextHoldingIds - holding.id
                restoringHoldingIds = restoringHoldingIds + holding.id
                pendingRestoreScrollHoldingId = holding.id
                screenScope.launch {
                    kotlinx.coroutines.delay(600)
                    restoringHoldingIds = restoringHoldingIds - holding.id
                }
            }
        }
    }

    fun deleteHolding(holding: Holding) {
        revealedHoldingId = null
        val indexBeforeDeletion = displayedHoldings.indexOfFirst { it.id == holding.id }
        val nextHoldingId = displayedHoldings.getOrNull(indexBeforeDeletion + 1)?.id
        val deleted = viewModel.deleteHoldingWithUndo(holding) ?: return
        exitingNextHoldingIds = exitingNextHoldingIds + (deleted.id to nextHoldingId)
        exitingHoldings = exitingHoldings + deleted
        screenScope.launch {
            kotlinx.coroutines.delay(420)
            exitingHoldings = exitingHoldings.filterNot { it.id == deleted.id }
            exitingNextHoldingIds = exitingNextHoldingIds - deleted.id
        }
    }

    holdingToConfirmDeletion?.let { expected ->
        AlertDialog(
            onDismissRequest = { holdingToConfirmDeletion = null; revealedHoldingId = null },
            title = { Text("保有銘柄を削除しますか？", color = OnSurface, fontWeight = FontWeight.Bold) },
            text = { Text("${expected.name}（${expected.code}）を保有銘柄から削除します。", color = OnSurfaceVariant) },
            confirmButton = { TextButton(modifier = Modifier.testTag("confirm_holding_deletion"), onClick = {
                holdingToConfirmDeletion = null
                deleteHolding(expected)
            }) { Text("削除", color = ErrorRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { holdingToConfirmDeletion = null; revealedHoldingId = null }) { Text(stringResource(R.string.cancel), color = OnSurfaceVariant) } },
            containerColor = SurfaceContainer
        )
    }

    fun getSortLabel(): String {
        val dir = if (sortDirection == "desc") resources.getString(R.string.asset_management_label_24) else resources.getString(R.string.asset_management_label_25)
        return when (sortCriteria) {
            "val" -> resources.getString(R.string.asset_management_label_26, (dir).toString())
            "gain" -> resources.getString(R.string.asset_management_label_27, (dir).toString())
            "div" -> resources.getString(R.string.asset_management_label_28, (dir).toString())
            "div_amt" -> resources.getString(R.string.asset_management_label_29, (dir).toString())
            "code" -> resources.getString(R.string.asset_management_label_30, (dir).toString())
            else -> resources.getString(R.string.asset_management_label_26, (dir).toString())
        }
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onOpenAddHolding("") },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape
            ) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = stringResource(R.string.asset_management_add_asset)
                )
            }
        },
        snackbarHost = {
            if (sharedSnackbarHostState == null) DiviewSnackbarHost(snackbarHostState)
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = SpaceNavy
    ) { innerPadding ->
        val listState = rememberLazyListState(
            initialFirstVisibleItemIndex = viewModel.assetScrollIndex,
            initialFirstVisibleItemScrollOffset = viewModel.assetScrollOffset
        )
        // Header-only measurements must not overwrite a restored position while the cold flow loads.
        // Capture LazyListState too, so saved-instance-state restoration keeps precedence.
        val initialScroll = remember(listState) {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
        LaunchedEffect(listState, listItemsSnapshot != null) {
            if (listItemsSnapshot == null) return@LaunchedEffect
            listState.scrollToItem(initialScroll.first, initialScroll.second)
            snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                .collect { (index, offset) ->
                    viewModel.assetScrollIndex = index
                    viewModel.assetScrollOffset = offset
                }
        }
        LaunchedEffect(pendingRestoreScrollHoldingId, animatedHoldingIds, hasMissingExchangeRate) {
            val holdingId = pendingRestoreScrollHoldingId ?: return@LaunchedEffect
            val restoredCardIndex = animatedHoldingIds.indexOf(holdingId)
            if (restoredCardIndex < 0) return@LaunchedEffect

            val fixedItemCountBeforeHoldings = 5 + if (hasMissingExchangeRate) 1 else 0
            listState.animateScrollToItem(fixedItemCountBeforeHoldings + restoredCardIndex)
            pendingRestoreScrollHoldingId = null
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("asset_management_list"),
            state = listState,
            contentPadding = PaddingValues(start = 14.dp, top = 0.dp, end = 14.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (hasMissingExchangeRate) {
                item(key = "exchange_rate_warning", contentType = "warning") {
                    Text(stringResource(R.string.asset_management_text), color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                }
            }
            // ================= TOTAL ASSET HERO CARD =================
            item(key = "asset_summary", contentType = "summary") {
                val summary by viewModel.assetManagementSummary.collectAsStateWithLifecycle()
                val freshnessNow = java.time.ZonedDateTime.now(com.kurogane.dividend.time.JapanMarketDate.zone)
                val freshnessResponse = viewModel.marketCatalogResponseAtForDisplay()
                val freshness = remember(holdingsSnapshot, freshnessQuotes, listingData, freshnessFinancials, freshnessResponse, freshnessNow.hour, freshnessNow.toLocalDate()) {
                    val active = holdingsSnapshot.filter { it.shares > 0 }
                    MarketFreshness.portfolio(active.filter { it.category == Category.JAPAN }.map { FreshnessPosition(it.code, it.price) },
                        active.count { it.category != Category.JAPAN }, freshnessQuotes, listingData, freshnessFinancials, freshnessNow, catalogResponseAtMillis = freshnessResponse)
                }
                MarketFreshnessStrip(freshness, "asset_market_freshness")
                if (hasOldHoldingPrices) Text("要確認の銘柄があり、資産評価・利回りには保存済みの過去データが含まれます。",
                    color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                val totalAssetsVal = summary.totalAssets
                val totalCostVal = summary.totalCost
                val totalGainVal = summary.totalGain
                val gainPctVal = summary.gainPercent
                val totalAnnualDivVal = summary.annualDividend
                val netAnnualDivVal = summary.netAnnualDividend
                val avgYield = summary.averageYield
                val badgeText = when {
                    avgYield >= 4.0 -> resources.getString(R.string.asset_management_label_5)
                    avgYield >= 3.0 -> resources.getString(R.string.asset_management_label_20)
                    avgYield >= 2.0 -> resources.getString(R.string.asset_management_label_21)
                    avgYield >= 0.5 -> resources.getString(R.string.asset_management_label_22)
                    else -> resources.getString(R.string.asset_management_label_23)
                }
                val badgeIcon = when {
                    avgYield >= 4.0 -> Icons.Default.Bolt
                    avgYield >= 3.0 -> Icons.Default.CheckCircle
                    avgYield >= 2.0 -> Icons.Default.Star
                    else -> Icons.Default.Info
                }
                val badgeColor = when {
                    avgYield >= 4.0 -> SecondaryIndigo
                    avgYield >= 3.0 -> StatusSuccess
                    avgYield >= 2.0 -> ChartBlue
                    avgYield >= 0.5 -> StatusWarning
                    else -> SoftGray
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    border = BorderStroke(1.dp, BorderBlue)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.asset_management_text_2), fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold, color = SoftGray)
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    if (isPrivacyActive) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = stringResource(R.string.asset_management_privacy),
                                    tint = SoftGray,
                                    modifier = Modifier.size(16.dp).clickable { viewModel.togglePrivacy() }
                                )
                            }
                            // Profit Pill
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background((if (totalGainVal >= 0) StatusSuccess else ErrorRed).copy(alpha = 0.12f))
                                    .border(0.5.dp, (if (totalGainVal >= 0) StatusSuccess else ErrorRed).copy(alpha = 0.45f), CircleShape)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Filled.TrendingUp, contentDescription = null, tint = if (totalGainVal >= 0) StatusSuccess else ErrorRed, modifier = Modifier.size(12.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    val gainText = if (isPrivacyActive) "+¥••••••" else if (summary.hasMissingValuation) "損益未取得" else {
                                        val sign = if (totalGainVal >= 0) "+" else ""
                                        val amount = "$sign¥${javaCurrencyFormat.format(totalGainVal.toLong())}"
                                        if (totalCostVal <= 0.0 && holdingsSnapshot.any { it.recordedAcquisitionJpy != null }) "$amount（率未取得）"
                                        else "$amount ($sign${String.format(java.util.Locale.JAPAN, "%.1f", gainPctVal)}%)"
                                    }
                                    Text(gainText, fontSize = AppTextSize.dense, fontWeight = FontWeight.ExtraBold, color = if (totalGainVal >= 0) StatusSuccess else ErrorRed)
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        if (isPrivacyActive) {
                            Text(
                                text = "¥ •,•••,•••,•••",
                                fontSize = AppTextSize.hero,
                                fontWeight = FontWeight.ExtraBold,
                                color = OnSurface,
                                fontFamily = FontFamily.SansSerif,
                                letterSpacing = (-0.5).sp
                            )
                        } else if (summary.hasMissingValuation) {
                            Text("評価額未取得", fontSize = AppTextSize.hero, fontWeight = FontWeight.ExtraBold, color = OnSurface)
                        } else {
                            OdometerAmount(
                                targetValue = totalAssetsVal.toLong(),
                                animate = animateTotalAssets,
                                numberFormat = javaCurrencyFormat
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isPrivacyActive) resources.getString(R.string.asset_management_label_3) else resources.getString(R.string.annual_dividend_label_25, (javaCurrencyFormat.format(totalCostVal.toLong())).toString()),
                            fontSize = AppTextSize.caption,
                            fontWeight = FontWeight.Medium,
                            color = SoftGray
                        )
                        if (holdingsSnapshot.any(com.kurogane.dividend.model.HoldingFxGain::needsAcquisitionFx)) {
                            Text(com.kurogane.dividend.model.HoldingFxGain.PORTFOLIO_REFERENCE_NOTE, fontSize = AppTextSize.dense, color = OnSurfaceVariant)
                        } else if (holdingsSnapshot.any { it.recordedAcquisitionJpy != null }) {
                            Text("米国株は登録された取得円額を使用（為替差込み）", fontSize = AppTextSize.dense, color = OnSurfaceVariant)
                        }
                        if (summary.hasMissingValuation) {
                            Text("価格または為替が未取得の銘柄があります", fontSize = AppTextSize.dense, color = OnSurfaceVariant)
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = BorderBlue, thickness = 0.5.dp)
                        Spacer(modifier = Modifier.height(8.dp))

                        // Sub-Grid 2 Columns
                        val compactMetricCards = LocalDensity.current.fontScale >= 1.8f
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth().then(
                                if (compactMetricCards) Modifier else Modifier.height(IntrinsicSize.Min)
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Expected Dividend Card
                            Box(
                                modifier = Modifier
                                    .then(
                                        if (compactMetricCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(SurfaceContainer)
                                    .border(0.5.dp, BorderBlue, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Column {
                                    Text(stringResource(R.string.asset_management_text_3), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = SoftGray)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (isPrivacyActive) resources.getString(R.string.asset_management_label_4) else if (summary.hasMissingDividend) "配当未取得" else resources.getString(R.string.add_holding_text_22, com.kurogane.dividend.model.formatFinancialAmountDisplay(totalAnnualDivVal)),
                                        fontSize = AppTextSize.metric,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = NeonGreen
                                    )
                                    Spacer(modifier = Modifier.height(1.dp))
                                    Text(
                                        text = if (isPrivacyActive) resources.getString(R.string.asset_management_label_6) else if (summary.hasMissingDividend) "一部銘柄の配当が未取得" else resources.getString(R.string.asset_management_label_7, com.kurogane.dividend.model.formatFinancialAmountDisplay(netAnnualDivVal)),
                                        fontSize = AppTextSize.dense,
                                        color = SoftGray
                                    )
                                }
                            }

                            // Dividend Yield Card
                            Box(
                                modifier = Modifier
                                    .then(
                                        if (compactMetricCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(SurfaceContainer)
                                    .border(0.5.dp, BorderBlue, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Column {
                                    Text(stringResource(R.string.asset_management_text_4), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = SoftGray)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        Text(
                                            text = if (isPrivacyActive) "•••" else if (summary.hasMissingIncludedDividend || (summary.hasMissingIncludedValuation && calculationBasis != "cost")) "未取得" else String.format(java.util.Locale.JAPAN, "%.2f", avgYield),
                                            fontSize = AppTextSize.metric,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = OnSurface
                                        )
                                        Spacer(modifier = Modifier.width(2.dp))
                                        Text(stringResource(R.string.annual_dividend_text_4), fontSize = AppTextSize.dense, color = SoftGray, modifier = Modifier.padding(bottom = 2.dp))
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(badgeColor.copy(alpha = 0.15f)).padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Icon(badgeIcon, contentDescription = null, tint = badgeColor, modifier = Modifier.size(10.dp))
                                        Spacer(modifier = Modifier.width(2.dp))
                                        Text(if (summary.hasMissingIncludedDividend) "配当未取得" else if (summary.hasMissingIncludedValuation && calculationBasis != "cost") "評価額未取得" else badgeText, fontSize = AppTextSize.dense, fontWeight = FontWeight.Black, color = badgeColor)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ================= GOAL PROGRESS CARD =================
            item(key = "dividend_goal", contentType = "goal") {
                val summary by viewModel.assetManagementSummary.collectAsStateWithLifecycle()
                val totalAnnualDivVal = summary.annualDividend
                val monthlyIncomeForRoadmap = summary.roadmapDividend / 12
                val roadmapMonthlyTargets = listOf(
                    1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 8_000, 10_000, 15_000, 20_000,
                    25_000, 30_000, 35_000, 40_000, 45_000, 50_000, 60_000, 70_000, 80_000, 100_000,
                    120_000, 150_000, 180_000, 200_000, 250_000, 300_000, 350_000, 400_000, 500_000, 600_000
                )
                val currentMonthlyTarget = roadmapMonthlyTargets.firstOrNull { monthlyIncomeForRoadmap < it }
                    ?: roadmapMonthlyTargets.last()
                val currentAnnualTarget = currentMonthlyTarget * 12
                if (summary.hasMissingDividend) {
                    Text("一部銘柄の配当が未取得のため、目標の進捗を表示できません。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                } else Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    border = BorderStroke(1.dp, BorderBlue)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)) {
                        val progressPct = ((totalAnnualDivVal / currentAnnualTarget.toDouble()) * 100).coerceAtLeast(0.0)
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Flag, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.asset_management_text_5 , javaCurrencyFormat.format(currentAnnualTarget)), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = OnSurface)
                            }
                            Text(String.format(java.util.Locale.JAPAN, "%.1f%%", progressPct), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = NeonGreen)
                        }

                        Spacer(modifier = Modifier.height(5.dp))
                        LinearProgressIndicator(
                            progress = { (progressPct / 100f).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                            color = NeonGreen,
                            trackColor = BorderColor
                        )

                        Spacer(modifier = Modifier.height(5.dp))
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isPrivacyActive) resources.getString(R.string.asset_management_label_8) else resources.getString(R.string.asset_management_label_9, com.kurogane.dividend.model.formatFinancialAmountDisplay(totalAnnualDivVal)),
                                fontSize = AppTextSize.dense,
                                color = SoftGray
                            )
                            val shortage = currentAnnualTarget.toDouble() - totalAnnualDivVal
                            val targetStatusText = if (shortage > 0) {
                                if (isPrivacyActive) {
                                    val formattedTarget = if (currentMonthlyTarget >= 10000) resources.getString(R.string.asset_management_label_10, (currentMonthlyTarget / 10000).toString()) else resources.getString(R.string.asset_management_label_11, (javaCurrencyFormat.format(currentMonthlyTarget)).toString())
                                    resources.getString(R.string.asset_management_label_12, (formattedTarget).toString())
                                } else {
                                    resources.getString(R.string.asset_management_label_13, (javaCurrencyFormat.format(shortage.toLong())).toString())
                                }
                            } else resources.getString(R.string.asset_management_label_14)
                            if (shortage > 0) {
                                Text(
                                    text = targetStatusText,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold,
                                    color = ErrorRed
                                )
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = targetStatusText,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold,
                                        color = StatusSuccess
                                    )
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = StatusSuccess, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }

            }

            // ================= HOLDINGS LIST HEADER & SORT =================
            item(key = "holdings_header", contentType = "header") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Inventory2, contentDescription = null, tint = NeonGreenLight, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (selectedMonth != null) resources.getString(R.string.asset_management_label_15, (selectedMonth).toString()) else resources.getString(R.string.asset_management_label_16),
                            modifier = Modifier.weight(1f, fill = false),
                            fontSize = AppTextSize.body,
                            fontWeight = FontWeight.Bold,
                            color = OnSurface
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(shape = CircleShape, color = SurfaceContainerHigh) {
                            Text(
                                stringResource(R.string.asset_management_text_6 , displayedHoldings.size),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                color = NeonGreenLight,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (selectedMonth != null) {
                            Text(
                                stringResource(R.string.asset_management_text_7),
                                color = NeonGreenLight,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable { viewModel.selectMonth(selectedMonth!!) }
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = CardDarkLighter,
                            border = BorderStroke(0.5.dp, BorderBlue),
                            modifier = Modifier.clickable {
                                draftSortCriteria = sortCriteria
                                draftSortDirection = sortDirection
                                showSortModal = true
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.SwapVert, contentDescription = null, tint = NeonGreenLight, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(getSortLabel(), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }

            }
            // ================= SEARCH FIELD =================
            item(key = "holdings_search", contentType = "search") {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.asset_management_text_8), color = SoftGray, fontSize = AppTextSize.dense) },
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
                        .padding(vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = FocusRingColor,
                        unfocusedBorderColor = ControlOutline,
                        focusedContainerColor = CardDark,
                        unfocusedContainerColor = CardDark,
                        focusedTextColor = OnSurface,
                        unfocusedTextColor = OnSurface
                    )
                )

            }
            // ================= CATEGORY FILTER CHIPS =================
            item(key = "holdings_categories", contentType = "categories") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val chips = listOf(
                        Pair(null, "すべて (${listItems.size})"),
                        Pair(Category.JAPAN, "日本株 (${categoryCounts[Category.JAPAN] ?: 0})"),
                        Pair(Category.US, "米国株 (${categoryCounts[Category.US] ?: 0})"),
                        Pair(Category.FUND, "投信 (${categoryCounts[Category.FUND] ?: 0})")
                    )
                    chips.forEach { (cat, label) ->
                        val isSelected = selectedCategory == cat
                        Surface(
                            shape = CircleShape,
                            color = if (isSelected) NeonGreen else CardDarkLighter,
                            border = BorderStroke(0.5.dp, if (isSelected) NeonGreen else BorderBlue),
                            modifier = Modifier.clickable { viewModel.selectCategory(cat) }
                        ) {
                            Text(
                                label,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                color = if (isSelected) OnPrimaryContainer else SoftGray,
                                fontSize = AppTextSize.dense,
                                fontWeight = if (isSelected) FontWeight.Black else FontWeight.Medium
                            )
                        }
                    }
                }

            }
            // ================= HOLDING STOCK CARDS LIST =================
            if (activeHoldings.isEmpty() && exitingHoldings.isEmpty()) {
                item(key = "empty_holdings", contentType = "empty") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CardDark),
                        border = BorderStroke(1.dp, BorderBlue)
                    ) {
                        Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            val hasFilters = selectedMonth != null || selectedCategory != null || searchQuery.isNotEmpty()
                            val currentReadiness = viewModel.currentAssetHoldingsReadiness()
                            val emptyState = assetEmptyState(
                                restored = holdingsRestored && currentReadiness.restored,
                                listReady = listItemsSnapshot != null,
                                hasRegisteredHoldings = holdingsSnapshot.isNotEmpty() || currentReadiness.hasRegisteredHoldings,
                                hasActiveFilters = hasFilters,
                                loadFailed = holdingsRestoreFailed || currentReadiness.loadFailed
                            )
                            val title = when (emptyState) {
                                AssetEmptyState.LOADING -> R.string.asset_empty_loading
                                AssetEmptyState.RECOVERY_REQUIRED -> R.string.asset_empty_recovery
                                AssetEmptyState.UNREGISTERED -> R.string.asset_empty_unregistered
                                AssetEmptyState.FILTERED -> R.string.asset_management_text_9
                                AssetEmptyState.UNAVAILABLE -> R.string.asset_empty_unavailable
                            }
                            val description = when (emptyState) {
                                AssetEmptyState.LOADING -> stringResource(R.string.asset_empty_loading_description)
                                AssetEmptyState.RECOVERY_REQUIRED -> stringResource(R.string.asset_empty_recovery_description)
                                AssetEmptyState.UNREGISTERED -> stringResource(R.string.asset_empty_unregistered_description)
                                AssetEmptyState.FILTERED -> {
                                    if (selectedMonth != null) resources.getString(R.string.asset_management_label_17, selectedMonth.toString())
                                    else stringResource(R.string.asset_management_label_18)
                                }
                                AssetEmptyState.UNAVAILABLE -> stringResource(R.string.asset_empty_unavailable_description)
                            }
                            Icon(Icons.Default.EventBusy, contentDescription = null, tint = SoftGray, modifier = Modifier.size(32.dp))
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                stringResource(title),
                                modifier = Modifier.fillMaxWidth(),
                                color = OnSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = AppTextSize.body,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                description,
                                color = SoftGray,
                                fontSize = AppTextSize.dense,
                                textAlign = TextAlign.Center
                            )
                            when (emptyState) {
                                AssetEmptyState.UNREGISTERED -> {
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            if (viewModel.currentAssetHoldingsReadiness().canOpenFirstUse) showFirstUseGuide = true
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("asset_first_use")
                                    ) { Text(stringResource(R.string.first_use_title)) }
                                }
                                AssetEmptyState.FILTERED -> {
                                    Spacer(Modifier.height(8.dp))
                                    TextButton(
                                        onClick = {
                                            searchQuery = ""
                                            selectedMonth?.let(viewModel::selectMonth)
                                            viewModel.selectCategory(null)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("asset_clear_empty_filters")
                                    ) { Text(stringResource(R.string.asset_empty_clear_filters)) }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            } else {
                items(animatedHoldingIds, key = { "holding:$it" }, contentType = { "holding" }) { holdingId ->
                    val exitingHolding = exitingHoldings.firstOrNull { it.id == holdingId }
                    val holdingFlow = remember(viewModel, holdingId) { viewModel.holdingForId(holdingId) }
                    val holdingState by holdingFlow.collectAsStateWithLifecycle(
                        initialValue = viewModel.holdingSnapshot(holdingId) ?: exitingHolding
                    )
                    val holding = holdingState ?: exitingHolding ?: return@items
                    val isExiting = exitingHolding != null
                    val isRestoring = holding.id in restoringHoldingIds
                    val taxRateMode by viewModel.taxRateMode.collectAsStateWithLifecycle()
                    val calculationBasis by viewModel.calculationBasis.collectAsStateWithLifecycle()
                    val exitOffset by animateIntOffsetAsState(
                        targetValue = if (isExiting) IntOffset(-listState.layoutInfo.viewportSize.width, 0) else IntOffset.Zero,
                        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                        label = "holding-exit-${holding.id}"
                    )
                    val exitAlpha by animateFloatAsState(
                        targetValue = if (isExiting) 0f else 1f,
                        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
                        label = "holding-exit-alpha-${holding.id}"
                    )
                    val restoreOffset by animateIntOffsetAsState(
                        targetValue = if (isRestoring) IntOffset(-listState.layoutInfo.viewportSize.width, 0) else IntOffset.Zero,
                        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                        label = "holding-restore-${holding.id}"
                    )
                    val restoreAlpha by animateFloatAsState(
                        targetValue = if (isRestoring) 0f else 1f,
                        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
                        label = "holding-restore-alpha-${holding.id}"
                    )
                    val isUSD = holding.currency == "$"
                    val curVal = holding.totalValuation
                    val curCost = holding.totalCost
                    val diff = holding.gainLoss
                    val diffPct = holding.gainLossPercent
                    val annualDiv = holding.getEffectiveAnnualDividend(taxRateMode)
                    val financialDataFlow = remember(viewModel, holding.code) { viewModel.financialDataFor(holding.code) }
                    val financialData by financialDataFlow.collectAsStateWithLifecycle(
                        initialValue = viewModel.financialDataSnapshot(holding.code)
                    )
                    val dividends = financialData?.dividends
                    val latestDividendPeriod = remember(dividends) {
                        dividends?.zipWithNext()
                            ?.lastOrNull { (previous, current) -> current.year == previous.year + 1 }
                    }
                    val latestDividendChange = latestDividendPeriod?.let { (previous, current) -> current.dps - previous.dps }
                    val latestDividendGrowth = latestDividendPeriod?.let { (previous, current) ->
                        if (previous.dps > 0.0) (current.dps - previous.dps) / previous.dps * 100.0 else null
                    }
                    val annualDividendChange = latestDividendChange?.let {
                        holding.shares * it / holding.priceUnit * holding.currencyFactor
                    }
                    val payoutMonthSummary = remember(holding.dividendMonths, holding.isNoDividendConfirmed) {
                        if (holding.isNoDividendConfirmed) "無配" else holding.dividendMonths.sorted()
                            .joinToString("・") { "${it}月" }
                            .ifEmpty { "配当月未取得" }
                    }
                    val swipeOffset = remember(holding.id) { Animatable(0f) }
                    LaunchedEffect(revealedHoldingId, holding.id) {
                        if (revealedHoldingId != holding.id) swipeOffset.animateTo(0f)
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("holding_card_${holding.id}")
                            .animateItemPlacement(animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { if (isExiting) exitOffset else restoreOffset }
                                .graphicsLayer { alpha = if (isExiting) exitAlpha else restoreAlpha }
                                .clip(RoundedCornerShape(16.dp))
                        ) {
                        Row(
                            modifier = Modifier.matchParentSize(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Box(
                                modifier = Modifier.width(deleteActionWidth).fillMaxHeight(),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                Surface(
                                    onClick = { holdingToConfirmDeletion = holding },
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(swipeOffset.value.toInt(), 0) }
                                .pointerInput(holding.id, deleteActionVisibleWidthPx) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            if (revealedHoldingId != holding.id) {
                                                revealedHoldingId = null
                                                screenScope.launch { swipeOffset.snapTo(0f) }
                                            }
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            screenScope.launch {
                                                swipeOffset.snapTo(
                                                    (swipeOffset.value + dragAmount).coerceIn(-deleteActionVisibleWidthPx, 0f)
                                                )
                                            }
                                        },
                                        onDragEnd = {
                                            val shouldReveal = swipeOffset.value <= -deleteActionVisibleWidthPx / 2f
                                            screenScope.launch {
                                                swipeOffset.animateTo(if (shouldReveal) -deleteActionVisibleWidthPx else 0f)
                                                revealedHoldingId = if (shouldReveal) holding.id else null
                                            }
                                        },
                                        onDragCancel = {
                                            screenScope.launch { swipeOffset.animateTo(0f) }
                                            if (revealedHoldingId == holding.id) revealedHoldingId = null
                                        }
                                    )
                                }
                                .clickable { onNavigateToDetail(holding.code) },
                            shape = if (swipeOffset.value < 0f) {
                                RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 16.dp, bottomEnd = 16.dp)
                            } else {
                                RoundedCornerShape(16.dp)
                            },
                            colors = CardDefaults.cardColors(containerColor = CardDark),
                            border = BorderStroke(
                                1.dp,
                                if (selectedMonth != null) NeonGreenLight.copy(alpha = 0.5f) else BorderBlue
                            )
                        ) {
                        Column(
                            modifier = Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 8.dp)
                        ) {
                            // Top Row: Code, Name, Sector, Valuation & Gain
                            AdaptiveRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            viewModel.japaneseDisplayName(holding.code, holding.name),
                                            fontWeight = FontWeight.Bold,
                                            color = OnSurface,
                                            fontSize = AppTextSize.body,
                                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (com.kurogane.dividend.data.normalizeJapaneseSecurityCode(holding.code) in reviewCodes) {
                                            Text("要確認・過去データ", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = when (holding.category) {
                                                    Category.US -> SecondaryIndigo.copy(alpha = 0.14f)
                                                    Category.FUND -> ErrorRed.copy(alpha = 0.14f)
                                                    else -> BorderColor
                                                }
                                            ) {
                                                Text(
                                                    holding.code,
                                                    modifier = Modifier.padding(start = 5.dp, top = 0.dp, end = 5.dp, bottom = 1.6.dp),
                                                    color = when (holding.category) {
                                                        Category.US -> SecondaryIndigo
                                                        Category.FUND -> ErrorRed
                                                        else -> OnSurface
                                                    },
                                                    fontSize = AppTextSize.dense * 0.8f,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                                )
                                            }
                                            if (holding.accountType.isNotBlank()) {
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Surface(shape = RoundedCornerShape(4.dp), color = BorderColor) {
                                                    Text(
                                                        compactAccountLabel(holding.accountType),
                                                        modifier = Modifier.padding(start = 5.dp, top = 0.dp, end = 5.dp, bottom = 1.6.dp),
                                                        color = SecondaryIndigo,
                                                        fontSize = AppTextSize.tiny,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                            val sectorLabel = listItemsById[holding.id]?.sector ?: holding.sector
                                            Text(
                                                sectorLabel,
                                                modifier = Modifier.weight(1f),
                                                color = SoftGray,
                                                fontSize = AppTextSize.dense,
                                                maxLines = when {
                                                    androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f -> Int.MAX_VALUE
                                                    sectorLabel != holding.sector -> 2
                                                    else -> 1
                                                },
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        if (holding.valuationJpy == null && holding.shares > 0) "評価額未取得" else stringResource(R.string.add_holding_1_s , javaCurrencyFormat.format(curVal.toLong())),
                                        fontWeight = FontWeight.Bold,
                                        color = OnSurface,
                                        fontSize = AppTextSize.body,
                                        fontFamily = AppNumericFontFamily
                                    )
                                    val sign = if (diff >= 0) "+" else ""
                                    Text(
                                        if (holding.valuationJpy == null && holding.shares > 0) "損益未取得"
                                        else if (holding.recordedAcquisitionJpy == 0.0) "$sign¥${javaCurrencyFormat.format(diff.toLong())}（率未取得）"
                                        else stringResource(R.string.asset_management_1_s_2_s_3_s_4_s , sign, javaCurrencyFormat.format(diff.toLong()), sign, String.format(java.util.Locale.JAPAN, "%.1f", diffPct)),
                                        fontWeight = FontWeight.Bold,
                                        color = if (diff >= 0) StatusSuccess else ErrorRed,
                                        fontSize = AppTextSize.dense,
                                        fontFamily = AppNumericFontFamily
                                    )
                                    if (holding.category == Category.US && holding.currency == "$" && holding.shares > 0) {
                                        Text(when {
                                            holding.recordedAcquisitionJpy != null -> "為替差込み（登録取得円額）"
                                            holding.acquisitionJpyBasis != null -> "取得円額要再確認・参考損益"
                                            else -> com.kurogane.dividend.model.HoldingFxGain.HOLDING_REFERENCE_NOTE
                                        }, color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                        if (!isPrivacyActive) {
                                            TextButton(onClick = { editingAcquisitionJpy = holding },
                                                modifier = Modifier.testTag("edit_acquisition_jpy_" + holding.id)) {
                                                Text(if (holding.acquisitionJpyBasis == null) "取得円額を登録" else "取得円額を確認・編集",
                                                    fontSize = AppTextSize.caption)
                                            }
                                            val fxGain = com.kurogane.dividend.model.HoldingFxGain.summarize(holding)?.fxComponentJpy
                                            if (holding.recordedAcquisitionJpy != null && fxGain != null) {
                                                Text("為替差 " + (if (fxGain >= 0) "+" else "-") + "¥" +
                                                    javaCurrencyFormat.format(kotlin.math.abs(fxGain).toLong()),
                                                    color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            HorizontalDivider(color = BorderBlue, thickness = 0.5.dp)
                            Spacer(modifier = Modifier.height(4.dp))

                            // Keep the four compact metrics in one row until their values collide.
                            val latestChangeColor = when {
                                latestDividendChange == null -> SoftGray
                                latestDividendChange >= 0.0 -> NeonGreenLight
                                else -> ErrorRed
                            }
                            val yieldValue = if (!holding.hasKnownAnnualDividend || (calculationBasis == "cost" && !holding.hasUsableYieldOnCost) || (calculationBasis != "cost" && holding.price <= 0.0)) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(
                                if (calculationBasis == "cost") holding.liveYoc else holding.liveYield,
                                holding.isNoDividendConfirmed
                            )
                            val yieldDetail = resources.getString(
                                R.string.asset_management_acquisition_yield_detail,
                                if (!holding.hasKnownAnnualDividend || !holding.hasUsableYieldOnCost) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(
                                    holding.liveYoc,
                                    holding.isNoDividendConfirmed
                                ).replace('%', '％')
                            )
                            val annualDividendValue = if (!holding.hasKnownAnnualDividend || holding.getEffectiveAnnualDividendJpy(taxRateMode) == null) "未取得" else if (annualDiv > 0) "¥${javaCurrencyFormat.format(annualDiv.toLong())}/年" else "¥0/年"
                            val dividendGrowthValue = latestDividendGrowth?.let {
                                if (it == 0.0) "0.0%" else String.format(java.util.Locale.JAPAN, "%+.1f%%", it)
                            } ?: "0.0%"
                            val dividendGrowthDetail = annualDividendChange?.let {
                                val sign = if (it > 0) "+" else if (it < 0) "−" else ""
                                "年額 $sign¥${javaCurrencyFormat.format(kotlin.math.abs(it).toLong())}"
                            } ?: "年額 ¥0"
                            val sharesValue = "${holding.shares}株"
                            val sharesDetail = if (holding.price <= 0.0) "価格未取得" else "@${holding.currency}${com.kurogane.dividend.model.formatStockPriceDisplay(holding.price, holding.code)}"
                            val metricCardModifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(CardDarkLighter)
                                .border(0.5.dp, BorderBlue, RoundedCornerShape(10.dp))
                                .padding(horizontal = 4.dp, vertical = 0.dp)

                            if (LocalDensity.current.fontScale >= 1.8f) {
                                Column(
                                    modifier = metricCardModifier.padding(vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        HoldingMetricTile(
                                            label = resources.getString(R.string.asset_management_label_31),
                                            value = yieldValue,
                                            detail = yieldDetail,
                                            modifier = Modifier.weight(1f),
                                            valueColor = NeonGreenLight
                                        )
                                        HoldingMetricDivider()
                                        HoldingMetricTile(
                                            label = if (financialData?.annualReference != null) "年間配当（参考）" else resources.getString(R.string.asset_management_label_32),
                                            value = annualDividendValue,
                                            detail = payoutMonthSummary,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    HorizontalDivider(color = BorderBlue, thickness = 0.5.dp)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        HoldingMetricTile(
                                            label = resources.getString(R.string.asset_management_label_33),
                                            value = dividendGrowthValue,
                                            detail = dividendGrowthDetail,
                                            modifier = Modifier.weight(1f),
                                            valueColor = latestChangeColor,
                                            detailColor = latestChangeColor
                                        )
                                        HoldingMetricDivider()
                                        HoldingMetricTile(
                                            label = resources.getString(R.string.csv_import_label_5),
                                            value = sharesValue,
                                            detail = sharesDetail,
                                            modifier = Modifier.weight(1f),
                                            showEditHint = true,
                                            onClick = { onOpenHoldingRegistration(holding.code) }
                                        )
                                    }
                                }
                            } else {
                                Row(
                                    modifier = metricCardModifier,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    HoldingMetricTile(
                                        label = resources.getString(R.string.asset_management_label_31),
                                        value = yieldValue,
                                        detail = yieldDetail,
                                        modifier = Modifier.weight(1f),
                                        valueColor = NeonGreenLight
                                    )
                                    HoldingMetricDivider()
                                    HoldingMetricTile(
                                        label = if (financialData?.annualReference != null) "年間配当（参考）" else resources.getString(R.string.asset_management_label_32),
                                        value = annualDividendValue,
                                        detail = payoutMonthSummary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HoldingMetricDivider()
                                    HoldingMetricTile(
                                        label = resources.getString(R.string.asset_management_label_33),
                                        value = dividendGrowthValue,
                                        detail = dividendGrowthDetail,
                                        modifier = Modifier.weight(1f),
                                        valueColor = latestChangeColor,
                                        detailColor = latestChangeColor
                                    )
                                    HoldingMetricDivider()
                                    HoldingMetricTile(
                                        label = resources.getString(R.string.csv_import_label_5),
                                        value = sharesValue,
                                        detail = sharesDetail,
                                        modifier = Modifier.weight(1f),
                                        showEditHint = true,
                                        onClick = { onOpenHoldingRegistration(holding.code) }
                                    )
                                }
                            }

                            // Month Highlight Banner if selected
                            if (selectedMonth != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = CardDarkLighter,
                                    border = BorderStroke(0.5.dp, NeonGreenLight.copy(alpha = 0.3f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.EventAvailable, contentDescription = null, tint = NeonGreenLight, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(stringResource(R.string.asset_management_text_10, selectedMonth.toString()), color = SoftGray, fontSize = AppTextSize.dense)
                                        }
                                        Text(holding.nextPayoutAmount, color = NeonGreenLight, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                                    }
                                }
                            }

                        }
                        }
                        }
                    }
                }
            }

            // ================= NEXT DIVIDEND PAYOUT STRIP (100% DYNAMIC) =================
            item(key = "next_dividend", contentType = "payout") {
                val upcomingDividend by viewModel.assetManagementUpcomingDividend.collectAsStateWithLifecycle()
                val nextStockName = upcomingDividend.name

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    border = BorderStroke(1.dp, BorderBlue)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(NeonGreen.copy(alpha = 0.2f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.CalendarToday, contentDescription = null, tint = NeonGreenLight, modifier = Modifier.size(18.dp))
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(stringResource(R.string.asset_management_text_11), color = SoftGray, fontSize = AppTextSize.dense)
                                Text(if (nextStockName != null) stringResource(R.string.asset_management_label, (upcomingDividend.month).toString(), nextStockName) else stringResource(R.string.asset_management_label_2), fontWeight = FontWeight.Bold, color = OnSurface, fontSize = AppTextSize.caption)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(stringResource(R.string.add_holding_1_s , com.kurogane.dividend.model.formatFinancialAmountDisplay(upcomingDividend.amount)), fontWeight = FontWeight.Bold, color = NeonGreenLight, fontSize = AppTextSize.body, fontFamily = AppNumericFontFamily)
                            Text(stringResource(R.string.asset_management_text_12 , upcomingDividend.dividendType ?: resources.getString(R.string.asset_management_label_19), upcomingDividend.shares), color = SoftGray, fontSize = AppTextSize.dense)
                        }
                    }
                }

            }
            item(key = "bottom_spacing", contentType = "spacing") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // ================= SORT MODAL BOTTOM SHEET =================
    if (showSortModal) {
        ModalBottomSheet(
            onDismissRequest = { showSortModal = false },
            containerColor = CardDark,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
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
                            stringResource(R.string.asset_management_text_13),
                            color = OnSurface,
                            fontSize = AppTextSize.body,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(
                        onClick = { showSortModal = false },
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
                        listOf(
                            "desc" to R.string.asset_management_text_14,
                            "asc" to R.string.asset_management_text_15
                        ).forEach { (direction, labelRes) ->
                            val isSelected = draftSortDirection == direction
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) PrimaryEmerald else Color.Transparent)
                                    .clickable { draftSortDirection = direction }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (direction == "desc") Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                                        contentDescription = null,
                                        tint = if (isSelected) OnPrimary else SoftGray,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        stringResource(labelRes),
                                        color = if (isSelected) OnPrimary else SoftGray,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.watchlist_text_24),
                        color = SoftGray,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    val criteriaOptions = listOf(
                        Triple("val", resources.getString(R.string.annual_dividend_label), Icons.Default.AccountBalance),
                        Triple("gain", resources.getString(R.string.asset_management_label_34), Icons.AutoMirrored.Filled.TrendingUp),
                        Triple("div", resources.getString(R.string.asset_management_label_31), Icons.Default.Percent),
                        Triple("div_amt", resources.getString(R.string.asset_management_label_35), Icons.Default.Payments),
                        Triple("code", resources.getString(R.string.dividend_change_analysis_cards_label_12), Icons.Default.Bookmark)
                    )
                    criteriaOptions.forEach { (key, label, icon) ->
                        val isSelected = draftSortCriteria == key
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
                                .clickable { draftSortCriteria = key }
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
                    }
                }

                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { showSortModal = false },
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
                            sortCriteria = draftSortCriteria
                            sortDirection = draftSortDirection
                            showSortModal = false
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

    // ================= ADD ASSET MODAL DIALOG =================
    if (showAddAssetModal) {
        AlertDialog(
            onDismissRequest = { showAddAssetModal = false },
            confirmButton = {
                Button(
                    onClick = {
                        if (stockCode.isNotEmpty() && shareCount.isNotEmpty() && acqPrice.isNotEmpty()) {
                            val shares = shareCount.toIntOrNull()
                            val price = acqPrice.toDoubleOrNull()
                            if (shares != null && price != null && viewModel.updateHolding(stockCode, shares, price)) {
                                showAddAssetModal = false
                                stockCode = ""
                                shareCount = ""
                                acqPrice = ""
                            } else if (shares != null && price != null) {
                                // The legacy editor cannot allocate mixed accounts. Use the account editor instead.
                                showAddAssetModal = false
                                onOpenHoldingRegistration(stockCode)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.asset_management_text_16), color = OnPrimaryContainer, fontWeight = FontWeight.ExtraBold, fontSize = AppTextSize.caption)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddAssetModal = false }) {
                    Text(stringResource(R.string.cancel), color = SoftGray, fontWeight = FontWeight.Bold, fontSize = AppTextSize.caption)
                }
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AddCircle, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.asset_management_text_17), color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.ExtraBold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.asset_management_text_18), color = SoftGray, fontSize = AppTextSize.dense, lineHeight = 15.sp)
                    OutlinedTextField(
                        value = stockCode,
                        onValueChange = { stockCode = it },
                        label = { Text(stringResource(R.string.asset_management_text_19), fontSize = AppTextSize.dense) },
                        singleLine = true,
                        trailingIcon = {
                            if (stockCode.isNotEmpty()) {
                                IconButton(onClick = { stockCode = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_a11y), tint = SoftGray, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FocusRingColor,
                            unfocusedBorderColor = ControlOutline,
                            focusedLabelColor = NeonGreen,
                            unfocusedLabelColor = SoftGray,
                            focusedTextColor = OnSurface,
                            unfocusedTextColor = OnSurface
                        )
                    )
                    OutlinedTextField(
                        value = shareCount,
                        onValueChange = { shareCount = it },
                        label = { Text(stringResource(R.string.asset_management_text_20), fontSize = AppTextSize.dense) },
                        singleLine = true,
                        trailingIcon = {
                            if (shareCount.isNotEmpty()) {
                                IconButton(onClick = { shareCount = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_a11y), tint = SoftGray, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FocusRingColor,
                            unfocusedBorderColor = ControlOutline,
                            focusedLabelColor = NeonGreen,
                            unfocusedLabelColor = SoftGray,
                            focusedTextColor = OnSurface,
                            unfocusedTextColor = OnSurface
                        )
                    )
                    OutlinedTextField(
                        value = acqPrice,
                        onValueChange = { acqPrice = it },
                        label = { Text(stringResource(R.string.asset_management_text_21), fontSize = AppTextSize.dense) },
                        singleLine = true,
                        trailingIcon = {
                            if (acqPrice.isNotEmpty()) {
                                IconButton(onClick = { acqPrice = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.search_a11y), tint = SoftGray, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = FocusRingColor,
                            unfocusedBorderColor = ControlOutline,
                            focusedLabelColor = NeonGreen,
                            unfocusedLabelColor = SoftGray,
                            focusedTextColor = OnSurface,
                            unfocusedTextColor = OnSurface
                        )
                    )
                }
            },
            containerColor = CardDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.border(1.dp, BorderBlue, RoundedCornerShape(20.dp))
        )
    }

    // ================= HOLDING QUICK EDIT BOTTOM SHEET =================
    quickEditHolding?.let { holding ->
        HoldingQuickEditModal(holding, viewModel) { quickEditHolding = null }
    }
}
