package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import kotlin.math.pow
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@Suppress("UNUSED_PARAMETER") // Keep callers compatible; the historical estimate now uses its own eligible scope.
@Composable
internal fun CompoundingSimulationSection(
    viewModel: DividendViewModel,
    holdings: List<com.kurogane.dividend.model.Holding>,
    taxRateMode: String,
    totalAnnualDiv: Double,
    totalCost: Double,
    isPrivacyActive: Boolean,
    chartViewportBounds: Rect?,
    isTabSelected: Boolean
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val financialData by viewModel.financialData.collectAsStateWithLifecycle()
    LaunchedEffect(holdings.map { it.code }) { viewModel.refreshAnalysisFinancialDataIfDue() }
    val currentYear by viewModel.financialCalendarYear.collectAsStateWithLifecycle()
    val comparisonYears = remember(holdings, financialData, taxRateMode, currentYear) {
        com.kurogane.dividend.model.DividendHistory.calculate(holdings, financialData, (currentYear - 5) until currentYear, taxRateMode) +
            com.kurogane.dividend.model.DividendHistory.currentEstimate(holdings, currentYear, taxRateMode)
    }
    val years = remember(comparisonYears) { comparisonYears.drop(1) }
    var annualChartVisible by remember { mutableStateOf(false) }
    val annualBarsProgress = remember { Animatable(1f) }
    LaunchedEffect(isTabSelected) {
        if (!isTabSelected) {
            annualBarsProgress.snapTo(1f)
            return@LaunchedEffect
        }
        annualBarsProgress.snapTo(0f)
        withFrameNanos { }
        if (annualChartVisible) {
            annualBarsProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.5f, stiffness = 300f)
            )
        } else {
            annualBarsProgress.snapTo(1f)
        }
    }
    val format = NumberFormat.getNumberInstance(Locale.JAPAN)
    fun money(value: Double?): String = if (value == null) "未取得" else if (isPrivacyActive) "¥••••" else "¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(value)}"
    fun compactMoney(value: Double): String {
        val absoluteValue = kotlin.math.abs(value)
        return when {
            absoluteValue >= 1_000_000_000_000.0 -> String.format(Locale.JAPAN, "%.1f兆", value / 1_000_000_000_000.0)
            absoluteValue >= 100_000_000.0 -> String.format(Locale.JAPAN, "%.1f億", value / 100_000_000.0)
            absoluteValue >= 10_000.0 -> String.format(Locale.JAPAN, "%.1f万", value / 10_000.0)
            else -> "¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(value)}"
        }
    }
    var selectedYearIndex by remember { mutableIntStateOf(4) }
    val trend = remember(years) { com.kurogane.dividend.model.DividendHistory.historicalTrend(years) }
    val firstPoint = trend.first
    val latestPoint = trend.last
    val increaseAmount = trend.increaseAmount
    val increaseRate = trend.increaseRate
    val cagr = trend.cagr
    val averageAnnualIncrease = trend.averageAnnualIncrease
    val maxValue = years.mapNotNull { it.amount }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
    val selectedIndex = selectedYearIndex.coerceIn(years.indices)
    val selectedYear = years[selectedIndex]
    fun signedMoney(value: Double?): String = when {
        value == null -> "未取得"
        isPrivacyActive -> "••••"
        value > 0 -> "+¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(value)}"
        value < 0 -> "−¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(kotlin.math.abs(value))}"
        else -> "¥0"
    }
    fun compactSignedMoney(value: Double?): String = when {
        value == null -> "未取得"
        isPrivacyActive -> "••••"
        value > 0 -> "+${compactMoney(value)}"
        value < 0 -> "−${compactMoney(kotlin.math.abs(value))}"
        else -> "¥0"
    }
    fun signedPercent(value: Double?): String = value?.let { String.format(Locale.JAPAN, "%+.2f%%", it) } ?: "未取得"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
            border = BorderStroke(1.dp, BorderColor)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Timeline, null, tint = PrimaryEmerald, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.annual_dividend_text_29), color = OnSurface, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(4.dp))
                        AnnualDividendHistoryInfo(stringResource(R.string.annual_dividend_text_32))
                    }
                    Surface(shape = RoundedCornerShape(8.dp), color = PrimaryEmerald.copy(alpha = .15f)) {
                        Text(stringResource(R.string.annual_dividend_text_31), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                }
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(PrimaryEmerald))
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.annual_dividend_text_40), color = OnSurface, fontSize = AppTextSize.dense)
                    }
                }
                val referenceHoldings = holdings.filter { it.shares > 0 && financialData[it.code]?.annualReference != null }
                if (referenceHoldings.isNotEmpty()) {
                    Text("年間予想を確認できない銘柄は、直近の年間実績を参考に集計しています。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                }
                Text("国内株の現在の保有明細が対象。取得件数が不足した年や決算期参考の年は比較せず、過去年の増加率は実績のみで計算します。当年の前年差は見込との差です。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                val restored = holdings.filter { h -> financialData[h.code]?.fiscalHistoryReferences?.keys?.any { it in currentYear-4 until currentYear } == true }
                if (restored.isNotEmpty()) {
                    val codes = if (isPrivacyActive) "一部銘柄" else restored.map { it.code }.distinct().joinToString("、")
                    Text("${codes}の暦年データがない年は、分割・併合調整後の決算期実績を参考に集計しています。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                }
                val excludedCodes = holdings.filter { holding ->
                    holding.shares > 0 && holding.category == com.kurogane.dividend.model.Category.JAPAN &&
                        financialData[holding.code]?.dividendShareBasisStatus == "unverified_incomplete_corporate_action_history"
                }.map { it.code }.distinct()
                if (excludedCodes.isNotEmpty()) {
                    val excluded = if (isPrivacyActive) "一部銘柄" else excludedCodes.joinToString("、")
                    Text("${excluded}は株式分割・併合の調整を確認できないため、過去年の集計から除外しています。",
                        color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                }
                val chartColor = PrimaryEmerald
                val chartGridColor = BorderColor
                val barAreaBottomFraction = .94f
                val barAreaHeightFraction = .76f
                val targetGridStep = maxValue / 3.0
                val gridMagnitude = 10.0.pow(kotlin.math.floor(kotlin.math.log10(targetGridStep)))
                val normalizedGridStep = targetGridStep / gridMagnitude
                val gridStepMultiplier = when {
                    normalizedGridStep >= 5.0 -> 5.0
                    normalizedGridStep >= 2.0 -> 2.0
                    else -> 1.0
                }
                val amountGuideStep = gridMagnitude * gridStepMultiplier
                val amountGuideCount = kotlin.math.floor(maxValue / amountGuideStep).toInt()
                Column(Modifier.fillMaxWidth()) {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().height(136.dp)
                        .reportViewportVisibility(chartViewportBounds) { annualChartVisible = it }
                ) {
                val chartHeight = 136.dp
                val labelTopOffset = 24.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
                val groupWidth = maxWidth / years.size
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(chartHeight)
                        .pointerInput(years.size) {
                            detectTapGestures { tap ->
                                if (size.width > 0) {
                                    selectedYearIndex = (tap.x / size.width * years.size)
                                        .toInt()
                                        .coerceIn(years.indices)
                                }
                            }
                        }
                ) {
                    val plotBottom = size.height * barAreaBottomFraction
                    val plotHeight = size.height * barAreaHeightFraction
                    (0..amountGuideCount).forEach { guideIndex ->
                        val guideAmount = guideIndex * amountGuideStep
                        val y = plotBottom - plotHeight * (guideAmount / maxValue).toFloat()
                        drawLine(chartGridColor, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                    val count = years.size
                    val canvasGroupWidth = size.width / count
                    years.forEachIndexed { index, point ->
                        val centerX = canvasGroupWidth * (index + .5f)
                        val stagger = index * 0.08f
                        val barProgress = ((annualBarsProgress.value - stagger) / (1f - stagger)).coerceAtLeast(0f)
                        val normalizedHeight = point.amount?.let { (it / maxValue).toFloat().coerceIn(0f, 1f) } ?: 0f
                        val barHeight = normalizedHeight * plotHeight * barProgress
                        if (index == selectedIndex) {
                            drawRoundRect(chartColor.copy(alpha = .08f), Offset(centerX - canvasGroupWidth * .45f, 0f), Size(canvasGroupWidth * .9f, size.height), cornerRadius = CornerRadius(6.dp.toPx()))
                            drawRoundRect(chartColor.copy(alpha = .35f), Offset(centerX - canvasGroupWidth * .45f, 0f), Size(canvasGroupWidth * .9f, size.height), cornerRadius = CornerRadius(6.dp.toPx()), style = Stroke(1.dp.toPx()))
                        }
                        if (barHeight > 0f) {
                            drawRoundRect(Brush.verticalGradient(listOf(chartColor, chartColor.copy(alpha = .45f)), startY = plotBottom - barHeight, endY = plotBottom), Offset(centerX - 16.dp.toPx(), plotBottom - barHeight), Size(32.dp.toPx(), barHeight), cornerRadius = CornerRadius(4.dp.toPx()))
                        }
                    }
                }
                if (!isPrivacyActive) {
                    years.forEachIndexed { index, point ->
                        point.amount?.let { amount ->
                            val stagger = index * 0.08f
                            val barProgress = ((annualBarsProgress.value - stagger) / (1f - stagger)).coerceAtLeast(0f)
                            val normalized = (amount / maxValue).toFloat().coerceIn(0f, 1f) * barProgress
                            Text(
                                text = compactMoney(amount),
                                modifier = Modifier
                                    .offset(
                                        x = groupWidth * (index + 0.5f) - 28.dp,
                                        y = chartHeight * (barAreaBottomFraction - normalized * barAreaHeightFraction) - labelTopOffset
                                    )
                                    .width(56.dp),
                                color = if (index == selectedIndex) PrimaryEmerald else OnSurfaceVariant,
                                fontSize = AppTextSize.chartLabel,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                }
                AdaptiveRow(Modifier.fillMaxWidth()) {
                    years.forEachIndexed { index, point ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(point.year.toString(), color = if (index == selectedIndex) PrimaryEmerald else OnSurfaceVariant,
                                fontSize = AppTextSize.dense, fontWeight = if (index == selectedIndex) FontWeight.Bold else FontWeight.Normal,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            Text("${point.covered}/${point.expected}件", fontSize = AppTextSize.caption,
                                color = OnSurfaceVariant, maxLines = 1, softWrap = false)
                            val coverageLabel = when {
                                point.pending > 0 -> stringResource(R.string.dividend_history_pending)
                                point.amount == null -> stringResource(R.string.not_available)
                                point.forecast -> if (point.completeCoverage) "見込" else "見込一部"
                                !point.completeCoverage -> "一部"
                                point.referenceCount > 0 -> "参考"
                                else -> null
                            }
                            if (coverageLabel != null) Text(coverageLabel, fontSize = AppTextSize.caption,
                                color = OnSurfaceVariant, maxLines = 1, softWrap = false)
                        }
                    }
                }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.annual_dividend_text_42), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        years.forEachIndexed { index, point ->
                            val yearChange = com.kurogane.dividend.model.DividendHistory.yearChange(comparisonYears.getOrNull(index), point)
                            val isSelected = index == selectedIndex
                            Card(Modifier.weight(1f).clickable { selectedYearIndex = index }, shape = RoundedCornerShape(8.dp), colors = CardDefaults.cardColors(containerColor = if (isSelected) SurfaceContainerHigh else BackgroundDark), border = BorderStroke(0.5.dp, BorderBlue)) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(stringResource(R.string.annual_dividend_1_s , point.year), color = if (isSelected) PrimaryEmerald else OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                    Text(
                                        compactSignedMoney(yearChange),
                                        color = if ((yearChange ?: 0.0) >= 0.0) StatusSuccess else ErrorRed,
                                        fontSize = AppTextSize.compact,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = BackgroundDark,
                    border = BorderStroke(0.5.dp, BorderColor),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (selectedYear.year == currentYear) {
                                    stringResource(R.string.annual_dividend_text_87, selectedYear.year)
                                } else {
                                    stringResource(R.string.annual_dividend_text_46, selectedYear.year)
                                },
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                            val amountLabel = when {
                                selectedYear.pending > 0 && selectedYear.amount == null -> stringResource(R.string.dividend_history_pending)
                                selectedYear.amount != null && !selectedYear.completeCoverage -> "一部 ${money(selectedYear.amount)}"
                                selectedYear.referenceCount > 0 -> "参考 ${money(selectedYear.amount)}"
                                else -> money(selectedYear.amount)
                            }
                            AnimatedContent(targetState = amountLabel,
                                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                                label = "Selected year dividend") { amount ->
                                Text(stringResource(R.string.annual_dividend_text_47, amount), color = OnSurface, fontWeight = FontWeight.Bold)
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "取得 ${selectedYear.covered}/${selectedYear.expected}件",
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                            if (selectedYear.pending > 0) {
                                Text(stringResource(R.string.dividend_history_pending), color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                            }
                            Text(stringResource(R.string.annual_dividend_text_49 , money(selectedYear.amount?.takeIf { selectedYear.comparable }?.div(12))), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                AdaptiveRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Card(Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = SurfaceContainerHigh), border = BorderStroke(0.5.dp, BorderBlue)) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Filled.TrendingUp, null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.annual_dividend_text_35), color = OnSurfaceVariant, fontSize = AppTextSize.dense, maxLines = 2)
                                }
                                Surface(shape = RoundedCornerShape(4.dp), color = PrimaryEmerald.copy(alpha = .15f)) {
                                    Text(signedPercent(increaseRate), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                                }
                            }
                            Text(signedMoney(increaseAmount), color = if ((increaseAmount ?: 0.0) >= 0.0) StatusSuccess else ErrorRed, fontSize = AppTextSize.metric, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                            Text(stringResource(R.string.annual_dividend_text_36, firstPoint?.year?.let { resources.getString(R.string.stock_detail_label_5, it.toString()) } ?: resources.getString(R.string.annual_dividend_label_20), latestPoint?.year?.let { resources.getString(R.string.stock_detail_label_5, it.toString()) } ?: resources.getString(R.string.annual_dividend_label_21)), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }
                    }
                    Card(Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = SurfaceContainerHigh), border = BorderStroke(0.5.dp, BorderBlue)) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Filled.ShowChart, null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.annual_dividend_text_37), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                            }
                            Text(cagr?.let { String.format(Locale.JAPAN, "%.2f%%", it) } ?: resources.getString(R.string.not_available), color = PrimaryEmerald, fontSize = AppTextSize.metric, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                            Text(stringResource(R.string.annual_dividend_text_39, signedMoney(averageAnnualIncrease)), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}
