package com.kurogane.dividend.ui.screens

import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.kurogane.dividend.R
import com.kurogane.dividend.data.DvmBackupExporter
import com.kurogane.dividend.data.DvmBackupImporter
import com.kurogane.dividend.data.DvmBackupKind
import com.kurogane.dividend.data.DvmBackupPreview
import com.kurogane.dividend.data.DvmSecureBundleCodec
import com.kurogane.dividend.data.GoogleDriveBackupClient
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.readBoundedBytes
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.ui.components.DataManagementActionButton
import com.kurogane.dividend.ui.theme.AppTextSize
import com.kurogane.dividend.ui.theme.OnSurfaceVariant
import com.kurogane.dividend.ui.theme.PrimaryEmerald
import com.kurogane.dividend.viewmodel.PortfolioRestorePreview
import com.kurogane.dividend.viewmodel.RestoreSource
import com.kurogane.dividend.viewmodel.StaleRestorePreviewException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

enum class GoogleDvmBackupAction { EXPORT, IMPORT }

private data class SelectedBackupFile(val name: String, val bytes: ByteArray)

internal fun isSecureBackupSelection(secureFlags: List<Boolean>): Boolean {
    require(secureFlags.size in 1..2)
    val secureCount = secureFlags.count { it }
    require(secureCount == 0 || (secureCount == 1 && secureFlags.size == 1))
    return secureCount == 1
}

internal fun validateLegacyBackupKinds(kinds: List<DvmBackupKind>) {
    require(kinds.size in 1..2 && kinds.all { it in setOf(DvmBackupKind.STOCKS, DvmBackupKind.DIVIEW_EXTRAS) })
    require(kinds.distinct().size == kinds.size)
}

private fun String.displayBackupFileName(): String = filterNot { it.isISOControl() }.take(120)

@Composable
fun GoogleDvmBackupCard(
    action: GoogleDvmBackupAction,
    holdings: List<Holding> = emptyList(),
    shareholderBenefits: Map<String, List<ShareholderBenefit>> = emptyMap(),
    stockClimateOverrides: Map<String, StockClimate> = emptyMap(),
    dividendHistoryOverrides: Map<String, List<DividendHistoryOverride>> = emptyMap(),
    watchlist: List<WatchlistStock> = emptyList(),
    yieldExcludedCodes: Set<String> = emptySet(),
    onPreviewDvm: suspend (List<DvmBackupPreview>, RestoreSource) -> PortfolioRestorePreview = { _, _ -> error("Restore unavailable") },
    onApplyDvm: suspend (PortfolioRestorePreview) -> Unit = { error("Restore unavailable") },
    hasPreRestoreRecovery: () -> Boolean = { false },
    onRecoverDvm: suspend () -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = context.resources
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showExportPassword by remember { mutableStateOf(false) }
    var pendingSecureFile by remember { mutableStateOf<SelectedBackupFile?>(null) }
    var pendingUpload by remember { mutableStateOf<ByteArray?>(null) }
    var pendingLegacyKind by remember { mutableStateOf<DvmBackupKind?>(null) }
    var showLegacyExport by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var restorePreview by remember { mutableStateOf<PortfolioRestorePreview?>(null) }
    var applyingPreview by remember { mutableStateOf<PortfolioRestorePreview?>(null) }
    var hasRecovery by remember { mutableStateOf(false) }
    var showRecoveryConfirm by remember { mutableStateOf(false) }
    val authorizationClient = remember(context) { Identity.getAuthorizationClient(context) }
    val latestPreview by rememberUpdatedState(onPreviewDvm)
    val latestApply by rememberUpdatedState(onApplyDvm)
    val latestHasRecovery by rememberUpdatedState(hasPreRestoreRecovery)
    val latestRecover by rememberUpdatedState(onRecoverDvm)
    suspend fun refreshRecovery() { hasRecovery = withContext(Dispatchers.IO) { runCatching { latestHasRecovery() }.getOrDefault(false) } }
    LaunchedEffect(action) { if (action == GoogleDvmBackupAction.IMPORT) refreshRecovery() }
    // This is not saved across recreation. No password/selected URI persists.
    val active = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    fun clearUpload() { pendingUpload?.fill(0); pendingUpload = null }
    fun clearSecureRestore() { pendingSecureFile?.bytes?.fill(0); pendingSecureFile = null }
    fun discardPreview() { restorePreview?.discardSensitivePayloads(); restorePreview = null }
    DisposableEffect(Unit) {
        active.set(true)
        onDispose {
            active.set(false); clearUpload(); clearSecureRestore(); discardPreview()
            applyingPreview?.discardSensitivePayloads(); applyingPreview = null
        }
    }

    fun resetMessages() { status = null; error = null }

    fun executeWithToken(accessToken: String) {
        val bytes = pendingUpload
        pendingUpload = null
        if (!active.get() || bytes == null || accessToken.isBlank()) {
            bytes?.fill(0)
            isWorking = false
            error = resources.getString(R.string.dvm_drive_auth_failed)
            return
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val verified = withContext(Dispatchers.IO) { GoogleDriveBackupClient.uploadGeneration(accessToken, bytes) }
                status = "暗号化バックアップを新規保存しました。\n${verified.fileName}\n保存内容の照合済み。以前の世代はそのまま残っています。"
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                // A connection failure may occur after the new file was created. Do not claim rollback or retry automatically.
                error = "保存結果を確認できませんでした。以前のバックアップは上書きしていません。Googleドライブをご確認ください。"
            } finally { bytes.fill(0); isWorking = false }
        }
    }
    val latestExecute by rememberUpdatedState<(String) -> Unit>({ executeWithToken(it) })
    val authorizationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (!active.get()) return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            runCatching { authorizationClient.getAuthorizationResultFromIntent(result.data!!).accessToken }
                .onSuccess { latestExecute(it.orEmpty()) }
                .onFailure { clearUpload(); isWorking = false; error = resources.getString(R.string.dvm_drive_auth_failed) }
        } else { clearUpload(); isWorking = false; error = resources.getString(R.string.dvm_drive_auth_cancelled) }
    }

    fun authorizeExport() {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file")))
            .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .build()
        authorizationClient.authorize(request)
            .addOnSuccessListener { result ->
                if (!active.get()) return@addOnSuccessListener
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent == null) {
                        clearUpload(); isWorking = false; error = resources.getString(R.string.dvm_drive_auth_failed)
                    } else runCatching {
                        authorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                    }.onFailure {
                        clearUpload(); isWorking = false; error = resources.getString(R.string.dvm_drive_auth_failed)
                    }
                } else latestExecute(result.accessToken.orEmpty())
            }
            .addOnFailureListener {
                if (active.get()) {
                    clearUpload(); isWorking = false; error = resources.getString(R.string.dvm_drive_auth_failed)
                }
            }
    }

    fun makeSecureBackup(passphrase: CharArray) {
        if (isWorking) { passphrase.fill('\u0000'); return }
        showExportPassword = false
        resetMessages()
        isWorking = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // Freeze this explicitly selected export before opening external authentication.
                val encrypted = withContext(Dispatchers.IO) {
                    DvmSecureBundleCodec.export(holdings, shareholderBenefits, stockClimateOverrides,
                        dividendHistoryOverrides, watchlist, yieldExcludedCodes, passphrase)
                }
                passphrase.fill('\u0000')
                pendingUpload = encrypted
                authorizeExport()
            } catch (failure: Throwable) {
                clearUpload(); isWorking = false
                if (failure is CancellationException) throw failure
                error = "暗号化バックアップを作成できませんでした。もう一度お試しください。"
            } finally { passphrase.fill('\u0000') }
        }
    }

    suspend fun readSelectedFiles(uris: List<Uri>): List<SelectedBackupFile> = withContext(Dispatchers.IO) {
        require(uris.size in 1..2 && uris.distinct().size == uris.size)
        val files = mutableListOf<SelectedBackupFile>()
        var remaining = DvmSecureBundleCodec.MAX_FILE_BYTES
        try {
            for (uri in uris) {
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    ?: uri.lastPathSegment?.substringAfterLast('/') ?: error("Unavailable file")
                require(name.endsWith(".dvm", ignoreCase = true) && remaining > 0)
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBoundedBytes(remaining) }
                    ?: error("Unavailable file")
                remaining -= bytes.size
                files += SelectedBackupFile(name, bytes)
            }
            files
        } catch (failure: Throwable) {
            files.forEach { it.bytes.fill(0) }
            throw failure
        }
    }

    val dvmFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pickerOpen = false
        if (uris.isEmpty() || isWorking) return@rememberLauncherForActivityResult
        resetMessages(); discardPreview(); clearSecureRestore(); isWorking = true
        scope.launch {
            var files = emptyList<SelectedBackupFile>()
            try {
                files = readSelectedFiles(uris)
                if (isSecureBackupSelection(files.map { DvmSecureBundleCodec.isSecureBundle(it.bytes) })) {
                    pendingSecureFile = files.single()
                    files = emptyList() // ownership transfers to the password prompt
                } else {
                    val previews = withContext(Dispatchers.IO) {
                        val parsed = mutableListOf<DvmBackupPreview>()
                        try {
                            files.forEach { file -> parsed += DvmBackupImporter.parse(file.name, file.bytes) }
                            validateLegacyBackupKinds(parsed.map { it.kind })
                            parsed
                        } catch (failure: Throwable) {
                            parsed.forEach { it.payload.fill(0) }
                            throw failure
                        }
                    }
                    try {
                        val plan = latestPreview(previews, RestoreSource("旧形式：${files.joinToString(" / ") { it.name.displayBackupFileName() }}"))
                        if (active.get()) restorePreview = plan else plan.discardSensitivePayloads()
                    } finally {
                        // The VM owns its independent plan copy; erase the original raw plaintext bytes.
                        previews.forEach { it.payload.fill(0) }
                    }
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                error = "選択したバックアップを読み込めません。新形式は1ファイルのみ、旧形式は銘柄・編集データ各1ファイルを選択してください。新旧混在はできません。"
            } finally { files.forEach { it.bytes.fill(0) }; isWorking = false }
        }
    }

    fun decryptSecureBackup(passphrase: CharArray) {
        val selected = pendingSecureFile
        pendingSecureFile = null
        if (selected == null) { passphrase.fill('\u0000'); return }
        isWorking = true; resetMessages()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val bundle = withContext(Dispatchers.IO) { DvmSecureBundleCodec.parseBundle(selected.bytes, passphrase) }
                passphrase.fill('\u0000')
                try {
                    val plan = latestPreview(bundle.previews, RestoreSource("暗号化：${selected.name.displayBackupFileName()}",
                        backupDateText(bundle.createdAt), bundle.generationId))
                    if (active.get()) restorePreview = plan else plan.discardSensitivePayloads()
                } finally { bundle.previews.forEach { it.payload.fill(0) } }
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                error = "復号・内容確認ができませんでした。パスフレーズと選択ファイルを確認してください。データは変更していません。"
            } finally { passphrase.fill('\u0000'); selected.bytes.fill(0); isWorking = false }
        }
    }

    fun applyPreview(preview: PortfolioRestorePreview) {
        if (preview.fxConflicts > 0 || isWorking) return
        restorePreview = null
        applyingPreview = preview
        isWorking = true; resetMessages()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                latestApply(preview)
                status = "復元内容を端末に保存しました。自動バックアップの状態は設定画面で確認してください。"
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                error = if (failure is StaleRestorePreviewException) "プレビュー後に現在のデータが変わりました。ファイルを再選択し、内容を確認してください。"
                else "復元の保存完了を確認できませんでした。現在のデータと復元前のバックアップを確認してください。"
            } finally {
                preview.discardSensitivePayloads()
                applyingPreview = null
                refreshRecovery(); isWorking = false
            }
        }
    }

    fun recoverPrevious() {
        if (isWorking) return
        showRecoveryConfirm = false; isWorking = true; resetMessages()
        scope.launch {
            try {
                if (latestRecover()) status = "復元前のデータを端末に保存しました。"
                else error = "復元前の記録がないか、その後にデータが変更されています。現在のデータは上書きしていません。"
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                error = "復元前のデータへの復帰完了を確認できませんでした。現在のデータを確認してください。"
            } finally { refreshRecovery(); isWorking = false }
        }
    }

    // Old-format export is a separate, explicit local file operation only.
    val legacyExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val kind = pendingLegacyKind
        pendingLegacyKind = null
        if (uri == null || kind == null) return@rememberLauncherForActivityResult
        isWorking = true; resetMessages()
        scope.launch {
            var bytes: ByteArray? = null
            try {
                withContext(Dispatchers.IO) {
                    val encrypted = if (kind == DvmBackupKind.STOCKS) DvmBackupExporter.export(holdings)
                    else DvmBackupExporter.exportExtras(shareholderBenefits, stockClimateOverrides, dividendHistoryOverrides, watchlist, yieldExcludedCodes)
                    bytes = encrypted
                    context.contentResolver.openOutputStream(uri, "w")?.use { it.write(encrypted) } ?: error("Unavailable destination")
                    val readBack = context.contentResolver.openInputStream(uri)?.use { it.readBoundedBytes(DvmSecureBundleCodec.MAX_FILE_BYTES) }
                        ?: error("Unverified destination")
                    try { require(MessageDigest.isEqual(encrypted, readBack)) } finally { readBack.fill(0) }
                }
                status = "旧形式ファイルを選択先に保存・照合しました。パスフレーズ保護はありません。"
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                error = "旧形式ファイルの保存結果を確認できませんでした。選択した保存先を確認してください。"
            } finally { bytes?.fill(0); isWorking = false }
        }
    }

    val busy = isWorking || pickerOpen || pendingLegacyKind != null || pendingSecureFile != null || restorePreview != null || showExportPassword || showLegacyExport || showRecoveryConfirm
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DataManagementActionButton(
            onClick = {
                resetMessages()
                if (action == GoogleDvmBackupAction.EXPORT) showExportPassword = true
                else if (!pickerOpen) {
                    pickerOpen = true
                    // Explicit fresh selection; never reuse an old grant.
                    runCatching { dvmFilePicker.launch(arrayOf("*/*")) }.onFailure {
                        pickerOpen = false; error = "ファイル選択を開けませんでした。"
                    }
                }
            }, enabled = !busy, title = if (action == GoogleDvmBackupAction.EXPORT) "暗号化バックアップ（Googleドライブ）"
                else "バックアップから復元",
            subtitle = if (action == GoogleDvmBackupAction.EXPORT) "パスフレーズで保護した新規1ファイルを保存。既存世代は保持します。"
                else "毎回ファイルを選択し、復元内容を確認してから反映します。新形式・旧形式に対応。",
            icon = if (action == GoogleDvmBackupAction.EXPORT) Icons.Default.CloudUpload else Icons.Default.CloudDownload,
            isWorking = isWorking
        ) {
            status?.let { Text(it, color = PrimaryEmerald, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold) }
            error?.let { Text(it, color = OnSurfaceVariant, fontSize = AppTextSize.dense) }
        }
        if (action == GoogleDvmBackupAction.EXPORT) TextButton(onClick = { showLegacyExport = true }, enabled = !busy) {
            Text("旧形式で個別ファイルを保存（非推奨）")
        }
        if (action == GoogleDvmBackupAction.IMPORT && hasRecovery) TextButton(onClick = { showRecoveryConfirm = true }, enabled = !busy) {
            Text("復元前の状態に戻す")
        }
    }
    if (showExportPassword) BackupPassphraseDialog(creating = true, onCancel = { showExportPassword = false }, onConfirm = ::makeSecureBackup)
    if (pendingSecureFile != null) BackupPassphraseDialog(creating = false, onCancel = ::clearSecureRestore, onConfirm = ::decryptSecureBackup)
    restorePreview?.let { preview ->
        BackupRestorePreviewDialog(BackupRestorePresentation.from(preview), onCancel = ::discardPreview, onApply = { applyPreview(preview) })
    }
    if (showRecoveryConfirm) AlertDialog(
        onDismissRequest = { showRecoveryConfirm = false }, title = { Text("復元前の状態に戻しますか？") },
        text = { Text("端末内に保護した復元前の記録を使用します。復元後にデータを編集している場合は実行せず、現在の記録を保持します。") },
        confirmButton = { TextButton(onClick = ::recoverPrevious) { Text("確認して戻す") } },
        dismissButton = { TextButton(onClick = { showRecoveryConfirm = false }) { Text("キャンセル") } }
    )
    if (showLegacyExport) AlertDialog(
        onDismissRequest = { showLegacyExport = false },
        title = { Text("旧形式ファイルの個別保存") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("旧形式は互換性のために残しています。パスフレーズによる保護はありません。銘柄と編集データの2ファイルを別々に保存してください。")
            for (kind in listOf(DvmBackupKind.STOCKS, DvmBackupKind.DIVIEW_EXTRAS)) TextButton(onClick = {
                showLegacyExport = false; pendingLegacyKind = kind
                runCatching { legacyExporter.launch(kind.fileName) }.onFailure {
                    pendingLegacyKind = null; error = "保存先の選択を開けませんでした。"
                }
            }) { Text(if (kind == DvmBackupKind.STOCKS) "銘柄ファイルを保存" else "編集データファイルを保存") }
        } }, confirmButton = { TextButton(onClick = { showLegacyExport = false }) { Text("閉じる") } }
    )
}
