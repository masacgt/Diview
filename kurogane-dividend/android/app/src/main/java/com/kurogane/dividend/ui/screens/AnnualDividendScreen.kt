package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import com.kurogane.dividend.ui.components.RollingMoney
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import kotlin.math.roundToInt
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun Modifier.reportViewportVisibility(
    viewportBounds: Rect?,
    onVisibilityChanged: (Boolean) -> Unit
): Modifier = onGloballyPositioned { coordinates ->
    val bounds = coordinates.boundsInRoot()
    val viewport = viewportBounds
    onVisibilityChanged(
        viewport != null &&
            bounds.right > viewport.left && bounds.bottom > viewport.top &&
            bounds.left < viewport.right && bounds.top < viewport.bottom
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnualDividendScreen(
    viewModel: DividendViewModel,
    onNavigateToDetail: (String) -> Unit = {},
    scrollToTopRequest: Int = 0,
    isTabSelected: Boolean = true
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val holdings by viewModel.holdings.collectAsStateWithLifecycle()
    val isPrivacyActive by viewModel.isPrivacyActive.collectAsStateWithLifecycle()
    val taxRateMode by viewModel.taxRateMode.collectAsStateWithLifecycle()
    val selectedMonth by viewModel.selectedMonth.collectAsStateWithLifecycle()
    var chartViewportBounds by remember { mutableStateOf<Rect?>(null) }
    val financialData by viewModel.financialData.collectAsStateWithLifecycle()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
    val compositionThreshold by viewModel.compositionThreshold.collectAsStateWithLifecycle()
    val compositionOtherEnabled by viewModel.compositionOtherEnabled.collectAsStateWithLifecycle()

    val totalAssets = remember(holdings) { holdings.sumOf { it.totalValuation } }
    val hasMissingValuation = remember(holdings) { holdings.any { it.shares > 0 && it.valuationJpy == null } }
    val hasMissingDividend = remember(holdings, taxRateMode) {
        holdings.any { !it.hasKnownAnnualDividend || (it.shares > 0 && it.getEffectiveAnnualDividendJpy(taxRateMode) == null) }
    }
    val totalCost = remember(holdings) { holdings.sumOf { it.totalCost } }
    val grossAnnualDividend = remember(holdings) { holdings.sumOf { it.getEffectiveAnnualDividend("gross") } }
    val netAnnualDividend = remember(holdings) { holdings.sumOf { it.getEffectiveAnnualDividend("net") } }
    val totalAnnualDiv = remember(holdings, taxRateMode) { holdings.sumOf { it.getEffectiveAnnualDividend(taxRateMode) } }
    val yieldOnCost = remember(grossAnnualDividend, totalCost) { if (totalCost > 0) (grossAnnualDividend / totalCost) * 100 else 0.0 }
    val yieldOnValuation = remember(grossAnnualDividend, totalAssets) { if (totalAssets > 0) (grossAnnualDividend / totalAssets) * 100 else 0.0 }

    val currencyFormat = NumberFormat.getNumberInstance(Locale.JAPAN)

    val listStates = List(3) { page ->
        val storedPosition = viewModel.annualAnalysisScrollPositions.getOrNull(page) ?: (0 to 0)
        val legacyPosition = if (page == 0 && storedPosition == (0 to 0) && viewModel.annualScrollIndex >= 2) {
            (viewModel.annualScrollIndex - 1) to viewModel.annualScrollOffset
        } else storedPosition
        rememberLazyListState(legacyPosition.first, legacyPosition.second)
    }
    val screenScope = rememberCoroutineScope()
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest > 0) listStates[pagerState.currentPage].scrollToTopIn200ms()
    }
    val analysisPagePosition = (
        pagerState.currentPage + pagerState.currentPageOffsetFraction
    ).coerceIn(0f, 2f)
    val selectAnalysisTab = rememberUpdatedState<(Int) -> Unit> { index ->
        if (index == 0 && pagerState.currentPage == 0 && pagerState.isScrollInProgress.not()) {
            screenScope.launch {
                val state = listStates[0]
                val startIndex = state.firstVisibleItemIndex
                val startOffset = state.firstVisibleItemScrollOffset
                if (startIndex != 0 || startOffset != 0) {
                    animate(1f, 0f, animationSpec = tween(durationMillis = 200)) { fraction, _ ->
                        state.requestScrollToItem(
                            (startIndex * fraction).roundToInt(),
                            if (startIndex == 0) (startOffset * fraction).roundToInt() else 0
                        )
                    }
                    state.scrollToItem(0)
                }
            }
        } else if (index in 0..2 && index != pagerState.currentPage) {
            screenScope.launch { pagerState.animateScrollToPage(index) }
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var commonHeaderHeightPx by remember { mutableIntStateOf(with(density) { 112.dp.roundToPx() }) }
    var subtabRowHeightPx by remember { mutableIntStateOf(with(density) { 56.dp.roundToPx() }) }
    var lastSettledPage by remember { mutableIntStateOf(pagerState.settledPage) }
    fun headerScrollOffset(page: Int): Int = listStates[page].let { state ->
        if (state.firstVisibleItemIndex > 0) commonHeaderHeightPx
        else state.firstVisibleItemScrollOffset.coerceAtMost(commonHeaderHeightPx)
    }
    val pagePosition = (
        pagerState.currentPage + pagerState.currentPageOffsetFraction
    ).coerceIn(0f, 2f)
    val pageDistanceFromSettled = pagePosition - lastSettledPage
    val swipeHasStarted = kotlin.math.abs(pageDistanceFromSettled) > 0.001f
    val swipeDestinationPage = (lastSettledPage + when {
        pageDistanceFromSettled > 0f -> 1
        pageDistanceFromSettled < 0f -> -1
        else -> 0
    }).coerceIn(0, 2)
    val swipeProgress = kotlin.math.abs(pageDistanceFromSettled).coerceIn(0f, 1f)
    val settledHeaderOffsetPx = headerScrollOffset(lastSettledPage)
    val targetPageAtTop = swipeHasStarted &&
        swipeDestinationPage != lastSettledPage &&
        listStates[swipeDestinationPage].firstVisibleItemIndex == 0 &&
        listStates[swipeDestinationPage].firstVisibleItemScrollOffset == 0
    val sourceHeaderHidden = settledHeaderOffsetPx >= subtabRowHeightPx
    val keepHeaderForTopTarget = targetPageAtTop
    val swipeHeaderHideOffsetPx = ((commonHeaderHeightPx - settledHeaderOffsetPx) * swipeProgress).roundToInt()
    val headerScrollOffsetPx = if (keepHeaderForTopTarget) {
        (settledHeaderOffsetPx * (1f - swipeProgress)).roundToInt()
    } else {
        maxOf(settledHeaderOffsetPx, settledHeaderOffsetPx + swipeHeaderHideOffsetPx)
    }
    LaunchedEffect(pagerState, listStates) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            if (page != lastSettledPage) {
                lastSettledPage = page
            }
        }
    }
    LaunchedEffect(listStates) {
        listStates.forEachIndexed { page, state ->
            launch {
                snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
                    .collect { (index, offset) ->
                        viewModel.annualAnalysisScrollPositions = viewModel.annualAnalysisScrollPositions
                            .toMutableList().also { it[page] = index to offset }
                        if (page == 0) {
                            viewModel.annualScrollIndex = if (index == 0) 0 else index + 1
                            viewModel.annualScrollOffset = offset
                        }
                    }
            }
        }
    }

    Scaffold(
        containerColor = BackgroundDark,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
          HorizontalPager(
              state = pagerState,
              modifier = Modifier.fillMaxSize().onGloballyPositioned {
                  chartViewportBounds = it.boundsInRoot()
              },
              beyondViewportPageCount = 0,
              key = { it }
          ) { page ->
            val incomingHeaderSpacePx = if (swipeHasStarted && page == swipeDestinationPage) {
                if (keepHeaderForTopTarget && sourceHeaderHidden) {
                    (commonHeaderHeightPx * swipeProgress).roundToInt()
                } else if (keepHeaderForTopTarget) {
                    commonHeaderHeightPx
                } else {
                    commonHeaderHeightPx - headerScrollOffsetPx
                }
            } else commonHeaderHeightPx
            LazyColumn(
                state = listStates[page],
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Spacer(
                        Modifier.height(
                            with(density) {
                                incomingHeaderSpacePx.coerceAtLeast(0).toDp()
                            }
                        )
                    )
                }

                if (hasMissingDividend) item {
                    Text("一部銘柄の配当が未取得です。集計とグラフは取得済みの銘柄のみを含みます。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                }

            // Hero Card: Annual Expected Dividend
            if (page == 0) item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderColor)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Savings,
                                        contentDescription = null,
                                        tint = OnSurfaceVariant,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        stringResource(R.string.annual_dividend_text),
                                        fontSize = AppTextSize.caption,
                                        fontWeight = FontWeight.Bold,
                                        color = OnSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    AnnualDividendHistoryInfo(stringResource(R.string.annual_dividend_gross_info_description))
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    RollingMoney(
                                        amount = if (isPrivacyActive) "¥••••••••" else "¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(grossAnnualDividend)}",
                                        modifier = Modifier.weight(1f, fill = false),
                                        style = MaterialTheme.typography.headlineLarge.copy(
                                                fontWeight = FontWeight.ExtraBold,
                                                color = OnSurface,
                                                fontFamily = FontFamily.SansSerif,
                                                fontSize = AppTextSize.hero,
                                                letterSpacing = (-0.5).sp
                                        )
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.annual_dividend_text_2), color = OnSurfaceVariant, fontSize = AppTextSize.caption, modifier = Modifier.padding(bottom = 4.dp))
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(PrimaryEmerald.copy(alpha = 0.12f))
                                        .border(0.5.dp, PrimaryEmerald.copy(alpha = 0.24f), CircleShape)
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_5) else resources.getString(R.string.annual_dividend_label_6, com.kurogane.dividend.model.formatFinancialAmountDisplay(grossAnnualDividend / 12)),
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryEmerald,
                                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                        softWrap = false
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_7) else resources.getString(R.string.annual_dividend_label_8, com.kurogane.dividend.model.formatFinancialAmountDisplay(netAnnualDividend / 12)),
                                    fontSize = AppTextSize.dense,
                                    color = OnSurfaceVariant,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    softWrap = false
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_9) else resources.getString(R.string.annual_dividend_label_10, com.kurogane.dividend.model.formatFinancialAmountDisplay(netAnnualDividend)),
                            fontSize = AppTextSize.caption,
                            fontWeight = FontWeight.Medium,
                            color = OnSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = BorderColor, thickness = 0.5.dp)
                        Spacer(modifier = Modifier.height(8.dp))

                        val compactYieldCards = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.8f
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth().then(
                                if (compactYieldCards) Modifier else Modifier.height(IntrinsicSize.Min)
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .then(
                                        if (compactYieldCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(SurfaceContainerHigh)
                                    .border(0.5.dp, BorderColor, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(stringResource(R.string.annual_dividend_text_3), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = OnSurfaceVariant, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1, softWrap = false)
                                Spacer(modifier = Modifier.height(1.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(
                                        text = if (isPrivacyActive) "•••" else if (hasMissingDividend || (totalCost <= 0.0 && holdings.any { it.recordedAcquisitionJpy != null })) "未取得" else String.format(Locale.JAPAN, "%.2f", yieldOnCost),
                                        fontSize = AppTextSize.metric,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = PrimaryEmerald,
                                        fontFamily = AppNumericFontFamily,
                                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                        softWrap = false
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(stringResource(R.string.annual_dividend_text_4), fontSize = AppTextSize.dense, color = OnSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp))
                                }
                                Spacer(modifier = Modifier.height(1.dp))
                                Text(
                                    text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_11) else resources.getString(R.string.annual_dividend_label_12, (currencyFormat.format(totalCost.toLong())).toString()),
                                    fontSize = AppTextSize.dense,
                                    color = OnSurfaceVariant,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    softWrap = false
                                )
                                if (holdings.any(com.kurogane.dividend.model.HoldingFxGain::needsAcquisitionFx)) {
                                    Text("取得円額未登録の米国株分は現在の為替換算（参考）", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .then(
                                        if (compactYieldCards) Modifier.fillMaxWidth()
                                        else Modifier.weight(1f).fillMaxHeight()
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(SurfaceContainerHigh)
                                    .border(0.5.dp, BorderColor, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(stringResource(R.string.annual_dividend_text_5), fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = OnSurfaceVariant, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1, softWrap = false)
                                Spacer(modifier = Modifier.height(1.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(
                                        text = if (isPrivacyActive) "•••" else if (hasMissingValuation || hasMissingDividend) "未取得" else String.format(Locale.JAPAN, "%.2f", yieldOnValuation),
                                        fontSize = AppTextSize.metric,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = PrimaryEmerald,
                                        fontFamily = AppNumericFontFamily,
                                        maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                        softWrap = false
                                    )
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(stringResource(R.string.annual_dividend_text_4), fontSize = AppTextSize.dense, color = OnSurfaceVariant, modifier = Modifier.padding(bottom = 2.dp))
                                }
                                Spacer(modifier = Modifier.height(1.dp))
                                Text(
                                    text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_13) else if (hasMissingValuation) "評価額未取得" else resources.getString(R.string.annual_dividend_label_14, (currencyFormat.format(totalAssets.toLong())).toString()),
                                    fontSize = AppTextSize.dense,
                                    color = OnSurfaceVariant,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
            // Tab 2: Sector & Composition Analysis
            if (page == 2) {
                item {
                    if (hasMissingValuation) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("価格または為替が未取得の銘柄があるため、構成分析を表示できません。", color = OnSurfaceVariant)
                            PortfolioDiagnosisCard(holdings)
                        }
                    } else {
                        CompositionAnalysisSection(holdings = holdings, taxRateMode = taxRateMode, totalAssets = totalAssets, totalAnnualDiv = totalAnnualDiv, compositionThreshold = compositionThreshold, compositionOtherEnabled = compositionOtherEnabled, viewModel = viewModel, onNavigateToDetail = onNavigateToDetail)
                    }
                }
            }

            // Tab 0: Dividend Compounding Simulation
            if (page == 0) {
                item {
                    CompoundingSimulationSection(
                        viewModel = viewModel,
                        holdings = holdings,
                        taxRateMode = taxRateMode,
                        totalAnnualDiv = totalAnnualDiv,
                        totalCost = totalCost,
                        isPrivacyActive = isPrivacyActive,
                        chartViewportBounds = chartViewportBounds,
                        isTabSelected = isTabSelected
                    )
                }
                item {
                    MonthlyDividendEstimateCard(
                        viewModel = viewModel,
                        holdings = holdings,
                        taxRateMode = taxRateMode,
                        selectedMonth = selectedMonth,
                        isPrivacyActive = isPrivacyActive,
                        chartViewportBounds = chartViewportBounds,
                        isTabSelected = isTabSelected
                    )
                }
                item {
                    DividendPayoutHealthAndRiskCards(
                        holdings = holdings,
                        financialData = financialData,
                        taxRateMode = taxRateMode,
                        onNavigateToDetail = onNavigateToDetail
                    )
                }
            }

            // Tab 1: Dividend increase/decrease
            if (page == 1) {
                item {
                    DividendChangeAnalysisCards(
                        holdings = holdings,
                        financialData = financialData,
                        isPrivacyActive = isPrivacyActive,
                        taxRateMode = taxRateMode,
                        onNavigateToDetail = onNavigateToDetail
                    )
                }
                item {
                    DividendChangeSecuritiesList(
                        holdings = holdings,
                        financialData = financialData,
                        isPrivacyActive = isPrivacyActive,
                        taxRateMode = taxRateMode,
                        onNavigateToDetail = onNavigateToDetail
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(32.dp))
            }
            }
          }
          Box(
              modifier = Modifier
                  .fillMaxWidth()
                  .height(3.dp)
                  .align(Alignment.TopCenter)
                  .zIndex(2f)
          ) {
              BoxWithConstraints(
                  modifier = Modifier
                      .fillMaxSize()
                      .padding(horizontal = 21.dp)
              ) {
                  val indicatorGap = 6.dp
                  val indicatorWidth = (maxWidth - indicatorGap * 2) / 3
                  Box(
                      modifier = Modifier
                          .width(indicatorWidth)
                          .fillMaxHeight()
                          .offset {
                              val stepPx = with(density) { (indicatorWidth + indicatorGap).toPx() }
                              IntOffset((analysisPagePosition * stepPx).roundToInt(), 0)
                          }
                          .background(PrimaryEmerald)
                  )
              }
          }
          Column(
              modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp)
                  .padding(top = 3.dp)
                  .offset { IntOffset(0, -headerScrollOffsetPx) }
                  .zIndex(1f)
                  .background(BackgroundDark)
                  .onSizeChanged { commonHeaderHeightPx = it.height + with(density) { 3.dp.roundToPx() } }
          ) {
              AdaptiveRow(
                  modifier = Modifier
                      .fillMaxWidth()
                      .clip(RoundedCornerShape(14.dp))
                      .background(SurfaceContainerLow)
                      .padding(5.dp)
                      .onSizeChanged { subtabRowHeightPx = it.height }
                      .selectableGroup(),
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  stackAtFontScale = 2.2f
              ) {
                  AnnualDividendTab(
                      label = resources.getString(R.string.annual_dividend_label_19),
                      icon = Icons.AutoMirrored.Filled.TrendingUp,
                      selectionProgress = (1f - kotlin.math.abs(pagerState.currentPage + pagerState.currentPageOffsetFraction)).coerceIn(0f, 1f),
                      onClick = { selectAnalysisTab.value(0) },
                      modifier = Modifier.weight(1f)
                  )
                  AnnualDividendTab(
                      label = resources.getString(R.string.annual_dividend_label_49),
                      icon = Icons.Default.AccountBalance,
                      selectionProgress = (1f - kotlin.math.abs(pagerState.currentPage + pagerState.currentPageOffsetFraction - 1f)).coerceIn(0f, 1f),
                      onClick = { selectAnalysisTab.value(1) },
                      modifier = Modifier.weight(1f)
                  )
                  AnnualDividendTab(
                      label = resources.getString(R.string.annual_dividend_label_61),
                      icon = Icons.Default.DataUsage,
                      selectionProgress = (1f - kotlin.math.abs(pagerState.currentPage + pagerState.currentPageOffsetFraction - 2f)).coerceIn(0f, 1f),
                      onClick = { selectAnalysisTab.value(2) },
                      modifier = Modifier.weight(1f)
                  )
              }
          }
        }
    }
}

@Composable
private fun AnnualDividendTab(
    label: String,
    icon: ImageVector,
    selectionProgress: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tabShape = RoundedCornerShape(12.dp)
    val selected = selectionProgress >= 0.5f
    val backgroundColor = lerp(SurfaceContainer, PrimaryEmerald, selectionProgress)
    val borderColor = lerp(BorderColor, PrimaryEmerald, selectionProgress)
    val foregroundColor = lerp(OnSurface, OnPrimary, selectionProgress)
    Column(
        modifier = modifier
            .clip(tabShape)
            .background(backgroundColor)
            .border(1.dp, borderColor, tabShape)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(horizontal = 3.dp, vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 23.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = lerp(OnSurfaceVariant, OnPrimary, selectionProgress),
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = foregroundColor,
                fontSize = AppTextSize.dense,
                maxLines = 1
            )
        }
        Box(
            Modifier.width(22.dp).height(2.dp).clip(CircleShape)
                .background(OnPrimary.copy(alpha = selectionProgress))
        )
    }
}

@Composable
internal fun AnnualDividendHistoryInfo(
    description: String,
    contentDescription: String? = null
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = contentDescription
                    ?: stringResource(R.string.annual_dividend_info_content_description),
                tint = OnSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(max = 300.dp),
            shape = RoundedCornerShape(16.dp),
            containerColor = CardDark,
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
                                tint = NeonGreen,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.annual_dividend_info_title),
                        color = OnSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = AppTextSize.body
                    )
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BorderBlue, thickness = 0.75.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    description,
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.caption,
                    lineHeight = 20.sp
                )
            }
        }
    }
}
