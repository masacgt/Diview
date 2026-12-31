package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import kotlin.math.pow
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Composable
internal fun MonthlyDividendEstimateCard(
    viewModel: DividendViewModel,
    holdings: List<Holding>,
    taxRateMode: String,
    selectedMonth: Int?,
    isPrivacyActive: Boolean,
    chartViewportBounds: Rect?,
    isTabSelected: Boolean
) {
    var chartBasis by remember { mutableStateOf(MonthlyDividendChartBasis.RECEIPT_MONTH) }
    val currencyFormat = NumberFormat.getNumberInstance(Locale.JAPAN)
    var showDividendInfo by remember { mutableStateOf(false) }
    var selectedQuarterIndex by remember { mutableStateOf<Int?>(null) }
    val dividendEventRevision by viewModel.dividendEventRevision.collectAsStateWithLifecycle()
    val forecastEndDate = LocalDate.now(ZoneId.of("Asia/Tokyo"))
    val forecastStartDate = forecastEndDate.minusYears(1)
    val monthlyByCategoryByBasis = remember(
        holdings,
        taxRateMode,
        dividendEventRevision,
        forecastStartDate,
        forecastEndDate
    ) {
        calculateMonthlyDividends(
            holdings, taxRateMode, forecastStartDate, forecastEndDate, viewModel::dividendEventsFor
        )
    }
    // The basis switch redistributes events across months; keep the average independent of bar animation values.
    val monthlyAverageAmount = remember(monthlyByCategoryByBasis) {
        monthlyByCategoryByBasis
            .getValue(MonthlyDividendChartBasis.EX_DIVIDEND_MONTH)
            .sumOf { categories -> categories.sum() } / 12.0
    }
    val targetMonthlyByCategory = monthlyByCategoryByBasis.getValue(chartBasis)
    var monthlyChartVisible by remember { mutableStateOf(false) }
    val monthlyValueAnimationSpec: AnimationSpec<Float> = if (monthlyChartVisible && isTabSelected) {
        tween(durationMillis = 280, easing = FastOutSlowInEasing)
    } else {
        snap()
    }
    val monthlyByCategory = mutableListOf<List<Double>>()
    targetMonthlyByCategory.forEachIndexed { monthIndex, categories ->
        val animatedCategories = mutableListOf<Double>()
        categories.forEachIndexed { categoryIndex, targetAmount ->
            val animatedAmount by animateFloatAsState(
                targetValue = targetAmount.toFloat(),
                animationSpec = monthlyValueAnimationSpec,
                label = "Monthly dividend amount $monthIndex $categoryIndex"
            )
            animatedCategories += animatedAmount.toDouble()
        }
        monthlyByCategory += animatedCategories
    }
    val targetMonthlyAmounts = targetMonthlyByCategory.map { it.sum() }
    val monthlyDividends = monthlyByCategory.mapIndexed { index, categories ->
        val month = index + 1
        val amount = categories.sum()
        val targetAmount = targetMonthlyAmounts[index]
        val label = when {
            targetAmount >= 1_000_000 -> String.format(Locale.JAPAN, "%.0f万", targetAmount / 10_000.0)
            targetAmount >= 10_000 -> String.format(Locale.JAPAN, "%.1f万", targetAmount / 10_000.0)
            targetAmount > 0 -> String.format(Locale.JAPAN, "%.1f千", targetAmount / 1_000.0)
            else -> "0"
        }
        Triple(month, amount, label)
    }
    val monthlyBarsProgress = remember { Animatable(1f) }
    LaunchedEffect(isTabSelected) {
        if (!isTabSelected) {
            monthlyBarsProgress.snapTo(1f)
            return@LaunchedEffect
        }
        monthlyBarsProgress.snapTo(0f)
        withFrameNanos { }
        if (monthlyChartVisible) {
            monthlyBarsProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.5f, stiffness = 300f)
            )
        } else {
            monthlyBarsProgress.snapTo(1f)
        }
    }
    val maxMonthlyAmount = remember(monthlyByCategoryByBasis) {
        monthlyByCategoryByBasis.values
            .flatMap { months -> months.map { it.sum() } }
            .maxOrNull()
            ?.coerceAtLeast(1.0)
            ?: 1.0
    }
    val quarterlyCashFlowAmounts = remember(monthlyDividends) {
        (0..3).map { quarterIndex ->
            monthlyDividends.drop(quarterIndex * 3).take(3).sumOf { it.second }
        }
    }
    val monthlyCashFlowTotal = quarterlyCashFlowAmounts.sum()
    val maxMonthSharePercent = remember(monthlyDividends, monthlyCashFlowTotal) {
        val maxMonthAmount = monthlyDividends.maxOfOrNull { it.second } ?: 0.0
        if (monthlyCashFlowTotal > 0.0) maxMonthAmount / monthlyCashFlowTotal * 100.0 else 0.0
    }
    val monthlyGridTargetStep = maxMonthlyAmount / 3.0
    val monthlyGridMagnitude = 10.0.pow(kotlin.math.floor(kotlin.math.log10(monthlyGridTargetStep)))
    val monthlyNormalizedGridStep = monthlyGridTargetStep / monthlyGridMagnitude
    val monthlyGridStepMultiplier = when {
        monthlyNormalizedGridStep >= 5.0 -> 5.0
        monthlyNormalizedGridStep >= 2.0 -> 2.0
        else -> 1.0
    }
    val monthlyGridStep = monthlyGridMagnitude * monthlyGridStepMultiplier
    val monthlyGridCount = kotlin.math.floor(maxMonthlyAmount / monthlyGridStep).toInt()
    val monthlyGridColor = BorderColor
    val monthlySelectionColor = PrimaryEmerald
    val monthlyChartCanvasHeight = 136.dp
    val monthlyBarAreaBottomFraction = .90f
    val monthlyBarAreaHeightFraction = .62f
    val monthlyPlotHeight = monthlyChartCanvasHeight * monthlyBarAreaHeightFraction
    val monthlyAmountLabelTopOffset = 24.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
    val monthlyAmountLabelSlotHeight = 16.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
    val monthlyAxisGap = 3.dp
    val monthlyAxisLabelHeight = monthlyAmountLabelSlotHeight
    val monthlyAxisInset = monthlyAxisGap + monthlyAxisLabelHeight
    val monthlyChartHeight = monthlyChartCanvasHeight + monthlyAxisInset
    val monthlyBarStaggerStep = if (monthlyDividends.size > 1) .32f / (monthlyDividends.size - 1) else 0f

    LaunchedEffect(chartBasis) {
        selectedQuarterIndex = null
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = CardDark),
        border = BorderStroke(1.dp, BorderBlue)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.DateRange, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.annual_dividend_text_6), fontSize = AppTextSize.body, fontWeight = FontWeight.ExtraBold, color = OnSurface)
                    Box {
                        IconButton(
                            onClick = { showDividendInfo = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = stringResource(R.string.annual_dividend_info_content_description),
                                tint = OnSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showDividendInfo,
                            onDismissRequest = { showDividendInfo = false },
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
                                    stringResource(R.string.annual_dividend_info_description),
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.caption,
                                    lineHeight = 20.sp
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(SurfaceContainer)
                    .padding(3.dp)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                MonthlyDividendChartBasis.entries.forEach { basis ->
                    val isSelected = chartBasis == basis
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (isSelected) PrimaryEmerald else Color.Transparent)
                            .selectable(
                                selected = isSelected,
                                onClick = { chartBasis = basis },
                                role = Role.Tab
                            )
                            .heightIn(min = 42.dp)
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(
                                when (basis) {
                                    MonthlyDividendChartBasis.EX_DIVIDEND_MONTH ->
                                        R.string.annual_dividend_month_mode_ex_dividend
                                    MonthlyDividendChartBasis.RECEIPT_MONTH ->
                                        R.string.annual_dividend_month_mode_receipt
                                }
                            ),
                            color = if (isSelected) OnPrimary else OnSurfaceVariant,
                            fontSize = AppTextSize.body,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth().height(monthlyChartHeight)
                    .reportViewportVisibility(chartViewportBounds) { monthlyChartVisible = it }
                    .drawBehind {
                    val plotBottom = monthlyChartCanvasHeight.toPx() * monthlyBarAreaBottomFraction
                    val plotHeight = monthlyPlotHeight.toPx()
                    (0..monthlyGridCount).forEach { guideIndex ->
                        val guideAmount = guideIndex * monthlyGridStep
                        val y = plotBottom - plotHeight * (guideAmount / maxMonthlyAmount).toFloat()
                        drawLine(monthlyGridColor, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                    selectedMonth?.takeIf { selectedQuarterIndex == null }?.let { month ->
                        val selectedIndex = monthlyDividends.indexOfFirst { it.first == month }
                        if (selectedIndex >= 0) {
                            val groupWidth = size.width / monthlyDividends.size
                            val highlightLeft = groupWidth * (selectedIndex + .05f)
                            val highlightSize = Size(groupWidth * .9f, monthlyChartCanvasHeight.toPx())
                            drawRoundRect(
                                color = monthlySelectionColor.copy(alpha = .08f),
                                topLeft = Offset(highlightLeft, 0f),
                                size = highlightSize,
                                cornerRadius = CornerRadius(6.dp.toPx())
                            )
                            drawRoundRect(
                                color = monthlySelectionColor.copy(alpha = .35f),
                                topLeft = Offset(highlightLeft, 0f),
                                size = highlightSize,
                                cornerRadius = CornerRadius(6.dp.toPx()),
                                style = Stroke(1.dp.toPx())
                            )
                        }
                    }
                },
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.Bottom
            ) {
                monthlyDividends.forEachIndexed { index, (month, amount, label) ->
                    val isSelected = selectedMonth == month
                    val heightFraction = (amount / maxMonthlyAmount).toFloat().coerceIn(0.0f, 1.0f)
                    val stagger = index * monthlyBarStaggerStep
                    val barProgress = ((monthlyBarsProgress.value - stagger) / (1f - stagger)).coerceAtLeast(0f)
                    val animatedHeightFraction = heightFraction * barProgress

                    Column(
                        modifier = Modifier.weight(1f).height(monthlyChartHeight).clickable {
                            selectedQuarterIndex = null
                            viewModel.selectMonth(month)
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().height(monthlyChartCanvasHeight)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(monthlyChartCanvasHeight * monthlyBarAreaBottomFraction)
                                    .align(Alignment.TopCenter),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                if (animatedHeightFraction > 0f) {
                                    Column(
                                        modifier = Modifier
                                            .widthIn(max = 32.dp)
                                            .fillMaxWidth()
                                            .height(monthlyPlotHeight * animatedHeightFraction)
                                            .clip(RoundedCornerShape(4.dp)),
                                        verticalArrangement = Arrangement.Bottom
                                    ) {
                                        val categories = monthlyByCategory[month - 1]
                                        listOf(2, 1, 0).forEach { categoryIndex ->
                                            val categoryAmount = categories[categoryIndex]
                                            if (categoryAmount > 0.0 && amount > 0.0) {
                                                val categoryColor = when (categoryIndex) {
                                                    0 -> NeonGreenLight
                                                    1 -> SkyBlue
                                                    else -> ChartBlue
                                                }
                                                Box(
                                                    Modifier.fillMaxWidth()
                                                        .weight((categoryAmount / amount).toFloat())
                                                        .background(Brush.verticalGradient(listOf(categoryColor, categoryColor.copy(alpha = .45f))))
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Crossfade(
                                targetState = label,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(monthlyAmountLabelSlotHeight)
                                    .align(Alignment.TopCenter)
                                    .offset(y = monthlyChartCanvasHeight * (monthlyBarAreaBottomFraction - animatedHeightFraction * monthlyBarAreaHeightFraction) - monthlyAmountLabelTopOffset),
                                animationSpec = tween(durationMillis = 140),
                                label = "Monthly dividend amount label"
                            ) { displayedLabel ->
                                Text(
                                    text = displayedLabel,
                                    modifier = Modifier.fillMaxSize(),
                                    fontSize = AppTextSize.chartLabel,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isSelected) PrimaryEmerald else OnSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    softWrap = false
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(monthlyAxisGap))
                        Box(
                            modifier = Modifier.fillMaxWidth().height(monthlyAxisLabelHeight),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.annual_dividend_1_s, month),
                                modifier = Modifier.fillMaxWidth(),
                                fontSize = AppTextSize.dense,
                                fontWeight = if (isSelected) FontWeight.Black else FontWeight.Bold,
                                color = if (isSelected) NeonGreenLight else SoftGray,
                                textAlign = TextAlign.Center,
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = BorderBlue, thickness = 0.5.dp)
            Spacer(modifier = Modifier.height(8.dp))
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(NeonGreenLight))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(stringResource(R.string.japanese_stocks), fontSize = AppTextSize.dense, color = SoftGray)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(SkyBlue))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(stringResource(R.string.us_stocks), fontSize = AppTextSize.dense, color = SoftGray)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(ChartBlue))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(stringResource(R.string.funds), fontSize = AppTextSize.dense, color = SoftGray)
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = NeonGreen.copy(alpha = 0.15f),
                    border = BorderStroke(0.5.dp, NeonGreen.copy(alpha = 0.3f))
                ) {
                    Text(
                        text = selectedMonth?.let { month ->
                            val amount = monthlyDividends.firstOrNull { it.first == month }?.second ?: 0.0
                            "${month}月: ¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(amount)}"
                        } ?: "月平均: ¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(monthlyAverageAmount)}",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        color = NeonGreenLight,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            QuarterlyCashFlowComparison(
                quarterlyAmounts = quarterlyCashFlowAmounts,
                totalMonthlyAmount = monthlyCashFlowTotal,
                maxMonthSharePercent = maxMonthSharePercent,
                isPrivacyActive = isPrivacyActive,
                currencyFormat = currencyFormat,
                selectedQuarterIndex = selectedQuarterIndex,
                onQuarterSelected = { selectedQuarterIndex = it }
            )
        }
    }
}

@Composable
private fun QuarterlyCashFlowComparison(
    quarterlyAmounts: List<Double>,
    totalMonthlyAmount: Double,
    maxMonthSharePercent: Double,
    isPrivacyActive: Boolean,
    currencyFormat: NumberFormat,
    selectedQuarterIndex: Int?,
    onQuarterSelected: (Int?) -> Unit
) {
    val quarterColors = listOf(PrimaryEmeraldContainer, SecondaryIndigo, SkyBlue, AccentAmber)
    val maxMonthShareText = if (isPrivacyActive) "•••%" else String.format(Locale.JAPAN, "%.1f%%", maxMonthSharePercent)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = SurfaceContainer,
        border = BorderStroke(1.dp, BorderBlue)
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.Default.PieChart, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                Text(
                    stringResource(R.string.annual_dividend_quarterly_cashflow_title),
                    modifier = Modifier.weight(1f),
                    color = OnSurface,
                    fontSize = AppTextSize.dense,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SecondaryIndigo.copy(alpha = 0.14f)
                ) {
                    Text(
                        stringResource(R.string.annual_dividend_quarterly_max_month_share, maxMonthShareText),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        color = SecondaryIndigo,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.fillMaxWidth()
                    .height(15.dp)
                    .clip(CircleShape)
                    .background(BorderBlue)
            ) {
                if (totalMonthlyAmount > 0.0) {
                    Row(Modifier.fillMaxSize()) {
                        quarterlyAmounts.forEachIndexed { index, amount ->
                            if (amount > 0.0) {
                                val isSelected = selectedQuarterIndex == index
                                val emphasisProgress by animateFloatAsState(
                                    targetValue = if (isSelected) 1f else 0f,
                                    label = "Quarterly cash flow emphasis $index"
                                )
                                Box(
                                    Modifier.weight((amount / totalMonthlyAmount).toFloat())
                                        .fillMaxHeight()
                                        .padding(horizontal = 0.5.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .height((9f + 6f * emphasisProgress).dp)
                                            .clip(CircleShape)
                                            .background(quarterColors[index])
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                quarterlyAmounts.forEachIndexed { index, amount ->
                    val firstMonth = index * 3 + 1
                    val lastMonth = firstMonth + 2
                    val sharePercent = if (totalMonthlyAmount > 0.0) amount / totalMonthlyAmount * 100.0 else 0.0
                    val amountText = if (isPrivacyActive) "¥••••" else "¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(amount)}"
                    val percentageText = if (isPrivacyActive) "•••%" else String.format(Locale.JAPAN, "%.1f%%", sharePercent)

                    Surface(
                        modifier = Modifier.weight(1f).clickable {
                            onQuarterSelected(if (selectedQuarterIndex == index) null else index)
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = BackgroundDark,
                        border = BorderStroke(0.5.dp, BorderColor)
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                stringResource(R.string.annual_dividend_quarterly_quarter_label, index + 1, firstMonth, lastMonth),
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                amountText,
                                color = OnSurface,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                fontFamily = AppNumericFontFamily,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                percentageText,
                                color = quarterColors[index],
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}
