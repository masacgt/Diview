package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.kurogane.dividend.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import java.util.Locale
import java.time.LocalDate
import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.data.CloudflareUpcomingDividendEvent
import com.kurogane.dividend.model.Category

@Composable
internal fun StockDetailDividendScheduleCard(
    currentHolding: Holding,
    currentDpsUnavailable: Boolean,
    dividendEventRevision: Int,
    dividendEventsFor: (String) -> List<CloudflareDividendEvent>,
    cachedDividendMonthsFor: (Category, String) -> List<Int>?,
    upcomingDividendEventFor: (String) -> CloudflareUpcomingDividendEvent?,
    isAlertOn: Boolean,
    resources: android.content.res.Resources,
    onAlertChange: (Boolean) -> Unit
) {
    val dividendEvents = remember(currentHolding.code, dividendEventRevision) {
        dividendEventsFor(currentHolding.code)
    }
    val displayedDividendMonths = remember(currentHolding.category, currentHolding.code, currentHolding.dividendMonths, dividendEventRevision) {
        cachedDividendMonthsFor(currentHolding.category, currentHolding.code)
            ?: currentHolding.dividendMonths
    }
    val nextDividendEvent = dividendEvents.firstOrNull { !it.date.isBefore(java.time.LocalDate.now()) }
    val upcomingDividendEvent = remember(currentHolding.code, dividendEventRevision) {
        upcomingDividendEventFor(currentHolding.code)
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
                    onCheckedChange = onAlertChange,
                    colors = SwitchDefaults.colors(checkedThumbColor = OnSurface, checkedTrackColor = PrimaryEmerald)
                )
            }
        }
    }
}
