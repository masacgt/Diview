package com.kurogane.dividend.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import com.kurogane.dividend.notifications.*
import com.kurogane.dividend.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect

@Composable
internal fun NotificationDiagnosticsSection(settings: NotificationSettings, priceAllowed: Boolean,
    dividendAllowed: Boolean, changeAllowed: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically) {
            Text("通知の動作状況", Modifier.weight(1f), color = OnSurface, fontWeight = FontWeight.Bold,
                fontSize = AppTextSize.body)
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = OnSurfaceVariant)
        }
        if (expanded) {
            val context = LocalContext.current
            val store = remember(context) { NotificationStore(context) }
            var changed by remember { mutableIntStateOf(0) }
            DisposableEffect(context) {
                val prefs = context.getSharedPreferences("notification_delivery", Context.MODE_PRIVATE)
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == null || key.startsWith("diagnostic_")) changed++
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            val records = remember(changed, settings) {
                NotificationKind.entries.associateWith { kind -> store.lastCheck(kind) to store.lastCheck(kind, refresh = true) }
            }
            Text("端末に保存された最終確認結果です。通知時刻を保証するものではありません。", color = OnSurfaceVariant,
                fontSize = AppTextSize.caption)
            NotificationKind.entries.forEach { kind ->
                val enabled = settings.enabled(kind)
                val permitted = when (kind) {
                    NotificationKind.PRICE -> priceAllowed
                    NotificationKind.DIVIDEND -> dividendAllowed
                    NotificationKind.DIVIDEND_CHANGE -> changeAllowed
                }
                var next by remember(kind, enabled) { mutableStateOf<Long?>(null) }
                if (enabled) LaunchedEffect(context, kind) {
                    try {
                        val work = WorkManager.getInstance(context)
                        val jobs = NotificationDiagnostic.jobNames(kind)
                        combine(work.getWorkInfosForUniqueWorkFlow(jobs[0]), work.getWorkInfosForUniqueWorkFlow(jobs[1])) { first, second ->
                            NotificationDiagnostic.earliest(listOf(first, second))
                        }.collect { next = it }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { next = null }
                }
                HorizontalDivider(color = BorderColor)
                Text(when (kind) {
                    NotificationKind.PRICE -> "目標利回り通知"
                    NotificationKind.DIVIDEND -> "配当権利通知"
                    NotificationKind.DIVIDEND_CHANGE -> "増減配通知"
                }, color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
                DiagnosticText(if (!enabled) "設定：OFF" else if (!permitted) "設定：ON（端末の通知許可なし）" else "設定：ON")
                DiagnosticText("通知確認：" + diagnosticDescription(records[kind]?.first))
                if (kind != NotificationKind.PRICE) DiagnosticText("データ確認：" + diagnosticDescription(records[kind]?.second))
                DiagnosticText("最早実行可能時刻（日本時間）：" + if (!enabled) "設定OFF" else NotificationDiagnostic.scheduleDescription(next))
            }
            Text("省電力設定や通信状況によって実行が遅れる場合があります。", color = OnSurfaceVariant, fontSize = AppTextSize.caption)
        }
    }
}

@Composable private fun DiagnosticText(text: String) {
    Text(text, color = OnSurfaceVariant, fontSize = AppTextSize.dense)
}

internal fun diagnosticDescription(record: NotificationCheckRecord?): String {
    if (record == null) return "未確認"
    val reason = when (record.result) {
        NotificationCheckResult.RUNNING -> "確認開始（終了結果なし）"
        NotificationCheckResult.POSTED -> "端末へ通知を送信"
        NotificationCheckResult.POSTED_PARTIAL -> "端末へ通知を送信（一部データ未確認）"
        NotificationCheckResult.POSTED_RETRY_PENDING -> "端末へ通知を送信（一部データは再確認予定）"
        NotificationCheckResult.NO_PENDING -> "送信待ちの通知なし"
        NotificationCheckResult.NO_TARGETS -> "対象なし"
        NotificationCheckResult.OUTSIDE_WINDOW -> "通知時間外"
        NotificationCheckResult.NOT_AVAILABLE -> "送信不可（設定、許可または時刻等）"
        NotificationCheckResult.DATA_CHECKED -> "取得処理終了（通知送信とは別）"
        NotificationCheckResult.DATA_PARTIAL -> "一部データ未確認"
        NotificationCheckResult.WAITING_FOR_DATA -> "最新データ確認待ち"
        NotificationCheckResult.FAILED -> "処理失敗（送信結果未確定）"
        NotificationCheckResult.RETRY_PENDING -> "再確認予定"
        NotificationCheckResult.CANCELLED -> "処理中断"
    }
    return NotificationDiagnostic.jst(record.atMillis) + " JST / " + reason
}
