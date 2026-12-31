package com.kurogane.dividend

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.ui.screens.BackupPassphraseDialog
import com.kurogane.dividend.ui.screens.GoogleDvmBackupAction
import com.kurogane.dividend.ui.screens.GoogleDvmBackupCard
import com.kurogane.dividend.ui.screens.BackupRestorePresentation
import com.kurogane.dividend.ui.screens.BackupRestorePreviewDialog
import com.kurogane.dividend.ui.screens.RestoreCountRow
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.RestoreCounts
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupDialogsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun defaultExportOpensPassphrasePromptBeforeAnyAuthorization() {
        compose.setContent { KuroganeDividendTheme { GoogleDvmBackupCard(action = GoogleDvmBackupAction.EXPORT) } }
        compose.onNodeWithText("暗号化バックアップ（Googleドライブ）").performClick()
        compose.onNodeWithText("バックアップのパスフレーズ").assertExists()
        compose.onNodeWithText("暗号化して保存").assertIsNotEnabled()
        compose.onNodeWithText("キャンセル").performClick()
        compose.onNodeWithText("バックアップのパスフレーズ").assertDoesNotExist()
        compose.onNodeWithText("旧形式で個別ファイルを保存（非推奨）").assertExists()
    }

    @Test fun creationRequiresLongMatchingPassphraseAndHandsOffOnlyOnExplicitConfirmation() {
        var confirmed = 0
        var matched = false
        compose.setContent { KuroganeDividendTheme {
            BackupPassphraseDialog(true, onCancel = {}, onConfirm = { chars ->
                confirmed++
                try { matched = chars.contentEquals(" Synthetic secret ".toCharArray()) } finally { chars.fill('\u0000') }
            })
        } }
        compose.onNodeWithText("暗号化して保存").assertIsNotEnabled()
        compose.onNodeWithText("パスフレーズ", substring = false).performTextInput(" Synthetic secret ")
        compose.onNodeWithText("パスフレーズ（確認）", substring = false).performTextInput("different password")
        compose.onNodeWithText("確認入力が一致しません。").assertExists()
        compose.onNodeWithText("暗号化して保存").assertIsNotEnabled()
        compose.onNodeWithText("パスフレーズ（確認）", substring = false).performTextReplacement(" Synthetic secret ")
        compose.onNodeWithText("暗号化して保存").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, confirmed); assertTrue(matched) }
    }

    @Test fun cancellingDecryptionNeverSubmitsPassphrase() {
        var cancelled = 0; var submitted = 0
        compose.setContent { KuroganeDividendTheme {
            BackupPassphraseDialog(false, onCancel = { cancelled++ }, onConfirm = { submitted++; it.fill('\u0000') })
        } }
        compose.onNodeWithText("パスフレーズ", substring = false).performTextInput("secret")
        compose.onNodeWithText("復元内容を確認").assertIsEnabled()
        compose.onNodeWithText("キャンセル").performClick()
        compose.runOnIdle { assertEquals(1, cancelled); assertEquals(0, submitted) }
    }

    private fun preview(conflicts: Int = 0) = BackupRestorePresentation(
        source = "合成ファイル", date = "2027/01/01 02:00 JST", generationId = "synthetic-generation", files = 2,
        rows = listOf(RestoreCountRow("保有銘柄", RestoreCounts(added=2, replaced=1, unchanged=3, retained=4)),
            RestoreCountRow("ウォッチリスト", RestoreCounts(added=0, replaced=0, unchanged=0, retained=5))),
        fxConflicts = conflicts, fxReviewRequired = 1
    )

    @Test fun restorationPreviewShowsSourceCountsAndCancelDoesNotApply() {
        var applied = 0; var cancelled = 0
        compose.setContent { KuroganeDividendTheme {
            BackupRestorePreviewDialog(preview(), onCancel = { cancelled++ }, onApply = { applied++ })
        } }
        compose.onNodeWithText("合成ファイル").assertExists()
        compose.onNodeWithText("作成日時：2027/01/01 02:00 JST").assertExists()
        compose.onNodeWithText("世代ID：synthetic-generation").assertExists()
        compose.onNodeWithText("追加 2件・上書き 1件").assertExists()
        compose.onNodeWithText("変更なし 3件・現在のまま保持 4件").assertExists()
        compose.onNodeWithText("確認して復元").assertIsEnabled()
        compose.onNodeWithText("キャンセル").performClick()
        compose.runOnIdle { assertEquals(0, applied); assertEquals(1, cancelled) }
    }

    @Test fun fxConflictDisablesApplyAndValidExplicitConfirmationInvokesOnce() {
        var applied = 0
        val conflicts = androidx.compose.runtime.mutableIntStateOf(1)
        compose.setContent { KuroganeDividendTheme {
            BackupRestorePreviewDialog(preview(conflicts.intValue), onCancel = {}, onApply = { applied++ })
        } }
        compose.onNodeWithText("確認して復元").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, applied); conflicts.intValue = 0 }
        compose.onNodeWithText("確認して復元").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, applied) }
    }
}
