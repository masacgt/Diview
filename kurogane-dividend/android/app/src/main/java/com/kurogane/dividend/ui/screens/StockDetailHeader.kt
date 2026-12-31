package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import java.util.Locale

@Composable
internal fun StockDetailHeader(
    currentHolding: Holding,
    isOwnedHolding: Boolean,
    isBookmarked: Boolean,
    fiscalMonth: Int?,
    hasAnnualReference: Boolean,
    topCardForecastDps: Double?,
    topCardDps: Double,
    topCardDpsUnavailable: Boolean,
    topCardNoDividendConfirmed: Boolean,
    topCardYield: Double,
    topCardYieldUnavailable: Boolean,
    topCardYoc: Double,
    onOpenAddHolding: (String) -> Unit,
    onToggleBookmark: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val researchSecurityCode = currentHolding.code.trim().uppercase(Locale.ROOT).removeSuffix(".T")
    val yahooFinanceCode = if (currentHolding.code.trim().endsWith(".T", ignoreCase = true)) {
        currentHolding.code.trim()
    } else {
        "$researchSecurityCode.T"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
        border = BorderStroke(1.dp, BorderColor)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            currentHolding.name,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = OnSurface
                            )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = SurfaceContainerHigh
                        ) {
                            Text(
                                currentHolding.code,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = BackgroundDark,
                            border = BorderStroke(1.dp, BorderColor)
                        ) {
                            Text(
                                currentHolding.market,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                color = OnSurfaceVariant,
                                fontSize = AppTextSize.dense
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isOwnedHolding) {
                                Surface(
                                    shape = CircleShape,
                                    color = PrimaryEmerald.copy(alpha = 0.15f),
                                    border = BorderStroke(0.5.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                ) {
                                    Text(
                                        currentHolding.accountType,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        color = PrimaryEmerald,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else {
                                Surface(
                                    modifier = Modifier.clip(CircleShape).clickable {
                                        onOpenAddHolding(currentHolding.code)
                                    },
                                    shape = CircleShape,
                                    color = PrimaryEmerald.copy(alpha = 0.15f),
                                    border = BorderStroke(0.5.dp, PrimaryEmerald.copy(alpha = 0.3f))
                                ) {
                                    Text(
                                        stringResource(R.string.stock_detail_add_holding_badge),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        color = PrimaryEmerald,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        fiscalMonth?.let { month ->
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(shape = RoundedCornerShape(4.dp), color = BackgroundDark, border = BorderStroke(1.dp, BorderColor)) {
                                Text("${month}月決算", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onToggleBookmark,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isBookmarked) PrimaryEmerald.copy(alpha = 0.2f) else SurfaceContainer)
                        .border(
                            1.dp,
                            if (isBookmarked) PrimaryEmerald else BorderColor,
                            RoundedCornerShape(12.dp)
                        )
                ) {
                    Icon(
                        if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                        contentDescription = if (isBookmarked) "ウォッチリスト登録済み" else "ウォッチリストに登録",
                        tint = if (isBookmarked) PrimaryEmerald else OnSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Price & Daily Change
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text(
                        stringResource(R.string.stock_detail_text_3),
                        color = OnSurfaceVariant,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        if (currentHolding.price <= 0.0) "未取得" else stringResource(R.string.add_holding_1_s_2_s_2 , currentHolding.currency, com.kurogane.dividend.model.formatStockPriceDisplay(currentHolding.price, currentHolding.code)),
                        fontSize = AppTextSize.largeMetric,
                        fontWeight = FontWeight.Black,
                        color = OnSurface,
                        fontFamily = AppNumericFontFamily
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (currentHolding.isPositive) StatusSuccess.copy(alpha = 0.14f) else ErrorRed.copy(alpha = 0.14f),
                    border = BorderStroke(0.5.dp, if (currentHolding.isPositive) StatusSuccess.copy(alpha = 0.45f) else ErrorRed.copy(alpha = 0.45f))
                ) {
                    Text(
                        currentHolding.dailyChange,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        color = if (currentHolding.isPositive) StatusSuccess else ErrorRed,
                        fontWeight = FontWeight.Bold,
                        fontSize = AppTextSize.dense
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Spacer(modifier = Modifier.height(14.dp))

            // Sub KPI Grid (3 columns)
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceContainer,
                    border = BorderStroke(0.5.dp, BorderBlue),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            when {
                                currentHolding.category == com.kurogane.dividend.model.Category.FUND -> stringResource(R.string.stock_detail_label)
                                hasAnnualReference -> "年間実績（参考）"
                                topCardForecastDps != null -> stringResource(R.string.stock_detail_label_forecast_dps)
                                else -> stringResource(R.string.stock_detail_label_2)
                            },
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                        Text(
                            if (topCardNoDividendConfirmed) "無配" else if (topCardDpsUnavailable) "未取得" else stringResource(
                                R.string.add_holding_1_s_2_s_2,
                                currentHolding.currency,
                                com.kurogane.dividend.model.formatFinancialAmountDisplay(topCardDps)
                            ),
                            fontWeight = FontWeight.Bold,
                            color = OnSurface,
                            fontSize = AppTextSize.caption,
                            fontFamily = AppNumericFontFamily
                        )
                        Text(stringResource(R.string.annual_dividend_text_44), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceContainer,
                    border = BorderStroke(0.5.dp, BorderBlue),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            if (topCardForecastDps != null) stringResource(R.string.stock_detail_label_forecast_yield)
                            else stringResource(R.string.stock_detail_text_4),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                        Text(
                            if (topCardYieldUnavailable) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(topCardYield, topCardNoDividendConfirmed),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryEmerald,
                            fontSize = AppTextSize.caption,
                            fontFamily = AppNumericFontFamily
                        )
                        Text(stringResource(R.string.stock_detail_text_5), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceContainer,
                    border = BorderStroke(0.5.dp, BorderBlue),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            if (topCardForecastDps != null) stringResource(R.string.stock_detail_label_forecast_yoc)
                            else stringResource(R.string.stock_detail_text_6),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense
                        )
                        Text(
                            if (currentHolding.acqPrice <= 0.0) "保有情報なし" else if (topCardDpsUnavailable) "未取得" else com.kurogane.dividend.model.formatDividendYieldDisplay(topCardYoc, topCardNoDividendConfirmed),
                            fontWeight = FontWeight.Bold,
                            color = PrimaryEmerald,
                            fontSize = AppTextSize.caption,
                            fontFamily = AppNumericFontFamily
                        )
                        Text(stringResource(R.string.stock_detail_text_7, currentHolding.currency, com.kurogane.dividend.model.formatStockPriceDisplay(currentHolding.acqPrice, currentHolding.code)), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                    }
                }
            }

            if (currentHolding.category == com.kurogane.dividend.model.Category.JAPAN) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(BorderColor)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1.5f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = PrimaryEmerald,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            "外部リサーチ:",
                            modifier = Modifier.weight(1f),
                            color = OnSurfaceVariant,
                            fontSize = AppTextSize.dense * 0.8f,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                    ExternalResearchLink(
                        label = "Y! ファイナンス",
                        indicatorColor = ErrorRed,
                        modifier = Modifier.weight(2f)
                    ) {
                        uriHandler.openUri("https://finance.yahoo.co.jp/quote/$yahooFinanceCode")
                    }
                    ExternalResearchLink(
                        label = "IR BANK",
                        indicatorColor = PrimaryEmerald,
                        modifier = Modifier.weight(1.3f)
                    ) {
                        uriHandler.openUri("https://irbank.net/$researchSecurityCode")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalResearchLink(
    label: String,
    indicatorColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(BackgroundDark)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(indicatorColor))
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            color = OnSurface,
            fontSize = AppTextSize.dense * 0.8f,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = OnSurfaceVariant, modifier = Modifier.size(12.dp))
    }
}
