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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.data.Tse33IndustryMaster
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.PortfolioDiagnosisGenerator
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import kotlin.math.atan2
import kotlin.math.sqrt
import java.util.Locale

data class DonutSliceData(
    val code: String,
    val name: String,
    val expectedDiv: Double,
    val sweepAngle: Float,
    val percentage: String,
    val color: Color
)

data class SectorGroupData(
    val name: String,
    val totalDiv: Double,
    val percentageVal: String,
    val rawPercentage: Float,
    val color: Color,
    val holdings: List<com.kurogane.dividend.model.Holding>
)

private enum class IndustryClimate { CYCLICAL, MIXED, DEFENSIVE }

private val cyclicalIndustries = setOf(
    "鉱業", "建設業", "繊維製品", "パルプ・紙", "石油・石炭製品", "ゴム製品", "ガラス・土石製品",
    "鉄鋼", "非鉄金属", "金属製品", "機械", "電気機器", "輸送用機器", "海運業", "空運業",
    "卸売業", "銀行業", "証券、商品先物取引業", "証券・商品先物", "証券・商品先物取引業", "証券業"
)
private val defensiveIndustries = setOf("食料品", "医薬品", "電気・ガス業", "陸運業", "情報・通信業", "情報・通信", "情報通信")
private val mixedIndustries = setOf(
    "水産・農林業", "化学", "精密機器", "その他製品", "倉庫・運輸関連業", "倉庫・運輸関連",
    "小売業", "保険業", "その他金融業", "不動産業", "サービス業"
)

private fun classifyIndustry(industryName: String?): IndustryClimate? {
    val name = industryName?.trim() ?: return null
    return when {
        name in cyclicalIndustries -> IndustryClimate.CYCLICAL
        name in defensiveIndustries -> IndustryClimate.DEFENSIVE
        name in mixedIndustries -> IndustryClimate.MIXED
        else -> null // ETFs and sectors outside the requested TSE classifications are excluded.
    }
}

private fun classifyStockClimate(climate: com.kurogane.dividend.model.StockClimate?): IndustryClimate? = when (climate) {
    com.kurogane.dividend.model.StockClimate.CYCLICAL -> IndustryClimate.CYCLICAL
    com.kurogane.dividend.model.StockClimate.DEFENSIVE -> IndustryClimate.DEFENSIVE
    com.kurogane.dividend.model.StockClimate.NEUTRAL -> IndustryClimate.MIXED
    null -> null
}

private data class SectorCompositionRow(
    val name: String,
    val holdings: List<com.kurogane.dividend.model.Holding>,
    val dividendTotal: Double,
    val valuationTotal: Double,
    val color: Color
)

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
internal fun CompositionAnalysisSection(holdings: List<com.kurogane.dividend.model.Holding>, taxRateMode: String, totalAssets: Double, totalAnnualDiv: Double, compositionThreshold: Int, compositionOtherEnabled: Boolean, viewModel: DividendViewModel, onNavigateToDetail: (String) -> Unit) {
    var isVisible by remember { mutableStateOf(false) }
    var chartMode by remember(viewModel) { mutableStateOf(viewModel.compositionChartMode.value) } // "holding", "dividend", or "yield"
    var yieldBasis by remember { mutableStateOf("current") } // "current" or "cost"
    var yieldBasisMenuExpanded by remember { mutableStateOf(false) }
    var sectorValueMode by remember { mutableStateOf("valuation") } // "valuation" or "dividend"
    val context = LocalContext.current
    val industriesByCode = remember(context) { Tse33IndustryMaster.industries(context) }
    val stockClimateOverrides by viewModel.stockClimateOverrides.collectAsStateWithLifecycle()

    fun climateForHolding(holding: com.kurogane.dividend.model.Holding): IndustryClimate? {
        if (holding.category != com.kurogane.dividend.model.Category.JAPAN) return null
        val code = Tse33IndustryMaster.normalizeCode(holding.code) ?: return null
        return classifyStockClimate(stockClimateOverrides[code])
            ?: classifyIndustry(industriesByCode[code])
    }

    LaunchedEffect(chartMode) {
        isVisible = false
        withFrameNanos { }
        isVisible = true
    }

    val animatedProgress by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0f,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "donutAnimation"
    )

    // 1. Group / Map Holdings to expected dividends and valuations in JPY optimized with remember
    val mappedHoldings = remember(holdings, chartMode, yieldBasis, taxRateMode) {
        holdings
            .map { h ->
                val rate = if (h.currency == "$") 150.0 else 1.0
                val expectedDiv = h.getEffectiveAnnualDividend(taxRateMode)
                val valuation = h.totalValuation
                Triple(h, expectedDiv, valuation)
            }
            .filter {
                when (chartMode) {
                    "dividend" -> it.second > 0.0
                    "holding" -> it.third > 0.0
                    else -> (if (yieldBasis == "cost") it.first.liveYoc else it.first.liveYield) > 0.0
                }
            }
            .sortedByDescending {
                when (chartMode) {
                    "dividend" -> it.second
                    "holding" -> it.third
                    else -> if (yieldBasis == "cost") it.first.liveYoc else it.first.liveYield
                }
            }
    }

    val totalChartValue = remember(mappedHoldings, chartMode, yieldBasis) {
        mappedHoldings.sumOf {
            when (chartMode) {
                "dividend" -> it.second
                "holding" -> it.third
                else -> if (yieldBasis == "cost") it.first.liveYoc else it.first.liveYield
            }
        }
    }
    val totalPortfolioDividend = remember(mappedHoldings) { mappedHoldings.sumOf { it.second } }

    // Color definitions
    val sliceColors = listOf(
        PrimaryEmeraldContainer, // Emerald
        SkyBlue, // Sky Blue
        SecondaryIndigo, // Indigo
        ErrorRed, // Rose
        AccentAmber, // Amber
        ChartPurple,
        ChartCyan,
        ErrorRed, // Pink
        OnSurfaceVariant  // Gray
    )

    // Build Donut Slice Objects
    val donutSlices = remember(mappedHoldings, chartMode, yieldBasis, compositionThreshold, compositionOtherEnabled, totalChartValue, context) {
        val compositionValues = mappedHoldings.map {
            when (chartMode) {
                "dividend" -> it.second
                "holding" -> it.third
                else -> if (yieldBasis == "cost") it.first.liveYoc else it.first.liveYield
            }
        }
        com.kurogane.dividend.model.PortfolioMath.compositionGroups(compositionValues, compositionThreshold, compositionOtherEnabled)
            .mapIndexed { index, group ->
                val itemVal = group.sumOf { compositionValues[it] }
                val ratio = if (totalChartValue > 0.0) itemVal / totalChartValue else 0.0
                val isOther = compositionOtherEnabled && totalChartValue > 0.0 && group.all { compositionValues[it] / totalChartValue * 100 < compositionThreshold }
                val holding = mappedHoldings[group.first()].first
                DonutSliceData(
                    code = if (isOther) "__other__" else holding.code,
                    name = if (isOther) context.getString(R.string.composition_other, group.size) else holding.name,
                    expectedDiv = itemVal,
                    sweepAngle = (ratio * 360).toFloat(),
                    percentage = String.format(Locale.JAPAN, "%.1f%%", ratio * 100),
                    color = if (isOther) sliceColors.last() else sliceColors[index % sliceColors.size]
                )
            }
    }

    var activeStockCode by remember { mutableStateOf<String?>(null) }

    // Reset active stock selection on load/mode switch to display totals by default
    LaunchedEffect(holdings, chartMode, yieldBasis, compositionThreshold, compositionOtherEnabled) {
        activeStockCode = null
    }

    val activeSlice = donutSlices.find { it.code == activeStockCode }

    // 2. Group holdings by sector optimized with remember
    val sectorGroups = remember(holdings, taxRateMode) {
        holdings
            .map { h ->
                val expectedDiv = h.getEffectiveAnnualDividend(taxRateMode)
                h to expectedDiv
            }
            .filter { it.second > 0.0 }
            .groupBy { (holding, _) ->
                val fullSector = holding.sector
                if (fullSector.contains("•")) {
                    fullSector.split("•").last().trim()
                } else if (fullSector.contains("·")) {
                    fullSector.split("·").first().trim()
                } else {
                    fullSector
                }
            }
            .map { (sectorName, list) ->
                val totalDiv = list.sumOf { it.second }
                sectorName to (totalDiv to list.map { it.first })
            }
            .sortedByDescending { it.second.first }
    }

    val totalSectorDividend = remember(sectorGroups) { sectorGroups.sumOf { it.second.first } }

    val formattedSectors = remember(sectorGroups) {
        sectorGroups.mapIndexed { index, (sectorName, pair) ->
        val (totalDiv, secHoldings) = pair
        val ratio = if (totalSectorDividend > 0.0) totalDiv / totalSectorDividend else 0.0
        val percentageVal = String.format(java.util.Locale.JAPAN, "%.1f%%", ratio * 100.0)
        val color = sliceColors[index % sliceColors.size]

        SectorGroupData(
            name = sectorName,
            totalDiv = totalDiv,
            percentageVal = percentageVal,
            rawPercentage = (ratio * 100.0).toFloat(),
            color = color,
            holdings = secHoldings
        )
        }
    }

    val sectorCompositionRows = remember(holdings, taxRateMode) {
        holdings.groupBy { holding ->
            val rawSector = holding.sector
            when {
                rawSector.contains("•") -> rawSector.split("•").last().trim()
                rawSector.contains("·") -> rawSector.split("·").first().trim()
                else -> rawSector.trim().ifBlank { "その他" }
            }
        }.entries.mapIndexed { index, entry ->
            val name = entry.key
            val sectorHoldings = entry.value
            SectorCompositionRow(
                name = name,
                holdings = sectorHoldings,
                dividendTotal = sectorHoldings.sumOf { it.getEffectiveAnnualDividend(taxRateMode) },
                valuationTotal = sectorHoldings.sumOf { it.totalValuation },
                color = sliceColors[index % sliceColors.size]
            )
        }
    }
    val sectorCompositionTotal = sectorCompositionRows.sumOf {
        if (sectorValueMode == "valuation") it.valuationTotal else it.dividendTotal
    }

    // Sectors Expanded Accordion State
    val expandedSectors = remember { mutableStateMapOf<String, Boolean>() }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // A. Donut Composition Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Default.DonutLarge,
                            contentDescription = null,
                            tint = PrimaryEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.annual_dividend_text_8),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = OnSurface
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        AnnualDividendHistoryInfo(
                            description = stringResource(R.string.annual_dividend_composition_info_description),
                            contentDescription = stringResource(R.string.annual_dividend_composition_info_content_description)
                        )
                    }

                    // Pill Toggle Switch: 構成比率 / 配当比率 / 利回り率
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(SurfaceContainerHigh)
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (chartMode == "holding") PrimaryEmerald else Color.Transparent)
                                .animateContentSize(animationSpec = tween(190))
                                .clickable {
                                    if (viewModel.setCompositionChartMode("holding")) chartMode = "holding"
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        ) {
                            Text(
                                stringResource(R.string.annual_dividend_text_9),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (chartMode == "holding") OnPrimary else OnSurfaceVariant,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = AppTextSize.dense
                                )
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (chartMode == "dividend") PrimaryEmerald else Color.Transparent)
                                .animateContentSize(animationSpec = tween(190))
                                .clickable {
                                    if (viewModel.setCompositionChartMode("dividend")) chartMode = "dividend"
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        ) {
                            Text(
                                stringResource(R.string.annual_dividend_text_10),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (chartMode == "dividend") OnPrimary else OnSurfaceVariant,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = AppTextSize.dense
                                )
                            )
                        }
                        Box(
                            modifier = Modifier.animateContentSize(animationSpec = tween(190))
                        ) {
                            val yieldModeColor = if (chartMode == "yield") PrimaryEmerald else Color.Transparent
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(yieldModeColor)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .clickable {
                                                if (chartMode == "yield") {
                                                    yieldBasisMenuExpanded = true
                                                } else {
                                                    chartMode = "yield"
                                                }
                                            }
                                            .padding(start = 6.dp, top = 3.dp, bottom = 3.dp, end = 0.dp)
                                    ) {
                                        Text(
                                            "利回り率",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = if (chartMode == "yield") OnPrimary else OnSurfaceVariant,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = AppTextSize.dense
                                            )
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .sizeIn(minWidth = 20.dp, minHeight = 24.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable { yieldBasisMenuExpanded = true }
                                            .padding(horizontal = 1.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ExpandMore,
                                            contentDescription = "利回り基準を選択",
                                            tint = if (chartMode == "yield") OnPrimary else OnSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = yieldBasisMenuExpanded,
                                onDismissRequest = { yieldBasisMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("現在利回り") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = if (yieldBasis == "current") PrimaryEmerald else Color.Transparent
                                        )
                                    },
                                    onClick = {
                                        yieldBasis = "current"
                                        chartMode = "yield"
                                        yieldBasisMenuExpanded = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("取得利回り") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = if (yieldBasis == "cost") PrimaryEmerald else Color.Transparent
                                        )
                                    },
                                    onClick = {
                                        yieldBasis = "cost"
                                        chartMode = "yield"
                                        yieldBasisMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                if (donutSlices.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            stringResource(R.string.annual_dividend_text_11),
                            style = MaterialTheme.typography.bodyMedium.copy(color = OnSurfaceVariant)
                        )
                    }
                } else {
                    // Donut Chart Canvas
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(
                            modifier = Modifier
                                .size(160.dp)
                                .pointerInput(donutSlices, activeStockCode) {
                                    detectTapGestures { tap ->
                                        val centerX = size.width / 2f
                                        val centerY = size.height / 2f
                                        val dx = tap.x - centerX
                                        val dy = tap.y - centerY
                                        val distance = sqrt(dx * dx + dy * dy)
                                        val ringCenterRadius = minOf(size.width, size.height) / 2f - 12.dp.toPx()
                                        val hitTolerance = 16.dp.toPx()

                                        if (kotlin.math.abs(distance - ringCenterRadius) <= hitTolerance) {
                                            val degrees = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                                            val chartAngle = ((degrees + 90f) % 360f + 360f) % 360f
                                            var accumulatedAngle = 0f
                                            val tappedSlice = donutSlices.firstOrNull { slice ->
                                                val containsAngle = chartAngle >= accumulatedAngle &&
                                                    chartAngle < accumulatedAngle + slice.sweepAngle
                                                accumulatedAngle += slice.sweepAngle
                                                containsAngle
                                            }
                                            tappedSlice?.let { slice ->
                                                activeStockCode = if (activeStockCode == slice.code) null else slice.code
                                            }
                                        }
                                    }
                                }
                        ) {
                            val normalStrokeWidth = 24.dp.toPx()
                            val activeStrokeWidth = 32.dp.toPx()
                            val centerOffset = Offset(size.width / 2, size.height / 2)

                            var currentStartAngle = -90f

                            donutSlices.forEach { slice ->
                                val isActive = slice.code == activeStockCode
                                val currentStrokeWidth = if (isActive) activeStrokeWidth else normalStrokeWidth
                                val radius = (size.minDimension - currentStrokeWidth) / 2

                                drawArc(
                                    color = slice.color,
                                    startAngle = currentStartAngle,
                                    sweepAngle = slice.sweepAngle * animatedProgress,
                                    useCenter = false,
                                    topLeft = Offset(centerOffset.x - radius, centerOffset.y - radius),
                                    size = Size(radius * 2, radius * 2),
                                    style = Stroke(currentStrokeWidth, cap = StrokeCap.Butt)
                                )
                                currentStartAngle += slice.sweepAngle
                            }
                        }

                        // Centered Focus text (Default is portfolio totals, toggleable to active stock on selection)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                activeSlice?.name ?: when (chartMode) {
                                    "holding" -> "資産総額"
                                    "yield" -> if (yieldBasis == "cost") "取得利回り構成" else "現在利回り構成"
                                    else -> "年間配当合計"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val yieldBasisAmount = if (yieldBasis == "cost") {
                                holdings.sumOf { it.totalCost }
                            } else {
                                totalAssets
                            }
                            val centerVal = activeSlice?.expectedDiv ?: when (chartMode) {
                                "holding" -> totalAssets
                                "yield" -> if (yieldBasisAmount > 0.0) totalPortfolioDividend / yieldBasisAmount * 100 else 0.0
                                else -> totalAnnualDiv
                            }
                            Text(
                                text = if (chartMode == "yield") String.format(Locale.JAPAN, "%.2f%%", centerVal)
                                    else stringResource(R.string.add_holding_1_s , NumberFormat.getNumberInstance(Locale.JAPAN).format(centerVal.toLong())),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    color = OnSurface,
                                    fontFamily = AppNumericFontFamily,
                                    fontSize = AppTextSize.metric,
                                    shadow = Shadow(
                                        color = Color.White.copy(alpha = 0.9f),
                                        blurRadius = 7f
                                    )
                                )
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(activeSlice?.color ?: PrimaryEmerald)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (activeSlice != null) {
                                        if (chartMode == "yield") "構成比 ${activeSlice.percentage}" else activeSlice.percentage
                                    } else "${mappedHoldings.size}銘柄分散中",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = activeSlice?.color ?: PrimaryEmerald,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.dense
                                    )
                                )
                            }
                        }
                    }

                    if (chartMode == "yield" && yieldBasis == "cost" && holdings.any(com.kurogane.dividend.model.HoldingFxGain::needsAcquisitionFx)) {
                        Text("取得利回りの取得円額未登録の米国株分は現在の為替換算（参考）", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                    }
                    Spacer(modifier = Modifier.height(16.dp))

                    // 2-Column Fully Expanded Grid List (Custom non-scrolling grid layout)
                    val chunkedSlices = donutSlices.chunked(2)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        chunkedSlices.forEach { rowSlices ->
                            AdaptiveRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowSlices.forEach { slice ->
                                    val isActive = slice.code == activeStockCode
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(SurfaceContainerHigh)
                                            .border(
                                                width = if (isActive) 1.5.dp else 1.dp,
                                                color = if (isActive) slice.color else Color.Transparent,
                                                shape = RoundedCornerShape(10.dp)
                                            )
                                            .clickable {
                                                activeStockCode = if (activeStockCode == slice.code) null else slice.code
                                            }
                                            .padding(10.dp)
                                    ) {
                                        AdaptiveRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(slice.color)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    slice.name,
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        color = OnSurface,
                                                        fontWeight = FontWeight.SemiBold
                                                    ),
                                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                slice.percentage,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    color = OnSurfaceVariant,
                                                    fontFamily = AppNumericFontFamily,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            )
                                        }
                                    }
                                }
                                // Fill missing space for uneven grids
                                if (rowSlices.size == 1) {
                                    Box(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // B. Stacked Sector Percentage Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = Icons.Default.Category,
                            contentDescription = null,
                            tint = PrimaryEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.annual_dividend_text_12),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = OnSurface
                            )
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(PrimaryEmerald.copy(alpha = 0.15f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            stringResource(R.string.annual_dividend_text_13 , formattedSectors.size),
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = PrimaryEmerald,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Stacked bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(12.dp)
                        .clip(CircleShape)
                        .background(SurfaceContainerHigh)
                ) {
                    formattedSectors.forEach { sec ->
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .weight(sec.rawPercentage.coerceAtLeast(0.01f))
                                .background(sec.color)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Sector Legends Chips (All sectors displayed cleanly without any slice truncation)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    formattedSectors.forEach { sec ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(sec.color))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                stringResource(R.string.add_holding_1_s_2_s , sec.name, sec.percentageVal),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Dynamic Category classification helper calculations
                val classifiedHoldings = holdings.filter { climateForHolding(it) != null }
                val totalValue = if (chartMode == "dividend") {
                    classifiedHoldings.sumOf { it.getEffectiveAnnualDividend(taxRateMode) }
                } else {
                    classifiedHoldings.sumOf { it.totalValuation }
                }

                fun valueForClimate(climate: IndustryClimate): Double = classifiedHoldings
                    .filter { climateForHolding(it) == climate }
                    .sumOf {
                        if (chartMode == "dividend") it.getEffectiveAnnualDividend(taxRateMode)
                        else it.totalValuation
                    }

                val cyclicalSum = valueForClimate(IndustryClimate.CYCLICAL)
                val mixedSum = valueForClimate(IndustryClimate.MIXED)
                val defensiveSum = valueForClimate(IndustryClimate.DEFENSIVE)

                val cyclicalPct = if (totalValue > 0.0) (cyclicalSum / totalValue) * 100.0 else 0.0
                val mixedPct = if (totalValue > 0.0) (mixedSum / totalValue) * 100.0 else 0.0
                val defensivePct = if (totalValue > 0.0) (defensiveSum / totalValue) * 100.0 else 0.0

                // Sector Quick Grid Metrics (Cyclical, Mixed, Defensive dynamic cards)
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Box 1: Cyclical
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                        border = BorderStroke(1.dp, ErrorRed.copy(alpha = 0.2f))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                stringResource(R.string.annual_dividend_text_14),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                             )
                             Spacer(modifier = Modifier.height(2.dp))
                             Text(
                                 text = String.format(java.util.Locale.JAPAN, "%.1f%%", cyclicalPct),
                                 style = MaterialTheme.typography.bodyMedium.copy(
                                     color = ErrorRed,
                                     fontWeight = FontWeight.Black,
                                     fontFamily = AppNumericFontFamily
                                 )
                             )
                             Text(
                                 stringResource(R.string.annual_dividend_text_15),
                                 style = MaterialTheme.typography.labelSmall.copy(
                                     color = OnSurfaceVariant,
                                     fontSize = AppTextSize.dense
                                 ),
                                 maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                             )
                        }
                    }

                    // Box 2: Mixed
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                        border = BorderStroke(1.dp, SkyBlue.copy(alpha = 0.2f))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                stringResource(R.string.annual_dividend_text_16),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = String.format(java.util.Locale.JAPAN, "%.1f%%", mixedPct),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = SkyBlue,
                                    fontWeight = FontWeight.Black,
                                    fontFamily = AppNumericFontFamily
                                )
                            )
                            Text(
                                stringResource(R.string.annual_dividend_text_17),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                            )
                        }
                    }

                    // Box 3: Defensive
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                        border = BorderStroke(1.dp, PrimaryEmeraldContainer.copy(alpha = 0.2f))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                stringResource(R.string.annual_dividend_text_18),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = String.format(java.util.Locale.JAPAN, "%.1f%%", defensivePct),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = PrimaryEmeraldContainer,
                                    fontWeight = FontWeight.Black,
                                    fontFamily = AppNumericFontFamily
                                )
                            )
                            Text(
                                stringResource(R.string.annual_dividend_text_19),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                ),
                                maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                            )
                        }
                    }
                }
            }
        }

        // C. Accordion Sector Details List
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ViewList,
                        contentDescription = null,
                        tint = PrimaryEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.annual_dividend_text_20),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, color = OnSurface),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(SurfaceContainerHigh).padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf("valuation" to stringResource(R.string.annual_dividend_label), "dividend" to stringResource(R.string.annual_dividend_label_2)).forEach { (mode, title) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (sectorValueMode == mode) PrimaryEmerald else Color.Transparent)
                                .clickable { sectorValueMode = mode }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(title, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, color = if (sectorValueMode == mode) OnPrimary else OnSurfaceVariant)
                        }
                    }
                }
            }

            sectorCompositionRows.sortedByDescending {
                if (sectorValueMode == "valuation") it.valuationTotal else it.dividendTotal
            }.forEach { sec ->
                val isOpen = expandedSectors[sec.name] ?: false
                val sectorAmount = if (sectorValueMode == "valuation") sec.valuationTotal else sec.dividendTotal
                val sectorShare = if (sectorCompositionTotal > 0.0) sectorAmount / sectorCompositionTotal * 100.0 else 0.0
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        AdaptiveRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expandedSectors[sec.name] = !isOpen }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(sec.color))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.annual_dividend_text_21 , sec.name, sec.holdings.size),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = OnSurface,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                                    modifier = Modifier.weight(1f, fill = false),
                                    softWrap = false
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(sec.color.copy(alpha = 0.15f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        String.format(Locale.JAPAN, "%.1f%%", sectorShare),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = sec.color,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = AppTextSize.dense
                                        )
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                    stringResource(R.string.annual_dividend_1_s_2_s , if (sectorValueMode == "dividend") com.kurogane.dividend.model.formatFinancialAmountDisplay(sectorAmount) else NumberFormat.getNumberInstance(Locale.JAPAN).format(sectorAmount.toLong()), if (sectorValueMode == "dividend") " / 年" else ""),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = sec.color,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = AppNumericFontFamily,
                                        fontSize = AppTextSize.dense
                                    )
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    if (isOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = OnSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        if (isOpen) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(SurfaceContainerHigh)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                sec.holdings.forEach { h ->
                                    val divContribution = h.getEffectiveAnnualDividend(taxRateMode)
                                    val holdingAmount = if (sectorValueMode == "valuation") h.totalValuation else divContribution
                                    val amountShare = if (sectorCompositionTotal > 0.0) holdingAmount / sectorCompositionTotal * 100.0 else 0.0
                                    val currentYield = if (h.price > 0) (h.dps / h.price) * 100 else 0.0

                                    AdaptiveRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(SurfaceContainer)
                                            .border(0.5.dp, BorderBlue, RoundedCornerShape(8.dp))
                                            .clickable { onNavigateToDetail(h.code) }
                                            .padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(SurfaceContainerHigh),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    h.code,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = OnSurface,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = AppTextSize.dense
                                                    )
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    h.name,
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        color = OnSurface,
                                                        fontWeight = FontWeight.Bold
                                                    ),
                                                    maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1
                                                )
                                                Text(
                                                    stringResource(
                                                        R.string.annual_dividend_text_22,
                                                        h.shares,
                                                        com.kurogane.dividend.model.formatDividendYieldDisplay(
                                                            currentYield,
                                                            h.isNoDividendConfirmed
                                                        )
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = OnSurfaceVariant,
                                                        fontSize = AppTextSize.dense
                                                    )
                                                )
                                            }
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(
                                                stringResource(R.string.annual_dividend_1_s_2_s , if (sectorValueMode == "dividend") com.kurogane.dividend.model.formatFinancialAmountDisplay(holdingAmount) else NumberFormat.getNumberInstance(Locale.JAPAN).format(holdingAmount.toLong()), if (sectorValueMode == "dividend") " / 年" else ""),
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    color = OnSurface,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontFamily = AppNumericFontFamily
                                                )
                                            )
                                            Text(
                                                stringResource(R.string.annual_dividend_text_23) + String.format(Locale.JAPAN, "%.1f%%", amountShare),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    color = sec.color,
                                                    fontSize = AppTextSize.dense,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // D. AI Portfolio Health Diagnosis Card
        Spacer(modifier = Modifier.height(16.dp))

        PortfolioDiagnosisCard(holdings)
    }
}

@Composable
internal fun PortfolioDiagnosisCard(holdings: List<Holding>) {
    val portfolioDiagnosis = remember(holdings) { PortfolioDiagnosisGenerator.generate(holdings) }
    val score = portfolioDiagnosis.score
    val grade = portfolioDiagnosis.grade
    val power = portfolioDiagnosis.dividendGrowthLabel
    val risk = portfolioDiagnosis.dividendRiskLabel
    val cardColor = when (grade) {
        "S" -> StatusSuccess
        "A" -> PrimaryEmerald
        "B" -> SkyBlue
        "C" -> AccentAmber
        "D" -> ErrorRed
        else -> OnSurfaceVariant
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
        border = BorderStroke(1.dp, BorderBlue)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Verified,
                        contentDescription = null,
                        tint = cardColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                stringResource(R.string.annual_dividend_text_24),
                                style = MaterialTheme.typography.titleSmall.copy(
                                    color = OnSurface,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = AppTextSize.body
                                )
                            )
                            PortfolioDiagnosisInfo()
                        }
                        Text(
                            stringResource(R.string.annual_dividend_text_25),
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cardColor.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, cardColor.copy(alpha = 0.3f))
                ) {
                    Text(
                        text = if (score == null) "健全度: 判定保留" else "健全度: $grade ($score/100)",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = cardColor,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            val valuationCoverage = portfolioDiagnosis.valuationCoverage
            val dividendCoverage = portfolioDiagnosis.dividendCoverage
            Text("評価額 ${valuationCoverage.covered}/${valuationCoverage.expected}件・年間配当 ${dividendCoverage.covered}/${dividendCoverage.expected}件",
                color = if (valuationCoverage.complete && dividendCoverage.complete) OnSurfaceVariant else AccentAmber,
                fontSize = AppTextSize.dense)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = portfolioDiagnosis.narrative,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.dense,
                    lineHeight = 16.sp
                )
            )

            if (portfolioDiagnosis.missingLabels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.annual_dividend_text_26 , portfolioDiagnosis.missingLabels.joinToString("、")),
                    color = AccentAmber,
                    fontSize = AppTextSize.dense
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BackgroundDark)
                        .border(1.dp, BorderBlue, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        stringResource(R.string.annual_dividend_text_27),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        power,
                        color = cardColor,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BackgroundDark)
                        .border(1.dp, BorderBlue, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        stringResource(R.string.annual_dividend_text_28),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        risk,
                        color = cardColor,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun PortfolioDiagnosisInfo() {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(28.dp)) {
            Icon(
                Icons.Default.Info,
                contentDescription = stringResource(R.string.annual_dividend_portfolio_info_content_description),
                tint = OnSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(max = 320.dp),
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
                            Icon(Icons.Default.Info, contentDescription = null, tint = NeonGreen, modifier = Modifier.size(17.dp))
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.annual_dividend_portfolio_info_title),
                        color = OnSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = AppTextSize.body
                    )
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BorderBlue, thickness = 0.75.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.annual_dividend_portfolio_info_description),
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.caption,
                    lineHeight = 20.sp
                )
            }
        }
    }
}
