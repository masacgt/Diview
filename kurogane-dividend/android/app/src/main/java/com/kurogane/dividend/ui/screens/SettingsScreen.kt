package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.ui.components.AdaptiveRow
import com.kurogane.dividend.ui.components.DataManagementActionButton
import androidx.compose.ui.res.stringResource
import com.kurogane.dividend.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import com.kurogane.dividend.security.fragmentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.*
import com.kurogane.dividend.ui.theme.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlin.math.roundToInt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.kurogane.dividend.data.PortfolioExporter
import com.kurogane.dividend.data.LocalAutoBackupStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import com.kurogane.dividend.ui.screens.GoogleDvmBackupAction
import com.kurogane.dividend.ui.screens.GoogleDvmBackupCard
import com.kurogane.dividend.data.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kurogane.dividend.notifications.NotificationKind
import com.kurogane.dividend.ui.components.rememberNotificationAccess

private val SettingsCard: Color @Composable get() = SurfaceContainerLow
private val SettingsInset: Color @Composable get() = BackgroundDark
private val SettingsBorder: Color @Composable get() = BorderColor
private val SettingsMint: Color @Composable get() = PrimaryEmerald
private val SettingsMuted: Color @Composable get() = OnSurfaceVariant

@Composable
internal fun LocalAutoBackupStatusRow(
    status: LocalAutoBackupStatus,
    retrying: Boolean,
    onRetry: () -> Unit
) {
    val label = when {
        status.recoveryRequired -> R.string.local_backup_recovery_required
        retrying -> R.string.local_backup_retrying
        status.pending -> R.string.local_backup_pending
        status.lastVerifiedAtMillis != null -> R.string.local_backup_updated
        else -> R.string.local_backup_unknown
    }
    val verifiedAt = status.lastVerifiedAtMillis?.let {
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
    } ?: stringResource(R.string.local_backup_unknown_date)
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(stringResource(R.string.local_backup_title), color = OnSurface,
            fontWeight = FontWeight.Bold, fontSize = AppTextSize.body)
        AdaptiveRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            stackAtFontScale = 1.6f
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(label),
                    color = when {
                        status.recoveryRequired || status.pending -> OnSurface
                        status.lastVerifiedAtMillis == null -> SettingsMuted
                        else -> SettingsMint
                    },
                    fontWeight = FontWeight.Bold, fontSize = AppTextSize.dense)
                Text(stringResource(R.string.local_backup_last_verified, verifiedAt),
                    color = SettingsMuted, fontSize = AppTextSize.caption)
            }
            if (status.pending && !status.recoveryRequired) {
                OutlinedButton(onClick = onRetry, enabled = !retrying) {
                    Text(stringResource(R.string.local_backup_retry), fontSize = AppTextSize.dense)
                }
            }
        }
        if (status.recoveryRequired) {
            Text(stringResource(R.string.local_backup_recovery_notice), color = SettingsMuted, fontSize = AppTextSize.caption)
        } else if (status.pending) {
            Text(stringResource(R.string.local_backup_pending_notice), color = SettingsMuted, fontSize = AppTextSize.caption)
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: DividendViewModel,
    onBack: () -> Unit = {},
    onNavigateToFeedback: () -> Unit = {},
    onNavigateToTerms: () -> Unit = {},
    onNavigateToCsv: () -> Unit = {}
) {
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    var showFirstUseGuide by remember { mutableStateOf(false) }
    if (showFirstUseGuide) {
        com.kurogane.dividend.ui.components.FirstUseGuideDialog(
            onDismiss = { showFirstUseGuide = false },
            onImportCsv = onNavigateToCsv
        )
    }
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val systemDarkTheme = isSystemInDarkTheme()
    val oledBlackAvailable = themeMode == "dark" || (themeMode == "system" && systemDarkTheme)
    val isOledBlack by viewModel.isOledBlack.collectAsStateWithLifecycle()
    val selectedAccent by viewModel.selectedAccent.collectAsStateWithLifecycle()
    val yieldExcludedCodes by viewModel.yieldExcludedCodes.collectAsStateWithLifecycle()
    val shareholderBenefits by viewModel.shareholderBenefits.collectAsStateWithLifecycle()
    val stockClimateOverrides by viewModel.stockClimateOverrides.collectAsStateWithLifecycle()
    val dividendHistoryOverrides by viewModel.dividendHistoryOverrides.collectAsStateWithLifecycle()
    val holdings by viewModel.holdings.collectAsStateWithLifecycle()
    val watchlist by viewModel.watchlist.collectAsStateWithLifecycle()
    val localBackupStatus by viewModel.localAutoBackupStatus.collectAsStateWithLifecycle()
    val localBackupRetrying by viewModel.localAutoBackupRetrying.collectAsStateWithLifecycle()
    var dataTab by rememberSaveable { mutableStateOf("import") }
    val biometricEnabled by viewModel.biometricEnabled.collectAsStateWithLifecycle()
    val targetYield by viewModel.roadmapTargetYield.collectAsStateWithLifecycle()
    val threshold by viewModel.compositionThreshold.collectAsStateWithLifecycle()
    val compositionOtherEnabled by viewModel.compositionOtherEnabled.collectAsStateWithLifecycle()
    val maskAtStartup by viewModel.maskAtStartup.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val notificationSettings by viewModel.notificationSettings.collectAsStateWithLifecycle()
    var notificationTypesExpanded by rememberSaveable { mutableStateOf(true) }
    val notificationAccess = rememberNotificationAccess { action ->
        when (action) {
            "price" -> viewModel.setNotificationEnabled(NotificationKind.PRICE, true)
            "dividend" -> viewModel.setNotificationEnabled(NotificationKind.DIVIDEND, true)
            "dividend_change" -> viewModel.setNotificationEnabled(NotificationKind.DIVIDEND_CHANGE, true)
        }
    }
    val exportScope = rememberCoroutineScope()
    var isExporting by remember { mutableStateOf(false) }
    val csvExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            isExporting = true
            val stocks = viewModel.holdings.value
            exportScope.launch {
                try {
                    val result = runCatchingCancellable { withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(PortfolioExporter.csv(stocks).toByteArray(Charsets.UTF_8)) }
                            ?: error(resources.getString(R.string.settings_label_63))
                    } }
                    Toast.makeText(context, if (result.isSuccess) context.getString(R.string.settings_message_3) else context.getString(R.string.settings_message_4), Toast.LENGTH_LONG).show()
                } finally { isExporting = false }
            }
        }
    }
    val accents = listOf("emerald", "cyan", "blue", "amber", "purple").map { accent ->
        accent to accentColorForMode(accent, oledBlackAvailable)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(BackgroundDark),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 9.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        item {
            SettingsSection(stringResource(R.string.settings_text), Icons.Default.Storage) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LocalAutoBackupStatusRow(localBackupStatus, localBackupRetrying, viewModel::retryLocalAutoBackup)
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    val splitSegmentLabels = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 2f
                    val importSegmentLabel = stringResource(R.string.settings_label).let { if (splitSegmentLabels) it.replace(" (", "\n(") else it }
                    val exportSegmentLabel = stringResource(R.string.settings_label_2).let { if (splitSegmentLabels) it.replace(" (", "\n(") else it }
                    AdaptiveRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(SettingsInset).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), stackAtFontScale = 2.2f) {
                        Segment(importSegmentLabel, dataTab == "import", Modifier.weight(1f)) { dataTab = "import" }
                        Segment(exportSegmentLabel, dataTab == "export", Modifier.weight(1f)) { dataTab = "export" }
                    }
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (dataTab == "import") {
                            DataManagementActionButton(
                                title = stringResource(R.string.backup_csv_import_title),
                                subtitle = stringResource(R.string.backup_csv_import_subtitle),
                                icon = Icons.Default.UploadFile,
                                onClick = onNavigateToCsv
                            )
                            GoogleDvmBackupCard(
                                action = GoogleDvmBackupAction.IMPORT,
                                onPreviewDvm = { backups, source -> viewModel.previewDvmRestore(backups, source) },
                                onApplyDvm = { preview -> viewModel.applyDvmRestore(preview) },
                                hasPreRestoreRecovery = { viewModel.hasPreRestoreRecovery() },
                                onRecoverDvm = { viewModel.recoverPreviousDvmRestore() }
                            )
                        } else {
                            DataManagementActionButton(
                                title = stringResource(R.string.settings_label_12),
                                subtitle = stringResource(R.string.backup_csv_export_subtitle),
                                icon = Icons.Default.Save,
                                enabled = !isExporting,
                                isWorking = isExporting,
                                onClick = { if (!isExporting) csvExporter.launch("Diview-portfolio.csv") }
                            )
                            GoogleDvmBackupCard(
                                action = GoogleDvmBackupAction.EXPORT,
                                holdings = holdings,
                                shareholderBenefits = shareholderBenefits,
                                stockClimateOverrides = stockClimateOverrides,
                                dividendHistoryOverrides = dividendHistoryOverrides,
                                watchlist = watchlist,
                                yieldExcludedCodes = yieldExcludedCodes
                            )
                        }
                    }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    Label(stringResource(R.string.settings_label_14), 7, SettingsMuted)
                }
            }
        }

        item {
            SettingsSection(stringResource(R.string.settings_text_2), Icons.Default.Palette) {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, stackAtFontScale = 2.2f) {
                        Label(stringResource(R.string.settings_label_15), 9, OnSurface, true)
                        Label(if (themeMode == "dark") resources.getString(R.string.settings_dark_active) else if (themeMode == "light") resources.getString(R.string.settings_label_59) else resources.getString(R.string.settings_label_60), 8, SettingsMint)
                    }
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), stackAtFontScale = 2.2f) {
                        listOf("system" to stringResource(R.string.settings_label_44), "light" to stringResource(R.string.settings_label_43), "dark" to stringResource(R.string.settings_label_42)).forEach { (mode, name) ->
                            val modeIcon = when (mode) {
                                "system" -> Icons.Default.SettingsBrightness
                                "light" -> Icons.Default.LightMode
                                "dark" -> Icons.Default.DarkMode
                                else -> null
                            }
                            Segment(name, themeMode == mode, Modifier.weight(1f), leadingIcon = modeIcon) { viewModel.setThemeMode(mode) }
                        }
                    }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, stackAtFontScale = 2.2f) {
                        Label(stringResource(R.string.settings_label_16), 9, OnSurface, true)
                        Label(selectedAccent.replaceFirstChar { it.uppercase() }, 8, SettingsMint)
                    }
                    AdaptiveRow(Modifier.fillMaxWidth().padding(horizontal = 5.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, stackAtFontScale = 2.2f) {
                        accents.forEach { (name, color) ->
                            val accentLabel = stringResource(when (name) {
                                "cyan" -> R.string.accent_cyan
                                "blue" -> R.string.accent_blue
                                "amber" -> R.string.accent_amber
                                "purple" -> R.string.accent_purple
                                else -> R.string.accent_emerald
                            })
                            Box(
                                Modifier.size(42.dp)
                                    .clip(CircleShape)
                                    .background(if (selectedAccent == name) SettingsMint.copy(alpha = .14f) else SettingsCard)
                                    .border(
                                        if (selectedAccent == name) 2.dp else 1.dp,
                                        if (selectedAccent == name) SettingsMint else SettingsMuted.copy(alpha = .75f),
                                        CircleShape
                                    )
                                    .selectable(selectedAccent == name, role = Role.RadioButton, onClick = { viewModel.setSelectedAccent(name) })
                                    .semantics { contentDescription = accentLabel },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(Modifier.size(25.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                                    if (selectedAccent == name) Icon(Icons.Default.Check, null, tint = OnSurface, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SettingToggle(
                        stringResource(R.string.settings_text_3),
                        if (oledBlackAvailable) stringResource(R.string.settings_label_45) else "ダークテーマで利用できます",
                        isOledBlack,
                        { viewModel.setIsOledBlack(it) },
                        tag = stringResource(R.string.settings_label_46),
                        enabled = oledBlackAvailable
                    )
                }
            }
        }

        item {
            SettingsSection(stringResource(R.string.settings_text_4), Icons.Default.Tune) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Label(stringResource(R.string.settings_label_21), 9, OnSurface, true); Label(stringResource(R.string.settings_label_22 , String.format(java.util.Locale.JAPAN, "%.2f", targetYield)), 8, SettingsMint) }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf("3.5" to stringResource(R.string.settings_label_51), "4.0" to stringResource(R.string.settings_label_52), "4.5" to stringResource(R.string.settings_label_53)).forEach { (value, label) ->
                            Segment(label, targetYield == value.toDouble(), Modifier.weight(1f)) { viewModel.setRoadmapTargetYield(value.toDouble()) }
                        }
                    }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SettingToggle("構成比の小さい項目を「その他」に集約", "有効時、選択した閾値未満の項目をまとめます", compositionOtherEnabled, viewModel::setCompositionOtherEnabled)
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Label(stringResource(R.string.settings_label_23), 9, if (compositionOtherEnabled) OnSurface else SettingsMuted.copy(alpha = .55f), true); Label(stringResource(R.string.settings_1_s , threshold), 8, if (compositionOtherEnabled) SettingsMint else SettingsMuted.copy(alpha = .55f)) }
                    ThresholdSlider(
                        value = threshold,
                        onValueChange = viewModel::updateCompositionThreshold,
                        onValueChangeFinished = viewModel::persistCompositionThreshold,
                        enabled = compositionOtherEnabled
                    )
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Label("1%", 7, if (compositionOtherEnabled) SettingsMuted else SettingsMuted.copy(alpha = .45f)); Label("10%", 7, if (compositionOtherEnabled) SettingsMuted else SettingsMuted.copy(alpha = .45f)) }
                }
            }
        }

        item {
            SettingsSection(stringResource(R.string.settings_text_9), Icons.Default.Notifications) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NotificationSubsection {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NotificationStepNumber(1)
                                Label(stringResource(R.string.settings_notification_timing_title), 9, OnSurface, true)
                                Spacer(Modifier.weight(1f))
                                Label(stringResource(R.string.settings_label_29), 8, SettingsMint)
                            }
                            Label(stringResource(R.string.settings_label_28), 7, SettingsMuted)
                            Label(stringResource(R.string.settings_label_30), 7, SettingsMuted)
                        }
                    }

                    NotificationSubsection {
                        Column {
                            val notificationTypesStateDescription = stringResource(
                                if (notificationTypesExpanded) R.string.settings_notification_expanded else R.string.settings_notification_collapsed
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .heightIn(min = 40.dp)
                                    .clickable(role = Role.Button) { notificationTypesExpanded = !notificationTypesExpanded }
                                    .semantics { stateDescription = notificationTypesStateDescription },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                NotificationStepNumber(2)
                                Label(stringResource(R.string.settings_notification_types_title), 9, OnSurface, true)
                                Spacer(Modifier.weight(1f))
                                Icon(
                                    if (notificationTypesExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    tint = SettingsMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            if (notificationTypesExpanded) {
                                Column {
                                    SettingToggle(stringResource(R.string.settings_text_10), stringResource(R.string.settings_label_54), notificationSettings.dividendEnabled, {
                                        if (it) notificationAccess.request("dividend") else viewModel.setNotificationEnabled(NotificationKind.DIVIDEND, false)
                                    })
                                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                                    SettingToggle(stringResource(R.string.notification_dividend_change_title), stringResource(R.string.notification_dividend_change_summary), notificationSettings.dividendChangeEnabled, {
                                        if (it) notificationAccess.request("dividend_change") else viewModel.setNotificationEnabled(NotificationKind.DIVIDEND_CHANGE, false)
                                    })
                                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                                    SettingToggle(stringResource(R.string.settings_text_11), stringResource(R.string.settings_label_55), notificationSettings.priceEnabled, {
                                        if (it) notificationAccess.request("price") else viewModel.setNotificationEnabled(NotificationKind.PRICE, false)
                                    })
                                }
                            }
                        }
                    }

                    val allNotificationsAllowed = notificationAccess.dividendAllowed && notificationAccess.priceAllowed && notificationAccess.dividendChangeAllowed
                    NotificationSubsection {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NotificationStepNumber(3)
                                Label(stringResource(R.string.settings_notification_permission_title), 9, OnSurface, true)
                                Spacer(Modifier.weight(1f))
                                NotificationStatusBadge(
                                    text = stringResource(if (allNotificationsAllowed) R.string.settings_notification_permission_allowed else R.string.settings_notification_permission_unavailable),
                                    allowed = allNotificationsAllowed
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Label(
                                    stringResource(
                                        R.string.settings_label_31,
                                        if (notificationAccess.dividendAllowed) "ON" else "OFF",
                                        if (notificationAccess.priceAllowed) "ON" else "OFF",
                                        if (notificationAccess.dividendChangeAllowed) "ON" else "OFF"
                                    ),
                                    7,
                                    SettingsMuted,
                                    modifier = Modifier.weight(1f)
                                )
                                ActionButton(
                                    stringResource(R.string.settings_label_33),
                                    Modifier.widthIn(min = 112.dp)
                                ) { notificationAccess.openSettings() }
                            }
                        }
                    }
                    NotificationSubsection {
                        NotificationDiagnosticsSection(notificationSettings,
                            notificationAccess.priceAllowed, notificationAccess.dividendAllowed,
                            notificationAccess.dividendChangeAllowed)
                    }
                }
            }
        }

        item {
            SettingsSection(stringResource(R.string.settings_text_12), Icons.Default.Shield) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingToggle(stringResource(R.string.settings_text_13), stringResource(R.string.settings_label_56), biometricEnabled, { enabled ->
                        val activity = context.fragmentActivity()
                        if (activity is com.kurogane.dividend.MainActivity) activity.authenticatePreference(enabled)
                        else Toast.makeText(context, context.getString(R.string.settings_message_7), Toast.LENGTH_LONG).show()
                    })
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SettingToggle(stringResource(R.string.settings_text_14), stringResource(R.string.settings_label_57), maskAtStartup, { viewModel.setMaskAtStartup(it) }, tag = stringResource(R.string.settings_label_58))
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    AdaptiveRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Label(stringResource(R.string.settings_label_34), 9, ErrorRed, true); Label(stringResource(R.string.settings_label_35), 7, SettingsMuted) }
                        Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(5.dp)).background(ErrorRed.copy(alpha = .10f)).border(1.dp, ErrorRed.copy(alpha = .45f), RoundedCornerShape(5.dp)).clickable(role = Role.Button) { confirmReset = true }.padding(horizontal = 9.dp, vertical = 5.dp), contentAlignment = Alignment.Center) { Label(stringResource(R.string.settings_label_36), 8, ErrorRed, true) }
                    }
                }
            }
        }

        item {
            SettingsSection(stringResource(R.string.settings_text_15), Icons.Default.Info) {
                Column {
                    SupportRow(stringResource(R.string.first_use_title)) { showFirstUseGuide = true }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SupportRow(stringResource(R.string.settings_label_37), onNavigateToFeedback)
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SupportRow(stringResource(R.string.settings_label_38), onNavigateToTerms)
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    SupportRow(stringResource(R.string.settings_label_39)) {
                        val market = android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("market://details?id=${context.packageName}"))
                        try { context.startActivity(market) }
                        catch (_: android.content.ActivityNotFoundException) {
                            try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://play.google.com/store/apps/details?id=${context.packageName}"))) }
                            catch (_: android.content.ActivityNotFoundException) {
                                Toast.makeText(context, R.string.review_open_failed, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    HorizontalDivider(color = SettingsBorder, thickness = .6.dp)
                    AdaptiveRow(Modifier.fillMaxWidth().padding(vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween) { Label(stringResource(R.string.settings_label_40), 8, SettingsMuted); Label(stringResource(R.string.settings_v_1_s_build_2_s , com.kurogane.dividend.BuildConfig.VERSION_NAME, com.kurogane.dividend.BuildConfig.VERSION_CODE), 8, OnSurface, true) }
                }
            }
        }

        item {
            Column(Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = SettingsMint, modifier = Modifier.size(12.dp))
                    Label(stringResource(R.string.settings_label_41), 7, SettingsMint)
                }
                Spacer(Modifier.height(3.dp)); Label(stringResource(R.string.settings_2025_diview), 6, SettingsMuted)
            }
        }
    }

    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(stringResource(R.string.settings_text_16), color = OnSurface) },
        text = { Text(stringResource(R.string.settings_text_17), color = SettingsMuted) },
        confirmButton = { TextButton(onClick = {
            confirmReset = false
            exportScope.launch {
                val result = runCatchingCancellable { viewModel.resetLocalData() }
                Toast.makeText(context, if (result.isSuccess) context.getString(R.string.settings_message_8) else context.getString(R.string.settings_message_9), Toast.LENGTH_LONG).show()
            }
        }) { Text(stringResource(R.string.settings_label_36), color = ErrorRed) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.cancel), color = SettingsMuted) } },
        containerColor = SettingsCard
    )
}

@Composable
private fun SettingsSection(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(start = 3.dp)) {
            Icon(icon, null, tint = SettingsMint, modifier = Modifier.size(14.dp))
            Text(title, color = OnSurface, fontSize = AppTextSize.body, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SettingsCard).border(.7.dp, SettingsBorder, RoundedCornerShape(10.dp)).padding(10.dp), content = content)
    }
}

@Composable
private fun NotificationSubsection(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(SettingsInset)
            .border(1.dp, SettingsBorder.copy(alpha = .75f), RoundedCornerShape(8.dp))
            .padding(8.dp),
        content = content
    )
}

@Composable
private fun NotificationStepNumber(number: Int) {
    Box(
        Modifier.size(26.dp).clip(CircleShape).border(1.dp, SettingsBorder, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(number.toString(), color = OnSurface, fontSize = AppTextSize.caption, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun NotificationStatusBadge(text: String, allowed: Boolean) {
    val color = if (allowed) SettingsMint else ErrorRed
    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = .16f)).padding(horizontal = 7.dp, vertical = 3.dp)) {
        Label(text, 7, color, true)
    }
}

@Composable
private fun Label(text: String, size: Int, color: Color, bold: Boolean = false, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = color, fontSize = AppTextSize.caption, lineHeight = AppTextLineHeight.caption, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal)
}

@Composable
private fun Segment(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) SettingsMint.copy(alpha = .16f) else SettingsCard)
            .border(1.dp, if (selected) SettingsMint else SettingsMuted.copy(alpha = .75f), shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (selected) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) SettingsMint else SettingsMuted,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(4.dp))
        if (leadingIcon != null) {
            Icon(
                leadingIcon,
                contentDescription = null,
                tint = if (selected) SettingsMint else SettingsMuted,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(3.dp))
        }
        Text(text, color = if (selected) SettingsMint else OnSurface, fontSize = AppTextSize.dense, fontWeight = FontWeight.Bold, lineHeight = 14.sp)
    }
}

@Composable
private fun SettingToggle(title: String, detail: String, checked: Boolean, onChanged: (Boolean) -> Unit, tag: String? = null, enabled: Boolean = true) {
    AdaptiveRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChanged), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Label(title, 8, if (enabled) OnSurface else SettingsMuted, true)
                if (tag != null) Box(Modifier.clip(RoundedCornerShape(3.dp)).background(SettingsMint.copy(alpha = .13f)).padding(horizontal = 4.dp, vertical = 1.dp)) { Label(tag, 6, SettingsMint, true) }
            }
            Label(detail, 7, if (enabled) SettingsMuted else SettingsMuted.copy(alpha = .65f))
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.width(31.dp).height(17.dp).clip(CircleShape).background(if (!enabled) SettingsMuted.copy(alpha = .35f) else if (checked) PrimaryEmeraldContainer else SurfaceContainerHighest).padding(2.dp), contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(13.dp).clip(CircleShape).background(if (enabled) OnSurface else SettingsMuted.copy(alpha = .7f)))
        }
    }
}

@Composable
private fun ActionButton(label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(7.dp)).background(SettingsInset).border(1.dp, SettingsBorder, RoundedCornerShape(7.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(6.dp), contentAlignment = Alignment.Center) { Label(label, 8, OnSurface, true) }
}

@Composable
private fun SupportRow(label: String, onClick: () -> Unit) {
    AdaptiveRow(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Label(label, 8, OnSurface, true)
        Icon(Icons.Default.ChevronRight, null, tint = SettingsMuted, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun ThresholdSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    onValueChangeFinished: () -> Unit,
    enabled: Boolean = true
) {
    val changeValue by rememberUpdatedState(onValueChange)
    val finishValueChange by rememberUpdatedState(onValueChangeFinished)
    val label = stringResource(R.string.settings_label_23)
    val trackColor = SurfaceContainerHighest
    val accentColor = PrimaryEmeraldContainer
    val disabledColor = SettingsMuted
    Canvas(Modifier.fillMaxWidth().height(48.dp).semantics {
        contentDescription = label
        if (enabled) progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 1f..10f, 8)
        else disabled()
        setProgress { requested ->
            if (!enabled || !requested.isFinite()) false else {
                val nextValue = requested.roundToInt().coerceIn(1, 10)
                if (nextValue != value) {
                    changeValue(nextValue)
                    finishValueChange()
                }
                true
            }
        }
    }.pointerInput(enabled) {
        detectTapGestures {
            if (enabled) {
                val nextValue = (1 + (it.x / size.width * 9).roundToInt()).coerceIn(1, 10)
                if (nextValue != value) {
                    changeValue(nextValue)
                    finishValueChange()
                }
            }
        }
    }.pointerInput(enabled) {
        detectDragGestures(
            onDragEnd = { if (enabled) finishValueChange() },
            onDragCancel = { if (enabled) finishValueChange() }
        ) { change, _ ->
            change.consume()
            if (enabled) changeValue((1 + (change.position.x / size.width * 9).roundToInt()).coerceIn(1, 10))
        }
    }) {
        val y = size.height / 2f
        val x = (value - 1) / 9f * size.width
        drawLine(trackColor, Offset(0f, y), Offset(size.width, y), 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawLine(if (enabled) accentColor else disabledColor, Offset(0f, y), Offset(x, y), 4.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
        drawCircle(if (enabled) accentColor else disabledColor, 6.dp.toPx(), Offset(x, y))
    }
}
