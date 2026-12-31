package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*
import java.util.Locale
import java.time.LocalDate
import com.kurogane.dividend.data.FinancialData
import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.data.CloudflareUpcomingDividendEvent

internal data class StockDetailDividendPeriod(
    val year: Int,
    val stockPrice: Double?,
    val annualDividend: Double?,
    val isForecast: Boolean = false
)

internal data class StockDetailDividendChartState(
    val dividendChartLoading: Boolean,
    val isJreit: Boolean,
    val dividendShareBasisUnverified: Boolean,
    val dividendPeriods: List<StockDetailDividendPeriod>,
    val observedFiscalTotals: Map<Int, Double>,
    val useFiscalChart: Boolean,
    val selectedDividendYear: Int?,
    val selectedYearMonthlyDividends: List<Pair<Int, Double>>?,
    val fiscalMonth: Int?,
    val chartDividendEvents: List<CloudflareDividendEvent>,
    val chartUpcomingDividend: CloudflareUpcomingDividendEvent?,
    val currentCalendarDate: LocalDate,
    val useJreitCalendarHistory: Boolean,
    val dividendEventsLoading: Boolean,
    val dividendEventsLoadFailed: Boolean,
    val hasConsecutiveYears: Boolean
)

@Composable
internal fun StockDetailDividendHistoryCard(
    stockCode: String,
    currency: String,
    financial: FinancialData?,
    state: StockDetailDividendChartState,
    onEditHistory: () -> Unit,
    onSelectYear: (Int) -> Unit,
    readKnownDividendMonths: () -> List<Int>
) {
    val dividendChartLoading = state.dividendChartLoading
    val isJreit = state.isJreit
    val dividendShareBasisUnverified = state.dividendShareBasisUnverified
    val dividendPeriods = state.dividendPeriods
    val observedFiscalTotals = state.observedFiscalTotals
    val useFiscalChart = state.useFiscalChart
    val selectedDividendYear = state.selectedDividendYear
    val selectedYearMonthlyDividends = state.selectedYearMonthlyDividends
    val fiscalMonth = state.fiscalMonth
    val chartDividendEvents = state.chartDividendEvents
    val chartUpcomingDividend = state.chartUpcomingDividend
    val currentCalendarDate = state.currentCalendarDate
    val useJreitCalendarHistory = state.useJreitCalendarHistory
    val dividendEventsLoading = state.dividendEventsLoading
    val dividendEventsLoadFailed = state.dividendEventsLoadFailed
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
                        onClick = onEditHistory,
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
                    Text(if (state.hasConsecutiveYears) stringResource(R.string.stock_detail_label_3) else stringResource(R.string.stock_detail_label_4), modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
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
                    val prefix = currency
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
                                    onSelectYear(history[index].year)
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
                        "${month}月$kind${currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(amount)}/株"
                    }
                val interimAndYearEnd = if (useFiscalChart && !isJreit && financial?.annualReference == null)
                    com.kurogane.dividend.model.AnnualDividendResolver.equityInterimAndYearEndReference(
                        financial, year, selectedForecastDps, chartDividendEvents, chartUpcomingDividend, currentCalendarDate
                    ) else null
                val knownDividendMonths = readKnownDividendMonths()
                val selectedYearAmount = when {
                    selectedForecastDps != null && financial?.annualReference != null ->
                        "年間予想未確認・直近実績 " + currency +
                            com.kurogane.dividend.model.formatFinancialAmountDisplay(selectedForecastDps) + "/株（参考）"
                    !isJreit && monthlyAmounts.isBlank() && dividendPeriods.any { it.year == year && it.annualDividend == 0.0 } -> "無配"
                    interimAndYearEnd != null -> "中間配当 ${currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(interimAndYearEnd.first)}　期末配当予想 ${currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(interimAndYearEnd.second)}"
                    useJreitCalendarHistory && monthlyAmounts.isNotBlank() -> monthlyAmounts
                    selectedForecastDps != null ->
                        (if (!isJreit && useFiscalChart && financial?.forecastAnnualDividend == null) "参考" else "予想") +
                            "${currency}${com.kurogane.dividend.model.formatFinancialAmountDisplay(selectedForecastDps)}/株"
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
