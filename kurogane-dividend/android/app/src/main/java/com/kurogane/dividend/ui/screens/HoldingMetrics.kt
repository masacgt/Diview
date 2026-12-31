package com.kurogane.dividend.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.*

@Composable
internal fun HoldingMetricTile(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    valueColor: Color = OnSurface,
    detailColor: Color = SoftGray,
    showEditHint: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(8.dp)
    val clickModifier = if (onClick != null) {
        Modifier
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
    } else Modifier
    Column(
        modifier = modifier
            .then(clickModifier)
            .padding(horizontal = if (showEditHint) 3.dp else 2.dp, vertical = 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = SoftGray, fontSize = AppTextSize.tiny, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
            if (showEditHint) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = null,
                    tint = NeonGreenLight.copy(alpha = 0.72f),
                    modifier = Modifier.size(10.dp)
                )
            }
        }
        Text(value, color = valueColor, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, fontFamily = AppNumericFontFamily, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
        Text(detail, color = detailColor, fontSize = AppTextSize.chartLabel, maxLines = if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.4f) Int.MAX_VALUE else 1)
    }
}

@Composable
internal fun HoldingMetricDivider() {
    Box(
        Modifier
            .width(1.dp)
            .height(24.dp)
            .background(BorderBlue)
    )
}

internal fun compactAccountLabel(accountType: String): String = when {
    accountType.startsWith("特定口座") -> accountType
        .replace("特定口座", "特定")
        .replace(" (四半期)", "・四半期")
        .replace("(四半期)", "・四半期")
    accountType.startsWith("新NISA成長枠") -> accountType.replace("新NISA成長枠", "新NISA")
    accountType.startsWith("新NISAつみたて投資枠") -> accountType.replace("新NISAつみたて投資枠", "新NISA積立")
    else -> accountType
}
