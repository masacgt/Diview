package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.animation.core.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.ui.theme.*
import java.util.Locale
import com.kurogane.dividend.model.WatchlistProjection
import com.kurogane.dividend.model.RankedIncomeAdviceCandidate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchlistDividendCalendarSheet(
    sheetState: SheetState,
    watchlist: List<WatchlistStock>,
    projection: WatchlistProjection,
    projectionNote: String,
    selectedProjectionQuarterIndex: Int?,
    onToggleProjectionQuarter: (Int) -> Unit,
    showCalendarInfo: Boolean,
    onShowCalendarInfo: (Boolean) -> Unit,
    incomeAdviceCandidates: List<RankedIncomeAdviceCandidate>,
    hasIncomeAdviceCatalog: Boolean,
    incomeAdviceFetchFailed: Boolean,
    resources: android.content.res.Resources,
    isAddingWatchlist: Boolean,
    onNavigateToDetail: (String) -> Unit,
    onAddWatchlist: (String, () -> Unit) -> Unit,
    yen: (Double) -> String,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BackgroundDark,
        tonalElevation = 8.dp,
        scrimColor = Color.Black.copy(alpha = 0.6f)
    ) {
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
                        Icon(Icons.Default.BarChart, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.minimumInteractiveComponentSize().size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.watchlist_text_12), color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = SkyBlue.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    stringResource(R.string.watchlist_text_48),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    color = SkyBlue,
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

            // Card 2: 12-month calendar bar graph Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .heightIn(max = 320.dp),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.dp, BorderColor)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.GridOn, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.watchlist_text_66), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            Box {
                                IconButton(
                                    onClick = { onShowCalendarInfo(true) },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Info,
                                        contentDescription = stringResource(R.string.watchlist_calendar_info_content_description),
                                        tint = OnSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showCalendarInfo,
                                    onDismissRequest = { onShowCalendarInfo(false) },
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
                                                stringResource(R.string.watchlist_calendar_info_title),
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

                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Match the analysis screen's stacked monthly bars and amount labels.
                    val calendarFontScale = LocalDensity.current.fontScale
                    val calendarChartCanvasHeight = 136.dp
                    val calendarBarAreaBottomFraction = .90f
                    val calendarBarAreaHeightFraction = .73f
                    val calendarPlotHeight = calendarChartCanvasHeight * calendarBarAreaHeightFraction
                    val calendarAmountLabelTopOffset = 19.dp * calendarFontScale
                    val calendarAmountLabelSlotHeight = 16.dp * calendarFontScale
                    val calendarAxisGap = 3.dp
                    val calendarAxisLabelHeight = calendarAmountLabelSlotHeight
                    val calendarMaximumAmount = projection.monthlyTotals.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
                    val calendarGridTargetStep = calendarMaximumAmount / 3.0
                    val calendarGridMagnitude = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(calendarGridTargetStep)))
                    val calendarNormalizedGridStep = calendarGridTargetStep / calendarGridMagnitude
                    val calendarGridStepMultiplier = when {
                        calendarNormalizedGridStep >= 5.0 -> 5.0
                        calendarNormalizedGridStep >= 2.0 -> 2.0
                        else -> 1.0
                    }
                    val calendarGridStep = calendarGridMagnitude * calendarGridStepMultiplier
                    val calendarGridCount = kotlin.math.floor(calendarMaximumAmount / calendarGridStep).toInt()
                    val calendarGridColor = BorderColor
                    val calendarMonthlyByCategory = remember(projection, watchlist) {
                        (1..12).map { month ->
                            listOf(
                                watchlist.filter { it.category != "us" }.sumOf { projection.monthly(it, month) },
                                watchlist.filter { it.category == "us" }.sumOf { projection.monthly(it, month) }
                            )
                        }
                    }
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth().drawBehind {
                            val plotBottom = calendarChartCanvasHeight.toPx() * calendarBarAreaBottomFraction
                            val plotHeight = calendarPlotHeight.toPx()
                            (0..calendarGridCount).forEach { guideIndex ->
                                val guideAmount = guideIndex * calendarGridStep
                                val y = plotBottom - plotHeight * (guideAmount / calendarMaximumAmount).toFloat()
                                drawLine(calendarGridColor, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                            }
                        },
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.Top
                    ) {
                        (1..12).forEach { month ->
                            val amount = projection.monthlyTotals[month - 1]
                            val amountLabel = when {
                                amount >= 1_000_000 -> String.format(Locale.JAPAN, "%.0f万", amount / 10_000.0)
                                amount >= 10_000 -> String.format(Locale.JAPAN, "%.1f万", amount / 10_000.0)
                                amount > 0 -> String.format(Locale.JAPAN, "%.1f千", amount / 1_000.0)
                                else -> "—"
                            }
                            val heightFraction = (amount / calendarMaximumAmount).toFloat().coerceIn(0f, 1f)

                            Column(
                                modifier = Modifier.weight(1f)
                                    .height(calendarChartCanvasHeight + calendarAxisGap + calendarAxisLabelHeight),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom
                            ) {
                                Box(modifier = Modifier.fillMaxWidth().height(calendarChartCanvasHeight)) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth()
                                            .height(calendarChartCanvasHeight * calendarBarAreaBottomFraction)
                                            .align(Alignment.TopCenter),
                                        contentAlignment = Alignment.BottomCenter
                                    ) {
                                        if (amount > 0.0) {
                                            Column(
                                                modifier = Modifier.widthIn(max = 32.dp)
                                                    .fillMaxWidth()
                                                    .height(calendarPlotHeight * heightFraction)
                                                    .clip(RoundedCornerShape(4.dp)),
                                                verticalArrangement = Arrangement.Bottom
                                            ) {
                                                val categories = calendarMonthlyByCategory[month - 1]
                                                listOf(1, 0).forEach { categoryIndex ->
                                                    val categoryAmount = categories[categoryIndex]
                                                    if (categoryAmount > 0.0) {
                                                        val categoryColor = if (categoryIndex == 0) PrimaryEmeraldContainer else SecondaryIndigo
                                                        Box(
                                                            Modifier.fillMaxWidth()
                                                                .weight((categoryAmount / amount).toFloat())
                                                                .background(Brush.verticalGradient(listOf(categoryColor, categoryColor.copy(alpha = .45f))))
                                                        )
                                                    }
                                                }
                                            }
                                        } else {
                                            // Preserve the existing empty-month marker when no payout is projected.
                                            Box(
                                                modifier = Modifier.widthIn(max = 32.dp)
                                                    .fillMaxWidth()
                                                    .height(12.dp)
                                                    .align(Alignment.BottomCenter)
                                                    .border(1.dp, BorderColor, RoundedCornerShape(2.dp))
                                            )
                                        }
                                    }
                                    Text(
                                        text = amountLabel,
                                        modifier = Modifier.fillMaxWidth()
                                            .height(calendarAmountLabelSlotHeight)
                                            .align(Alignment.TopCenter)
                                            .offset(y = calendarChartCanvasHeight * (calendarBarAreaBottomFraction - heightFraction * calendarBarAreaHeightFraction) - calendarAmountLabelTopOffset),
                                        fontSize = AppTextSize.chartLabel,
                                        fontWeight = FontWeight.SemiBold,
                                        color = OnSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = if (calendarFontScale >= 1.4f) Int.MAX_VALUE else 1,
                                        softWrap = false
                                    )
                                }
                                Spacer(modifier = Modifier.height(calendarAxisGap))
                                Box(
                                    modifier = Modifier.fillMaxWidth().height(calendarAxisLabelHeight),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = stringResource(R.string.annual_dividend_1_s, month),
                                        modifier = Modifier.fillMaxWidth(),
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold,
                                        color = OnSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = if (calendarFontScale >= 1.4f) Int.MAX_VALUE else 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = BorderColor)
                    Spacer(modifier = Modifier.height(8.dp))

                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        Text(stringResource(R.string.watchlist_empty_months, projection.emptyMonths.joinToString("・").ifEmpty { "—" }), color = ErrorRed, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // KPI Row (3 cards side-by-side)
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Card 1
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(stringResource(R.string.watchlist_annual_estimate), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(yen(projection.annualTotal), color = PrimaryEmerald, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                }

                // Card 2
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(stringResource(R.string.watchlist_monthly_estimate), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(yen(projection.annualTotal / 12), color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                }

                // Card 3
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainerHigh)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(13.dp))
                        Text(stringResource(R.string.watchlist_text_54), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(stringResource(R.string.watchlist_empty_month_count, projection.emptyMonths.size), color = ErrorRed, fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold)
                }
            }

            // Quarterly cash-flow comparison aligned with the analysis screen.
            val projectionQuarterColors = listOf(PrimaryEmeraldContainer, SecondaryIndigo, SkyBlue, AccentAmber)
            val projectionQuarterTotal = projection.quarterlyTotals.sum()
            val projectionMaxMonthShare = if (projectionQuarterTotal > 0.0) {
                projection.monthlyTotals.maxOrNull()?.div(projectionQuarterTotal)?.times(100.0) ?: 0.0
            } else 0.0
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.dp, BorderColor)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PieChart, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.annual_dividend_quarterly_cashflow_title), modifier = Modifier.weight(1f), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = SecondaryIndigo.copy(alpha = 0.14f)
                        ) {
                            Text(
                                stringResource(R.string.annual_dividend_quarterly_max_month_share, String.format(Locale.JAPAN, "%.1f%%", projectionMaxMonthShare)),
                                color = SecondaryIndigo,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(15.dp)
                            .clip(CircleShape)
                            .background(BorderBlue)
                    ) {
                        if (projectionQuarterTotal > 0.0) {
                            Row(Modifier.fillMaxSize()) {
                                projection.quarterlyTotals.forEachIndexed { index, amount ->
                                    if (amount > 0.0) {
                                        val isSelected = selectedProjectionQuarterIndex == index
                                        val emphasisProgress by animateFloatAsState(
                                            targetValue = if (isSelected) 1f else 0f,
                                            label = "Watchlist quarterly cash flow emphasis $index"
                                        )
                                        Box(
                                            Modifier.weight((amount / projectionQuarterTotal).toFloat())
                                                .fillMaxHeight()
                                                .padding(horizontal = 0.5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(
                                                Modifier.fillMaxWidth()
                                                    .height((9f + 6f * emphasisProgress).dp)
                                                    .clip(CircleShape)
                                                    .background(projectionQuarterColors[index])
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        projection.quarterlyTotals.forEachIndexed { index, amount ->
                            val firstMonth = index * 3 + 1
                            val lastMonth = firstMonth + 2
                            val sharePercent = if (projectionQuarterTotal > 0.0) amount / projectionQuarterTotal * 100.0 else 0.0
                            Surface(
                                modifier = Modifier.weight(1f).clickable {
                                    onToggleProjectionQuarter(index)
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = BackgroundDark,
                                border = BorderStroke(0.5.dp, BorderColor)
                            ) {
                                Column(
                                Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(stringResource(R.string.annual_dividend_quarterly_quarter_label, index + 1, firstMonth, lastMonth), color = OnSurfaceVariant, fontSize = AppTextSize.dense, maxLines = 1, softWrap = false)
                                    Spacer(Modifier.height(2.dp))
                                    Text("¥${com.kurogane.dividend.model.formatFinancialAmountDisplay(amount)}", color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily, textAlign = TextAlign.Center, maxLines = 1, softWrap = false)
                                    Spacer(Modifier.height(2.dp))
                                    Text(String.format(Locale.JAPAN, "%.1f%%", sharePercent), color = projectionQuarterColors[index], fontSize = AppTextSize.dense, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            // Card 3: V2-backed income-gap advice
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.dp, BorderBlue)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Lightbulb, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                stringResource(R.string.watchlist_income_advice_title),
                                color = OnSurface,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = stringResource(R.string.watchlist_income_advice_explanation),
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense,
                            lineHeight = 14.sp
                        )
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    when {
                        projection.emptyMonths.isEmpty() -> Text(
                            stringResource(R.string.watchlist_income_advice_no_gaps),
                            color = PrimaryEmerald,
                            fontSize = AppTextSize.dense,
                            fontWeight = FontWeight.Bold
                        )
                        incomeAdviceCandidates.isNotEmpty() -> incomeAdviceCandidates.forEach { ranked ->
                            val candidate = ranked.candidate
                            val adviceControlWidth = maxOf(140.dp, (78 + 31 * ranked.coveredMonths.size).dp)
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = BackgroundDark,
                                border = BorderStroke(1.dp, BorderColor),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 4.dp)
                                    .clickable { onNavigateToDetail(candidate.code) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(candidate.code, color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                            Spacer(Modifier.width(8.dp))
                                            Text(candidate.name, color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Text(
                                            stringResource(R.string.watchlist_income_advice_monthly_estimate, yen(ranked.estimatedAmountPerCoveredMonth)),
                                            color = PrimaryEmerald,
                                            fontSize = AppTextSize.dense,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            stringResource(
                                                if (candidate.annualDividendBasis == "next_fiscal_year_forecast") R.string.watchlist_income_advice_annual_forecast
                                                else R.string.watchlist_income_advice_annual_reference,
                                                yen(candidate.annualDividendPerShare * 100)
                                            ),
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.caption,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                        horizontalAlignment = Alignment.End
                                    ) {
                                        Button(
                                            onClick = { onAddWatchlist(candidate.code, onDismiss) },
                                            enabled = !isAddingWatchlist,
                                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald),
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.width(adviceControlWidth).height(29.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = OnPrimary, modifier = Modifier.size(12.dp))
                                            Spacer(Modifier.width(3.dp))
                                            Text(stringResource(R.string.watchlist_income_advice_add), color = OnPrimary, fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = SurfaceContainerLow,
                                            border = BorderStroke(1.dp, BorderColor),
                                            modifier = Modifier.width(adviceControlWidth).height(29.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(horizontal = 6.dp),
                                                horizontalArrangement = Arrangement.Center,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    stringResource(R.string.watchlist_income_advice_covered_months_label),
                                                    color = OnSurfaceVariant,
                                                    fontSize = AppTextSize.caption,
                                                    maxLines = 1
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                ranked.coveredMonths.forEach { month ->
                                                    Surface(
                                                        shape = RoundedCornerShape(5.dp),
                                                        color = PrimaryEmerald.copy(alpha = 0.12f)
                                                    ) {
                                                        Text(
                                                            "${month}月",
                                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                                            color = PrimaryEmerald,
                                                            fontSize = AppTextSize.caption,
                                                            fontWeight = FontWeight.Bold,
                                                            maxLines = 1
                                                        )
                                                    }
                                                    Spacer(Modifier.width(3.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        !hasIncomeAdviceCatalog && incomeAdviceFetchFailed -> Text(
                            stringResource(R.string.watchlist_income_advice_fetch_failed),
                            color = ErrorRed,
                            fontSize = AppTextSize.dense
                        )
                        !hasIncomeAdviceCatalog -> Text(
                            stringResource(R.string.watchlist_income_advice_loading),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                        else -> Text(
                            stringResource(R.string.watchlist_income_advice_no_candidates),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                    }
                }
            }

            // Row 4: Stocks contribution card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.dp, BorderColor)
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Tune, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.watchlist_text_80), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.watchlist_projection_header, watchlist.size), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    watchlist.forEach { stock ->
                        AdaptiveRow(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("${stock.code} ${stock.name}", color = OnSurface, fontSize = AppTextSize.dense)
                                Text(projection.months(stock).joinToString(" / ") { "${it}月" }.ifEmpty { resources.getString(R.string.watchlist_months_missing) }, color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                            }
                            Text(yen(projection.annual(stock)), color = PrimaryEmerald, fontSize = AppTextSize.dense)
                        }
                    }
                }
            }
        }
    }
}
