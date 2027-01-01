package com.kurogane.dividend.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kurogane.dividend.ui.theme.AppTextSize
import com.kurogane.dividend.ui.theme.ErrorRed
import com.kurogane.dividend.ui.theme.OnSurface
import com.kurogane.dividend.ui.theme.OnSurfaceVariant
import com.kurogane.dividend.viewmodel.PortfolioRestorePreview
import com.kurogane.dividend.viewmodel.RestoreCounts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Presentation-only data; never retains holdings, account allocations or raw restore payloads. */
internal data class RestoreCountRow(val label: String, val counts: RestoreCounts)
internal data class BackupRestorePresentation(
    val source: String,
    val date: String?,
    val generationId: String?,
    val files: Int,
    val rows: List<RestoreCountRow>,
    val fxConflicts: Int,
    val fxReviewRequired: Int = 0
) {
    companion object {
        fun from(preview: PortfolioRestorePreview) = BackupRestorePresentation(
            preview.source.label, preview.source.date, preview.source.generationId, preview.backupFiles,
            listOf(RestoreCountRow("保有銘柄", preview.holdings), RestoreCountRow("ウォッチリスト", preview.watchlist),
                RestoreCountRow("株主優待", preview.benefits), RestoreCountRow("銘柄区分の編集", preview.climates),
                RestoreCountRow("配当履歴の編集", preview.history), RestoreCountRow("利回りの除外設定", preview.excluded)),
            preview.fxConflicts, preview.fxReviewRequired
        )
    }
}

internal fun backupDateText(instant: Instant): String = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm 'JST'")
    .withZone(ZoneId.of("Asia/Tokyo")).format(instant)

@Composable
internal fun BackupPassphraseDialog(creating: Boolean, onCancel: () -> Unit, onConfirm: (CharArray) -> Unit) {
    // Plaintext is transient UI input, never rememberSaveable/disk/log. Caller wipes the transferred CharArray.
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val valid = password.length in (if (creating) 12 else 1)..1024 && password.any { !it.isWhitespace() }
    val matching = !creating || password == confirmation
    fun cancel() { password = ""; confirmation = ""; onCancel() }
    AlertDialog(
        onDismissRequest = ::cancel,
        title = { Text(if (creating) "バックアップのパスフレーズ" else "バックアップを復号") },
        text = { Column(Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (creating) "12文字以上の、他で使っていない長いパスフレーズを設定してください。忘れた場合は復元できません。アプリには保存しないため、安全な場所に控えてください。"
                else "このバックアップを作成したときのパスフレーズを入力してください。復号だけでは端末のデータは変更されません。",
                color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            OutlinedTextField(value = password, onValueChange = { if (it.length <= 1024) password = it },
                modifier = Modifier.fillMaxWidth(), label = { Text("パスフレーズ") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            if (creating) {
                OutlinedTextField(value = confirmation, onValueChange = { if (it.length <= 1024) confirmation = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("パスフレーズ（確認）") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = confirmation.isNotEmpty() && !matching)
                if (confirmation.isNotEmpty() && !matching) Text("確認入力が一致しません。", color = ErrorRed, fontSize = AppTextSize.dense)
            }
        } },
        confirmButton = { Button(enabled = valid && matching, onClick = {
            val chars = password.toCharArray()
            password = ""; confirmation = ""
            onConfirm(chars)
        }) { Text(if (creating) "暗号化して保存" else "復元内容を確認") } },
        dismissButton = { TextButton(onClick = ::cancel) { Text("キャンセル") } }
    )
}

@Composable
internal fun BackupRestorePreviewDialog(presentation: BackupRestorePresentation, onCancel: () -> Unit, onApply: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("復元内容の確認") },
        text = { Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(presentation.source, color = OnSurface, fontWeight = FontWeight.Bold)
            Text("作成日時：${presentation.date ?: "未確認（旧形式）"}", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            presentation.generationId?.let { Text("世代ID：$it", color = OnSurfaceVariant, fontSize = AppTextSize.dense) }
            Text("バックアップデータ ${presentation.files}件", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            Text("同じ対象のデータは確認後に上書きされます。バックアップにない現在の記録は保持します。キャンセルしても現在のデータは変わりません。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            for (row in presentation.rows) {
                HorizontalDivider()
                Text(row.label, color = OnSurface, fontWeight = FontWeight.Bold, fontSize = AppTextSize.caption)
                Text("追加 ${row.counts.added}件・上書き ${row.counts.replaced}件", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
                Text("変更なし ${row.counts.unchanged}件・現在のまま保持 ${row.counts.retained}件", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            }
            if (presentation.fxConflicts > 0) Text("取得時の円換算額に矛盾する記録が${presentation.fxConflicts}件あります。現在の情報を確認するまで復元できません。", color = ErrorRed, fontWeight = FontWeight.Bold)
            if (presentation.fxReviewRequired > 0) Text("取得時の円換算額は${presentation.fxReviewRequired}件で再確認が必要になります。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
            Text("復元前の端末内バックアップを保護し、確認した内容のみ反映します。", color = OnSurfaceVariant, fontSize = AppTextSize.dense)
        } },
        confirmButton = { Button(enabled = presentation.fxConflicts == 0, onClick = onApply) { Text("確認して復元") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("キャンセル") } }
    )
}
