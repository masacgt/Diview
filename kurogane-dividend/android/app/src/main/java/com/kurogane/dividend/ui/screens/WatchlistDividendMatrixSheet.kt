package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.core.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.WatchlistProjection
import com.kurogane.dividend.data.CloudflareDividendEvent
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchlistDividendMatrixSheet(
    sheetState: SheetState,
    watchlist: List<WatchlistStock>,
    projection: WatchlistProjection,
    projectionNote: String,
    showHeatmapInfo: Boolean,
    onShowHeatmapInfo: (Boolean) -> Unit,
    dividendEventRevision: StateFlow<Int>,
    dividendEventsFor: (String) -> List<CloudflareDividendEvent>,
    yen: (Double) -> String,
    percent: (Double) -> String,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BackgroundDark,
        tonalElevation = 8.dp,
        scrimColor = Color.Black.copy(alpha = 0.6f)
    ) {
        val eventRevision by dividendEventRevision.collectAsStateWithLifecycle()
        val latestRightsDateInfo = remember(watchlist, eventRevision) {
            val eventsByStock = watchlist.map { stock ->
                stock to dividendEventsFor(stock.code)
            }
            val date = eventsByStock.asSequence()
                .flatMap { (_, events) -> events.asSequence() }
                .mapNotNull { it.finalRightsDate }
                .maxOrNull()
            val stockNames = date?.let { latestDate ->
                eventsByStock
                    .filter { (_, events) -> events.any { it.finalRightsDate == latestDate } }
                    .map { (stock, _) -> stock.name }
                    .distinct()
            }.orEmpty()
            date to stockNames
        }
        val latestCalculatedRightsDate = latestRightsDateInfo.first
        val latestCalculatedRightsStockNames = latestRightsDateInfo.second
        val totalAmountTextMeasurer = rememberTextMeasurer()
        val heatmapAmountCellWidth = 68.dp
        val totalAmountCellWidthPx = with(LocalDensity.current) { heatmapAmountCellWidth.roundToPx() }
        val totalAmountTextStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Row
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(PrimaryEmerald.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CalendarToday, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.minimumInteractiveComponentSize().size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.watchlist_text_11), color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = PrimaryEmerald.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    stringResource(R.string.watchlist_text_25),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    color = PrimaryEmerald,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.watchlist_projection_header, watchlist.size),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(SurfaceContainerHigh)
                        .clickable { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close), tint = OnSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }

            HorizontalDivider(color = BorderColor)

            // KPI Sub-Grid Row (3 Cards)
            val kpiCardsInSingleRow = LocalDensity.current.fontScale < 1.4f
            val kpiValueColor = OnSurface
            val kpiValueFontSize = AppTextSize.metric
            val kpiValueFontWeight = FontWeight.Bold
            val kpiValueFontFamily = AppNumericFontFamily
            AdaptiveRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (kpiCardsInSingleRow) Modifier.height(IntrinsicSize.Min) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Card 1
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .then(if (kpiCardsInSingleRow) Modifier.fillMaxHeight() else Modifier)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(stringResource(R.string.watchlist_text_27), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            projection.paymentCount.toString(),
                            color = kpiValueColor,
                            fontSize = kpiValueFontSize,
                            fontWeight = kpiValueFontWeight,
                            fontFamily = kpiValueFontFamily
                        )
                        Text(
                            stringResource(R.string.watchlist_text_29),
                            color = kpiValueColor,
                            fontSize = kpiValueFontSize,
                            fontWeight = kpiValueFontWeight,
                            fontFamily = kpiValueFontFamily
                        )
                    }
                }

                // Card 2
                Column(
                    modifier = Modifier
                        .weight(1.1f)
                        .then(if (kpiCardsInSingleRow) Modifier.fillMaxHeight() else Modifier)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, PrimaryEmerald.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(stringResource(R.string.watchlist_text_31), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        latestCalculatedRightsDate?.let { stringResource(R.string.watchlist_next_ex_date_value, it.monthValue, it.dayOfMonth) }
                            ?: stringResource(R.string.not_available),
                        color = kpiValueColor,
                        fontSize = kpiValueFontSize,
                        fontWeight = kpiValueFontWeight,
                        fontFamily = kpiValueFontFamily
                    )
                    if (latestCalculatedRightsDate == null) {
                        Text(
                            stringResource(R.string.watchlist_ex_date_missing),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                    } else if (latestCalculatedRightsStockNames.isNotEmpty()) {
                        Text(
                            latestCalculatedRightsStockNames.joinToString("、"),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Card 3
                Column(
                    modifier = Modifier
                        .weight(1.1f)
                        .then(if (kpiCardsInSingleRow) Modifier.fillMaxHeight() else Modifier)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(stringResource(R.string.watchlist_text_34), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        yen(projection.annualTotal),
                        color = kpiValueColor,
                        fontSize = kpiValueFontSize,
                        fontWeight = kpiValueFontWeight,
                        fontFamily = kpiValueFontFamily
                    )
                    Text(
                        stringResource(
                            R.string.watchlist_potential_yield,
                            percent(com.kurogane.dividend.model.PortfolioMath.portfolioYield(projection.annualTotal, projection.investment, 0.0, "eval"))
                        ),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense
                    )
                }
            }

            // Table Section Title
            val maxMonthlyDividend = watchlist.maxOfOrNull { stock ->
                projection.months(stock).maxOfOrNull { month -> projection.monthly(stock, month) } ?: 0.0
            } ?: 0.0
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.watchlist_text_37),
                        color = OnSurface,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    Box {
                        IconButton(onClick = { onShowHeatmapInfo(true) }, modifier = Modifier.size(24.dp)) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = stringResource(R.string.watchlist_heatmap_info_content_description),
                                tint = OnSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showHeatmapInfo,
                            onDismissRequest = { onShowHeatmapInfo(false) },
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
                                        stringResource(R.string.watchlist_text_42),
                                        color = OnSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.body
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                HorizontalDivider(color = BorderColor, thickness = 0.75.dp)
                                Spacer(Modifier.height(12.dp))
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

                // Small Legend indicator
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(stringResource(R.string.watchlist_text_38), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(PrimaryEmerald.copy(alpha = 0.12f), PrimaryEmerald.copy(alpha = 0.9f))
                                )
                            )
                    )
                    Text(stringResource(R.string.watchlist_text_39), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
            }

            // Heatmap Scrollable Row Table
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                Column {
                    // Header Row
                    Row(
                        modifier = Modifier.background(SurfaceContainerHigh).padding(vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.watchlist_text_40), modifier = Modifier.width(80.dp).padding(start = 8.dp), color = OnSurfaceVariant, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        (1..12).forEach { m ->
                            Text(
                                text = stringResource(R.string.ex_dividend_matrix_dialog_text_4, m),
                                modifier = Modifier.width(heatmapAmountCellWidth),
                                color = if (m == 3 || m == 9 || m == 6 || m == 12) PrimaryEmerald else OnSurfaceVariant,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    // Each cell's color strength follows its projected dividend amount.
                    watchlist.forEach { stock ->
                        HeatmapRow(stock.code, stock.name, projection.months(stock).associateWith { month ->
                            val amount = projection.monthly(stock, month)
                            val intensity = if (maxMonthlyDividend > 0.0) (amount / maxMonthlyDividend).toFloat().coerceIn(0f, 1f) else 0f
                            yen(amount) to PrimaryEmerald.copy(alpha = 0.12f + 0.78f * intensity)
                        })
                    }

                    // Row 5: 想定受取計 (買付時)
                    Row(
                        modifier = Modifier.background(SurfaceContainerHigh.copy(alpha = 0.5f)).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.watchlist_text_41), modifier = Modifier.width(80.dp).padding(start = 8.dp), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        (1..12).forEach { m ->
                            val sumText = if (projection.monthlyTotals[m - 1] > 0) yen(projection.monthlyTotals[m - 1]) else "—"
                            val amountFontSize = remember(sumText, totalAmountCellWidthPx, totalAmountTextStyle) {
                                (AppTextSize.dense.value.toInt() downTo 6).firstOrNull { sizeSp ->
                                    !totalAmountTextMeasurer.measure(
                                        text = sumText,
                                        style = totalAmountTextStyle.copy(fontSize = sizeSp.sp),
                                        softWrap = false,
                                        maxLines = 1,
                                        constraints = Constraints(maxWidth = totalAmountCellWidthPx)
                                    ).didOverflowWidth
                                }?.sp ?: 6.sp
                            }
                            Text(
                                text = sumText,
                                modifier = Modifier.width(heatmapAmountCellWidth),
                                color = if (sumText != "-") OnSurface else OnSurfaceVariant,
                                style = totalAmountTextStyle.copy(fontSize = amountFontSize),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip
                            )
                        }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.dp, BorderBlue)
            ) {
                AdaptiveRow(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.watchlist_peak_share, percent(projection.peakShare)),
                        color = SecondaryIndigo,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        stringResource(R.string.watchlist_jp_projection, yen(watchlist.filter { it.category != "us" }.sumOf(projection::annual))),
                        color = PrimaryEmerald,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        stringResource(R.string.watchlist_us_projection, yen(watchlist.filter { it.category == "us" }.sumOf(projection::annual))),
                        color = SecondaryIndigo,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Dismiss Matrix Button
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainerHigh),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = null, tint = OnSurface, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.watchlist_text_47), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// Custom cell row for Ex-dividend heatmap matrix (Image 2)
@Composable
private fun HeatmapRow(
    code: String,
    name: String,
    cells: Map<Int, Pair<String, Color>>
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(0.5.dp, BorderColor)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.width(80.dp).padding(start = 8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = SurfaceContainerHighest,
                modifier = Modifier.padding(bottom = 2.dp)
            ) {
                Text(
                    code,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.dense,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(name, color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
        }

        (1..12).forEach { m ->
            val cellData = cells[m]
            Box(
                modifier = Modifier
                    .width(68.dp)
                    .heightIn(min = 48.dp)
                    .padding(2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(cellData?.second ?: Color.Transparent),
                contentAlignment = Alignment.Center
            ) {
                if (cellData != null) {
                    Text(
                        text = cellData.first,
                        color = OnSurface,
                        fontSize = AppTextSize.tiny,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false
                    )
                } else {
                    Text("—", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
            }
        }
    }
}
