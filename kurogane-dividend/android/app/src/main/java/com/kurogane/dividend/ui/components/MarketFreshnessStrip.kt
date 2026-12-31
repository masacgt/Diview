package com.kurogane.dividend.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.model.MarketFreshnessSummary
import com.kurogane.dividend.ui.theme.AppTextSize
import com.kurogane.dividend.ui.theme.OnSurfaceVariant

/** Quiet inline information: normal text semantics, wrapping at any width/font scale. */
@Composable
internal fun MarketFreshnessStrip(summary: MarketFreshnessSummary, tag: String, modifier: Modifier = Modifier) {
    if (summary.lines.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth().testTag(tag).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        summary.lines.forEach { line ->
            Text(line, color = OnSurfaceVariant, fontSize = AppTextSize.caption, softWrap = true)
        }
    }
}
