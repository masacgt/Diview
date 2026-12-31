package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import com.kurogane.dividend.ui.components.DiviewSnackbarHost
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kurogane.dividend.data.financialText
import com.kurogane.dividend.data.financialSignedText
import com.kurogane.dividend.data.financialYears
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.layout.onGloballyPositioned
import com.kurogane.dividend.R
import com.kurogane.dividend.ui.components.StatusMessage
import com.kurogane.dividend.ui.components.DiviewSnackbarTone
import com.kurogane.dividend.ui.components.showDiviewSnackbar
import com.kurogane.dividend.ui.networkErrorMessage
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.StockAnalysisNarrativeGenerator
import com.kurogane.dividend.model.JreitDetailAnalysis
import com.kurogane.dividend.model.isJreitProduct
import com.kurogane.dividend.data.normalizeJapaneseSecurityCode
import com.kurogane.dividend.data.JpxFundMarketMaster
import com.kurogane.dividend.model.StockEvaluationPositionComment
import com.kurogane.dividend.viewmodel.DividendViewModel
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.Tse33IndustryMaster
import java.text.NumberFormat
import java.util.Locale
import java.time.ZoneId
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive

private data class StockDetailDividendPeriod(
    val year: Int,
    val stockPrice: Double?,
    val annualDividend: Double?,
    val isForecast: Boolean = false
)

@Composable
private fun DividendChartSkeleton() {
    val transition = rememberInfiniteTransition(label = "Dividend chart loading")
    val shimmer by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "Dividend chart shimmer"
    )
    val placeholder = BorderColor.copy(alpha = shimmer)
    val heights = listOf(0.28f, 0.30f, 0.44f, 0.55f, 0.62f, 0.70f, 0.80f, 0.88f)
    Row(
        modifier = Modifier.fillMaxSize().padding(12.dp)
            .semantics { contentDescription = "配当グラフを読み込み中" },
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Bottom
    ) {
        heights.forEachIndexed { index, height ->
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                BoxWithConstraints(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    val barHeight = maxHeight * height * 0.52f
                    if (index == heights.lastIndex) {
                        Box(
                            Modifier.align(Alignment.BottomCenter).offset(y = -(barHeight + 30.dp))
                                .fillMaxWidth(0.5f).height(6.dp).clip(CircleShape).background(placeholder)
                        )
                    }
                    Box(
                        Modifier.align(Alignment.BottomCenter).offset(y = -(barHeight + 15.dp))
                            .fillMaxWidth(0.65f).height(6.dp).clip(CircleShape).background(placeholder)
                    )
                    Box(
                        Modifier.width(26.dp).fillMaxWidth(0.8f).height(barHeight)
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(placeholder)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth(0.75f).height(8.dp).clip(CircleShape).background(placeholder))
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun DividendChartSkeletonFooter() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.fillMaxWidth(0.32f).height(7.dp).clip(CircleShape).background(BorderColor.copy(alpha = 0.55f)))
        Box(Modifier.fillMaxWidth(0.62f).height(7.dp).clip(CircleShape).background(BorderColor.copy(alpha = 0.55f)))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StockDetailScreen(
    stockCode: String = "7203",
    viewModel: DividendViewModel,
    onBack: () -> Unit = {},
    onOpenAddHolding: (String) -> Unit = {},
    onHoldingRemoved: (Holding) -> Unit = { onBack() },
    sharedSnackbarHostState: SnackbarHostState? = null,
    calendarNow: () -> LocalDate = { LocalDate.now(ZoneId.of("Asia/Tokyo")) }
) {
    val context = LocalContext.current
    val resources = context.resources
    val holdings by viewModel.holdings.collectAsStateWithLifecycle()
    val watchlist by viewModel.watchlist.collectAsStateWithLifecycle()
    val yieldExcludedCodes by viewModel.yieldExcludedCodes.collectAsStateWithLifecycle()
    val shareholderBenefits by viewModel.shareholderBenefits.collectAsStateWithLifecycle()
    val stockClimateOverrides by viewModel.stockClimateOverrides.collectAsStateWithLifecycle()
    val dividendHistoryOverrides by viewModel.dividendHistoryOverrides.collectAsStateWithLifecycle()
    val taxRateMode by viewModel.taxRateMode.collectAsStateWithLifecycle()
    val financialData by viewModel.financialData.collectAsStateWithLifecycle()
    val dividendEventRevision by viewModel.dividendEventRevision.collectAsStateWithLifecycle()
    val stockAnalysisData by viewModel.stockAnalysisData.collectAsStateWithLifecycle()
    val securityCategories by viewModel.securityCategories.collectAsStateWithLifecycle()
    val cloudflareSecurityData by viewModel.cloudflareSecurityData.collectAsStateWithLifecycle()
    val exchangeRate by viewModel.exchangeRate.collectAsStateWithLifecycle()
    val publishedQuotes by viewModel.publishedJapaneseQuotes.collectAsStateWithLifecycle()
    val usTaxDeduction by viewModel.usTaxDeduction.collectAsStateWithLifecycle()
    val localSnackbarHostState = remember { SnackbarHostState() }
    val snackbarHostState = sharedSnackbarHostState ?: localSnackbarHostState
    val snackbarScope = rememberCoroutineScope()
    var watchlistSnackbarJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun showWatchlistSnackbar(message: String) {
        watchlistSnackbarJob?.cancel()
        snackbarHostState.currentSnackbarData?.dismiss()
        watchlistSnackbarJob = snackbarScope.launch {
            snackbarHostState.showDiviewSnackbar(
                message = message,
                tone = DiviewSnackbarTone.Success
            )
        }
    }
    
    var resolvedSecurity by remember(stockCode) { mutableStateOf<com.kurogane.dividend.data.CloudflareSecurity?>(null) }
    var lookupFinished by remember(stockCode) { mutableStateOf(false) }
    var lookupError by remember(stockCode) { mutableStateOf<String?>(null) }
    var lookupRetry by remember(stockCode) { mutableIntStateOf(0) }
    val normalizedSecurityCode = remember(stockCode) { com.kurogane.dividend.model.PortfolioMath.normalizeCode(stockCode).removeSuffix(".T") }
    val cachedSecurity = cloudflareSecurityData[normalizedSecurityCode]
    LaunchedEffect(stockCode, lookupRetry, cachedSecurity) {
        if (cachedSecurity != null) {
            resolvedSecurity = cachedSecurity
            lookupFinished = true
            lookupError = null
            com.kurogane.dividend.data.runCatchingCancellable {
                viewModel.resolveCloudflareSecurity(stockCode)
            }.getOrNull()?.let { resolvedSecurity = it }
            return@LaunchedEffect
        }
        lookupFinished = false
        lookupError = null
        val result = com.kurogane.dividend.data.runCatchingCancellable { viewModel.resolveCloudflareSecurity(stockCode) }
        resolvedSecurity = result.getOrNull()
        lookupError = result.exceptionOrNull()?.let { networkErrorMessage(resources, it) }
        lookupFinished = true
    }
    val currentHolding = com.kurogane.dividend.model.StockDetailResolver.resolve(stockCode, holdings, watchlist, resolvedSecurity)?.let { holding ->
        val japanese = holding.category == com.kurogane.dividend.model.Category.JAPAN
        val publishedQuote = if (japanese) publishedQuotes[normalizeJapaneseSecurityCode(holding.code)] else null
        val detailQuote = if (japanese) resolvedSecurity?.let { security ->
            com.kurogane.dividend.model.PublishedJapaneseQuote.from(
                security.code, security.marketPriceDate, security.marketPrice, security.marketPreviousClose, security.marketPriceCurrency
            )
        } else null
        val displayedQuote = publishedQuote ?: detailQuote
        val price = displayedQuote?.close ?: resolvedSecurity?.marketPrice?.takeIf { it.isFinite() && it > 0.0 } ?: holding.price
        val securityHasDividend = resolvedSecurity?.annualDividendPerShare?.let { it > 0.0 } == true
        val noDividendConfirmed = when {
            securityHasDividend -> false
            resolvedSecurity?.hasDividendStatus == true -> resolvedSecurity?.isNoDividendConfirmed == true
            else -> holding.isNoDividendConfirmed
        }
        val currentDps = com.kurogane.dividend.model.AnnualDividendResolver.publishedAnnual(financialData[holding.code])
            ?: resolvedSecurity?.annualDividendPerShare
        val dps = when {
            currentDps != null && currentDps > 0 -> currentDps
            noDividendConfirmed -> 0.0
            currentDps != null -> currentDps
            financialData[holding.code]?.dividendHistoryBasis == "calendar_year_observed_distributions" -> 0.0
            lookupFinished && lookupError == null && resolvedSecurity?.listingStatus != "inactive" && !com.kurogane.dividend.data.isIdentityQuarantined(resolvedSecurity?.identityStatus) -> 0.0
            else -> holding.dps
        }
        val calculatedYield = com.kurogane.dividend.model.PortfolioMath.yieldPercent(dps, price)
        val irbankYieldDps = resolvedSecurity?.annualDividendPerShare
        val yfinanceYieldRate = resolvedSecurity?.marketYieldRate?.takeIf {
            resolvedSecurity?.marketYieldSource == "yfinance_reported_dividendYield" && it.isFinite() && it in 0.0..100.0
        }
        val irbankYieldRate = resolvedSecurity?.marketYieldRate?.takeIf {
            resolvedSecurity?.marketYieldSource != "yfinance_reported_dividendYield" && dps == irbankYieldDps
        }
        val displayYield = yfinanceYieldRate ?: irbankYieldRate ?: calculatedYield
        val marketDailyChange = displayedQuote?.movement()
        val resolved = holding.copy(price = price, dps = dps, yieldRate = displayYield,
            dailyChange = if (japanese) marketDailyChange ?: "—" else holding.dailyChange.takeIf { it.isNotBlank() } ?: "—",
            isPositive = if (japanese) displayedQuote?.isPositive ?: true else holding.isPositive,
            isNoDividendConfirmed = noDividendConfirmed,
            irbankYieldRate = irbankYieldRate,
            irbankYieldDps = irbankYieldDps,
            yfinanceYieldRate = yfinanceYieldRate,
            yoc = com.kurogane.dividend.model.PortfolioMath.yieldPercent(dps, holding.acqPrice),
            usdJpyRate = exchangeRate?.usdJpy, usWithholdingEnabled = usTaxDeduction)
        val holdingProduct = normalizeJapaneseSecurityCode(holding.code)
        val holdingIsJreit = isJreitProduct(holding.category, securityCategories[holdingProduct],
            JpxFundMarketMaster.market(context, holdingProduct))
        val forecast = remember(holding.code, holdingIsJreit, noDividendConfirmed, currentDps, dividendEventRevision, financialData[holding.code]) {
            com.kurogane.dividend.model.AnnualDividendResolver.forecast(
                holding.category, financialData[holding.code], viewModel.dividendEventsFor(holding.code),
                viewModel.upcomingDividendEventFor(holding.code), isJreit = holdingIsJreit && !noDividendConfirmed,
                hasPublishedDividend = noDividendConfirmed || dps > 0.0
            )
        }
        com.kurogane.dividend.model.AnnualDividendResolver.applyForecast(resolved, forecast)
    }
    if (currentHolding == null) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (!lookupFinished) CircularProgressIndicator() else {
                Text(stringResource(R.string.stock_lookup_failed), color = OnSurface)
                if (lookupError != null) StatusMessage(lookupError!!,
                    actionLabel = resources.getString(R.string.retry), onAction = { lookupRetry++ })
                else TextButton(onClick = { lookupRetry++ }) { Text(stringResource(R.string.retry)) }
                TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            }
        }
        return
    }

    val currentDpsUnavailable = !currentHolding.isNoDividendConfirmed && currentHolding.dps <= 0.0
    val productCode = normalizeJapaneseSecurityCode(currentHolding.code)
    LaunchedEffect(currentHolding.category, productCode) {
        if (currentHolding.category == com.kurogane.dividend.model.Category.JAPAN) {
            viewModel.refreshDetailSecurityCategory(productCode)
        }
    }
    val productCategory = securityCategories[productCode]
    val fundMarket = remember(context, productCode) { JpxFundMarketMaster.market(context, productCode) }
    val isJreit = isJreitProduct(currentHolding.category, productCategory, fundMarket)
    val productCategoryUnknown = currentHolding.category == com.kurogane.dividend.model.Category.JAPAN &&
        !isJreit && fundMarket != "infrastructure" &&
        ((Tse33IndustryMaster.defaultClimate(currentHolding.sector) == null && productCategory == null) ||
            (productCategory == "013" && fundMarket == null))

    var showDeleteHoldingConfirmation by remember(currentHolding.id) { mutableStateOf(false) }
    val isOwnedHolding = holdings.any { it.id == currentHolding.id }
    val isBookmarked = watchlist.any { it.code.equals(currentHolding.code, true) }
    val stockBenefits = shareholderBenefits[currentHolding.code].orEmpty()
    val defaultClimate = remember(currentHolding.sector) { Tse33IndustryMaster.defaultClimate(currentHolding.sector) }
    val selectedClimate = stockClimateOverrides[currentHolding.code] ?: defaultClimate
    val hasClimateOverride = stockClimateOverrides[currentHolding.code]?.let { it != defaultClimate } == true
    var climateMenuExpanded by remember(currentHolding.code) { mutableStateOf(false) }
    var climateSelectorWidthPx by remember(currentHolding.code) { mutableIntStateOf(0) }
    var showClimateInfo by remember(currentHolding.code) { mutableStateOf(false) }
    var showDoeInfo by remember(currentHolding.code) { mutableStateOf(false) }
    var showNetDeRatioInfo by remember(currentHolding.code) { mutableStateOf(false) }
    val density = LocalDensity.current
    var editingBenefitIndex by rememberSaveable(currentHolding.code) { mutableIntStateOf(-1) }
    var newBenefitName by rememberSaveable(currentHolding.code) { mutableStateOf("") }
    var newBenefitValue by rememberSaveable(currentHolding.code) { mutableStateOf("") }

    // Start the diagnosis details on health; retain the user's selection while this screen is saved.
    var selectedStatusTab by rememberSaveable(stockCode) { mutableStateOf("health") }
    var simAddedSharesInput by rememberSaveable(stockCode) { mutableStateOf("100") }
    var showBuyUpSimulator by rememberSaveable(stockCode) { mutableStateOf(false) }
    val notificationSettings by viewModel.notificationSettings.collectAsStateWithLifecycle()
    val notificationAccess = com.kurogane.dividend.ui.components.rememberNotificationAccess {
        viewModel.setNotificationEnabled(com.kurogane.dividend.notifications.NotificationKind.DIVIDEND, true)
    }
    val isAlertOn = notificationSettings.dividendEnabled

    val currentPrice = currentHolding.price
    val dps = currentHolding.dps
    val financial = financialData[currentHolding.code]
    val fiscalMonth = financial?.period?.substringAfterLast('/')?.toIntOrNull()?.takeIf { it in 1..12 }
    var currentCalendarDate by remember { mutableStateOf(calendarNow()) }
    val currentCalendarProvider by rememberUpdatedState(calendarNow)
    val detailLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(detailLifecycle) {
        detailLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Resume immediately re-evaluates the JST day after long inactivity;
            // stable same-day state does not restart data effects or issue requests.
            while (isActive) {
                currentCalendarDate = currentCalendarProvider()
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    val currentCalendarYear = currentCalendarDate.year
    val dividendEventYears = (currentCalendarYear - 7..currentCalendarYear).toList()
    val useJreitCalendarHistory = com.kurogane.dividend.model.AnnualDividendResolver.useJreitCalendarHistory(isJreit, financial)
    val calendarAmountsVerified = financial?.dividendShareBasisStatus != "unverified_incomplete_corporate_action_history"
    val chartDividendEvents = remember(currentHolding.code, dividendEventRevision, calendarAmountsVerified) {
        // Keep the actual cache intact, but never sum unconfirmed share-basis values.
        if (calendarAmountsVerified) viewModel.dividendEventsFor(currentHolding.code) else emptyList()
    }
    var dividendEventsLoading by remember(currentHolding.code) { mutableStateOf(true) }
    var dividendEventsLoadFailed by remember(currentHolding.code) { mutableStateOf(false) }
    LaunchedEffect(currentHolding.category, currentHolding.code, dividendEventYears, currentCalendarDate) {
        dividendEventsLoading = true
        dividendEventsLoadFailed = false
        val loaded = com.kurogane.dividend.data.runCatchingCancellable {
            viewModel.refreshDividendMonthsForSecurity(
                currentHolding.category,
                currentHolding.code,
                dividendEventYears
            )
        }.getOrDefault(false)
        dividendEventsLoading = false
        dividendEventsLoadFailed = !loaded
    }
    val chartUpcomingDividend = remember(currentHolding.code, dividendEventRevision) {
        viewModel.upcomingDividendEventFor(currentHolding.code)
    }
    val useFiscalChart = currentHolding.category == com.kurogane.dividend.model.Category.JAPAN && !useJreitCalendarHistory
    val futureEventYear = com.kurogane.dividend.model.AnnualDividendResolver.futureEventChartYear(
        chartUpcomingDividend, currentCalendarDate, fiscalMonth, useFiscalChart
    )
    val chartForecastYear = financial?.forecastFiscalYear?.takeIf {
        useFiscalChart && !isJreit && financial.forecastAnnualDividend != null && it >= currentCalendarYear
    } ?: futureEventYear ?: currentCalendarYear
    val dividendHistoryYears = (chartForecastYear - 7..chartForecastYear).toList()
    var manualDividendYear by rememberSaveable(currentHolding.code) { mutableStateOf<Int?>(null) }
    val selectedDividendYear = com.kurogane.dividend.model.selectedHistoryYear(
        manualDividendYear, dividendHistoryYears, currentCalendarYear
    )
    LaunchedEffect(dividendHistoryYears) {
        if (manualDividendYear?.let { it !in dividendHistoryYears } == true) manualDividendYear = null
    }
    val selectedYearMonthlyDividends = remember(selectedDividendYear, chartDividendEvents) {
        selectedDividendYear?.let { year ->
            chartDividendEvents.filter { it.date.year == year }
                .groupBy { it.date.monthValue }.toSortedMap()
                .map { (month, events) -> month to events.sumOf { it.amountPerShare } }
        }
    }
    val currentYearForecastDps = com.kurogane.dividend.model.AnnualDividendResolver.eventForecast(
        chartDividendEvents, chartUpcomingDividend, currentCalendarDate
    )
    val normalizedDividendCode = currentHolding.code.trim().uppercase(Locale.ROOT).removeSuffix(".T")
    val savedDividendOverrides = dividendHistoryOverrides[normalizedDividendCode].orEmpty().associateBy { it.year }
    val issuerFiscalDividendsByYear = com.kurogane.dividend.model.AnnualDividendResolver.issuerFiscalHistory(financial)
    val sourceDividendsByYear = if (useFiscalChart || financial?.issuerDividends.orEmpty().isNotEmpty()) issuerFiscalDividendsByYear
        else financial?.dividends.orEmpty().associate { it.year to it.dps }
    val requestedYearEnds = dividendHistoryYears.filter { it < chartForecastYear }.map { "$it-12" }
    val publishedSession = publishedQuotes[normalizeJapaneseSecurityCode(currentHolding.code)]?.date
    fun cachedYearEnds() = viewModel.cachedMonthlyPriceHistory(listOf(normalizedDividendCode), requestedYearEnds)
        .firstOrNull()?.prices.orEmpty().associate { it.month.take(4).toInt() to it.close }
    var yearEndPrices by remember(currentHolding.code, requestedYearEnds) { mutableStateOf(cachedYearEnds()) }
    LaunchedEffect(currentHolding.code, requestedYearEnds, currentCalendarDate, publishedSession) {
        yearEndPrices = com.kurogane.dividend.data.runCatchingCancellable {
            viewModel.loadMonthlyPriceHistory(listOf(normalizedDividendCode), requestedYearEnds)
                .firstOrNull()?.prices.orEmpty().associate { price -> price.month.take(4).toInt() to price.close }
        }.getOrElse { cachedYearEnds() }
    }
    // Keep observed amounts separate from issuer results and from editable values.
    val observedFiscalTotals = dividendHistoryYears.mapNotNull { year ->
        if (!useFiscalChart || isJreit || sourceDividendsByYear.containsKey(year)) return@mapNotNull null
        com.kurogane.dividend.model.AnnualDividendResolver.completedFiscalEventReference(
            financial, year, chartDividendEvents, currentCalendarDate
        )?.let { year to it }
    }.toMap()
    val defaultDividendPeriods = dividendHistoryYears.map { year ->
        val forecast = if (year == chartForecastYear && !sourceDividendsByYear.containsKey(year)) {
            val sameCalendarYear = financial?.issuerIsInvestmentFund != true ||
                financial?.forecastFirstPeriodEnd?.year == financial?.forecastPeriodEnd?.year
            val issuerForecast = if (sameCalendarYear && !useJreitCalendarHistory)
                com.kurogane.dividend.model.AnnualDividendResolver.issuerFiscalForecast(financial, year, currentCalendarDate)
                else null
            issuerForecast ?: (if (isJreit && !currentHolding.isNoDividendConfirmed)
                com.kurogane.dividend.model.AnnualDividendResolver.jreitAnnualChartReference(financial, currentCalendarDate)
                else null) ?: (if (useFiscalChart && !isJreit && !currentHolding.isNoDividendConfirmed)
                financial?.annualReference?.takeIf { year > (financial.referenceFiscalYear ?: 0) }
                else null) ?: currentYearForecastDps.takeIf {
                    !useFiscalChart &&
                    (currentHolding.category == com.kurogane.dividend.model.Category.US || financial?.issuerIsKnownEquity == true) && year == currentCalendarYear
                }
        } else null
        val isForecast = forecast != null
        val confirmedNoDividend = 0.0.takeIf {
            year == currentCalendarYear && useFiscalChart && !isJreit &&
                currentHolding.isNoDividendConfirmed && financial?.forecastAnnualDividend?.let { it > 0.0 } != true
        }
        val completedJreitEvents = if (useJreitCalendarHistory)
            com.kurogane.dividend.model.AnnualDividendResolver.jreitCompletedCalendarEvents(year, chartDividendEvents, chartUpcomingDividend, currentCalendarDate)
            else null
        val observedCurrentYear = chartDividendEvents.filter {
            it.date.year == year && !it.date.isAfter(currentCalendarDate)
        }.takeIf { !useFiscalChart && !useJreitCalendarHistory && year == currentCalendarYear && financial?.issuerDividends.orEmpty().isEmpty() && it.isNotEmpty() }
            ?.sumOf { it.amountPerShare }
        val annualDividend = forecast ?: sourceDividendsByYear[year] ?: completedJreitEvents ?: observedCurrentYear ?: confirmedNoDividend
        StockDetailDividendPeriod(
            year,
            if (isForecast) null else yearEndPrices[year],
            annualDividend,
            isForecast
        )
    }
    val dividendPeriods = defaultDividendPeriods.map { period ->
        val override = savedDividendOverrides[period.year]
        period.copy(
            stockPrice = if (override?.hasStockPriceOverride == true) override.stockPrice else period.stockPrice,
            annualDividend = if (override?.hasAnnualDividendOverride == true) override.annualDividend else period.annualDividend
        )
    }
    var showDividendHistoryEditor by rememberSaveable(currentHolding.code) { mutableStateOf(false) }
    var dividendHistoryDraft by remember(currentHolding.code) { mutableStateOf(emptyList<DividendHistoryEditDraft>()) }
    var dividendHistoryEditorDefaults by remember(currentHolding.code) { mutableStateOf(emptyList<StockDetailDividendPeriod>()) }
    var shareSplitHistory by remember(currentHolding.code) {
        mutableStateOf<com.kurogane.dividend.data.CloudflareShareSplitHistory?>(null)
    }
    var shareSplitHistoryLoading by remember(currentHolding.code) { mutableStateOf(false) }
    var shareSplitHistoryError by remember(currentHolding.code) { mutableStateOf<String?>(null) }
    var shareSplitHistoryRetry by remember(currentHolding.code) { mutableIntStateOf(0) }
    var handledShareSplitHistoryRetry by remember(currentHolding.code) { mutableIntStateOf(0) }
    LaunchedEffect(showDividendHistoryEditor, currentHolding.code, shareSplitHistoryRetry) {
        if (!showDividendHistoryEditor) return@LaunchedEffect
        val explicitlyRetried = shareSplitHistoryRetry != handledShareSplitHistoryRetry
        handledShareSplitHistoryRetry = shareSplitHistoryRetry
        shareSplitHistoryLoading = true
        shareSplitHistoryError = null
        try {
            val result = com.kurogane.dividend.data.runCatchingCancellable {
                viewModel.loadShareSplitHistory(
                    normalizedDividendCode,
                    java.time.LocalDate.of(dividendHistoryYears.first(), 1, 1),
                    java.time.LocalDate.of(dividendHistoryYears.last(), 12, 31),
                    force = explicitlyRetried
                )
            }
            shareSplitHistory = result.getOrNull() ?: shareSplitHistory
            shareSplitHistoryError = result.exceptionOrNull()?.let { error ->
                android.util.Log.w("CloudflareMarket", "Split history display failed (${error.javaClass.simpleName})")
                networkErrorMessage(resources, error)
            }
        } finally { shareSplitHistoryLoading = false }
    }
    val isCalendarYearDividendHistory = financial?.dividendHistoryBasis == "calendar_year_observed_distributions"
    val dividendShareBasisUnverified = financial?.dividendShareBasisStatus == "unverified_incomplete_corporate_action_history"
        || financial?.issuerDividendShareBasisStatus in setOf("unverified_incomplete_corporate_action_history",
            "partially_verified_from_issuer_actions")
    val baseProfile = financial?.profile ?: com.kurogane.dividend.model.StockFinancialProfile()
    var financialError by remember(currentHolding.code) { mutableStateOf(false) }
    var financialLoading by remember(currentHolding.code) { mutableStateOf(currentHolding.category == com.kurogane.dividend.model.Category.JAPAN) }
    var financialFailure by remember(currentHolding.code) { mutableStateOf<String?>(null) }
    var financialRetry by remember(currentHolding.code) { mutableIntStateOf(0) }
    var handledFinancialRetry by remember(currentHolding.code) { mutableIntStateOf(0) }
    LaunchedEffect(currentHolding.code, financialRetry, currentCalendarDate) {
        if (currentHolding.category != com.kurogane.dividend.model.Category.JAPAN) return@LaunchedEffect
        val explicitlyRetried = financialRetry != handledFinancialRetry
        handledFinancialRetry = financialRetry
        financialLoading = true
        financialError = false
        financialFailure = null
        try {
            val result = com.kurogane.dividend.data.runCatchingCancellable {
                viewModel.fetchFinancialData(currentHolding.code, force = explicitlyRetried)
            }
            financialError = result.isFailure
            financialFailure = result.exceptionOrNull()?.let { networkErrorMessage(resources, it) }
        } finally { financialLoading = false }
    }
    val dividendChartLoading = financialLoading && financial == null && dividendPeriods.none { it.annualDividend != null }
    val backendAnalysisValues = stockAnalysisData[currentHolding.code.uppercase(Locale.ROOT).removeSuffix(".T")]?.values
    LaunchedEffect(currentHolding.code, currentCalendarDate) { viewModel.fetchStockAnalysis(currentHolding.code) }
    val mergedAnalysisValues = remember(backendAnalysisValues, financial) {
        buildMap {
            backendAnalysisValues.orEmpty().forEach { (key, value) ->
                value?.takeIf { it.isFinite() }?.let { put(key, it) }
            }
            financial?.values.orEmpty().forEach { (key, value) ->
                value?.takeIf { it.isFinite() }?.let { put(key, it) }
            }
        }
    }
    val reportedPer = mergedAnalysisValues["per"]
    val reportedPbr = mergedAnalysisValues["pbr"]
    val valuationPer = reportedPer
        ?: (currentHolding.price / baseProfile.eps).takeIf { baseProfile.eps.isFinite() && baseProfile.eps > 0 && currentHolding.price > 0 }
    val valuationPbr = reportedPbr
        ?: (currentHolding.price / baseProfile.bps).takeIf { baseProfile.bps.isFinite() && baseProfile.bps > 0 && currentHolding.price > 0 }
    val detailAnalysisValues = remember(mergedAnalysisValues, valuationPer, valuationPbr) {
        buildMap {
            putAll(mergedAnalysisValues)
            valuationPer?.takeIf { it.isFinite() }?.let { put("per", it) }
            valuationPbr?.takeIf { it.isFinite() }?.let { put("pbr", it) }
        }
    }
    val healthValues = remember(mergedAnalysisValues) {
        mergedAnalysisValues.filterKeys {
            it in setOf("payout_ratio", "equity_ratio", "operating_margin", "fcf_margin", "dividend_growth_years")
        }
    }
    val forecastHealthPayoutRatio = financial?.forecastPayoutRatio?.takeIf { it.isFinite() }
    val actualHealthPayoutRatio = healthValues["payout_ratio"]?.takeIf { it.isFinite() }
    val healthCardPayoutRatio = forecastHealthPayoutRatio ?: actualHealthPayoutRatio
    val healthCardPayoutIsForecast = forecastHealthPayoutRatio != null
    val healthCardPayoutIsActual = !healthCardPayoutIsForecast && actualHealthPayoutRatio != null
    val jreitExplanations = remember(detailAnalysisValues) { JreitDetailAnalysis.explanations(detailAnalysisValues) }
    val analysisContext = financial?.analysisContext ?: com.kurogane.dividend.model.StockAnalysisContext()
    val analysisNarrative = remember(detailAnalysisValues, analysisContext) {
        StockAnalysisNarrativeGenerator.generateDetailed(detailAnalysisValues, analysisContext)
    }
    val healthNarrative = remember(healthValues) { StockAnalysisNarrativeGenerator.generate(healthValues) }
    val positionNarrative = remember(detailAnalysisValues, analysisContext) {
        StockAnalysisNarrativeGenerator.generatePositionDetailed(detailAnalysisValues, analysisContext)
    }
    val healthPositionNarrative = remember(healthValues, analysisContext) {
        StockAnalysisNarrativeGenerator.generatePositionDetailed(healthValues, analysisContext)
    }
    val valuationValues = remember(detailAnalysisValues) {
        detailAnalysisValues.filterKeys { it == "per" || it == "pbr" }
    }
    val reportedOperatingMargin = mergedAnalysisValues["operating_margin"]
    val valuationNarrative = remember(valuationValues) { StockAnalysisNarrativeGenerator.generate(valuationValues) }
    val missingValuationLabels = valuationNarrative.missingLabels.filter { it == "PER" || it == "PBR" }
    val profile = baseProfile.copy(
        payoutRatio = healthValues["payout_ratio"]?.takeIf { it.isFinite() } ?: baseProfile.payoutRatio,
        perEvaluation = "取得値を優先／未取得時は決算EPSから計算",
        pbrEvaluation = "取得値を優先／未取得時は決算BPSから計算",
        operatingMargin = reportedOperatingMargin ?: baseProfile.operatingMargin,
        equityRatio = healthValues["equity_ratio"] ?: baseProfile.equityRatio,
        fcfMargin = healthValues["fcf_margin"] ?: baseProfile.fcfMargin,
        fcfStatus = when {
            baseProfile.fcfStatus != "未取得" -> baseProfile.fcfStatus
            healthValues["fcf_margin"]?.let { it >= 0.0 } == true -> "フリーキャッシュフロー黒字"
            healthValues["fcf_margin"]?.let { it < 0.0 } == true -> "フリーキャッシュフロー赤字"
            else -> baseProfile.fcfStatus
        },
        consecutiveYears = baseProfile.consecutiveYears.takeIf { it >= 0 }
            ?: healthValues["dividend_growth_years"]?.takeIf { it >= 0.0 }?.toInt() ?: -1,
        healthGrade = healthNarrative.grade ?: "未判定", healthScore = healthNarrative.score ?: -1,
        healthEvaluation = healthNarrative.title, healthDiagnosisComment = healthNarrative.findings.joinToString(" ") { it.text }.ifBlank { "財務指標のデータが未取得のため、解説を表示できません。" },
        valuationScore = valuationNarrative.score ?: -1,
        buySignalTitle = valuationNarrative.title,
        buySignalComment = valuationNarrative.findings.joinToString(" ") { it.text }.ifBlank { "PER・PBRが未取得のため、株価指標の解説を表示できません。" }
    )
    val healthMetricLabels = listOf(
        "payout_ratio" to "配当性向",
        "equity_ratio" to "自己資本比率",
        "operating_margin" to "営業利益率",
        "fcf_margin" to "フリーキャッシュフロー余力",
        "dividend_growth_years" to "連続増配年数"
    )
    val healthFindingsByKey = healthPositionNarrative.findings.associateBy { it.key }
    val healthPositionItems = healthMetricLabels.mapNotNull { (key, label) ->
        healthFindingsByKey[key]?.toStockAnalysisPositionItem()
            ?: label.takeIf { it in healthPositionNarrative.missingLabels }?.let {
                StockAnalysisPositionItem(
                    label = label, formattedValue = "未取得", bandLabel = "評価不可",
                    positionLabel = "データなし", score = null,
                    text = StockEvaluationPositionComment.unavailable("${label}の値が未取得のため、評価基準内の位置は判定できません。")
                )
            }
    }
    val liveYield = currentHolding.liveYield
    val liveYoc = if (currentHolding.acqPrice > 0) (dps / currentHolding.acqPrice) * 100.0 else liveYield
    val topCardForecastDps = com.kurogane.dividend.model.AnnualDividendResolver.forecast(
        currentHolding.category, financial, chartDividendEvents, chartUpcomingDividend, currentCalendarDate,
        isJreit = isJreit && !currentHolding.isNoDividendConfirmed,
        hasPublishedDividend = !currentDpsUnavailable
    )
    val topCardDps = topCardForecastDps ?: dps
    val topCardDpsUnavailable = currentDpsUnavailable && topCardForecastDps == null
    val topCardNoDividendConfirmed = topCardForecastDps?.let { it == 0.0 }
        ?: currentHolding.isNoDividendConfirmed
    val topCardYield = topCardForecastDps?.let {
        com.kurogane.dividend.model.PortfolioMath.yieldPercent(it, currentPrice)
    } ?: liveYield
    val topCardYieldUnavailable = (topCardDpsUnavailable && resolvedSecurity?.marketYieldRate == null) ||
        (topCardForecastDps != null && currentPrice <= 0.0)
    val topCardYoc = topCardForecastDps?.let { forecastDps ->
        if (currentHolding.acqPrice > 0) {
            com.kurogane.dividend.model.PortfolioMath.yieldPercent(forecastDps, currentHolding.acqPrice)
        } else topCardYield
    } ?: liveYoc

    val buySignalPositionItems = buildList {
        val hasYieldHistory = profile.yieldRangeMin.isFinite() &&
            profile.yieldRangeAvg.isFinite() && profile.yieldRangeMax.isFinite()
        val currentYieldText = com.kurogane.dividend.model.formatDividendYieldDisplay(
            topCardYield, topCardNoDividendConfirmed
        )
        add(
            when {
                topCardYieldUnavailable -> StockAnalysisPositionItem(
                    label = "配当利回り", formattedValue = "未取得", bandLabel = "比較不可",
                    positionLabel = "評価基準なし", score = null,
                    text = StockEvaluationPositionComment.unavailable("DPSが未取得で、現在利回りと評価基準内の位置は算出できません。")
                )
                !hasYieldHistory -> StockAnalysisPositionItem(
                    label = "配当利回り", formattedValue = currentYieldText, bandLabel = "過去実績未取得",
                    positionLabel = "比較基準なし", score = null,
                    text = StockEvaluationPositionComment.yield(
                        topCardYield, Double.NaN, Double.NaN, Double.NaN
                    )
                )
                else -> {
                    val yield = topCardYield
                    val band = when {
                        yield < profile.yieldRangeMin -> "過去最低未満"
                        yield > profile.yieldRangeMax -> "過去最高超"
                        yield < profile.yieldRangeAvg -> "過去平均未満"
                        else -> "過去平均以上"
                    }
                    val position = when {
                        yield < profile.yieldRangeMin -> "基準未満"
                        yield > profile.yieldRangeMax -> "基準超過"
                        yield < profile.yieldRangeAvg -> positionWithinBand(yield, profile.yieldRangeMin, profile.yieldRangeAvg)
                        else -> positionWithinBand(yield, profile.yieldRangeAvg, profile.yieldRangeMax)
                    }
                    StockAnalysisPositionItem(
                        label = "配当利回り", formattedValue = currentYieldText, bandLabel = band,
                        positionLabel = position,
                        score = when (band) {
                            "過去平均以上" -> 85
                            "過去平均未満" -> 60
                            else -> 40
                        },
                        text = StockEvaluationPositionComment.yield(
                            yield,
                            profile.yieldRangeMin,
                            profile.yieldRangeAvg,
                            profile.yieldRangeMax
                        )
                    )
                }
            }
        )
        positionNarrative.findings.filter { it.key == "per" || it.key == "pbr" }.forEach { finding ->
            add(finding.toStockAnalysisPositionItem())
        }
        missingValuationLabels.forEach { label ->
            add(
                StockAnalysisPositionItem(
                    label = label, formattedValue = "未取得", bandLabel = "評価不可",
                    positionLabel = "データなし", score = null,
                    text = StockEvaluationPositionComment.unavailable("${label}の値が未取得のため、評価基準内の位置は判定できません。")
                )
            )
        }
    }
    val growthPositionItems = buildList {
        positionNarrative.findings.firstOrNull { it.key == "dividend_growth_years" }?.let { finding ->
            add(
                finding.toStockAnalysisPositionItem()
            )
        } ?: add(
            StockAnalysisPositionItem(
                label = "連続増配年数", formattedValue = "未取得", bandLabel = "評価不可",
                positionLabel = "データなし", score = null,
                text = StockEvaluationPositionComment.unavailable("連続増配年数が未取得のため、判定帯・帯内位置・境界との差は算出できません。")

            )
        )

        if (profile.noCutYears >= 0) {
            val years = profile.noCutYears.toDouble()
            val bandIndex = listOf(1.0, 3.0, 5.0, 10.0).indexOfFirst { years <= it }.let { if (it < 0) 4 else it }
            val bandLabels = listOf("1年以内", "1年超3年以内", "3年超5年以内", "5年超10年以内", "10年超")
            val ranges = listOf(0.0 to 1.0, 1.0 to 3.0, 3.0 to 5.0, 5.0 to 10.0, 10.0 to 25.0)
            val scores = listOf(40, 55, 70, 85, 100)
            val range = ranges[bandIndex]
            val position = if (bandIndex == 4) "下側境界超" else positionWithinBand(years, range.first, range.second)
            add(
                StockAnalysisPositionItem(
                    label = "非減配年数", formattedValue = "${profile.noCutYears}年",
                    bandLabel = bandLabels[bandIndex], positionLabel = position,
                    score = scores[bandIndex],
                    text = StockEvaluationPositionComment.threshold(years, listOf(1.0, 3.0, 5.0, 10.0), "年", minimum = 0.0, key = "non_cut_years")
                )
            )
        } else {
            add(
                StockAnalysisPositionItem(
                    label = "非減配年数", formattedValue = "未取得", bandLabel = "評価不可",
                    positionLabel = "比較期間不足", score = null,
                    text = StockEvaluationPositionComment.unavailable("非減配年数の比較期間が不足しているため、判定帯・帯内位置・境界との差は算出できません。")
                )
            )
        }

        val cagrLabel = if (isCalendarYearDividendHistory) "暦年配当の年平均成長率" else "年間配当の年平均成長率"
        if (profile.growthRate.isFinite()) {
            val cagrBand = when {
                profile.growthRate > 0.0 -> "0%超・増加傾向"
                profile.growthRate < 0.0 -> "0%未満・減少傾向"
                else -> "0%・横ばい"
            }
            val cagrPosition = when {
                profile.growthRate > 0.0 -> "基準を上回る"
                profile.growthRate < 0.0 -> "基準を下回る"
                else -> "基準値"
            }
            add(
                StockAnalysisPositionItem(
                    label = cagrLabel, formattedValue = profile.growthRate.financialSignedText(1, "%"),
                    bandLabel = cagrBand, positionLabel = cagrPosition,
                    score = when { profile.growthRate > 0.0 -> 85; profile.growthRate == 0.0 -> 65; else -> 40 },
                    text = StockEvaluationPositionComment.cagr(profile.growthRate)
                )
            )
        } else {
            add(
                StockAnalysisPositionItem(
                    label = cagrLabel, formattedValue = "未取得", bandLabel = "評価不可",
                    positionLabel = "比較期間不足", score = null,
                    text = StockEvaluationPositionComment.unavailable("配当CAGRの比較期間が不足しているため、0%の判定境界に対する位置と差は算出できません。")
                )
            )
        }
    }

    val cutImpact = (currentHolding.getEffectiveAnnualDividend(taxRateMode) / 2).toLong()
    val displayCutImpact = currentHolding.getEffectiveAnnualDividend(taxRateMode) / 2.0

    // A concentration ratio is meaningful only when every included dividend can be converted to JPY.
    val portfolioDividendUnavailable = currentDpsUnavailable || holdings.any {
        it.shares > 0 && (!it.hasKnownAnnualDividend || it.getEffectiveAnnualDividendJpy(taxRateMode) == null)
    } || (currentHolding.shares > 0 && currentHolding.getEffectiveAnnualDividendJpy(taxRateMode) == null)
    val totalPortfolioDiv = holdings.sumOf { it.getEffectiveAnnualDividendJpy(taxRateMode)?.value ?: 0.0 }
    val currentStockAnnualDiv = currentHolding.getEffectiveAnnualDividendJpy(taxRateMode)?.value ?: 0.0
    val divDependency = if (totalPortfolioDiv > 0) currentStockAnnualDiv / totalPortfolioDiv * 100.0 else 0.0
    val divDependencyStr = if (portfolioDividendUnavailable) "未取得" else String.format(java.util.Locale.JAPAN, "%.1f", divDependency)

    val totalPortfolioVal = holdings.sumOf { it.totalValuation.toLong() }
    val portfolioValuationUnavailable = holdings.any { it.shares > 0 && it.valuationJpy == null }
    val sectorVal = holdings.filter { it.sector == currentHolding.sector }.sumOf { it.totalValuation.toLong() }
    val sectorDependency = if (totalPortfolioVal > 0) (sectorVal.toDouble() / totalPortfolioVal.toDouble()) * 100.0 else 0.0
    val sectorDependencyStr = String.format(java.util.Locale.JAPAN, "%.1f", sectorDependency)
    val cleanSectorName = currentHolding.sector.replace(Regex("^.*[•·]\\s*"), "")
    val sectorRiskText = if (portfolioValuationUnavailable) "評価額未取得" else if (sectorDependency > 30.0) "高集中" else if (sectorDependency > 20.0) "やや集中" else "適正分散"

    val isHighRisk = !portfolioDividendUnavailable && divDependency > 10.0
    val riskBadgeText = when {
        portfolioDividendUnavailable -> "配当データ未取得"
        divDependency > 25.0 -> "高リスク・要分散"
        divDependency > 10.0 -> "やや高め"
        else -> "適正範囲"
    }
    val cutImpactRatio = if (totalPortfolioDiv > 0) currentStockAnnualDiv / 2.0 / totalPortfolioDiv * 100.0 else 0.0
    val detailListState = rememberLazyListState()
    val riskPositionItems = buildList {
        if (!portfolioDividendUnavailable && totalPortfolioDiv > 0) {
            val band = when {
                divDependency <= 10.0 -> "適正範囲"
                divDependency <= 25.0 -> "やや高め"
                else -> "高リスク・要分散"
            }
            val position = when {
                divDependency <= 10.0 -> positionWithinBand(divDependency, 0.0, 10.0)
                divDependency <= 25.0 -> positionWithinBand(divDependency, 10.0, 25.0)
                else -> "基準超過"
            }
            add(
                StockAnalysisPositionItem(
                    label = "銘柄配当依存度", formattedValue = "$divDependencyStr%", bandLabel = band,
                    positionLabel = position,
                    score = when { divDependency <= 10.0 -> 85; divDependency <= 25.0 -> 55; else -> 35 },
                    text = StockEvaluationPositionComment.threshold(divDependency, listOf(10.0, 25.0), "%", minimum = 0.0, key = "dividend_dependency")
                )
            )
        } else {
            add(
                StockAnalysisPositionItem(
                    label = "銘柄配当依存度", formattedValue = "算出不可", bandLabel = "評価不可",
                    positionLabel = "分母またはDPSなし", score = null,
                    text = StockEvaluationPositionComment.unavailable("DPSまたは保有全体の年間配当が不足し、評価基準内の位置を算出できません。")
                )
            )
        }

        if (!portfolioDividendUnavailable && totalPortfolioDiv > 0) {
            val impactBand = when {
                cutImpactRatio <= 5.0 -> "小さめ"
                cutImpactRatio <= 12.5 -> "中程度"
                else -> "大きめ"
            }
            val impactPosition = when {
                cutImpactRatio <= 5.0 -> positionWithinBand(cutImpactRatio, 0.0, 5.0)
                cutImpactRatio <= 12.5 -> positionWithinBand(cutImpactRatio, 5.0, 12.5)
                else -> "基準超過"
            }
            add(
                StockAnalysisPositionItem(
                    label = "配当半減時の影響比率",
                    formattedValue = "${String.format(Locale.JAPAN, "%.1f", cutImpactRatio)}%",
                    bandLabel = impactBand,
                    positionLabel = impactPosition,
                    score = when { cutImpactRatio <= 5.0 -> 85; cutImpactRatio <= 12.5 -> 55; else -> 35 },
                    text = StockEvaluationPositionComment.threshold(cutImpactRatio, listOf(5.0, 12.5), "%", minimum = 0.0, key = "half_dividend_impact")
                )
            )
        } else {
            add(
                StockAnalysisPositionItem(
                    label = "配当半減時の影響比率", formattedValue = "算出不可", bandLabel = "評価不可",
                    positionLabel = "分母またはDPSなし", score = null,
                    text = StockEvaluationPositionComment.unavailable("DPSまたは保有全体の年間配当が不足し、影響比率の評価基準内の位置を算出できません。")
                )
            )
        }

        if (totalPortfolioVal > 0 && !portfolioValuationUnavailable) {
            val band = when {
                sectorDependency <= 20.0 -> "適正分散"
                sectorDependency <= 30.0 -> "やや集中"
                else -> "高集中"
            }
            val position = when {
                sectorDependency <= 20.0 -> positionWithinBand(sectorDependency, 0.0, 20.0)
                sectorDependency <= 30.0 -> positionWithinBand(sectorDependency, 20.0, 30.0)
                else -> "基準超過"
            }
            add(
                StockAnalysisPositionItem(
                    label = "セクター集中度", formattedValue = "$sectorDependencyStr%",
                    bandLabel = band, positionLabel = position,
                    score = when { sectorDependency <= 20.0 -> 85; sectorDependency <= 30.0 -> 55; else -> 35 },
                    text = StockEvaluationPositionComment.threshold(sectorDependency, listOf(20.0, 30.0), "%", minimum = 0.0, key = "sector_concentration")
                )
            )
        } else {
            add(
                StockAnalysisPositionItem(
                    label = "セクター集中度", formattedValue = "算出不可", bandLabel = "評価不可",
                    positionLabel = "分母なし", score = null,
                    text = StockEvaluationPositionComment.unavailable("保有資産の評価額合計が不足し、セクター集中度の位置は判定できません。")
                )
            )
        }
    }
    val growthStatusBadge = when {
        profile.consecutiveYears > 0 -> resources.getString(R.string.stock_detail_label_34, "${profile.consecutiveYears}期")
        profile.consecutiveYears == 0 -> resources.getString(R.string.stock_detail_label_32)
        else -> resources.getString(R.string.stock_detail_label_33)
    }
    val growthDiagnosisTitle = if (profile.consecutiveYears > 0) {
        resources.getString(R.string.stock_detail_label_35, "${profile.consecutiveYears}期")
    } else {
        resources.getString(R.string.stock_detail_label_36)
    }

    Scaffold(
        snackbarHost = { DiviewSnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = BackgroundDark
    ) { innerPadding ->
        LazyColumn(
            state = detailListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (currentHolding.category == com.kurogane.dividend.model.Category.JAPAN) item {
                when {
                    financialLoading -> StatusMessage(resources.getString(R.string.data_loading))
                    financialError -> StatusMessage(financialFailure ?: resources.getString(R.string.financial_update_failed),
                        color = ErrorRed, actionLabel = resources.getString(R.string.retry), onAction = { financialRetry++ })
                    financial == null -> StatusMessage(resources.getString(R.string.financial_empty),
                        actionLabel = resources.getString(R.string.retry), onAction = { financialRetry++ })
                }
                if (financial?.issuerDividends.orEmpty().groupBy { it.fiscalYear }.any { it.value.size > 1 }) {
                    StatusMessage("同一年に複数の決算期がある配当実績は、年単位のグラフでは未取得として表示します。")
                }
            }
            // 1. Hero Stock Header Card
            item {
                StockDetailHeader(
                    currentHolding = currentHolding,
                    isOwnedHolding = isOwnedHolding,
                    isBookmarked = isBookmarked,
                    fiscalMonth = fiscalMonth,
                    hasAnnualReference = financial?.annualReference != null,
                    topCardForecastDps = topCardForecastDps,
                    topCardDps = topCardDps,
                    topCardDpsUnavailable = topCardDpsUnavailable,
                    topCardNoDividendConfirmed = topCardNoDividendConfirmed,
                    topCardYield = topCardYield,
                    topCardYieldUnavailable = topCardYieldUnavailable,
                    topCardYoc = topCardYoc,
                    onOpenAddHolding = onOpenAddHolding,
                    onToggleBookmark = {
                        if (isBookmarked) viewModel.removeWatchlistStock(currentHolding.code)
                        else viewModel.addHoldingToWatchlist(currentHolding)
                        showWatchlistSnackbar(if (isBookmarked) "Watchlistから解除しました" else "Watchlistに登録しました")
                    }
                )
            }

            if (currentHolding.category == com.kurogane.dividend.model.Category.JAPAN && resolvedSecurity != null) item {
                val security = resolvedSecurity
                val checkedAt = security?.listingCheckedAt?.take(10)
                val status = when (security?.listingStatus) {
                    "inactive" -> "取得元の銘柄一覧からは外れています（上場廃止は未確認）"
                    "unknown" -> "銘柄の掲載状態は未確認です"
                    else -> null
                }
                if (com.kurogane.dividend.data.isIdentityQuarantined(security?.identityStatus)) {
                    StatusMessage("銘柄コードの識別情報が変更された可能性があります。保有・取引履歴と手動データを保持し、新しい市場データとの結合を停止しています。要確認。")
                }
                status?.let { StatusMessage(if (checkedAt != null) "$it　確認日: $checkedAt" else it) }
                if (security?.quoteStatus == "unavailable") {
                    val lastQuoteDate = publishedQuotes[normalizedSecurityCode]?.date?.toString()
                    StatusMessage("最新の終値は未取得です。表示価格がある場合は保存済みの過去の価格です。" +
                        (lastQuoteDate?.let { " 最終確認日: $it" } ?: ""))
                } else {
                    security?.marketPriceDate?.let { StatusMessage("終値の基準日: $it") }
                }
            }

            // 2. 1株配当金の推移 (最大8期) Bar Chart Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderColor)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.BarChart, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.stock_detail_text_8), fontWeight = FontWeight.Bold, color = OnSurface, fontSize = AppTextSize.body)
                                IconButton(
                                    onClick = {
                                        dividendHistoryEditorDefaults = defaultDividendPeriods
                                        dividendHistoryDraft = dividendPeriods.map { period ->
                                            val defaults = defaultDividendPeriods.firstOrNull { it.year == period.year }
                                            DividendHistoryEditDraft(
                                                year = period.year,
                                                stockPriceInput = period.stockPrice.toEditableStockPrice(currentHolding.code),
                                                annualDividendInput = period.annualDividend.toEditableAmount(),
                                                defaultStockPrice = defaults?.stockPrice,
                                                defaultAnnualDividend = defaults?.annualDividend
                                            )
                                        }
                                        showDividendHistoryEditor = true
                                    },
                                    modifier = Modifier.size(32.dp),
                                    enabled = !dividendChartLoading
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "配当金の推移を編集",
                                        tint = PrimaryEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            if (dividendChartLoading) {
                                Box(Modifier.width(60.dp).height(20.dp).clip(CircleShape).background(BorderColor.copy(alpha = 0.55f)))
                            } else Surface(shape = CircleShape, color = PrimaryEmerald.copy(alpha = 0.15f)) {
                                Text(if (profile.consecutiveYears > 0) stringResource(R.string.stock_detail_label_3) else stringResource(R.string.stock_detail_label_4), modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            }
                        }

                        if (financial?.annualReference != null && !isJreit) {
                            val target = financial.annualTargetMinimum?.let {
                                "　年間目標 " + com.kurogane.dividend.model.formatFinancialAmountDisplay(it) + "円以上"
                            }.orEmpty()
                            Text("年間予想未確認　${financial.referenceFiscalYear}期実績を参考表示$target",
                                color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }
                        if (financial?.adjustedYears?.isNotEmpty() == true) {
                            Text("分割・併合を反映した現在の1株あたりの金額です。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }
                        if (dividendShareBasisUnverified) {
                            Text(
                                "株式分割・併合履歴が不完全なため、過去の1株配当額の基準は未確認です。",
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // 4 Bars Container
                        val chartFontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                        val chartHeight = (132f + 80f * (chartFontScale - 1f).coerceAtLeast(0f)).dp
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = BackgroundDark,
                            border = BorderStroke(1.dp, BorderColor),
                            modifier = Modifier.fillMaxWidth().height(chartHeight)
                        ) {
                            if (dividendChartLoading) {
                                DividendChartSkeleton()
                            } else Row(
                                modifier = Modifier.fillMaxSize().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.Bottom
                            ) {
                                val history = dividendPeriods
                                val maxDps = history.maxOfOrNull { it.annualDividend ?: observedFiscalTotals[it.year] ?: 0.0 }?.takeIf { it > 0 } ?: 1.0
                                val prefix = currentHolding.currency
                                val bars = history.map { point ->
                                    val dps = point.annualDividend ?: observedFiscalTotals[point.year]
                                    val dpsText = dps?.let {
                                        if (point.year in financial?.adjustedYears.orEmpty())
                                            java.text.DecimalFormat("#,##0.##", java.text.DecimalFormatSymbols.getInstance(Locale.JAPAN)).format(it)
                                        else com.kurogane.dividend.model.formatFinancialAmountDisplay(it)
                                    } ?: "未取得"
                                    val fiscalPeriodLabel = if (isJreit || useFiscalChart || financial?.issuerDividends.orEmpty().isNotEmpty()) "${point.year}期" else "${point.year}年"
                                    Triple(
                                        fiscalPeriodLabel,
                                        when {
                                            dps == null -> "未取得"
                                            dps == 0.0 && !isJreit -> "無配"
                                            else -> stringResource(R.string.add_holding_1_s_2_s_2, prefix, dpsText)
                                        },
                                        ((dps ?: 0.0) / maxDps * 0.95).toFloat()
                                    )
                                }
                                var barsVisible by remember(stockCode) { mutableStateOf(false) }
                                LaunchedEffect(stockCode, bars.isNotEmpty()) { if (bars.isNotEmpty()) barsVisible = true }
                                bars.forEachIndexed { index, (term, dpsVal, ratio) ->
                                    val animatedRatio by animateFloatAsState(
                                        targetValue = if (barsVisible) ratio.coerceIn(0f, 0.95f) else 0f,
                                        animationSpec = tween(durationMillis = 560, delayMillis = index * 30),
                                        label = "Dividend bar height"
                                    )
                                    val isProjected = history[index].isForecast
                                    val isReference = isProjected && !isJreit && useFiscalChart && financial?.forecastAnnualDividend == null
                                    val isSelected = selectedDividendYear == history[index].year
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clickable(onClickLabel = if (useFiscalChart) "${history[index].year}年の配当イベントを表示" else "${term}の配当内訳を表示") {
                                                manualDividendYear = history[index].year
                                            }
                                    ) {
                                        BoxWithConstraints(
                                            modifier = Modifier.weight(1f).fillMaxWidth(),
                                            contentAlignment = Alignment.BottomCenter
                                        ) {
                                            val barHeight = maxHeight * animatedRatio.coerceIn(0f, 0.95f) * 0.52f
                                            if (isProjected || (history[index].annualDividend == null && history[index].year in observedFiscalTotals)) {
                                                Text(
                                                    if (isReference) "参考" else if (isProjected) "予想" else "権利日計",
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .offset(y = -(barHeight + 30.dp))
                                                        .fillMaxWidth(),
                                                    color = PrimaryEmerald,
                                                    fontSize = AppTextSize.dense * 0.85f,
                                                    fontWeight = FontWeight.Bold,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                            Text(
                                                dpsVal,
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .offset(y = -(barHeight + 15.dp))
                                                    .fillMaxWidth(),
                                                color = if (isProjected) PrimaryEmerald else OnSurfaceVariant,
                                                fontSize = if (dpsVal.length >= 6) AppTextSize.dense * 0.8f else AppTextSize.dense,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = AppNumericFontFamily,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .width(26.dp)
                                                    .height(barHeight)
                                                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                                                    .background(
                                                        if (isProjected) Brush.verticalGradient(listOf(PrimaryEmerald, PrimaryEmeraldContainer))
                                                        else Brush.verticalGradient(listOf(ChartBlue, ChartBlue.copy(alpha = 0.78f)))
                                                    )
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            term,
                                            color = if (isSelected || isProjected) PrimaryEmerald else OnSurfaceVariant,
                                            fontSize = AppTextSize.dense,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        if (dividendChartLoading) DividendChartSkeletonFooter()
                        if (!dividendChartLoading) selectedDividendYear?.let { year ->
                            val selectedForecastDps = dividendPeriods
                                .firstOrNull { it.year == year && it.isForecast }
                                ?.annualDividend
                            val monthlyAmounts = selectedYearMonthlyDividends.orEmpty()
                                .joinToString("　") { (month, amount) ->
                                    val kind = when {
                                        !useFiscalChart || isJreit || fiscalMonth == null -> ""
                                        month == fiscalMonth -> "期末"
                                        (month + 5) % 12 + 1 == fiscalMonth -> "中間"
                                        else -> ""
                                    }
                                    "${month}月$kind${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(amount)}/株"
                                }
                            val interimAndYearEnd = if (useFiscalChart && !isJreit && financial?.annualReference == null)
                                com.kurogane.dividend.model.AnnualDividendResolver.equityInterimAndYearEndReference(
                                    financial, year, selectedForecastDps, chartDividendEvents, chartUpcomingDividend, currentCalendarDate
                                ) else null
                            val knownDividendMonths = viewModel.cachedDividendMonthsFor(currentHolding.category, currentHolding.code)
                                ?: currentHolding.dividendMonths
                            val selectedYearAmount = when {
                                selectedForecastDps != null && financial?.annualReference != null ->
                                    "年間予想未確認・直近実績 " + currentHolding.currency +
                                        com.kurogane.dividend.model.formatFinancialAmountDisplay(selectedForecastDps) + "/株（参考）"
                                !isJreit && monthlyAmounts.isBlank() && dividendPeriods.any { it.year == year && it.annualDividend == 0.0 } -> "無配"
                                interimAndYearEnd != null -> "中間配当 ${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(interimAndYearEnd.first)}　期末配当予想 ${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(interimAndYearEnd.second)}"
                                useJreitCalendarHistory && monthlyAmounts.isNotBlank() -> monthlyAmounts
                                selectedForecastDps != null ->
                                    (if (!isJreit && useFiscalChart && financial?.forecastAnnualDividend == null) "参考" else "予想") +
                                        "${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(selectedForecastDps)}/株"
                                monthlyAmounts.isNotBlank() -> monthlyAmounts
                                dividendEventsLoading -> "配当イベント取得中"
                                chartDividendEvents.isEmpty() && knownDividendMonths.isNotEmpty() ->
                                    "配当月のみ取得（詳細未取得）"
                                dividendEventsLoadFailed -> "配当イベントを取得できません"
                                else -> "この年の配当イベントなし"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${year}年の配当イベント",
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    selectedYearAmount,
                                    color = OnSurface,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1.35f),
                                    textAlign = TextAlign.End,
                                    maxLines = 3,
                                    softWrap = true,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // 3. 銘柄総合分析ステータス (2x2 Grid + Detailed Panels matching image.png)
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderColor)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Insights, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.stock_detail_text_22), fontWeight = FontWeight.Bold, color = OnSurface, fontSize = AppTextSize.body)
                                Spacer(modifier = Modifier.width(2.dp))
                                StockAnalysisInfoPopup(
                                    contentDescription = stringResource(R.string.stock_detail_analysis_status_info_content_description),
                                    title = stringResource(R.string.stock_detail_analysis_status_info_title),
                                    description = stringResource(R.string.stock_detail_analysis_status_info_description)
                                )
                            }
                            Text(stringResource(R.string.stock_detail_text_23), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // 2x2 Grid of Status Cards
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // 1. Health
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selectedStatusTab == "health") SurfaceContainer else BackgroundDark,
                                border = BorderStroke(
                                    if (selectedStatusTab == "health") 1.5.dp else 1.dp,
                                    if (selectedStatusTab == "health") PrimaryEmerald else BorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedStatusTab = "health" }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    AdaptiveRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(stringResource(R.string.stock_detail_text_24), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val healthBadgeColor = when (if (isJreit || productCategoryUnknown) "未判定" else profile.healthGrade) {
                                        "S", "A", "B" -> PrimaryEmerald
                                        "C", "D" -> AccentAmber
                                        else -> OnSurfaceVariant
                                    }
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (isJreit) "参考情報" else if (productCategoryUnknown) "分類未確認" else stringResource(R.string.stock_detail_health_grade, profile.healthGrade), modifier = Modifier.weight(1f), color = if (isJreit || productCategoryUnknown) OnSurfaceVariant else PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.body, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        Surface(shape = RoundedCornerShape(50), color = healthBadgeColor.copy(alpha = 0.14f), border = BorderStroke(1.dp, healthBadgeColor.copy(alpha = 0.35f))) {
                                            Text(if (isJreit) "点数なし" else if (productCategoryUnknown) "評価保留" else profile.healthEvaluation, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = healthBadgeColor, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                    }
                                    Text(if (productCategoryUnknown) "銘柄の種類を確認できません" else "${if (isJreit) { if (healthCardPayoutIsActual) "分配性向 (実績)" else "予想分配性向" } else if (healthCardPayoutIsActual) "配当性向 (実績)" else "予想配当性向"} ${healthCardPayoutRatio?.financialText(1, "%") ?: "未取得"}", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }

                            // 2. Buy Signal
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selectedStatusTab == "value") SurfaceContainer else BackgroundDark,
                                border = BorderStroke(
                                    if (selectedStatusTab == "value") 1.5.dp else 1.dp,
                                    if (selectedStatusTab == "value") PrimaryEmerald else BorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedStatusTab = "value" }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    AdaptiveRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(stringResource(R.string.stock_detail_text_25), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Icon(Icons.Default.TrackChanges, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        stringResource(
                                            R.string.stock_detail_text_26,
                                            if (topCardYieldUnavailable) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(topCardYield, topCardNoDividendConfirmed)
                                        ),
                                        color = PrimaryEmerald,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.body
                                    )
                                    Text(
                                        if (topCardDpsUnavailable) "配当データ未取得のため判定できません" else profile.getValuationStatus(currentPrice, topCardDps).split(resources.getString(R.string.stock_detail_label_20)).first(),
                                        color = if (topCardDpsUnavailable) OnSurfaceVariant else PrimaryEmerald,
                                        fontSize = AppTextSize.dense
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // 3. Growth
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selectedStatusTab == "growth") SurfaceContainer else BackgroundDark,
                                border = BorderStroke(
                                    if (selectedStatusTab == "growth") 1.5.dp else 1.dp,
                                    if (selectedStatusTab == "growth") SecondaryIndigo else BorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedStatusTab = "growth" }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    AdaptiveRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(stringResource(R.string.stock_detail_text_27), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Icon(Icons.Default.MilitaryTech, contentDescription = null, tint = SecondaryIndigo, modifier = Modifier.size(14.dp))
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val growthSummary = when {
                                        isCalendarYearDividendHistory -> stringResource(R.string.stock_detail_calendar_growth_cagr, profile.growthRate.financialSignedText(1, "%"))
                                        profile.consecutiveYears > 0 -> stringResource(R.string.stock_detail_label_10, resources.getString(R.string.stock_detail_label_5, profile.consecutiveYears.toString()), profile.growthRate.financialText(1, "%"))
                                        else -> stringResource(R.string.stock_detail_label_11, profile.growthRate.financialText(1, "%"))
                                    }
                                    Text(growthSummary, color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.body)
                                    Text(stringResource(R.string.dividend_change_analysis_cards_text_15 , profile.noCutYears.financialYears()), color = PrimaryEmerald, fontSize = AppTextSize.dense)
                                }
                            }

                            // 4. Concentration Risk (Matching image (6).png)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selectedStatusTab == "risk") SurfaceContainer else BackgroundDark,
                                border = BorderStroke(
                                    if (selectedStatusTab == "risk") 1.5.dp else 1.dp,
                                    if (selectedStatusTab == "risk") AccentAmber else BorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selectedStatusTab = "risk" }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    AdaptiveRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(stringResource(R.string.stock_detail_text_28), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Icon(Icons.Default.Warning, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(14.dp))
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        if (portfolioDividendUnavailable) "配当依存度：未取得" else stringResource(
                                            R.string.stock_detail_1_s_2_s,
                                            if (isHighRisk) resources.getString(R.string.stock_detail_label_21) else resources.getString(R.string.stock_detail_label_22),
                                            divDependencyStr
                                        ),
                                        color = AccentAmber,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.body
                                    )
                                    Text(
                                        if (portfolioDividendUnavailable) "配当情報未取得のため判定できません" else stringResource(R.string.stock_detail_text_29),
                                        color = AccentAmber,
                                        fontSize = AppTextSize.dense
                                    )
                                }
                            }
                        }

                        // DETAIL ACCORDION CONTENT MATCHING IMAGE (6).PNG
                        if (selectedStatusTab == "risk") {
                            Spacer(modifier = Modifier.height(10.dp))

                            // Header follows the buy-signal detail card format.
                            AdaptiveRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = AccentAmber,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        stringResource(R.string.stock_detail_text_30),
                                        fontWeight = FontWeight.Bold,
                                        color = OnSurface,
                                        fontSize = AppTextSize.section
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = AccentAmber.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.4f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(Modifier.size(6.dp).clip(CircleShape).background(AccentAmber))
                                        Text(riskBadgeText, color = AccentAmber, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Main panel uses the same dark outer card and inset metric cards as buy-signal analysis.
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = BackgroundDark,
                                border = BorderStroke(1.dp, BorderColor),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = SurfaceContainer,
                                        border = BorderStroke(1.dp, BorderColor),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp)) {
                                            // Portfolio dependency card, parallel to the yield-range card.
                                            AdaptiveRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                stringResource(R.string.stock_detail_text_31),
                                                color = OnSurface,
                                                fontSize = AppTextSize.caption,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (portfolioDividendUnavailable) SurfaceContainerHigh else if (isHighRisk) AccentAmber.copy(alpha = 0.15f) else PrimaryEmerald.copy(alpha = 0.15f)
                                            ) {
                                                Text(
                                                    if (portfolioDividendUnavailable) "未取得" else if (isHighRisk) resources.getString(R.string.stock_detail_label_23) else resources.getString(R.string.stock_detail_label_24),
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                                    color = if (portfolioDividendUnavailable) OnSurfaceVariant else if (isHighRisk) AccentAmber else PrimaryEmerald,
                                                    fontSize = AppTextSize.dense,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                        Text(
                                            if (portfolioDividendUnavailable) "未取得" else stringResource(R.string.settings_1_s, divDependencyStr),
                                            color = if (portfolioDividendUnavailable) OnSurfaceVariant else if (isHighRisk) AccentAmber else PrimaryEmerald,
                                            fontSize = AppTextSize.metric,
                                            fontWeight = FontWeight.Black,
                                            fontFamily = AppNumericFontFamily
                                        )
                                    }

                                            Spacer(modifier = Modifier.height(8.dp))

                                    if (portfolioDividendUnavailable) {
                                        Text("配当データ未取得のため算出できません", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                    } else {
                                        // Gradient Progress Bar
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(BorderColor)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth((divDependency / 50.0).coerceIn(0.08, 1.0).toFloat())
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(
                                                        Brush.horizontalGradient(
                                                            listOf(PrimaryEmeraldContainer, AccentAmber, AccentAmber)
                                                        )
                                                    )
                                            )
                                        }
                                    }

                                            Spacer(modifier = Modifier.height(4.dp))
                                            AdaptiveRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                        Text(stringResource(R.string.stock_detail_text_32), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Text(stringResource(R.string.stock_detail_text_33), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Text(
                                            if (portfolioDividendUnavailable) "配当依存度：未取得" else stringResource(R.string.stock_detail_text_34, currentHolding.name, divDependencyStr),
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.dense
                                        )
                                    }

                                        }
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // Secondary risk metrics use the same inset-card treatment as the other analyses.
                                    AdaptiveRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp)) {
                                                Text(stringResource(R.string.stock_detail_text_35), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(if (portfolioValuationUnavailable) "未取得" else stringResource(R.string.settings_1_s , sectorDependencyStr), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(stringResource(R.string.stock_detail_text_36, sectorRiskText), color = AccentAmber, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Column(modifier = Modifier.padding(10.dp)) {
                                                Text(stringResource(R.string.stock_detail_text_37), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    if (currentDpsUnavailable) "未取得" else stringResource(
                                                        R.string.stock_detail_1_s,
                                                        com.kurogane.dividend.model.formatFinancialAmountDisplay(displayCutImpact)
                                                    ),
                                                    color = if (currentDpsUnavailable) OnSurfaceVariant else ErrorRed,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = AppTextSize.metric,
                                                    fontFamily = AppNumericFontFamily
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    if (currentDpsUnavailable) "配当情報未取得のため試算できません" else stringResource(
                                                        R.string.stock_detail_text_38,
                                                        if (cutImpact > 8000) resources.getString(R.string.stock_detail_label_25) else if (cutImpact > 3000) resources.getString(R.string.stock_detail_label_26) else resources.getString(R.string.stock_detail_label_27)
                                                    ),
                                                    color = OnSurfaceVariant,
                                                    fontSize = AppTextSize.dense
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Rebalance Recommendation Row
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = SurfaceContainer,
                                        border = BorderStroke(1.dp, BorderColor),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.Tune, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(stringResource(R.string.stock_detail_text_39), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = AccentAmber.copy(alpha = 0.15f)
                                            ) {
                                                Text(
                                                    stringResource(R.string.stock_detail_text_40),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    color = AccentAmber,
                                                    fontSize = AppTextSize.dense,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Diagnosis comment card follows the shared analysis-card styling.
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = AccentAmber.copy(alpha = 0.08f),
                                        border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.35f)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    modifier = Modifier.weight(1f),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(15.dp))
                                                    Text(
                                                        stringResource(R.string.stock_detail_text_28),
                                                        color = AccentAmber,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = AppTextSize.dense,
                                                        maxLines = 1,
                                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                    )
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = AccentAmber.copy(alpha = 0.15f),
                                                    border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.3f))
                                                ) {
                                                    Text(
                                                        riskBadgeText,
                                                        color = AccentAmber,
                                                        fontSize = AppTextSize.dense,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                riskPositionItems.forEach { item -> StockAnalysisPositionRow(item) }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (selectedStatusTab == "value") {
                            // 買場シグナル詳細分析 (Exact match to image.png)
                            Spacer(modifier = Modifier.height(10.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Header row
                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.TrackChanges,
                                            contentDescription = null,
                                            tint = PrimaryEmerald,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            stringResource(R.string.stock_detail_text_41),
                                            color = OnSurface,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = AppTextSize.section
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = PrimaryEmerald.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(PrimaryEmerald)
                                            )
                                            Text(
                                                profile.buySignalZone,
                                                color = PrimaryEmerald,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = AppTextSize.dense
                                            )
                                        }
                                    }
                                }

                                // Container Card
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = BackgroundDark,
                                    border = BorderStroke(1.dp, BorderColor),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        // 1. 配当利回りレンジ判定
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                AdaptiveRow(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(stringResource(R.string.stock_detail_text_42), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.caption)
                                                        Surface(
                                                            shape = RoundedCornerShape(4.dp),
                                                            color = PrimaryEmerald.copy(alpha = 0.12f),
                                                            border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                                        ) {
                                                            Text(
                                                                profile.yieldRangeBadge,
                                                                color = PrimaryEmerald,
                                                                fontSize = AppTextSize.dense,
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        com.kurogane.dividend.model.formatDividendYieldDisplay(
                                                            topCardYield,
                                                            topCardNoDividendConfirmed
                                                        ),
                                                        color = PrimaryEmerald,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        fontSize = AppTextSize.metric,
                                                        fontFamily = AppNumericFontFamily
                                                    )
                                                }

                                                Spacer(modifier = Modifier.height(8.dp))
                                                if (topCardDpsUnavailable) {
                                                    Text("配当情報未取得のため、過去の利回り範囲と比較できません", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                } else {
                                                    val yld = topCardYield
                                                    val rangeProgress = ((yld - profile.yieldRangeMin) / (profile.yieldRangeMax - profile.yieldRangeMin)).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat() ?: 0f
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .height(8.dp)
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(BorderColor)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth(rangeProgress)
                                                                .fillMaxHeight()
                                                                .clip(RoundedCornerShape(4.dp))
                                                                .background(
                                                                    Brush.horizontalGradient(
                                                                        listOf(ChartPurple, SkyBlue, PrimaryEmerald)
                                                                    )
                                                                )
                                                        )
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    AdaptiveRow(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(stringResource(R.string.stock_detail_text_43, profile.yieldRangeMin.financialText(2)), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                        Text(stringResource(R.string.stock_detail_text_44, profile.yieldRangeAvg.financialText(2)), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                        Text(stringResource(R.string.stock_detail_text_45, profile.yieldRangeMax.financialText(2)), color = PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                    }
                                                }
                                            }
                                        }

                                        // 2. 2x1 Grid for PER & PBR
                                        AdaptiveRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            // PER
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    AdaptiveRow(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(stringResource(R.string.stock_detail_text_46), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                        Icon(Icons.Default.Tune, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(13.dp))
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(profile.getPer(currentHolding.price, reportedPer), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(profile.perEvaluation, color = PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                            }

                                            // PBR
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    AdaptiveRow(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(stringResource(R.string.stock_detail_text_47), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                        Icon(Icons.Default.Tune, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(13.dp))
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(profile.getPbr(currentHolding.price, reportedPbr), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(profile.pbrEvaluation, color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                }
                                            }
                                        }

                                        // 3. 買場シグナル総合スコア
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Icon(Icons.Default.TrackChanges, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                                                    Text(stringResource(R.string.stock_detail_text_48), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = PrimaryEmerald.copy(alpha = 0.12f),
                                                    border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.35f))
                                                ) {
                                                    Text(
                                                        stringResource(R.string.stock_detail_text_49 , if (profile.valuationScore >= 0) "${profile.valuationScore} / 100" else resources.getString(R.string.stock_detail_label_30)),
                                                        color = PrimaryEmerald,
                                                        fontSize = AppTextSize.dense,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            }
                                        }

                                        // 4. 総合自動診断 Box
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = PrimaryEmerald.copy(alpha = 0.12f),
                                            border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        modifier = Modifier.weight(1f),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(15.dp))
                                                        Text(
                                                            profile.buySignalTitle,
                                                            color = PrimaryEmerald,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = AppTextSize.dense,
                                                            maxLines = 1,
                                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = PrimaryEmerald.copy(alpha = 0.14f),
                                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                                    ) {
                                                        Text(
                                                            profile.buySignalBadge,
                                                            color = PrimaryEmerald,
                                                            fontSize = AppTextSize.dense,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    buySignalPositionItems.forEach { item -> StockAnalysisPositionRow(item) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (selectedStatusTab == "health" && (isJreit || productCategoryUnknown)) {
                            Spacer(modifier = Modifier.height(10.dp))
                            JreitAnalysisCard(
                                title = stringResource(R.string.stock_detail_text_50),
                                items = jreitExplanations.filter { it.key !in setOf("per", "pbr") },
                                categoryUnknown = productCategoryUnknown
                            )
                        } else if (selectedStatusTab == "health") {
                            Spacer(modifier = Modifier.height(10.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Header row
                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.VerifiedUser,
                                            contentDescription = null,
                                            tint = PrimaryEmerald,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            stringResource(R.string.stock_detail_text_50),
                                            color = OnSurface,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = AppTextSize.section
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = PrimaryEmerald.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(6.dp)
                                                    .clip(CircleShape)
                                                    .background(PrimaryEmerald)
                                            )
                                            Text(
                                                stringResource(R.string.stock_detail_text_51 , profile.healthGrade),
                                                color = PrimaryEmerald,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = AppTextSize.dense
                                            )
                                            Text(
                                                stringResource(R.string.stock_detail_1_s_2 , profile.healthEvaluation),
                                                color = OnSurfaceVariant,
                                                fontSize = AppTextSize.dense
                                            )
                                        }
                                    }
                                }

                                // Container Card
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = BackgroundDark,
                                    border = BorderStroke(1.dp, BorderColor),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        // 1. Payout ratio card
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                AdaptiveRow(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(if (healthCardPayoutIsActual) "配当性向 (実績)" else stringResource(R.string.stock_detail_text_52), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.caption)
                                                        Surface(
                                                            shape = RoundedCornerShape(4.dp),
                                                            color = PrimaryEmerald.copy(alpha = 0.12f),
                                                            border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                                        ) {
                                                            Text(
                                                                when { healthCardPayoutIsForecast -> "予想"; healthCardPayoutIsActual -> "実績"; else -> "予想未取得" },
                                                                color = PrimaryEmerald,
                                                                fontSize = AppTextSize.dense,
                                                                fontWeight = FontWeight.Bold,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        healthCardPayoutRatio?.financialText(1, "%") ?: "未取得",
                                                        color = PrimaryEmerald,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        fontSize = AppTextSize.metric,
                                                        fontFamily = AppNumericFontFamily
                                                    )
                                                }

                                                Spacer(modifier = Modifier.height(8.dp))
                                                val progress = (profile.payoutRatio / 100.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)?.toFloat() ?: 0f
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(8.dp)
                                                        .clip(RoundedCornerShape(4.dp))
                                                        .background(BorderColor)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth(progress)
                                                            .fillMaxHeight()
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(
                                                                Brush.horizontalGradient(
                                                                    listOf(PrimaryEmerald, PrimaryEmerald)
                                                                )
                                                            )
                                                    )
                                                }
                                                Spacer(modifier = Modifier.height(4.dp))
                                                AdaptiveRow(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(stringResource(R.string.stock_detail_text_54), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                    Text(stringResource(R.string.stock_detail_text_55), color = PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                    Text(stringResource(R.string.stock_detail_text_56), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                }
                                            }
                                        }

                                        // 2. 2x2 Grid of Financial Metrics
                                        Row(
                                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                            // 自己資本比率
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.fillMaxWidth().weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    Text(stringResource(R.string.stock_detail_text_57), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(stringResource(R.string.annual_dividend_1_s , profile.equityRatio.financialText(1, "%")), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(profile.equityRatioSub, color = PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                            }
                                            // ネットD/Eレシオ
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.fillMaxWidth().weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    StockDetailMetricTitleWithInfo(
                                                        title = stringResource(R.string.stock_detail_text_59),
                                                        contentDescription = stringResource(R.string.stock_detail_net_de_ratio_info_content_description),
                                                        description = stringResource(R.string.stock_detail_net_de_ratio_info_description),
                                                        expanded = showNetDeRatioInfo,
                                                        onExpandedChange = { showNetDeRatioInfo = it }
                                                    )
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(profile.netDeRatio, color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(stringResource(R.string.stock_detail_text_60), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                }
                                            }
                                            }
                                            Column(
                                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                            // 株主還元方針
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.fillMaxWidth().weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    StockDetailMetricTitleWithInfo(
                                                        title = stringResource(R.string.stock_detail_text_58),
                                                        contentDescription = stringResource(R.string.stock_detail_doe_info_content_description),
                                                        description = stringResource(R.string.stock_detail_doe_info_description),
                                                        expanded = showDoeInfo,
                                                        onExpandedChange = { showDoeInfo = it }
                                                    )
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(profile.calculatedDoe, color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(profile.calculatedDoeSub, color = PrimaryEmerald, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                            }
                                            // 営業利益率
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.fillMaxWidth().weight(1f)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp)) {
                                                    Text(stringResource(R.string.stock_detail_text_61), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(stringResource(R.string.annual_dividend_1_s , profile.operatingMargin.financialText(1, "%")), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    Text(stringResource(R.string.stock_detail_text_62), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                }
                                            }
                                            }
                                        }

                                        // 3. FCF Row
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Icon(Icons.Default.WaterDrop, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                                                    Text(stringResource(R.string.stock_detail_text_63), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = PrimaryEmerald.copy(alpha = 0.12f),
                                                    border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.35f))
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(12.dp))
                                                        Text(profile.fcfStatus, color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                        }

                                        // 4. 総合自動診断 Box
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = PrimaryEmerald.copy(alpha = 0.12f),
                                            border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(
                                                        modifier = Modifier.weight(1f),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(15.dp))
                                                        Text(
                                                            profile.modelType,
                                                            color = PrimaryEmerald,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = AppTextSize.dense,
                                                            maxLines = 1,
                                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = SurfaceContainer,
                                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                                    ) {
                                                        Text(
                                                            stringResource(R.string.stock_detail_text_64 , if (profile.healthScore >= 0) "${profile.healthScore}/100" else resources.getString(R.string.stock_detail_label_30)),
                                                            color = PrimaryEmerald,
                                                            fontSize = AppTextSize.dense,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    healthPositionItems.forEach { item -> StockAnalysisPositionRow(item) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (selectedStatusTab == "growth") {
                            Spacer(modifier = Modifier.height(10.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AdaptiveRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.MilitaryTech, null, tint = PrimaryEmerald, modifier = Modifier.size(20.dp))
                                        Text(stringResource(R.string.stock_detail_text_66), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.section)
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = PrimaryEmerald.copy(alpha = 0.12f),
                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Box(Modifier.size(6.dp).clip(CircleShape).background(PrimaryEmerald))
                                            Text(
                                                if (profile.consecutiveYears > 0) resources.getString(R.string.stock_detail_label_31, (if (profile.consecutiveYears >= 0) "${profile.consecutiveYears}期" else "未取得").toString()) else if (profile.consecutiveYears == 0) resources.getString(R.string.stock_detail_label_32) else resources.getString(R.string.stock_detail_label_33),
                                                color = PrimaryEmerald,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = AppTextSize.dense
                                            )
                                        }
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = BackgroundDark,
                                    border = BorderStroke(1.dp, BorderColor),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        AdaptiveRow(
                                            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.weight(1f).fillMaxHeight()
                                            ) {
                                                Column(Modifier.padding(12.dp)) {
                                                    Text(stringResource(R.string.stock_detail_text_67), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                    Spacer(Modifier.height(4.dp))
                                                    Text(stringResource(R.string.annual_dividend_1_s , if (profile.consecutiveYears >= 0) resources.getString(R.string.stock_detail_label_5, (profile.consecutiveYears).toString()) else resources.getString(R.string.not_available)), color = PrimaryEmerald, fontWeight = FontWeight.ExtraBold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Text(
                                                        if (isCalendarYearDividendHistory) stringResource(R.string.stock_detail_calendar_growth_cagr_detail, profile.growthRate.financialSignedText(1, "%"))
                                                        else stringResource(R.string.stock_detail_text_68, profile.growthRate.financialText(1, "%")),
                                                        color = PrimaryEmerald,
                                                        fontSize = AppTextSize.dense,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = SurfaceContainer,
                                                border = BorderStroke(1.dp, BorderColor),
                                                modifier = Modifier.weight(1f).fillMaxHeight()
                                            ) {
                                                Column(Modifier.padding(12.dp)) {
                                                    Text(stringResource(R.string.stock_detail_text_69), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                    Spacer(Modifier.height(4.dp))
                                                    Text(stringResource(R.string.annual_dividend_1_s , profile.noCutYears.financialYears()), color = OnSurface, fontWeight = FontWeight.ExtraBold, fontSize = AppTextSize.metric, fontFamily = AppNumericFontFamily)
                                                    Text(stringResource(R.string.stock_detail_text_70), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                                }
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = SurfaceContainer,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Icon(Icons.AutoMirrored.Filled.TrendingUp, null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                                                    Text(stringResource(R.string.stock_detail_text_71), color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                                                }
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = PrimaryEmerald.copy(alpha = 0.12f),
                                                    border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.35f))
                                                ) {
                                                    Text(
                                                        if (profile.consecutiveYears > 0) resources.getString(R.string.stock_detail_label_34, (if (profile.consecutiveYears >= 0) "${profile.consecutiveYears}期" else "未取得").toString()) else if (profile.consecutiveYears == 0) resources.getString(R.string.stock_detail_label_32) else resources.getString(R.string.stock_detail_label_33),
                                                        color = PrimaryEmerald,
                                                        fontSize = AppTextSize.dense,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    )
                                                }
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = PrimaryEmerald.copy(alpha = 0.12f),
                                            border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(Modifier.padding(12.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Row(
                                                        modifier = Modifier.weight(1f),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(15.dp))
                                                        Text(
                                                            growthDiagnosisTitle,
                                                            color = PrimaryEmerald,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = AppTextSize.dense,
                                                            maxLines = 1,
                                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    Surface(
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = PrimaryEmerald.copy(alpha = 0.14f),
                                                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                                    ) {
                                                        Text(
                                                            growthStatusBadge,
                                                            color = PrimaryEmerald,
                                                            fontSize = AppTextSize.dense,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(Modifier.height(6.dp))
                                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    growthPositionItems.forEach { item -> StockAnalysisPositionRow(item) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }



            item {
                if (isJreit || productCategoryUnknown) {
                    JreitAnalysisCard(stringResource(R.string.stock_detail_text_79), jreitExplanations, productCategoryUnknown)
                } else {
                    StockAnalysisNarrativeCard(analysisNarrative)
                }
            }

            // 5. 配当月・通知設定
            if (!currentHolding.isNoDividendConfirmed) item {
                val dividendEvents = remember(currentHolding.code, dividendEventRevision) {
                    viewModel.dividendEventsFor(currentHolding.code)
                }
                val displayedDividendMonths = remember(currentHolding.category, currentHolding.code, currentHolding.dividendMonths, dividendEventRevision) {
                    viewModel.cachedDividendMonthsFor(currentHolding.category, currentHolding.code)
                        ?: currentHolding.dividendMonths
                }
                val nextDividendEvent = dividendEvents.firstOrNull { !it.date.isBefore(java.time.LocalDate.now()) }
                val upcomingDividendEvent = remember(currentHolding.code, dividendEventRevision) {
                    viewModel.upcomingDividendEventFor(currentHolding.code)
                }
                val scheduleStatusText = when {
                    upcomingDividendEvent?.estimatedFromHistory == true -> null
                    upcomingDividendEvent != null || nextDividendEvent != null -> "権利日程取得済み"
                    else -> "配当月情報に基づく目安"
                }
                val nextExDividendDate = upcomingDividendEvent?.exDividendDate ?: nextDividendEvent?.date
                val finalRightsDate = upcomingDividendEvent?.finalRightsDate ?: nextDividendEvent?.finalRightsDate
                val recordDate = upcomingDividendEvent?.recordDate ?: nextDividendEvent?.recordDate
                val dateFormat = java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.JAPAN)
                val nextExDividendText = nextExDividendDate?.format(dateFormat) ?: "権利落ち日未取得"
                val estimatedAmount = currentHolding.shares * currentHolding.dps / currentHolding.priceUnit * currentHolding.currencyFactor
                val finalRightsDateText = finalRightsDate?.format(dateFormat) ?: "未取得"
                val recordDateText = recordDate?.format(dateFormat) ?: "未取得"
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderColor)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier.size(34.dp).clip(RoundedCornerShape(11.dp))
                                        .background(PrimaryEmerald.copy(alpha = 0.12f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.EventAvailable, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(20.dp))
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("次回配当金 & 権利確定スケジュール", fontWeight = FontWeight.Bold, color = OnSurface, fontSize = AppTextSize.body, lineHeight = 20.sp)
                            }
                            Surface(shape = RoundedCornerShape(8.dp), color = AccentAmber.copy(alpha = 0.12f)) {
                                Text(
                                    currentHolding.dividendType.ifBlank { "配当予定" },
                                    modifier = Modifier.widthIn(max = 76.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                                    color = AccentAmber,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = BackgroundDark.copy(alpha = 0.8f),
                            border = BorderStroke(0.5.dp, BorderBlue),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "次回権利落ち日",
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.dense
                                        )
                                        Text(nextExDividendText, color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            if (currentDpsUnavailable) "予想受取額（未取得）" else "予想受取額（1株 ${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(currentHolding.dps)}）",
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.dense
                                        )
                                        Text(
                                            if (currentDpsUnavailable) "未取得" else "${currentHolding.currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(estimatedAmount)}",
                                            color = if (currentDpsUnavailable) OnSurfaceVariant else PrimaryEmerald,
                                            fontSize = AppTextSize.metric,
                                            fontWeight = FontWeight.Black
                                        )
                                        scheduleStatusText?.let { status ->
                                            Text(status, color = PrimaryEmerald, fontSize = AppTextSize.dense)
                                        }
                                    }
                                }
                                Text(
                                    "配当月：" + displayedDividendMonths.filter { it in 1..12 }.distinct().sorted()
                                        .joinToString("・") { "${it}月" }.ifEmpty { resources.getString(R.string.not_available) },
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                )
                            }
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceContainer,
                            border = BorderStroke(0.5.dp, BorderBlue)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                listOf(
                                    "権利付き最終日" to finalRightsDateText,
                                    "権利落ち日" to nextExDividendText,
                                    "権利確定日" to recordDateText
                                ).forEachIndexed { index, (label, value) ->
                                    if (index > 0) HorizontalDivider(color = BorderColor.copy(alpha = 0.55f))
                                    AdaptiveRow(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(label, color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Text(value, color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = BorderColor.copy(alpha = 0.7f))

                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AlarmOn, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text("現在の配当月リマインダー", color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                    Text("保有銘柄共通", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }
                            Switch(
                                checked = isAlertOn,
                                onCheckedChange = {
                                    if (it) notificationAccess.request("dividend")
                                    else viewModel.setNotificationEnabled(com.kurogane.dividend.notifications.NotificationKind.DIVIDEND, false)
                                },
                                colors = SwitchDefaults.colors(checkedThumbColor = OnSurface, checkedTrackColor = PrimaryEmerald)
                            )
                        }
                    }
                }
            }

            item {
                val displayedBenefits = stockBenefits.filter { it.name.isNotBlank() || it.marketValue.isNotBlank() }
                val benefitAnnualValue = displayedBenefits.sumOf { it.marketValue.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0 }
                val positionValue = currentHolding.totalValuation
                val benefitYield = if (positionValue > 0.0) benefitAnnualValue / positionValue * 100.0 else null
                val combinedAnnualValue = currentHolding.getEffectiveAnnualDividend(taxRateMode) + benefitAnnualValue
                val combinedYield = if (!currentDpsUnavailable && positionValue > 0.0) combinedAnnualValue / positionValue * 100.0 else null
                val yenFormat = NumberFormat.getIntegerInstance(Locale.JAPAN)
                val hasSavedBenefit = displayedBenefits.isNotEmpty()
                val climateDescription = when (selectedClimate) {
                    StockClimate.CYCLICAL -> "景気拡大期に業績・株価が大きく伸長する特性を持ちます。インフレ・金利動向に注視したポートフォリオ管理が有効です。"
                    StockClimate.DEFENSIVE -> "景気後退局面でも需要が比較的安定し、業績や株価の変動が小さい傾向があります。"
                    StockClimate.NEUTRAL -> "景気による業績への影響は中程度です。企業固有の成長性や収益動向も確認しましょう。"
                    null -> "業種の初期分類がありません。景気特性を選択して登録できます。"
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                    border = BorderStroke(1.dp, BorderColor)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(10.dp))
                                    .background(PrimaryEmerald.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, tint = PrimaryEmerald)
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("銘柄属性・特典設定", color = OnSurface, fontSize = AppTextSize.heading, fontWeight = FontWeight.Bold)
                                Text(
                                    "景気サイクル耐性・株主優待の記録と利回り換算",
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = PrimaryEmerald.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier.widthIn(max = 220.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(PrimaryEmerald))
                                    Text(
                                        "${selectedClimate?.label ?: "景気特性未設定"} / ${if (hasSavedBenefit) "優待あり" else "優待未登録"}",
                                        color = PrimaryEmerald,
                                        fontSize = AppTextSize.dense,
                                        lineHeight = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = BorderColor.copy(alpha = 0.7f))

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
                            border = BorderStroke(1.dp, BorderColor.copy(alpha = 0.65f))
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Percent, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("平均配当利回りから除外", color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.Bold)
                                    }
                                    Text("この銘柄の配当額と評価額・取得額を平均の計算に含めません。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                }
                                Switch(
                                    checked = com.kurogane.dividend.model.PortfolioMath.normalizeCode(currentHolding.code) in yieldExcludedCodes,
                                    onCheckedChange = { viewModel.setYieldExcluded(currentHolding.code, it) },
                                    modifier = Modifier.semantics { contentDescription = "平均配当利回りから除外" }
                                )
                            }
                        }

                        if (currentHolding.category == com.kurogane.dividend.model.Category.JAPAN) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
                                border = BorderStroke(1.dp, BorderColor.copy(alpha = 0.65f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.SwapHoriz, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("景気特性", color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.Bold)
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = if (hasClimateOverride) PrimaryEmerald.copy(alpha = 0.14f) else OnSurfaceVariant.copy(alpha = 0.12f)
                                        ) {
                                            Text(
                                                if (hasClimateOverride) "手動" else "自動",
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                color = if (hasClimateOverride) PrimaryEmerald else OnSurfaceVariant,
                                                fontSize = AppTextSize.dense,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Box {
                                            IconButton(onClick = { showClimateInfo = true }, modifier = Modifier.size(28.dp)) {
                                                Icon(
                                                    Icons.Default.Info,
                                                    contentDescription = stringResource(R.string.stock_climate_info_content_description),
                                                    tint = OnSurfaceVariant,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showClimateInfo,
                                                onDismissRequest = { showClimateInfo = false },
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
                                                                Icon(Icons.Default.Info, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(17.dp))
                                                            }
                                                        }
                                                        Spacer(Modifier.width(10.dp))
                                                        Text(
                                                            "景気特性：${selectedClimate?.label ?: "未設定"}",
                                                            color = OnSurface,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = AppTextSize.body
                                                        )
                                                    }
                                                    Spacer(Modifier.height(12.dp))
                                                    HorizontalDivider(color = BorderColor, thickness = 0.75.dp)
                                                    Spacer(Modifier.height(12.dp))
                                                    Text(climateDescription, color = OnSurfaceVariant, fontSize = AppTextSize.caption, lineHeight = 20.sp)
                                                }
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        if (hasClimateOverride) {
                                            Text(
                                                "業種の初期分類に戻す",
                                                modifier = Modifier
                                                    .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                                        viewModel.setStockClimateOverride(currentHolding.code, null)
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                                color = OnSurfaceVariant,
                                                fontSize = AppTextSize.dense,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        } else {
                                            Text(
                                                "${cleanSectorName}の標準分類",
                                                color = OnSurfaceVariant,
                                                fontSize = AppTextSize.caption,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier.fillMaxWidth()
                                            .onGloballyPositioned { climateSelectorWidthPx = it.size.width }
                                    ) {
                                        OutlinedButton(
                                            onClick = { climateMenuExpanded = true },
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 52.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(containerColor = SurfaceContainerLowest)
                                        ) {
                                            Text(
                                                selectedClimate?.label ?: "選択してください",
                                                modifier = Modifier.weight(1f),
                                                color = PrimaryEmerald,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Icon(Icons.Default.ArrowDropDown, contentDescription = "景気特性を選択", tint = OnSurfaceVariant)
                                        }
                                        DropdownMenu(
                                            expanded = climateMenuExpanded,
                                            onDismissRequest = { climateMenuExpanded = false },
                                            modifier = Modifier.width(
                                                if (climateSelectorWidthPx > 0) {
                                                    with(density) { climateSelectorWidthPx.toDp() }
                                                } else {
                                                    240.dp
                                                }
                                            ),
                                            shape = RoundedCornerShape(16.dp),
                                            containerColor = SurfaceContainerLow,
                                            tonalElevation = 3.dp,
                                            shadowElevation = 8.dp,
                                            border = BorderStroke(1.dp, BorderColor)
                                        ) {
                                            StockClimate.entries.forEach { climate ->
                                                val isSelected = selectedClimate == climate
                                                DropdownMenuItem(
                                                    text = {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                        ) {
                                                            Box(
                                                                modifier = Modifier.size(8.dp).clip(CircleShape)
                                                                    .background(if (isSelected) PrimaryEmerald else BorderColor)
                                                            )
                                                            Text(
                                                                climate.label,
                                                                color = if (isSelected) PrimaryEmerald else OnSurface,
                                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                                            )
                                                            Spacer(Modifier.weight(1f))
                                                            if (isSelected) {
                                                                Icon(
                                                                    Icons.Default.Check,
                                                                    contentDescription = "選択中",
                                                                    tint = PrimaryEmerald,
                                                                    modifier = Modifier.size(18.dp)
                                                                )
                                                            }
                                                        }
                                                    },
                                                    onClick = {
                                                        viewModel.setStockClimateOverride(
                                                            currentHolding.code,
                                                            climate.takeUnless { it == defaultClimate }
                                                        )
                                                        climateMenuExpanded = false
                                                    },
                                                    modifier = Modifier.padding(horizontal = 6.dp)
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .background(if (isSelected) PrimaryEmerald.copy(alpha = 0.1f) else Color.Transparent),
                                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = SurfaceContainer),
                            border = BorderStroke(1.dp, BorderColor.copy(alpha = 0.65f))
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CardGiftcard, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("株主優待", color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        "優待利回り ${benefitYield?.let { "+${String.format(Locale.JAPAN, "%.2f", it)}%" } ?: "—"}",
                                        color = PrimaryEmerald,
                                        fontSize = AppTextSize.caption,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text("優待の名前と相場金額を記録できます。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)

                                displayedBenefits.forEachIndexed { index, benefit ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                            .background(SurfaceContainerLowest)
                                            .border(1.dp, PrimaryEmerald.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                            .clickable { editingBenefitIndex = if (editingBenefitIndex == index) -1 else index }
                                    .padding(start = 6.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp))
                                                .background(PrimaryEmerald.copy(alpha = 0.14f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.CardGiftcard, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(benefit.name.ifBlank { "優待名未設定" }, color = OnSurface, fontWeight = FontWeight.Bold, maxLines = 1)
                                            Text("年間相当額", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                                        }
                                        Text(
                                            "¥${benefit.marketValue.toLongOrNull()?.let { yenFormat.format(it) } ?: "0"}",
                                            color = PrimaryEmerald,
                                            fontSize = AppTextSize.body,
                                            fontWeight = FontWeight.Bold
                                        )
                                        IconButton(
                                            onClick = {
                                                viewModel.setShareholderBenefits(
                                                    currentHolding.code,
                                                    displayedBenefits.filterIndexed { itemIndex, _ -> itemIndex != index }
                                                )
                                                editingBenefitIndex = -1
                                            },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "${benefit.name.ifBlank { "株主優待" }}を削除", tint = OnSurfaceVariant)
                                        }
                                    }
                                    if (editingBenefitIndex == index) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedTextField(
                                                value = benefit.name,
                                                onValueChange = { value ->
                                                    val updated = displayedBenefits.toMutableList()
                                                    updated[index] = benefit.copy(name = value)
                                                    viewModel.setShareholderBenefits(currentHolding.code, updated)
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                placeholder = { Text("優待名", fontSize = AppTextSize.body) },
                                                singleLine = true,
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            OutlinedTextField(
                                                value = benefit.marketValue,
                                                onValueChange = { value ->
                                                    val updated = displayedBenefits.toMutableList()
                                                    updated[index] = benefit.copy(marketValue = value.filter(Char::isDigit))
                                                    viewModel.setShareholderBenefits(currentHolding.code, updated)
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                placeholder = { Text("相場金額（円）", fontSize = AppTextSize.body) },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = newBenefitName,
                                    onValueChange = { newBenefitName = it },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    placeholder = { Text("優待名", fontSize = AppTextSize.body) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                OutlinedTextField(
                                    value = newBenefitValue,
                                    onValueChange = { newBenefitValue = it.filter(Char::isDigit) },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    placeholder = { Text("相場金額（円）", fontSize = AppTextSize.body) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(14.dp)
                                )
                                Button(
                                    onClick = {
                                        viewModel.setShareholderBenefits(
                                            currentHolding.code,
                                            displayedBenefits + ShareholderBenefit(newBenefitName.trim(), newBenefitValue)
                                        )
                                        newBenefitName = ""
                                        newBenefitValue = ""
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    enabled = newBenefitName.isNotBlank(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHigh, contentColor = PrimaryEmerald),
                                    border = BorderStroke(0.5.dp, BorderBlue)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("優待を追加", fontWeight = FontWeight.Bold)
                                }

                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLowest),
                                    border = BorderStroke(0.5.dp, BorderBlue)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Default.Percent, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("配当＋優待 合計実質利回り ", color = OnSurface, fontSize = AppTextSize.dense)
                                                Text(
                                                    combinedYield?.let { "${String.format(Locale.JAPAN, "%.2f", it)}%" } ?: if (currentDpsUnavailable) "未取得" else "—",
                                                    color = PrimaryEmerald,
                                                    fontSize = AppTextSize.metric,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                            Text(
                                                if (currentDpsUnavailable) "配当データ未取得のため合計未取得" else "年間 ¥${yenFormat.format(combinedAnnualValue.coerceAtLeast(0.0).toLong())} 相当",
                                                color = OnSurfaceVariant,
                                                fontSize = AppTextSize.dense
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }


            // 6. Action buttons
            item {
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onOpenAddHolding(currentHolding.code) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, BorderBlue)
                    ) {
                        Icon(
                            imageVector = if (isOwnedHolding) Icons.Default.Edit else Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = OnSurface
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isOwnedHolding) stringResource(R.string.stock_detail_text_77) else stringResource(R.string.stock_detail_text_89),
                            color = OnSurface,
                            fontSize = AppTextSize.caption,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Button(
                        onClick = { showDeleteHoldingConfirmation = true },
                        enabled = isOwnedHolding,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, BorderBlue)
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = ErrorRed)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.stock_detail_text_78), color = ErrorRed, fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold)
                    }
                }
            }

            item {
                Button(
                    onClick = { showBuyUpSimulator = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald)
                ) {
                    Icon(Icons.Default.Calculate, contentDescription = null, tint = OnPrimary)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.stock_detail_text_12), color = OnPrimary, fontWeight = FontWeight.Bold)
                }
            }


            item {
                Spacer(modifier = Modifier.height(60.dp))
            }
        }
    }

    if (showBuyUpSimulator) {
        BuyUpSimulatorSheet(
            currentHolding = currentHolding,
            currentDpsUnavailable = currentDpsUnavailable,
            taxRateMode = taxRateMode,
            exchangeRate = exchangeRate,
            simAddedSharesInput = simAddedSharesInput,
            onSharesChange = { simAddedSharesInput = it },
            onDismiss = { showBuyUpSimulator = false }
        )
    }

    if (showDividendHistoryEditor) {
        DividendHistoryEditorSheet(
            currency = currentHolding.currency,
            draftRows = dividendHistoryDraft,
            onDraftRowsChange = { dividendHistoryDraft = it },
            onReset = {
                dividendHistoryDraft = dividendHistoryEditorDefaults.map { period ->
                    DividendHistoryEditDraft(
                        year = period.year,
                        stockPriceInput = period.stockPrice.toEditableStockPrice(currentHolding.code),
                        annualDividendInput = period.annualDividend.toEditableAmount(),
                        defaultStockPrice = period.stockPrice,
                        defaultAnnualDividend = period.annualDividend
                    )
                }
            },
            splitHistory = shareSplitHistory,
            splitHistoryLoading = shareSplitHistoryLoading,
            splitHistoryError = shareSplitHistoryError,
            onRetrySplitHistory = { shareSplitHistoryRetry++ },
            onDismiss = { showDividendHistoryEditor = false },
            onSave = { editedRows ->
                val defaultsByYear = dividendHistoryEditorDefaults.associateBy { it.year }
                val overrides = editedRows.mapNotNull { edited ->
                    val defaults = defaultsByYear[edited.year] ?: return@mapNotNull null
                    val editedPrice = edited.stockPrice
                    val editedDividend = edited.annualDividend
                    val priceChanged = !sameEditableAmount(editedPrice, defaults.stockPrice)
                    val dividendChanged = !sameEditableAmount(editedDividend, defaults.annualDividend)
                    if (!priceChanged && !dividendChanged) null else DividendHistoryOverride(
                        year = edited.year,
                        stockPrice = editedPrice.takeIf { priceChanged },
                        annualDividend = editedDividend.takeIf { dividendChanged },
                        hasStockPriceOverride = priceChanged,
                        hasAnnualDividendOverride = dividendChanged
                    )
                }
                viewModel.saveDividendHistoryOverrides(normalizedDividendCode, editedRows.map { it.year }.toSet(), overrides)
                showDividendHistoryEditor = false
            }
        )
    }

    if (showDeleteHoldingConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteHoldingConfirmation = false },
            title = {
                Text("保有銘柄を削除しますか？", color = OnSurface, fontWeight = FontWeight.Bold)
            },
            text = {
                Text("${currentHolding.name}（${currentHolding.code}）を保有銘柄から削除します。", color = OnSurfaceVariant)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteHoldingConfirmation = false
                        if (viewModel.removeHolding(currentHolding.id)) onHoldingRemoved(currentHolding)
                    }
                ) {
                    Text("削除", color = ErrorRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteHoldingConfirmation = false }) {
                    Text(stringResource(R.string.cancel), color = OnSurfaceVariant)
                }
            },
            containerColor = SurfaceContainer,
            titleContentColor = OnSurface,
            textContentColor = OnSurfaceVariant
        )
    }
}
