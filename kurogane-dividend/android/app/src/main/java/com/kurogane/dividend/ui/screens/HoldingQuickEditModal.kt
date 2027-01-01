package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.accountQuantityPrefill
import com.kurogane.dividend.model.taxFreeSharesAfterQuantityEdit
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import java.text.NumberFormat
import java.util.Locale

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun HoldingQuickEditModal(
    holding: Holding,
    viewModel: DividendViewModel,
    onDismiss: () -> Unit
) {
    var quickEditShares by remember(holding.id) { mutableStateOf(holding.shares.toString()) }
    val accountPrefill = holding.accountQuantityPrefill()
    val needsAccountQuantities = accountPrefill.requiresConfirmation
    var taxFreeInput by remember(holding.id) { mutableStateOf(if (accountPrefill.requiresExplicitQuantity) "" else holding.effectiveTaxFreeShares.toString()) }
    var taxableInput by remember(holding.id) { mutableStateOf(if (accountPrefill.requiresExplicitQuantity) "" else (holding.shares - holding.effectiveTaxFreeShares).toString()) }
    var saveFailed by remember(holding.id) { mutableStateOf(false) }
    var quickEditAcqPrice by remember(holding.id) { mutableStateOf(holding.acqPrice.toString().removeSuffix(".0")) }
    var quickEditMarketPrice by remember(holding.id) { mutableDoubleStateOf(holding.price) }
    val javaCurrencyFormat = remember { NumberFormat.getNumberInstance(Locale.JAPAN) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val explicitFree = taxFreeInput.toIntOrNull()?.takeIf { it >= 0 }
    val explicitTaxable = taxableInput.toIntOrNull()?.takeIf { it >= 0 }
    val enteredTotal = if (needsAccountQuantities) {
        if (explicitFree == null || explicitTaxable == null) null else
            (explicitFree.toLong() + explicitTaxable).takeIf { it <= Int.MAX_VALUE }?.toInt()
    } else quickEditShares.toIntOrNull()?.takeIf { it >= 0 }
    val shares = enteredTotal ?: 0
    val allocationValid = enteredTotal != null && holding.taxFreeSharesAfterQuantityEdit(
        enteredTotal, if (needsAccountQuantities) explicitFree else null
    ) != null
    val editValid = allocationValid && quickEditAcqPrice.toDoubleOrNull()?.let(com.kurogane.dividend.model.PortfolioMath::validMoney) == true
    val averagePrice = quickEditAcqPrice.toDoubleOrNull()?.takeIf(com.kurogane.dividend.model.PortfolioMath::validMoney) ?: 0.0
    val currencyFactor = holding.currencyFactor
    val cost = shares * averagePrice / holding.priceUnit * currencyFactor
    val currentPrice = quickEditMarketPrice.takeIf { it > 0.0 } ?: holding.price
    val valuation = shares * currentPrice / holding.priceUnit * currencyFactor
    val gain = valuation - cost
    val gainPct = if (cost > 0.0) gain / cost * 100.0 else 0.0
    val projectedDividend = shares * holding.dps / holding.priceUnit * currencyFactor
    val modalCurrency = if (holding.currency == "$") "$" else "¥"
    ModalBottomSheet(
        onDismissRequest = { onDismiss() },
        sheetState = sheetState,
        containerColor = CardDark,
        contentColor = OnSurface,
        scrimColor = Color.Black.copy(alpha = 0.72f),
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.86f)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).width(44.dp).height(5.dp)
                    .clip(CircleShape).background(BorderBlue)
            )

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))
                        .background(CardDarkLighter).border(1.dp, BorderBlue, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Tune, null, tint = NeonGreenLight, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.asset_management_text_22), color = OnSurface, fontSize = AppTextSize.headline, fontWeight = FontWeight.ExtraBold, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
                    Text(stringResource(R.string.asset_management_1_s_2_s_3_s , holding.code, viewModel.japaneseDisplayName(holding.code, holding.name), holding.market), color = SoftGray, fontSize = AppTextSize.caption, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
                }
                IconButton(onClick = { onDismiss() }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close), tint = SoftGray)
                }
            }

            AdaptiveRow(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BackgroundDark)
                    .border(1.dp, BorderBlue, RoundedCornerShape(16.dp)).padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(stringResource(R.string.asset_management_text_23), color = SoftGray, fontSize = AppTextSize.dense)
                    Text(stringResource(R.string.add_holding_1_s_2_s_2 , modalCurrency, com.kurogane.dividend.model.formatStockPriceDisplay(currentPrice, holding.code)), color = OnSurface, fontSize = AppTextSize.metric, fontWeight = FontWeight.ExtraBold, fontFamily = AppNumericFontFamily)
                }
                Surface(shape = CircleShape, color = NeonGreen.copy(alpha = 0.18f)) {
                    Text(
                        stringResource(R.string.asset_management_text_24 , holding.dailyChange),
                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        color = if (holding.isPositive) StatusSuccess else ErrorRed,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            AdaptiveRow(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(BackgroundDark).padding(horizontal = 9.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(stringResource(R.string.asset_management_text_25), color = SoftGray, fontSize = AppTextSize.dense, modifier = Modifier.weight(1f))
                listOf(-50.0, -10.0, 10.0, 50.0).forEach { delta ->
                    val label = if (delta > 0) "+${delta.toInt()}" else delta.toInt().toString()
                    Surface(
                        modifier = Modifier.clickable { quickEditMarketPrice = (currentPrice + delta).coerceAtLeast(1.0) },
                        shape = RoundedCornerShape(7.dp),
                        color = CardDarkLighter
                    ) {
                        Text(label, Modifier.padding(horizontal = 7.dp, vertical = 6.dp), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton(onClick = { quickEditMarketPrice = holding.price }, contentPadding = PaddingValues(horizontal = 3.dp, vertical = 0.dp)) {
                    Text(stringResource(R.string.asset_management_text_26), color = NeonGreenLight, fontSize = AppTextSize.dense)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Inventory2, null, tint = NeonGreenLight, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.asset_management_text_27), color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.Bold)
                    }
                    Text(stringResource(R.string.asset_management_text_28), color = SoftGray, fontSize = AppTextSize.caption)
                }
                if (needsAccountQuantities) {
                    Text("非課税口座・課税口座それぞれの変更後の数量を入力してください。", color = SoftGray, fontSize = AppTextSize.caption)
                    OutlinedTextField(value = taxFreeInput, onValueChange = { taxFreeInput = it; saveFailed = false },
                        label = { Text("非課税口座の保有数量") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = taxableInput, onValueChange = { taxableInput = it; saveFailed = false },
                        label = { Text("課税口座の保有数量") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    Text("合計 ${enteredTotal?.toString() ?: "—"}株", color = OnSurface, fontWeight = FontWeight.Bold)
                    if (!allocationValid) Text("数量を確認してください。口座間の振替は口座別の登録画面で確認してください。", color = ErrorRed, fontSize = AppTextSize.caption)
                } else {
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        QuickEditStepButton("−", enabled = shares > 1) { quickEditShares = (shares - 10).coerceAtLeast(1).toString() }
                        OutlinedTextField(
                            value = quickEditShares,
                            onValueChange = { quickEditShares = it.filter(Char::isDigit).ifEmpty { "1" } },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.titleLarge.copy(color = OnSurface, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily, textAlign = TextAlign.Center),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            suffix = { Text(stringResource(R.string.asset_management_text_29), color = SoftGray) },
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = FocusRingColor, unfocusedBorderColor = ControlOutline, focusedContainerColor = BackgroundDark, unfocusedContainerColor = BackgroundDark)
                        )
                        QuickEditStepButton("＋") { quickEditShares = com.kurogane.dividend.model.PortfolioMath.addShares(shares, 10).toString() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf("1単元 (100株)" to { quickEditShares = "100" }, "+10" to { quickEditShares = com.kurogane.dividend.model.PortfolioMath.addShares(shares, 10).toString() }, "+100" to { quickEditShares = com.kurogane.dividend.model.PortfolioMath.addShares(shares, 100).toString() }, "+500" to { quickEditShares = com.kurogane.dividend.model.PortfolioMath.addShares(shares, 500).toString() }).forEach { (label, action) ->
                            Surface(Modifier.clickable(onClick = action), shape = RoundedCornerShape(10.dp), color = CardDarkLighter, border = BorderStroke(1.dp, BorderBlue)) {
                                Text(label, Modifier.padding(horizontal = 10.dp, vertical = 9.dp), color = OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily)
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Sell, null, tint = NeonGreenLight, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.asset_management_text_30 , modalCurrency), color = OnSurface, fontSize = AppTextSize.section, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = { quickEditAcqPrice = currentPrice.toString().removeSuffix(".0") }) {
                        Text(stringResource(R.string.add_holding_text_9), color = NeonGreenLight, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                    }
                }
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    QuickEditStepButton("−", enabled = averagePrice > 1) { quickEditAcqPrice = (averagePrice - 10).coerceAtLeast(1.0).toString().removeSuffix(".0") }
                    OutlinedTextField(
                        value = quickEditAcqPrice,
                        onValueChange = { quickEditAcqPrice = it.filter { ch -> ch.isDigit() || ch == '.' }.ifEmpty { "1" } },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(color = OnSurface, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily, textAlign = TextAlign.Center),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        prefix = { Text(modalCurrency, color = SoftGray) },
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = FocusRingColor, unfocusedBorderColor = ControlOutline, focusedContainerColor = BackgroundDark, unfocusedContainerColor = BackgroundDark)
                    )
                    QuickEditStepButton("＋") { quickEditAcqPrice = (averagePrice + 10).toString().removeSuffix(".0") }
                }
            }

            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(BackgroundDark)
                    .border(1.dp, NeonGreenLight.copy(alpha = 0.45f), RoundedCornerShape(16.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Analytics, null, tint = NeonGreenLight, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.asset_management_text_31), color = NeonGreenLight, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                    }
                    Surface(shape = CircleShape, color = NeonGreen.copy(alpha = 0.18f)) {
                        Text(stringResource(R.string.asset_management_text_32), Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = NeonGreenLight, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold)
                    }
                }
                HorizontalDivider(color = BorderBlue)
                AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    QuickEditSummary("投資元本", "$modalCurrency${javaCurrencyFormat.format(cost.toLong())}", OnSurface, Modifier.weight(1f))
                    QuickEditSummary("評価損益", "${if (gain >= 0) "+" else "−"}$modalCurrency${javaCurrencyFormat.format(kotlin.math.abs(gain).toLong())}\n(${String.format(Locale.JAPAN, "%+.1f%%", gainPct)})", if (gain >= 0) StatusSuccess else ErrorRed, Modifier.weight(1f), Alignment.CenterHorizontally)
                    QuickEditSummary("年間予想配当金", "$modalCurrency${com.kurogane.dividend.model.formatFinancialAmountDisplay(projectedDividend)}/年", NeonGreenLight, Modifier.weight(1f), Alignment.End)
                }
            }

            if (saveFailed) Text("変更できませんでした。最新の保有数量を確認してから再度お試しください。", color = ErrorRed, fontSize = AppTextSize.caption)
            AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onDismiss() },
                    modifier = Modifier.weight(0.8f).heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = CardDarkLighter, contentColor = OnSurface),
                    border = BorderStroke(1.dp, ControlOutline)
                ) { Text(stringResource(R.string.cancel), fontWeight = FontWeight.Bold) }
                Button(
                    onClick = {
                        if (viewModel.updateHolding(holding.code, shares, averagePrice, currentPrice,
                                taxFreeShares = if (needsAccountQuantities) explicitFree else null,
                                expectedQuantity = holding.shares to holding.effectiveTaxFreeShares)) onDismiss()
                        else saveFailed = true
                    },
                    enabled = editValid,
                    modifier = Modifier.weight(1.5f).heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = NeonGreen)
                ) {
                    Icon(Icons.Default.Check, null, tint = OnPrimaryContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.asset_management_text_33), color = OnPrimaryContainer, fontWeight = FontWeight.ExtraBold)
                }
            }
        }
    }
}

@Composable
private fun QuickEditStepButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.size(50.dp).clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = CardDarkLighter,
        border = BorderStroke(1.dp, ControlOutline)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, color = if (enabled) OnSurface else SoftGray, fontSize = AppTextSize.metric, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun QuickEditSummary(label: String, value: String, valueColor: Color, modifier: Modifier, alignment: Alignment.Horizontal = Alignment.Start) {
    Column(modifier, horizontalAlignment = alignment, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = SoftGray, fontSize = AppTextSize.dense, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
        Text(value, color = valueColor, fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily, maxLines = 2)
    }
}
