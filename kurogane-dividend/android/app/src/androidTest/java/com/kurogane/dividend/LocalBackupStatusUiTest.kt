package com.kurogane.dividend

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.LocalAutoBackupStatus
import com.kurogane.dividend.ui.screens.LocalAutoBackupStatusRow
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalBackupStatusUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun localStatusAndRetryAreVisibleOnlyWhenAppropriate() {
        val status = mutableStateOf(LocalAutoBackupStatus())
        val retrying = mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            KuroganeDividendTheme {
                LocalAutoBackupStatusRow(status.value, retrying.value) { clicks++ }
            }
        }
        compose.onNodeWithText("端末内の自動バックアップ").assertIsDisplayed()
        compose.onNodeWithText("日時未確認").assertIsDisplayed()
        compose.onNodeWithText("再試行").assertDoesNotExist()
        compose.runOnIdle { status.value = LocalAutoBackupStatus(pending = true, lastVerifiedAtMillis = 1_700_000_000_000L) }
        compose.onNodeWithText("未更新").assertIsDisplayed()
        compose.onNodeWithText("最終成功日時：", substring = true).assertIsDisplayed()
        compose.onNodeWithText("再試行").assertIsEnabled().performClick()
        assertEquals(1, clicks)
        compose.runOnIdle { retrying.value = true }
        compose.onNodeWithText("更新中").assertIsDisplayed()
        compose.onNodeWithText("再試行").assertIsNotEnabled()
        compose.runOnIdle {
            retrying.value = false
            status.value = status.value.copy(recoveryRequired = true)
        }
        compose.onNodeWithText("復元が必要です").assertIsDisplayed()
        compose.onNodeWithText("再試行").assertDoesNotExist()
        compose.runOnIdle { status.value = LocalAutoBackupStatus(lastVerifiedAtMillis = 1_700_000_010_000L) }
        compose.onNodeWithText("更新済み").assertIsDisplayed()
        compose.onNodeWithText("再試行").assertDoesNotExist()
        assertEquals(1, clicks)
    }
}