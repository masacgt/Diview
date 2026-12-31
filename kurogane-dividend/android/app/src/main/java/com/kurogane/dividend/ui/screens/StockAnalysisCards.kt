package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.model.StockAnalysisNarrative

internal data class StockAnalysisPositionItem(
    val label: String,
    val formattedValue: String,
    val bandLabel: String,
    val positionLabel: String,
    val score: Int?,
    val text: String
)

internal fun com.kurogane.dividend.model.StockAnalysisFinding.toStockAnalysisPositionItem() =
    StockAnalysisPositionItem(
        label = label,
        formattedValue = formattedValue,
        bandLabel = bandLabel,
        positionLabel = evaluationPositionLabel ?: position.label,
        score = score,
        text = text
    )

internal fun positionWithinBand(value: Double, lower: Double, upper: Double): String {
    val width = upper - lower
    if (!width.isFinite() || width <= 0.0) return "中央"
    val relativePosition = ((value - lower) / width).coerceIn(0.0, 1.0)
    val labels = listOf(
        "下端に近い位置", "下端寄り", "下側寄り", "中央より下", "中央付近",
        "中央より上", "上側寄り", "上端寄り", "上端に近い位置"
    )
    val index = (relativePosition * labels.size).toInt().coerceIn(labels.indices)
    return labels[index]
}

@Composable
internal fun StockAnalysisPositionRow(item: StockAnalysisPositionItem) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(
                R.string.stock_detail_text_87,
                item.label,
                item.formattedValue,
                item.bandLabel,
                item.positionLabel
            ),
            color = when {
                item.score == null -> OnSurfaceVariant
                item.score >= 65 -> PrimaryEmerald
                else -> AccentAmber
            },
            fontSize = AppTextSize.dense,
            fontWeight = FontWeight.Bold
        )
        Text(
            item.text,
            color = OnSurfaceVariant,
            fontSize = AppTextSize.dense,
            lineHeight = 15.sp
        )
    }
}

@Composable
internal fun JreitAnalysisCard(
    title: String,
    items: List<com.kurogane.dividend.model.JreitMetricExplanation>,
    categoryUnknown: Boolean
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = BackgroundDark,
        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
            if (categoryUnknown) {
                Text("銘柄の種類を取得できないため、評価と解説を保留しています。通信状況を確認して、もう一度銘柄情報を開いてください。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            } else {
                Text("J-REITの指標を参考表示します。総合点や評価帯は付けていません。分配性向は取得元の数値で、対象期間や分配金の内訳を確認してください。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                HorizontalDivider(color = BorderColor)
                items.forEach { item ->
                    StockAnalysisPositionRow(StockAnalysisPositionItem(
                        label = item.label, formattedValue = item.value,
                        bandLabel = if (item.value == "未取得") "データなし" else "参考情報",
                        positionLabel = "点数対象外", score = null, text = item.text
                    ))
                }
                Text("LTV、稼働率、借入条件や分配金の内訳は最新の開示資料でも確認してください。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            }
        }
    }
}

@Composable
internal fun StockAnalysisNarrativeCard(
    analysisNarrative: StockAnalysisNarrative
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = BackgroundDark,
        border = BorderStroke(1.dp, PrimaryEmerald.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AdaptiveRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.stock_detail_text_79), color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(2.dp))
                        StockAnalysisInfoPopup(
                            contentDescription = stringResource(R.string.stock_detail_indicator_evaluation_info_content_description),
                            title = stringResource(R.string.stock_detail_indicator_evaluation_info_title),
                            description = stringResource(R.string.stock_detail_indicator_evaluation_info_description)
                        )
                    }
                    Text(stringResource(R.string.stock_detail_text_80), color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                }
                if (analysisNarrative.score != null) {
                    Text(
                        stringResource(R.string.stock_detail_text_81, analysisNarrative.grade.toString(), analysisNarrative.score),
                        color = PrimaryEmerald,
                        fontWeight = FontWeight.Bold,
                        fontSize = AppTextSize.body
                    )
                }
            }
            HorizontalDivider(color = BorderColor)
            analysisNarrative.findings.forEach { finding ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.stock_detail_text_87 , finding.label, finding.formattedValue, finding.bandLabel, finding.position.label),
                        color = if (finding.score >= 65) PrimaryEmerald else AccentAmber,
                        fontSize = AppTextSize.dense,
                        fontWeight = FontWeight.Bold
                    )
                    Text(finding.text, color = OnSurfaceVariant, fontSize = AppTextSize.dense, lineHeight = 15.sp)
                }
            }
            Text(
                stringResource(R.string.stock_detail_text_88),
                color = OnSurfaceVariant,
                fontSize = AppTextSize.dense,
                lineHeight = 14.sp
            )
        }
    }
}

@Composable
internal fun StockAnalysisInfoPopup(
    contentDescription: String,
    title: String,
    description: String
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(28.dp)) {
            Icon(
                Icons.Default.Info,
                contentDescription = contentDescription,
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
                        title,
                        color = OnSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = AppTextSize.body
                    )
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = BorderBlue, thickness = 0.75.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    description,
                    color = OnSurfaceVariant,
                    fontSize = AppTextSize.caption,
                    lineHeight = 20.sp
                )
            }
        }
    }
}

@Composable
internal fun StockDetailMetricTitleWithInfo(
    title: String,
    contentDescription: String,
    description: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f, fill = false),
            color = OnSurfaceVariant,
            fontSize = AppTextSize.dense,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Box {
            IconButton(onClick = { onExpandedChange(true) }, modifier = Modifier.size(26.dp)) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = contentDescription,
                    tint = OnSurfaceVariant,
                    modifier = Modifier.size(17.dp)
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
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
                        Text(title, color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.body)
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = BorderColor, thickness = 0.75.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(description, color = OnSurfaceVariant, fontSize = AppTextSize.caption, lineHeight = 20.sp)
                }
            }
        }
    }
}
