package com.kurogane.dividend.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import java.text.NumberFormat
import java.util.Locale

internal data class DividendHistoryEditValue(
    val year: Int,
    val stockPrice: Double?,
    val annualDividend: Double?
)

internal data class DividendHistoryEditDraft(
    val year: Int,
    val stockPriceInput: String,
    val annualDividendInput: String,
    val defaultStockPrice: Double?,
    val defaultAnnualDividend: Double?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DividendHistoryEditorSheet(
    currency: String,
    draftRows: List<DividendHistoryEditDraft>,
    onDraftRowsChange: (List<DividendHistoryEditDraft>) -> Unit,
    onReset: () -> Unit,
    splitHistory: com.kurogane.dividend.data.CloudflareShareSplitHistory?,
    splitHistoryLoading: Boolean,
    splitHistoryError: String?,
    onRetrySplitHistory: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (List<DividendHistoryEditValue>) -> Unit
) {
    val allInputsValid = draftRows.all { row ->
        (row.stockPriceInput.isBlank() || row.stockPriceInput.toNullableEditableAmount()?.let { it > 0.0 } == true) &&
            (row.annualDividendInput.isBlank() || row.annualDividendInput.toNullableEditableAmount() != null)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = SurfaceContainerLow,
        contentColor = OnSurface,
        scrimColor = Color.Black.copy(alpha = 0.75f),
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.92f)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp)
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 4.dp)
                    .width(44.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(SurfaceContainerHighest)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceContainer)
                        .border(1.dp, BorderColor, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, tint = PrimaryEmerald, modifier = Modifier.size(19.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("配当金の推移を編集", color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.body)
                    Text("過去8期の株価と年間配当金", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(SurfaceContainer)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "閉じる", tint = OnSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }

            HorizontalDivider(color = BorderColor, thickness = 0.5.dp)

            Text(
                "株価は各年12月の最終営業日終値です。空欄は未入力として扱います。",
                color = OnSurfaceVariant,
                fontSize = AppTextSize.dense,
                lineHeight = 15.sp
            )

            when {
                splitHistoryLoading -> Text("分割・併合情報を取得中です。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                splitHistoryError != null -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        if (splitHistory?.events?.isNotEmpty() == true) "分割・併合情報を再取得できません。保存済み履歴を表示しています。"
                        else "分割・併合情報を取得できません。",
                        color = ErrorRed,
                        fontSize = AppTextSize.dense,
                        lineHeight = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetrySplitHistory, modifier = Modifier.testTag("dividend_history_split_retry"), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("再試行", color = PrimaryEmerald)
                    }
                }
                splitHistory?.events?.isNotEmpty() == true -> Text(
                    if (splitHistory?.historyStatus == "failed") "保存済みの分割・併合履歴を表示しています。最新データの取得は失敗しています。"
                    else "分割・併合イベントは該当する年の行に表示しています。",
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.dense,
                    lineHeight = 15.sp
                )
                splitHistory?.historyStatus == "not_fetched" || splitHistory == null -> Text(
                    "分割・併合履歴は未取得です。",
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.dense
                )
                splitHistory.historyStatus == "failed" -> Text(
                    "最新の取得に失敗したため、分割・併合の有無を確認できません。",
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.dense,
                    lineHeight = 15.sp
                )
                else -> Text("この期間の分割・併合イベントはありません。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("年度", modifier = Modifier.width(46.dp), color = OnSurfaceVariant, fontSize = AppTextSize.caption)
                Text("株価（$currency）", modifier = Modifier.weight(1f), color = OnSurfaceVariant, fontSize = AppTextSize.caption, maxLines = 1)
                Text("年間配当金（1株）", modifier = Modifier.weight(1f), color = OnSurfaceVariant, fontSize = AppTextSize.caption, maxLines = 1)
            }

            Column(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                draftRows.forEachIndexed { index, row ->
                    val yearEvents = splitHistory?.events.orEmpty().filter { it.date.year == row.year }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${row.year}年",
                                modifier = Modifier.width(46.dp),
                                color = OnSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = AppTextSize.dense,
                                maxLines = 1
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                DividendHistoryCompactInput(
                                    value = row.stockPriceInput,
                                    onValueChange = { value -> onDraftRowsChange(draftRows.toMutableList().also {
                                        it[index] = row.copy(stockPriceInput = value)
                                    }) },
                                    contentDescription = "${row.year}年の株価（$currency）"
                                )
                                val edited = isEditableValueModified(row.stockPriceInput, row.defaultStockPrice)
                                Text(
                                    if (edited) "ユーザー編集" else "初期値",
                                    color = if (edited) PrimaryEmerald else OnSurfaceVariant,
                                    fontSize = AppTextSize.chartLabel,
                                    lineHeight = 10.sp,
                                    maxLines = 1
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                DividendHistoryCompactInput(
                                    value = row.annualDividendInput,
                                    onValueChange = { value -> onDraftRowsChange(draftRows.toMutableList().also {
                                        it[index] = row.copy(annualDividendInput = value)
                                    }) },
                                    contentDescription = "${row.year}年の年間配当金（1株）"
                                )
                                val edited = isEditableValueModified(row.annualDividendInput, row.defaultAnnualDividend)
                                Text(
                                    if (edited) "ユーザー編集" else "初期値",
                                    color = if (edited) PrimaryEmerald else OnSurfaceVariant,
                                    fontSize = AppTextSize.chartLabel,
                                    lineHeight = 10.sp,
                                    maxLines = 1
                                )
                            }
                        }
                        yearEvents.forEach { event ->
                            Text(
                                formatShareSplitEvent(event),
                                modifier = Modifier.padding(start = 52.dp, top = 1.dp, bottom = 2.dp),
                                color = PrimaryEmerald,
                                fontSize = AppTextSize.caption,
                                lineHeight = 12.sp,
                                maxLines = 1
                            )
                        }
                        HorizontalDivider(color = BorderColor.copy(alpha = 0.55f), thickness = 0.5.dp)
                    }
                }
            }

            if (!allInputsValid) {
                Text(
                    "株価は0より大きく、年間配当金は0以上の数値を入力してください。",
                    color = ErrorRed,
                    fontSize = AppTextSize.caption,
                    lineHeight = 13.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("初期値に戻す", color = PrimaryEmerald, fontSize = AppTextSize.dense)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("キャンセル", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
                Button(
                    enabled = allInputsValid,
                    onClick = {
                        onSave(draftRows.map { row ->
                            DividendHistoryEditValue(
                                year = row.year,
                                stockPrice = row.stockPriceInput.toNullableEditableAmount(),
                                annualDividend = row.annualDividendInput.toNullableEditableAmount()
                            )
                        })
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryEmerald, contentColor = OnPrimary),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Text("保存", fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                }
            }
        }
    }
}

@Composable
private fun DividendHistoryCompactInput(
    value: String,
    onValueChange: (String) -> Unit,
    contentDescription: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(SurfaceContainer)
            .border(1.dp, BorderColor, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().semantics { this.contentDescription = contentDescription },
            singleLine = true,
            textStyle = TextStyle(color = OnSurface, fontSize = AppTextSize.caption, fontWeight = FontWeight.SemiBold),
            cursorBrush = SolidColor(PrimaryEmerald),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            decorationBox = { innerTextField ->
                if (value.isBlank()) Text("未入力", color = OnSurfaceVariant, fontSize = AppTextSize.dense, maxLines = 1)
                innerTextField()
            }
        )
    }
}

private fun formatShareSplitEvent(event: com.kurogane.dividend.data.CloudflareShareSplitEvent): String {
    val formatter = NumberFormat.getNumberInstance(Locale.JAPAN).apply {
        maximumFractionDigits = 4
        minimumFractionDigits = 0
    }
    return if (event.ratio > 1.0) {
        "${event.date} 株式分割（比率 ${formatter.format(event.ratio)}:1）"
    } else {
        "${event.date} 株式併合（比率 1:${formatter.format(1.0 / event.ratio)}）"
    }
}

internal fun isEditableValueModified(input: String, defaultValue: Double?): Boolean {
    if (input.isBlank()) return defaultValue != null
    val value = input.toNullableEditableAmount() ?: return true
    return !sameEditableAmount(value, defaultValue)
}

internal fun Double?.toEditableAmount(): String = this?.takeIf { it.isFinite() }?.let {
    java.math.BigDecimal.valueOf(it)
        .setScale(1, java.math.RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}.orEmpty()

internal fun Double?.toEditableStockPrice(code: String): String = this?.takeIf { it.isFinite() }?.let {
    com.kurogane.dividend.model.formatStockPriceDisplay(it, code).replace(",", "")
}.orEmpty()

internal fun String.toNullableEditableAmount(): Double? {
    if (isBlank()) return null
    return replace(",", "").trim().toDoubleOrNull()?.takeIf {
        it.isFinite() && it >= 0.0 && com.kurogane.dividend.model.PortfolioMath.validMoney(it)
    }
}

internal fun sameEditableAmount(left: Double?, right: Double?): Boolean = when {
    left == null || right == null -> left == right
    else -> java.math.BigDecimal.valueOf(left).setScale(1, java.math.RoundingMode.HALF_UP)
        .compareTo(java.math.BigDecimal.valueOf(right).setScale(1, java.math.RoundingMode.HALF_UP)) == 0
}
