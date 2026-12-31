package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.Holding
import java.text.NumberFormat
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BuyUpSimulatorSheet(
    currentHolding: Holding,
    currentDpsUnavailable: Boolean,
    taxRateMode: String,
    exchangeRate: com.kurogane.dividend.data.ExchangeRate?,
    simAddedSharesInput: String,
    onSharesChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalContext.current.resources
    val simAddedShares = simAddedSharesInput.toIntOrNull() ?: 0
    val baseShares = currentHolding.shares
    val totalSimShares = baseShares.toLong() + simAddedShares
    val simPurchaseAmount = simAddedShares * currentHolding.price / currentHolding.priceUnit
    val displayNewTotalAnnualDiv = currentHolding.getEffectiveDividendForShares(totalSimShares, taxRateMode)
    val displayNewMonthlyDiv = displayNewTotalAnnualDiv / 12.0
    val multiplier = if (baseShares > 0) String.format(java.util.Locale.JAPAN, "%.1f", totalSimShares.toFloat() / baseShares) else "1.0"
    val currencyFormat = NumberFormat.getNumberInstance(Locale.JAPAN)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SurfaceContainerLow,
        contentColor = OnSurface
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceContainerLow),
                border = BorderStroke(1.5.dp, PrimaryEmerald.copy(alpha = 0.35f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Calculate, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.stock_detail_text_12), fontWeight = FontWeight.Bold, color = OnSurface, fontSize = AppTextSize.body)
                        }
                        Surface(
                            shape = CircleShape,
                            color = PrimaryEmerald.copy(alpha = 0.15f),
                            border = BorderStroke(0.5.dp, PrimaryEmerald.copy(alpha = 0.3f))
                        ) {
                            Text(
                                stringResource(R.string.stock_detail_text_13 , simAddedShares, totalSimShares),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                color = PrimaryEmerald,
                                fontSize = AppTextSize.dense,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Comparison Impact Card
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = SurfaceContainer,
                        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            AdaptiveRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.stock_detail_text_14), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                Surface(shape = CircleShape, color = if (currentDpsUnavailable) SurfaceContainerHigh else PrimaryEmerald) {
                                    Text(
                                        if (currentDpsUnavailable) "配当 未取得" else stringResource(R.string.stock_detail_text_15, multiplier),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        color = if (currentDpsUnavailable) OnSurfaceVariant else OnPrimary,
                                        fontSize = AppTextSize.dense,
                                        fontWeight = FontWeight.Black
                                    )
                                }
                            }
                            Text(stringResource(R.string.add_holding_1_s_2_s_2 , if (taxRateMode == "net") resources.getString(R.string.stock_detail_label_15) else resources.getString(R.string.stock_detail_label_16), if (currentHolding.currency == "$") if (exchangeRate == null) resources.getString(R.string.stock_detail_label_17) else resources.getString(R.string.stock_detail_label_18, (exchangeRate!!.date).toString()) else ""), color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                            Spacer(modifier = Modifier.height(8.dp))
                            AdaptiveRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(shape = RoundedCornerShape(10.dp), color = BackgroundDark, modifier = Modifier.weight(1f)) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text(stringResource(R.string.stock_detail_text_16 , baseShares), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                        Text(
                                            if (currentDpsUnavailable) "未取得" else stringResource(
                                                R.string.add_holding_text_11,
                                                com.kurogane.dividend.model.formatFinancialAmountDisplay(currentHolding.getEffectiveAnnualDividend(taxRateMode))
                                            ),
                                            fontWeight = FontWeight.Bold,
                                            color = if (currentDpsUnavailable) OnSurfaceVariant else OnSurface,
                                            fontSize = AppTextSize.body,
                                            fontFamily = AppNumericFontFamily
                                        )
                                        Text(
                                            if (currentDpsUnavailable) "配当情報未取得" else stringResource(
                                                R.string.stock_detail_text_17,
                                                com.kurogane.dividend.model.formatFinancialAmountDisplay(currentHolding.getEffectiveAnnualDividend(taxRateMode) / 12.0)
                                            ),
                                            color = OnSurfaceVariant,
                                            fontSize = AppTextSize.dense
                                        )
                                    }
                                }
                                Surface(shape = RoundedCornerShape(10.dp), color = PrimaryEmerald.copy(alpha = 0.1f), border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.4f)), modifier = Modifier.weight(1f)) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text(stringResource(R.string.stock_detail_text_18 , totalSimShares), color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                                        Text(
                                            if (currentDpsUnavailable) "未取得" else stringResource(
                                                R.string.add_holding_text_11,
                                                com.kurogane.dividend.model.formatFinancialAmountDisplay(displayNewTotalAnnualDiv)
                                            ),
                                            fontWeight = FontWeight.Bold,
                                            color = if (currentDpsUnavailable) OnSurfaceVariant else PrimaryEmerald,
                                            fontSize = AppTextSize.body,
                                            fontFamily = AppNumericFontFamily
                                        )
                                        Text(
                                            if (currentDpsUnavailable) "配当情報未取得" else stringResource(
                                                R.string.stock_detail_text_19,
                                                com.kurogane.dividend.model.formatFinancialAmountDisplay(displayNewMonthlyDiv)
                                            ),
                                            color = if (currentDpsUnavailable) OnSurfaceVariant else PrimaryEmerald,
                                            fontSize = AppTextSize.dense,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = BackgroundDark,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AdaptiveRow(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.stock_detail_text_20), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                            Column(horizontalAlignment = Alignment.End) {
                                val nativeAmount = if (currentHolding.currency == "$") {
                                    String.format(Locale.US, "$%,.2f", simPurchaseAmount)
                                } else {
                                    "¥${currencyFormat.format(simPurchaseAmount.toLong())}"
                                }
                                Text(nativeAmount, color = PrimaryEmerald, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                                if (currentHolding.currency == "$") {
                                    val yenAmount = exchangeRate?.usdJpy?.takeIf { it.isFinite() && it > 0.0 }
                                        ?.let { "約¥${currencyFormat.format((simPurchaseAmount * it).toLong())}" }
                                    Text(yenAmount ?: resources.getString(R.string.stock_detail_label_19), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Stepper row
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = BackgroundDark,
                            border = BorderStroke(1.dp, BorderColor),
                            modifier = Modifier.weight(1.5f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BasicTextField(
                                    value = simAddedSharesInput,
                                    onValueChange = { input ->
                                        onSharesChange(input.filter(Char::isDigit).take(9))
                                    },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = OnSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = AppTextSize.body,
                                        fontFamily = AppNumericFontFamily,
                                        fontFeatureSettings = LocalTextStyle.current.fontFeatureSettings
                                    ),
                                    cursorBrush = SolidColor(PrimaryEmerald),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                )
                                Text(stringResource(R.string.asset_management_text_29), color = OnSurfaceVariant, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                            }
                        }
                        Button(
                            onClick = { onSharesChange((simAddedShares - 100).coerceAtLeast(0).toString()) },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainer),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("-100", color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { onSharesChange(com.kurogane.dividend.model.PortfolioMath.addShares(simAddedShares, 100).toString()) },
                            colors = ButtonDefaults.buttonColors(containerColor = SurfaceContainer),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Text("+100", color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                        }
                        IconButton(
                            onClick = { onSharesChange("100") },
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceContainer)
                        ) {
                            Icon(Icons.Default.Autorenew, contentDescription = stringResource(R.string.stock_detail_a11y), tint = OnSurfaceVariant)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Quick Presets
                    AdaptiveRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            0 to stringResource(R.string.stock_detail_label_6),
                            100 to stringResource(R.string.stock_detail_label_7),
                            500 to stringResource(R.string.stock_detail_label_8),
                            1000 to stringResource(R.string.stock_detail_label_9)
                        ).forEach { (count, label) ->
                            val isSelected = simAddedShares == count
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) PrimaryEmerald else SurfaceContainer,
                                border = BorderStroke(0.5.dp, if (isSelected) PrimaryEmerald else BorderColor),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSharesChange(count.toString()) }
                            ) {
                                Text(
                                    label,
                                    modifier = Modifier.padding(vertical = 6.dp),
                                    color = if (isSelected) OnPrimary else OnSurface,
                                    fontSize = AppTextSize.dense,
                                    fontWeight = if (isSelected) FontWeight.Black else FontWeight.Medium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
