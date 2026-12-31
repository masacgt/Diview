package com.kurogane.dividend

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.model.MarketFreshnessSummary
import com.kurogane.dividend.ui.components.MarketFreshnessStrip
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Rendering and semantics of the shared strip only. No ViewModel or service. */
@RunWith(AndroidJUnit4::class)
class MarketFreshnessLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun wrapsAtSmallWidthAndLargeFontWithoutHidingEvidence() {
        val lines = listOf(
            "終値基準日：2026-12-30（前回の値・最新終値未反映）",
            "財務決算期：2026-03（取得失敗・保存済み資料）",
            "財務資料の端末保存日：2026-12-28",
            "配当資料：要確認（現在の銘柄への紐付け未確認）",
        )
        compose.setContent {
            KuroganeDividendTheme {
                val deviceDensity = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(deviceDensity.density, 1.5f)) {
                    Box(Modifier.width(240.dp)) {
                        MarketFreshnessStrip(MarketFreshnessSummary(lines), "compact_freshness")
                    }
                }
            }
        }
        val bounds = compose.onNodeWithTag("compact_freshness").fetchSemanticsNode().boundsInRoot
        lines.forEach { text ->
            val node = compose.onNodeWithText(text, substring = false).assertIsDisplayed().fetchSemanticsNode()
            assertTrue(node.boundsInRoot.left >= bounds.left && node.boundsInRoot.right <= bounds.right)
            assertTrue(node.boundsInRoot.top >= bounds.top && node.boundsInRoot.bottom <= bounds.bottom)
        }
    }
}
