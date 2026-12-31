package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.data.CloudflareMonthlyPrice
import com.kurogane.dividend.data.CloudflareMonthlyPriceSeries
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.Category
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

@Composable
internal fun AssetTrackingSection(
    holdings: List<Holding>,
    totalAssets: Double,
    totalCost: Double,
    totalAnnualDiv: Double,
    currencyFormat: NumberFormat,
    isPrivacyActive: Boolean,
    selectedPeriod: String,
    onPeriodSelected: (String) -> Unit,
    loadMonthlyPriceHistory: suspend (List<String>, List<String>) -> List<CloudflareMonthlyPriceSeries>
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val currentYear = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).year
    // 1. Dynamic states for user interactivity
    var selectedYearIndex by remember { mutableIntStateOf(4) }
    // Adapt to actual portfolio data or fallback to image defaults if empty
    val realCost = totalCost.coerceAtLeast(0.0)
    val realAssets = totalAssets.coerceAtLeast(0.0)

    val yearLabels = (currentYear - 4..currentYear).toList()
    val yearMonths = yearLabels.map { if (it == currentYear) YearMonth.now(ZoneId.of("Asia/Tokyo")).toString() else "$it-12" }
    val domesticHoldings = holdings.filter { it.category == Category.JAPAN && it.shares > 0 }
    fun normalizedCode(code: String): String = code.trim().uppercase(Locale.ROOT).removeSuffix(".T").let {
        if (it.length == 5 && it.endsWith('0')) it.dropLast(1) else it
    }
    val codes = domesticHoldings.map { normalizedCode(it.code) }.distinct()
    val requestedYearMonths = (yearMonths + yearMonths.map { YearMonth.parse(it).minusMonths(1).toString() }).distinct()
    var annualPrices by remember(codes, yearMonths) { mutableStateOf<List<CloudflareMonthlyPriceSeries>>(emptyList()) }
    var annualHistoryFailed by remember(codes, yearMonths) { mutableStateOf(false) }
    LaunchedEffect(codes, requestedYearMonths, selectedPeriod) {
        if (selectedPeriod == "5y" && codes.isNotEmpty()) {
            com.kurogane.dividend.data.runCatchingCancellable { loadMonthlyPriceHistory(codes, requestedYearMonths) }
                .onSuccess { annualPrices = it; annualHistoryFailed = false }
                .onFailure { annualHistoryFailed = true }
        }
    }
    val priceMap = annualPrices.associate { it.code to it.prices.associateBy { price -> price.month } }
    val unverifiedPriceMonths = annualPrices.associate { it.code to it.unverifiedMonths }
    val domesticCost = domesticHoldings.sumOf { it.totalCost }
    val costs = List(5) { domesticCost }
    fun priceForMonth(code: String, month: String): CloudflareMonthlyPrice? =
        if (month in unverifiedPriceMonths[normalizedCode(code)].orEmpty()) null
        else priceMap[normalizedCode(code)]?.let { prices ->
            prices[month] ?: prices[YearMonth.parse(month).minusMonths(1).toString()]
        }
    val assets = yearMonths.map { month ->
        if (domesticHoldings.isEmpty() || domesticHoldings.any { priceForMonth(it.code, month) == null }) Double.NaN
        else domesticHoldings.sumOf { it.shares * priceForMonth(it.code, month)!!.close }
    }
    val usedPreviousMonth = yearMonths.any { month ->
        domesticHoldings.any { holding ->
            val prices = priceMap[normalizedCode(holding.code)]
            month !in unverifiedPriceMonths[normalizedCode(holding.code)].orEmpty() &&
                prices?.get(month) == null && prices?.get(YearMonth.parse(month).minusMonths(1).toString()) != null
        }
    }
    val gains = assets.map { it - domesticCost }
    val gainsPct = gains.map { if (domesticCost > 0) it / domesticCost * 100 else Double.NaN }
    fun historicalMoney(amount: Double): String = if (amount.isFinite()) currencyFormat.format(amount.toLong()) else "未取得"
    fun historicalPercent(amount: Double): String = if (amount.isFinite()) String.format(Locale.JAPAN, "%.1f%%", amount) else "未取得"
    fun historicalWan(amount: Double): String = if (amount.isFinite()) String.format(Locale.JAPAN, "%.0f万", amount / 10_000) else "未取得"

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (annualHistoryFailed) Text(stringResource(R.string.annual_dividend_text_53), color = OnSurfaceVariant, fontSize = AppTextSize.caption)
        if (selectedPeriod == "5y" && usedPreviousMonth) Text("一部銘柄は前月末の株価を使用しています。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
        // A. Header Title row with switch pills
        AdaptiveRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Timeline,
                        contentDescription = null,
                        tint = PrimaryEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (selectedPeriod == "5y") R.string.annual_dividend_text_62
                            else R.string.annual_dividend_text_54
                        ),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = OnSurface
                        )
                    )
                }
                Text(
                    if (selectedPeriod == "5y") resources.getString(R.string.annual_dividend_label_22, (currentYear - 4).toString(), (currentYear).toString()) else resources.getString(R.string.annual_dividend_label_23),
                    style = MaterialTheme.typography.labelSmall.copy(color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                )
            }

            // Interval selector pills
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(SurfaceContainerHigh)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (selectedPeriod == "5y") PrimaryEmerald else Color.Transparent,
                    border = BorderStroke(1.dp, if (selectedPeriod == "5y") PrimaryEmerald else Color.Transparent),
                    modifier = Modifier.clickable { onPeriodSelected("5y") }
                ) {
                    Text(
                        stringResource(R.string.annual_dividend_text_55),
                        color = if (selectedPeriod == "5y") OnPrimary else OnSurfaceVariant,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (selectedPeriod == "12m") PrimaryEmerald else Color.Transparent,
                    border = BorderStroke(1.dp, if (selectedPeriod == "12m") PrimaryEmerald else Color.Transparent),
                    modifier = Modifier.clickable { onPeriodSelected("12m") }
                ) {
                    Text(
                        stringResource(R.string.annual_dividend_text_56),
                        color = if (selectedPeriod == "12m") OnPrimary else OnSurfaceVariant,
                        fontSize = AppTextSize.dense,
                        fontWeight = if (selectedPeriod == "12m") FontWeight.ExtraBold else FontWeight.Normal,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (selectedPeriod == "5y") {
            Text(
                stringResource(R.string.annual_dividend_text_52),
                color = OnSurfaceVariant,
                fontSize = AppTextSize.caption
            )
        }

        // B. Dual Asset KPI Header Rows
        AdaptiveRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Card Left: Asset Evaluation
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.AccountBalance, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.annual_dividend_text_57), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = PrimaryEmerald.copy(alpha = 0.15f)
                        ) {
                            Text(
                                historicalPercent(gainsPct[4]),
                                color = PrimaryEmerald,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isPrivacyActive) "¥••••••••" else "¥${currencyFormat.format(realAssets.toLong())}",
                        color = OnSurface,
                        fontSize = AppTextSize.metric,
                        fontWeight = FontWeight.Bold,
                        fontFamily = AppNumericFontFamily
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_24) else resources.getString(R.string.annual_dividend_label_25, (currencyFormat.format(realCost.toLong())).toString()),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense
                    )
                }
            }

            // Card Right: Total Unrealized Gain
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.TrendingUp, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.annual_dividend_text_58), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                        }
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = SkyBlue.copy(alpha = 0.15f)
                        ) {
                            Text(
                                stringResource(R.string.annual_dividend_text_59),
                                color = SkyBlue,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isPrivacyActive) "+¥••••••" else "+¥${historicalMoney(gains[4])}",
                        color = PrimaryEmerald,
                        fontSize = AppTextSize.metric,
                        fontWeight = FontWeight.Bold,
                        fontFamily = AppNumericFontFamily
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.annual_dividend_yield_on_cost) + String.format(java.util.Locale.JAPAN, "%.2f%%", (totalAnnualDiv / realCost) * 100),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense
                    )
                }
            }
        }

        if (selectedPeriod == "5y") {
        // C. Double Bar Grouped Chart Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(PrimaryEmeraldContainer))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.annual_dividend_text_60), color = OnSurface, fontSize = AppTextSize.dense)
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(ChartNeutral))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.annual_dividend_text_61), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = PrimaryEmerald.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                    ) {
                        Text(
                            text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_26) else resources.getString(R.string.annual_dividend_label_27, (historicalMoney(gains[4])).toString(), (historicalPercent(gainsPct[4])).toString()),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            color = PrimaryEmerald,
                            fontSize = AppTextSize.dense,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // custom grouped double bars rendering
                val maxVal = (costs + assets).filter { it.isFinite() }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
                val assetChartGridColor = BorderColor
                val assetChartAccent = PrimaryEmerald
                val assetChartBarColor = PrimaryEmeraldContainer
                val assetChartNeutralColor = ChartNeutral
                var assetBarsVisible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { assetBarsVisible = true }
                val assetBarProgress by animateFloatAsState(
                    targetValue = if (assetBarsVisible) 1f else 0f,
                    animationSpec = tween(durationMillis = 600),
                    label = "Asset history bars"
                )
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp)
                ) {
                    val gridY1 = size.height * 0.25f
                    val gridY2 = size.height * 0.55f
                    val gridY3 = size.height * 0.85f
                    drawLine(color = assetChartGridColor, start = Offset(0f, gridY1), end = Offset(size.width, gridY1))
                    drawLine(color = assetChartGridColor, start = Offset(0f, gridY2), end = Offset(size.width, gridY2))
                    drawLine(color = assetChartGridColor, start = Offset(0f, gridY3), end = Offset(size.width, gridY3))

                    val numYears = 5
                    val groupWidth = 36.dp.toPx()
                    val barWidth = 10.dp.toPx()
                    val spacing = (size.width - (groupWidth * numYears)) / (numYears + 1)

                    for (i in 0 until numYears) {
                        val costVal = costs[i]
                        val assetVal = assets[i]

                        val costRatio = (costVal / maxVal).toFloat()
                        val assetRatio = (assetVal / maxVal).takeIf { it.isFinite() }?.toFloat() ?: 0f

                        val costBarHeight = size.height * costRatio * 0.8f * assetBarProgress
                        val assetBarHeight = size.height * assetRatio * 0.8f * assetBarProgress

                        val groupLeft = spacing + i * (groupWidth + spacing)

                        // If year is selected, draw highlight background
                        if (selectedYearIndex == i) {
                            drawRoundRect(
                                color = assetChartAccent.copy(alpha = 0.08f),
                                topLeft = Offset(groupLeft - 6.dp.toPx(), 0f),
                                size = Size(groupWidth + 12.dp.toPx(), size.height),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                            drawRoundRect(
                                color = assetChartAccent.copy(alpha = 0.3f),
                                topLeft = Offset(groupLeft - 6.dp.toPx(), 0f),
                                size = Size(groupWidth + 12.dp.toPx(), size.height),
                                style = Stroke(width = 1.dp.toPx()),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                        }

                        // Cost Bar (Left side of group - Gray)
                        val costBarLeft = groupLeft + 4.dp.toPx()
                        val costBarTop = size.height - costBarHeight
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(assetChartNeutralColor, assetChartNeutralColor.copy(alpha = 0.82f))),
                            topLeft = Offset(costBarLeft, costBarTop),
                            size = Size(barWidth, costBarHeight),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )

                        // Asset Bar (Right side of group - Emerald)
                        val assetBarLeft = costBarLeft + barWidth + 3.dp.toPx()
                        val assetBarTop = size.height - assetBarHeight
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(assetChartBarColor, assetChartBarColor.copy(alpha = 0.3f))),
                            topLeft = Offset(assetBarLeft, assetBarTop),
                            size = Size(barWidth, assetBarHeight),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }

                // X-Axis
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    yearLabels.map { it.toString() }.forEachIndexed { idx, year ->
                        Text(
                            text = year,
                            color = if (selectedYearIndex == idx) PrimaryEmerald else OnSurfaceVariant,
                            fontSize = AppTextSize.dense,
                            fontWeight = if (selectedYearIndex == idx) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    yearLabels.map { it.toString() }.forEachIndexed { idx, yr ->
                        val isSelected = selectedYearIndex == idx
                        Card(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { selectedYearIndex = idx },
                            shape = RoundedCornerShape(8.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) SurfaceContainerHigh else BackgroundDark
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) PrimaryEmerald else Color.Transparent
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(yr, color = if (isSelected) PrimaryEmerald else OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    stringResource(R.string.annual_dividend_text_63) + String.format(java.util.Locale.JAPAN, resources.getString(R.string.annual_dividend_label_28), costs[idx] / 10000.0),
                                    color = OnSurfaceVariant,
                                    fontSize = AppTextSize.dense
                                )
                                Text(
                                    stringResource(R.string.annual_dividend_text_64) + historicalWan(assets[idx]),
                                    color = OnSurface,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = historicalWan(gains[idx]),
                                    color = if (gains[idx] >= 0) StatusSuccess else ErrorRed,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // E. Selected Year Summary Card details block
                val selYearStr = "${currentYear - 4 + selectedYearIndex}年末株価比較"
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = BackgroundDark,
                    border = BorderStroke(1.dp, BorderBlue),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(stringResource(R.string.annual_dividend_text_65 , selYearStr), color = OnSurfaceVariant, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_29) else resources.getString(R.string.annual_dividend_label_30, (historicalMoney(assets[selectedYearIndex])).toString()),
                                color = OnSurface,
                                fontSize = AppTextSize.body,
                                fontWeight = FontWeight.Bold,
                                fontFamily = AppNumericFontFamily
                            )
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_24) else resources.getString(R.string.annual_dividend_label_25, (historicalMoney(costs[selectedYearIndex])).toString()),
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                            Text(
                                text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_31) else resources.getString(R.string.annual_dividend_label_32, (historicalMoney(gains[selectedYearIndex])).toString(), (historicalPercent(gainsPct[selectedYearIndex])).toString()),
                                color = if (gains[selectedYearIndex] >= 0) StatusSuccess else ErrorRed,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                fontFamily = AppNumericFontFamily
                            )
                        }
                    }
                }
            }
        }

        // G. Historical Timeline detailed list (Timeline vertical list at the bottom of Image 2)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.History,
                        contentDescription = null,
                        tint = PrimaryEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.annual_dividend_text_77),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = OnSurface
                        )
                    )
                }
                Text(stringResource(R.string.annual_dividend_1_s_2_s_2 , currentYear - 4, currentYear), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                yearLabels.reversed().map { "${it}年 株価比較" }.forEachIndexed { idx, title ->
                    val index = 4 - idx
                    val isGain = gains[index] >= 0
                    val prefix = if (isGain) "+" else ""

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = BackgroundDark,
                        border = BorderStroke(1.dp, BorderBlue),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Year circle badge
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(SurfaceContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        stringResource(R.string.annual_dividend_text_78) + title.take(4).drop(2),
                                        color = OnSurface,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Spacer(modifier = Modifier.width(10.dp))

                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(title, color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        if (index == 4) {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = PrimaryEmeraldContainer.copy(alpha = 0.15f)
                                            ) {
                                                Text(
                                                    stringResource(R.string.annual_dividend_text_79),
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                    color = PrimaryEmeraldContainer,
                                                    fontSize = AppTextSize.dense,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        } else if (index > 0) {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = OnSurfaceVariant.copy(alpha = 0.15f)
                                            ) {
                                                Text(
                                                    stringResource(R.string.annual_dividend_text_80),
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                    color = OnSurfaceVariant,
                                                    fontSize = AppTextSize.dense,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_41) else resources.getString(R.string.annual_dividend_label_42, (historicalMoney(costs[index])).toString(), (historicalMoney(assets[index])).toString()),
                                        color = OnSurfaceVariant,
                                        fontSize = AppTextSize.dense
                                    )
                                }
                            }

                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = if (isPrivacyActive) "••••" else String.format(java.util.Locale.JAPAN, "%s¥%s", prefix, historicalMoney(gains[index])),
                                    color = if (isGain) StatusSuccess else ErrorRed,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = AppNumericFontFamily
                                )
                                Text(
                                    text = if (index == 0) resources.getString(R.string.annual_dividend_label_43) else historicalPercent(gainsPct[index]),
                                    color = if (index == 0) OnSurfaceVariant else if (isGain) StatusSuccess else ErrorRed,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
        } else {
            AssetTrackingTwelveMonthSection(
                holdings = holdings,
                isPrivacyActive = isPrivacyActive,
                currencyFormat = currencyFormat,
                loadMonthlyPriceHistory = loadMonthlyPriceHistory
            )
        }
    }
}

@Composable
private fun AssetTrackingTwelveMonthSection(
    holdings: List<Holding>,
    isPrivacyActive: Boolean,
    currencyFormat: NumberFormat,
    loadMonthlyPriceHistory: suspend (List<String>, List<String>) -> List<CloudflareMonthlyPriceSeries>
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val months = remember {
        val currentMonth = YearMonth.now(ZoneId.of("Asia/Tokyo"))
        (11 downTo 0).map { currentMonth.minusMonths(it.toLong()) }
    }
    val targetHoldings = remember(holdings) {
        holdings.filter { holding ->
            holding.category == Category.JAPAN && holding.shares > 0 &&
                holding.code.trim().uppercase(Locale.ROOT).removeSuffix(".T").let {
                    it.matches(Regex("[A-Z0-9]{4}0?"))
                }
        }
    }
    val targetCodes = remember(targetHoldings) {
        targetHoldings.map { it.code.trim().uppercase(Locale.ROOT).removeSuffix(".T").let { code -> if (code.length == 5 && code.endsWith('0')) code.dropLast(1) else code } }.distinct()
    }
    val monthKeys = remember(months) { listOf(months.first().minusMonths(1).toString()) + months.map { it.toString() } }
    var monthlyPriceHistory by remember(targetCodes, monthKeys) { mutableStateOf<Map<String, Map<String, CloudflareMonthlyPrice>>>(emptyMap()) }
    var monthlyUnverifiedPrices by remember(targetCodes, monthKeys) { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var isHistoryLoading by remember(targetCodes, monthKeys) { mutableStateOf(false) }
    var historyLoadFailed by remember(targetCodes, monthKeys) { mutableStateOf(false) }
    LaunchedEffect(targetCodes, monthKeys) {
        if (targetCodes.isEmpty()) return@LaunchedEffect
        isHistoryLoading = true
        historyLoadFailed = false
        com.kurogane.dividend.data.runCatchingCancellable { loadMonthlyPriceHistory(targetCodes, monthKeys) }
            .onSuccess { series ->
                monthlyPriceHistory = series.associate { row -> row.code to row.prices.associateBy { it.month } }
                monthlyUnverifiedPrices = series.associate { row -> row.code to row.unverifiedMonths }
            }
            .onFailure {
                monthlyPriceHistory = emptyMap()
                monthlyUnverifiedPrices = emptyMap()
                historyLoadFailed = true
            }
        isHistoryLoading = false
    }
    val currentCost = targetHoldings.sumOf { it.totalCost }
    var usedPreviousMonth = false
    val monthlySnapshots = remember(targetHoldings, months, monthlyPriceHistory, monthlyUnverifiedPrices) {
        months.map { month ->
            val prices = targetHoldings.mapNotNull { holding ->
                val code = holding.code.trim().uppercase(Locale.ROOT).removeSuffix(".T").let {
                    if (it.length == 5 && it.endsWith('0')) it.dropLast(1) else it
                }
                val series = monthlyPriceHistory[code]
                val price = if (month.toString() in monthlyUnverifiedPrices[code].orEmpty()) null
                    else series?.get(month.toString()) ?: series?.get(month.minusMonths(1).toString())
                price?.let { holding to it.close }
            }
            val value = if (targetHoldings.isNotEmpty() && prices.size == targetHoldings.size) {
                prices.sumOf { (holding, close) -> holding.shares * close }
            } else null
            MonthAssetSnapshot(
                month = month.monthValue,
                yearMonth = month,
                cost = currentCost,
                value = value,
                gain = value?.minus(currentCost)
            )
        }
    }
    usedPreviousMonth = months.any { month ->
        targetHoldings.any { holding ->
            val code = holding.code.trim().uppercase(Locale.ROOT).removeSuffix(".T").let {
                if (it.length == 5 && it.endsWith('0')) it.dropLast(1) else it
            }
            month.toString() !in monthlyUnverifiedPrices[code].orEmpty() &&
                monthlyPriceHistory[code]?.get(month.toString()) == null &&
                monthlyPriceHistory[code]?.get(month.minusMonths(1).toString()) != null
        }
    }
    val latest = monthlySnapshots.last()
    val validValues = monthlySnapshots.mapNotNull { it.value }
    val axisMin = (listOf(currentCost) + validValues).minOrNull()?.times(0.85) ?: 0.0
    val axisMax = (listOf(currentCost) + validValues).maxOrNull()?.times(1.03)?.coerceAtLeast(axisMin + 1.0) ?: 1.0
    val axisRange = (axisMax - axisMin).coerceAtLeast(1.0)
    val unsupportedCount = holdings.size - targetHoldings.size
    val chartGridColor = BorderColor
    val chartHighlightColor = PrimaryEmerald
    val chartAssetColor = PrimaryEmeraldContainer
    val chartNeutralColor = ChartNeutral
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
        border = BorderStroke(1.dp, BorderColor)
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(PrimaryEmeraldContainer))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.annual_dividend_text_81), color = OnSurface, fontSize = AppTextSize.dense)
                    Spacer(Modifier.width(10.dp))
                        Box(Modifier.size(6.dp).clip(CircleShape).background(ChartNeutral))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.annual_dividend_text_82), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = PrimaryEmerald.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f))
                ) {
                    Text(
                        text = when {
                            isPrivacyActive -> resources.getString(R.string.annual_dividend_label_44)
                            latest.gain == null -> if (isHistoryLoading) resources.getString(R.string.annual_dividend_label_45) else resources.getString(R.string.annual_dividend_label_46)
                            else -> resources.getString(R.string.annual_dividend_label_47, (if (latest.gain >= 0) "+" else "−").toString(), (currencyFormat.format(kotlin.math.abs(latest.gain).toLong())).toString())
                        },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        color = if ((latest.gain ?: 0.0) >= 0) StatusSuccess else ErrorRed,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(176.dp)
                    .padding(horizontal = 3.dp)
            ) {
                val numMonths = monthlySnapshots.size
                val groupWidth = 14.dp.toPx()
                val barWidth = 5.5.dp.toPx()
                val innerGap = 2.dp.toPx()
                val spacing = ((size.width - groupWidth * numMonths) / (numMonths + 1)).coerceAtLeast(0f)
                val chartBottom = size.height - 5.dp.toPx()
                val chartHeight = size.height * 0.9f
                val gridY1 = chartBottom - chartHeight * 0.33f
                val gridY2 = chartBottom - chartHeight * 0.66f
                drawLine(chartGridColor, Offset(0f, gridY1), Offset(size.width, gridY1), strokeWidth = 1.dp.toPx())
                drawLine(chartGridColor, Offset(0f, gridY2), Offset(size.width, gridY2), strokeWidth = 1.dp.toPx())

                monthlySnapshots.forEachIndexed { index, item ->
                    val groupLeft = spacing + index * (groupWidth + spacing)
                    val groupTop = chartBottom - chartHeight
                    if (index == monthlySnapshots.lastIndex) {
                        drawRoundRect(
                            color = chartHighlightColor.copy(alpha = 0.08f),
                            topLeft = Offset(groupLeft - 2.dp.toPx(), groupTop),
                            size = Size(groupWidth + 4.dp.toPx(), chartHeight),
                            cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx())
                        )
                    }

                    val costHeight = (chartHeight * ((item.cost - axisMin) / axisRange).toFloat()).coerceAtLeast(1f)
                    val barsWidth = barWidth * 2 + innerGap
                    val barsLeft = groupLeft + (groupWidth - barsWidth) / 2f
                    drawRoundRect(
                        brush = Brush.verticalGradient(listOf(chartNeutralColor, chartNeutralColor.copy(alpha = 0.82f))),
                        topLeft = Offset(barsLeft, chartBottom - costHeight),
                        size = Size(barWidth, costHeight),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                    item.value?.let { value ->
                        val valueHeight = (chartHeight * ((value - axisMin) / axisRange).toFloat()).coerceAtLeast(1f)
                        drawRoundRect(
                            brush = Brush.verticalGradient(listOf(chartAssetColor, chartAssetColor.copy(alpha = 0.55f))),
                            topLeft = Offset(barsLeft + barWidth + innerGap, chartBottom - valueHeight),
                            size = Size(barWidth, valueHeight),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }
            }

            AdaptiveRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                monthlySnapshots.forEach { item ->
                    Text(
                        text = item.month.toString(),
                        color = if (item == latest) PrimaryEmerald else OnSurfaceVariant,
                        fontSize = AppTextSize.dense,
                        fontWeight = if (item == latest) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.width(14.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.annual_dividend_text_83), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                Text(if (isHistoryLoading) stringResource(R.string.annual_dividend_label_3) else stringResource(R.string.annual_dividend_label_4), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))

            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                monthlySnapshots.filterIndexed { index, _ -> (index + 1) % 3 == 0 }.forEach { item ->
                    val isLatest = item == latest
                    val gainColor = if ((item.gain ?: 0.0) >= 0) StatusSuccess else ErrorRed
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isLatest) PrimaryEmerald.copy(alpha = 0.12f) else BackgroundDark)
                            .border(
                                1.dp,
                                if (isLatest) PrimaryEmerald.copy(alpha = 0.5f) else Color.Transparent,
                                RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (isLatest) resources.getString(R.string.annual_dividend_label_48, (item.month).toString()) else resources.getString(R.string.ex_dividend_matrix_dialog_text_4, (item.month).toString()),
                            modifier = Modifier.fillMaxWidth(),
                            color = if (isLatest) PrimaryEmerald else OnSurface,
                            fontSize = AppTextSize.dense,
                            fontWeight = FontWeight.Bold,
                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                            textAlign = TextAlign.Center,
                            softWrap = false
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            text = if (isPrivacyActive) resources.getString(R.string.annual_dividend_label_50) else resources.getString(R.string.annual_dividend_label_51, (formatAssetWan(item.cost)).toString()),
                            modifier = Modifier.fillMaxWidth(),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense,
                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                            textAlign = TextAlign.Center,
                            softWrap = false
                        )
                        Text(
                            text = when {
                                isPrivacyActive -> resources.getString(R.string.annual_dividend_label_52)
                                item.value == null -> resources.getString(R.string.annual_dividend_label_53)
                                else -> resources.getString(R.string.annual_dividend_label_54, (formatAssetWan(item.value)).toString())
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = if (isLatest) PrimaryEmerald else OnSurface,
                            fontSize = AppTextSize.dense,
                            fontWeight = FontWeight.Bold,
                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                            textAlign = TextAlign.Center,
                            softWrap = false
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = when {
                                isPrivacyActive -> "••••"
                                item.gain == null -> resources.getString(R.string.annual_dividend_label_55)
                                else -> "${if (item.gain >= 0) "+" else "−"}${formatAssetWan(kotlin.math.abs(item.gain))}"
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = gainColor,
                            fontSize = AppTextSize.dense,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1,
                            textAlign = TextAlign.Center,
                            softWrap = false
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = buildString {
                    append(resources.getString(R.string.annual_dividend_label_56))
                    if (unsupportedCount > 0) append(resources.getString(R.string.annual_dividend_label_57, (unsupportedCount).toString()))
                    if (usedPreviousMonth) append(" 一部銘柄は前月末の株価を使用しています。")
                    if (historyLoadFailed) append(resources.getString(R.string.annual_dividend_label_58))
                    else if (targetHoldings.isEmpty()) append(resources.getString(R.string.annual_dividend_label_59))
                    else if (!isHistoryLoading && monthlySnapshots.none { it.value != null }) append(resources.getString(R.string.annual_dividend_label_60))
                },
                color = OnSurfaceVariant,
                fontSize = AppTextSize.dense
            )
        }
    }
}

private fun formatAssetWan(amount: Double): String {
    val amountInWan = amount / 10_000.0
    val formatted = String.format(Locale.JAPAN, "%.1f", amountInWan).removeSuffix(".0")
    return "${formatted}万"
}

private data class MonthAssetSnapshot(
    val month: Int,
    val yearMonth: YearMonth,
    val cost: Double,
    val value: Double?,
    val gain: Double?
)
