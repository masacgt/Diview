package com.kurogane.dividend.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import android.app.backup.BackupManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.AtomicFile
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.reconcileAcquisitionJpyBasis
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.model.WatchlistStock
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.io.File
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class LocalAutoBackupStatus(
    val pending: Boolean = false,
    val lastVerifiedAtMillis: Long? = null,
    val recoveryRequired: Boolean = false
)

private class BackupRecoveryRequiredException(cause: Exception? = null) : IllegalStateException("Local backup requires recovery", cause)

/** App-private encrypted storage. Nothing in this class performs network access. */
class LocalImportStore internal constructor(
    context: Context, private val keyAlias: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onBackupStale: () -> Unit
) {
    constructor(context: Context, onBackupStale: () -> Unit = {}) : this(context, KEY_ALIAS, onBackupStale = onBackupStale)
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
    private val autoBackup = AutoBackupSnapshot(File(appContext.filesDir, "diview_auto_backup.json"))
    private var cachedKey: SecretKey? = null
    private val previousRestore = AtomicFile(File(appContext.noBackupFilesDir, "diview_pre_restore.enc"))

    fun hasHoldings(): Boolean = prefs.contains("holdings") || autoBackup.exists()

    fun saveHoldings(holdings: List<Holding>) {
        saveWithAutoBackup("holdings", JSONArray().apply { holdings.forEach { put(it.toJson()) } }.toString().toByteArray())
    }
    fun loadHoldings(): List<Holding>? = load("holdings")?.let { bytes ->
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        (0 until array.length()).map { array.getJSONObject(it).toHolding() }
    } ?: autoBackup.readHoldings()?.let { array ->
        (0 until array.length()).map { array.getJSONObject(it).toHolding() }.also { restored ->
            save("holdings", JSONArray().apply { restored.forEach { put(it.toJson()) } }.toString().toByteArray())
        }
    }
    fun saveBackup(kind: DvmBackupKind, plaintext: ByteArray) {
        saveWithAutoBackup("dvm_${kind.name}", plaintext)
    }
    fun readBackup(kind: DvmBackupKind): ByteArray? {
        val key = "dvm_${kind.name}"
        if (prefs.contains(key)) return load(key)?.takeIf { it.isNotEmpty() }
        return autoBackup.readBackup(kind)?.also { bytes -> save(key, bytes) }
    }
    fun saveDriveImportUris(uris: List<String>) {
        save("drive_import_uris", JSONArray(uris.distinct()).toString().toByteArray(Charsets.UTF_8))
    }
    fun loadDriveImportUris(): List<String> = load("drive_import_uris")?.let { bytes ->
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        (0 until array.length()).map { array.getString(it) }
    }.orEmpty()
    fun saveFeedbackDraft(draft: JSONObject) = save("feedback_draft", draft.toString().toByteArray(Charsets.UTF_8))
    fun loadFeedbackDraft(): JSONObject? = load("feedback_draft")?.let { JSONObject(it.toString(Charsets.UTF_8)) }

    fun saveShareholderBenefits(benefitsByCode: Map<String, List<ShareholderBenefit>>) = saveWithAutoBackup("shareholder_benefits", encodeShareholderBenefits(benefitsByCode))

    private fun encodeShareholderBenefits(benefitsByCode: Map<String, List<ShareholderBenefit>>): ByteArray {
        val json = JSONObject().apply {
            benefitsByCode.forEach { (code, benefits) ->
                put(code, JSONArray().apply {
                    benefits.forEach { benefit ->
                        put(JSONObject().put("name", benefit.name).put("marketValue", benefit.marketValue))
                    }
                })
            }
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    fun loadShareholderBenefits(): Map<String, List<ShareholderBenefit>> =
        loadPortableOverride("shareholder_benefits")?.let { bytes ->
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            buildMap {
                val codes = json.keys()
                while (codes.hasNext()) {
                    val code = codes.next()
                    val entries = json.optJSONArray(code) ?: continue
                    put(code, (0 until entries.length()).map { index ->
                        val item = entries.getJSONObject(index)
                        ShareholderBenefit(item.optString("name"), item.optString("marketValue"))
                    })
                }
            }
        }.orEmpty()

    fun saveYieldExcludedCodes(codes: Set<String>) = saveWithAutoBackup("yield_excluded_codes", encodeYieldExcludedCodes(codes))

    private fun encodeYieldExcludedCodes(codes: Set<String>): ByteArray {
        val json = JSONObject().apply { codes.forEach { put(it, true) } }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    fun loadYieldExcludedCodes(): Set<String> = loadPortableOverride("yield_excluded_codes")?.let { bytes ->
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        buildSet {
            val codes = json.keys()
            while (codes.hasNext()) {
                val rawCode = codes.next()
                val code = PortfolioMath.normalizeCode(rawCode)
                if (json.optBoolean(rawCode) && PortfolioMath.validCode(code)) add(code)
            }
        }
    }.orEmpty()

    fun saveStockClimateOverrides(overrides: Map<String, StockClimate>) = saveWithAutoBackup("stock_climate_overrides", encodeStockClimateOverrides(overrides))

    private fun encodeStockClimateOverrides(overrides: Map<String, StockClimate>): ByteArray {
        val json = JSONObject().apply { overrides.forEach { (code, climate) -> put(code, climate.name) } }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    fun loadStockClimateOverrides(): Map<String, StockClimate> =
        loadPortableOverride("stock_climate_overrides")?.let { bytes ->
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            buildMap {
                val codes = json.keys()
                while (codes.hasNext()) {
                    val code = codes.next()
                    runCatching { StockClimate.valueOf(json.getString(code)) }.getOrNull()?.let { put(code, it) }
                }
            }
        }.orEmpty()

    fun saveDividendHistoryOverrides(overridesByCode: Map<String, List<DividendHistoryOverride>>) = saveWithAutoBackup("dividend_history_overrides", encodeDividendHistoryOverrides(overridesByCode))

    private fun encodeDividendHistoryOverrides(overridesByCode: Map<String, List<DividendHistoryOverride>>): ByteArray {
        val json = JSONObject().apply {
            overridesByCode.forEach { (rawCode, overrides) ->
                val code = rawCode.trim().uppercase(java.util.Locale.ROOT).removeSuffix(".T")
                if (!code.matches(Regex("[A-Z0-9]{4,5}"))) return@forEach
                put(code, JSONArray().apply {
                    overrides.filter { it.year in 1900..2100 && (it.hasStockPriceOverride || it.hasAnnualDividendOverride) }
                        .sortedBy { it.year }
                        .forEach { row ->
                            put(JSONObject().apply {
                                put("year", row.year)
                                put("stock_price_overridden", row.hasStockPriceOverride)
                                put("stock_price", if (row.stockPrice == null) JSONObject.NULL else row.stockPrice)
                                put("annual_dividend_overridden", row.hasAnnualDividendOverride)
                                put("annual_dividend", if (row.annualDividend == null) JSONObject.NULL else row.annualDividend)
                            })
                        }
                })
            }
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    fun loadDividendHistoryOverrides(): Map<String, List<DividendHistoryOverride>> =
        loadPortableOverride("dividend_history_overrides")?.let { bytes ->
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            buildMap {
                val codes = json.keys()
                while (codes.hasNext()) {
                    val rawCode = codes.next()
                    val code = rawCode.trim().uppercase(java.util.Locale.ROOT).removeSuffix(".T")
                    if (!code.matches(Regex("[A-Z0-9]{4,5}"))) continue
                    val rows = json.optJSONArray(rawCode) ?: continue
                    put(code, (0 until rows.length()).mapNotNull { index ->
                        val row = rows.optJSONObject(index) ?: return@mapNotNull null
                        val hasPrice = row.optBoolean("stock_price_overridden")
                        val hasDividend = row.optBoolean("annual_dividend_overridden")
                        val price = if (row.isNull("stock_price")) null else row.optDouble("stock_price", Double.NaN)
                            .takeIf { it.isFinite() && it >= 0.0 && PortfolioMath.validMoney(it) }
                        val dividend = if (row.isNull("annual_dividend")) null else row.optDouble("annual_dividend", Double.NaN)
                            .takeIf { it.isFinite() && it >= 0.0 && PortfolioMath.validMoney(it) }
                        if (row.optInt("year") !in 1900..2100 || (!hasPrice && !hasDividend)) null
                        else DividendHistoryOverride(row.optInt("year"), price, dividend, hasPrice, hasDividend)
                    }.sortedBy { it.year })
                }
            }
        }.orEmpty()

    fun clearFeedbackDraft() { check(prefs.edit().remove("feedback_draft").commit()) }

    fun clear() = synchronized(STORE_LOCK) {
        check(prefs.edit().clear().commit()) { "データを初期化できませんでした" }
        autoBackup.delete()
        previousRestore.delete()
        BackupManager(appContext).dataChanged()
    }

    fun saveWatchlist(stocks: List<WatchlistStock>) {
        saveWithAutoBackup("watchlist", JSONArray().apply { stocks.forEach { put(it.toJson()) } }
            .toString().toByteArray(Charsets.UTF_8))
    }

    fun loadWatchlist(): List<WatchlistStock>? = load("watchlist")?.let { bytes ->
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        (0 until array.length()).map { index ->
            val row = array.getJSONObject(index)
            row.toWatchlistStock()
        }
    } ?: autoBackup.readWatchlist()?.let { array ->
        (0 until array.length()).map { array.getJSONObject(it).toWatchlistStock() }.also { restored ->
            save("watchlist", JSONArray().apply { restored.forEach { put(it.toJson()) } }.toString().toByteArray(Charsets.UTF_8))
        }
    }

    /** Marker is written atomically with the primary ciphertext, surviving process/power loss. */
    fun hasPendingAutoBackup(): Boolean = prefs.getBoolean(AUTO_BACKUP_PENDING, false)

    fun localAutoBackupStatus(): LocalAutoBackupStatus {
        // Snapshot the metadata keys together. No encrypted records are decrypted.
        val metadata = prefs.all
        val pending = metadata[AUTO_BACKUP_PENDING]
        val recovery = metadata[AUTO_BACKUP_RECOVERY_REQUIRED]
        val invalidMetadata = (pending != null && pending !is Boolean) ||
            (recovery != null && recovery !is Boolean)
        return LocalAutoBackupStatus(
            pending = pending == true || invalidMetadata,
            lastVerifiedAtMillis = (metadata[AUTO_BACKUP_LAST_VERIFIED] as? Long)?.takeIf { it > 0L },
            recoveryRequired = recovery == true || invalidMetadata
        )
    }

    /** Preference notifications are process-local; no polling or backup content reads. */
    fun observeLocalAutoBackupStatus(): Flow<LocalAutoBackupStatus> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in BACKUP_STATUS_KEYS) trySend(localAutoBackupStatus())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        trySend(localAutoBackupStatus())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun retryPendingAutoBackup(): Boolean = retryPendingAutoBackup(allowPrimaryRecovery = true)

    /** Settings retry is not a restore operation and never writes primary records. */
    fun retryPendingAutoBackupFromSettings(): Boolean = retryPendingAutoBackup(allowPrimaryRecovery = false)

    private fun retryPendingAutoBackup(allowPrimaryRecovery: Boolean): Boolean = synchronized(STORE_LOCK) {
        if (!hasPendingAutoBackup()) return@synchronized true
        val previous = localAutoBackupStatus()
        try {
            if (allowPrimaryRecovery) {
                writeAutoBackupSnapshot(loadHoldings().orEmpty(), loadWatchlist().orEmpty())
            } else {
                writeBackupWithoutPrimaryRecovery()
            }
            if (!prefs.edit().remove(AUTO_BACKUP_PENDING).remove(AUTO_BACKUP_RECOVERY_REQUIRED)
                    .putLong(AUTO_BACKUP_LAST_VERIFIED, clock()).commit()) {
                // SharedPreferences can mutate memory even when commit fails.
                // Restore the old metadata; the durable pending state remains conservative.
                val marker = prefs.edit().putBoolean(AUTO_BACKUP_PENDING, true)
                previous.lastVerifiedAtMillis?.let { marker.putLong(AUTO_BACKUP_LAST_VERIFIED, it) }
                    ?: marker.remove(AUTO_BACKUP_LAST_VERIFIED)
                if (previous.recoveryRequired) marker.putBoolean(AUTO_BACKUP_RECOVERY_REQUIRED, true)
                else marker.remove(AUTO_BACKUP_RECOVERY_REQUIRED)
                marker.apply()
                error("Automatic backup marker could not be cleared")
            }
            true
        } catch (failure: Exception) {
            if (failure is BackupRecoveryRequiredException) {
                prefs.edit().putBoolean(AUTO_BACKUP_RECOVERY_REQUIRED, true).commit()
            }
            // Primary data was already saved. Do not turn a backup failure into a
            // failed edit (which would invite a duplicate retry of an additive edit).
            android.util.Log.w("LocalImportStore", "Auto backup pending: ${failure.javaClass.simpleName}")
            runCatching { onBackupStale() }
            false
        }
    }

    private fun <T> readForManualBackup(read: () -> T): T = try {
        read()
    } catch (failure: Exception) {
        throw BackupRecoveryRequiredException(failure)
    }

    private fun writeBackupWithoutPrimaryRecovery() {
        // If a nonempty record is only in the old portable snapshot, a backup-only
        // retry must neither restore it into primary storage nor replace it with defaults.
        val holdings = readForManualBackup {
            load("holdings")?.let { bytes ->
                val rows = JSONArray(bytes.toString(Charsets.UTF_8))
                JSONArray().apply {
                    for (i in 0 until rows.length()) put(rows.getJSONObject(i).toHolding().toJson())
                }
            } ?: JSONArray().also { check((autoBackup.readHoldings()?.length() ?: 0) == 0) }
        }
        val watchlist = readForManualBackup {
            load("watchlist")?.let { bytes ->
                val rows = JSONArray(bytes.toString(Charsets.UTF_8))
                JSONArray().apply {
                    for (i in 0 until rows.length()) put(rows.getJSONObject(i).toWatchlistStock().toJson())
                }
            } ?: JSONArray().also { check((autoBackup.readWatchlist()?.length() ?: 0) == 0) }
        }
        val overrides = readForManualBackup {
            val previous = autoBackup.readOverrides()
            JSONObject().apply {
                PORTABLE_OVERRIDE_KEYS.forEach { key ->
                    val primary = load(key)?.let { JSONObject(it.toString(Charsets.UTF_8)) }
                    if (primary == null) check((previous?.optJSONObject(key)?.length() ?: 0) == 0)
                    put(key, primary ?: JSONObject())
                }
            }
        }
        readForManualBackup {
            DvmBackupKind.entries.filterNot { prefs.contains("dvm_${it.name}") }.forEach {
                check(autoBackup.readBackup(it) == null)
            }
        }
        autoBackup.write(holdings, watchlist, overrides) { kind ->
            readForManualBackup { load("dvm_${kind.name}")?.takeIf { it.isNotEmpty() } }
        }
        // This explicit retry is local only. Existing normal-save OS backup scheduling is unchanged.
    }


    /** Exact ciphertext token detects edits by any LocalImportStore instance in this process. */
    internal fun portfolioRestoreToken(): Map<String, String?> = synchronized(STORE_LOCK) {
        (listOf("holdings", "watchlist") + PORTABLE_OVERRIDE_KEYS + DvmBackupKind.entries.map { "dvm_${it.name}" })
            .associateWith { prefs.getString(it, null) }
    }

    private fun restorePayload(state: RestorePortfolioState): Map<String, ByteArray> = mapOf(
        "holdings" to JSONArray().apply { state.holdings.forEach { put(it.toJson()) } }.toString().toByteArray(Charsets.UTF_8),
        "watchlist" to JSONArray().apply { state.watchlist.forEach { put(it.toJson()) } }.toString().toByteArray(Charsets.UTF_8),
        "shareholder_benefits" to encodeShareholderBenefits(state.benefits),
        "yield_excluded_codes" to encodeYieldExcludedCodes(state.excludedCodes),
        "stock_climate_overrides" to encodeStockClimateOverrides(state.climates),
        "dividend_history_overrides" to encodeDividendHistoryOverrides(state.history)
    )

    /** Prepare encryption off the UI thread, without changing any stored record. */
    internal fun preparePortfolioRestore(expected: Map<String, String?>, before: RestorePortfolioState,
                                        next: RestorePortfolioState, backups: List<DvmBackupPreview>): PreparedPortfolioRestore = synchronized(STORE_LOCK) {
        if (portfolioRestoreToken() != expected) throw RestoreStorageChangedException()
        // Verify existing primary ciphertext before creating a replacement, even for absent incoming records.
        expected.forEach { (key, value) -> value?.let {
            val clear = unseal(it)
            try {
                when (key) {
                    "holdings", "watchlist" -> JSONArray(clear.toString(Charsets.UTF_8))
                    in PORTABLE_OVERRIDE_KEYS -> JSONObject(clear.toString(Charsets.UTF_8))
                    else -> Unit
                }
            } finally { clear.fill(0) }
        } }
        val prior = linkedMapOf<String, String?>().apply { restorePayload(before).forEach { (key, value) -> put(key, seal(value)) } }
        val replacement = restorePayload(next).mapValues { seal(it.value) }.toMutableMap()
        backups.forEach { backup ->
            val key = "dvm_${backup.kind.name}"
            val old = load(key) ?: autoBackup.readBackup(backup.kind)
            prior[key] = seal(old ?: ByteArray(0))
            replacement[key] = seal(backup.payload)
        }
        // Avoid allocating an unbounded extra checkpoint while importing a very large archive.
        require(prior.values.sumOf { it?.length?.toLong() ?: 0L } <= 64L * 1024 * 1024) { "復元前のデータが大きすぎるため安全に保存できません" }
        val checkpoint = JSONObject().put("version", 1)
            .put("prior", JSONObject().apply { prior.forEach { (k,v) -> put(k, v ?: JSONObject.NULL) } })
            .put("before", JSONObject().apply { expected.forEach { (k,v) -> put(k, v?.let { restoreDigest(k, it) } ?: JSONObject.NULL) } })
            .put("after", JSONObject().apply { replacement.forEach { (k,v) -> put(k, restoreDigest(k, v)) } })
        PreparedPortfolioRestore(expected, replacement, seal(checkpoint.toString().toByteArray(Charsets.UTF_8)))
    }

    /** Recovery compares durable editable fields, not randomly re-encrypted ciphertext or market-derived payout metrics.
     * Prices/names are retained in the fingerprint conservatively, because legacy imports also allow supplying them.
     * Ordinary preview/apply still use exact ciphertext CAS. */
    private fun restoreDigest(key: String, value: String): String {
        val clear = unseal(value)
        val fields = when (key) {
            "holdings" -> listOf("id", "code", "name", "market", "category", "currency", "price", "shares", "acqPrice", "dividendType", "accountType", "taxFreeShares", AcquisitionJpyBasisCodec.KEY)
            "watchlist" -> listOf("code", "name", "market", "category", "currency", "price", "targetYield", "alertEnabled", "defaultShares", "desc", "badge")
            else -> emptyList()
        }
        val normalized = if (fields.isEmpty()) clear else try {
            val rows = JSONArray(clear.toString(Charsets.UTF_8))
            JSONArray().apply {
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    put(JSONObject().apply { fields.forEach { field -> put(field, row.opt(field) ?: JSONObject.NULL) } })
                }
            }.toString().toByteArray(Charsets.UTF_8)
        } finally { clear.fill(0) }
        return try { Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(normalized), Base64.NO_WRAP) }
            finally { normalized.fill(0) }
    }

    /** Save an independent authenticated recovery checkpoint before one primary prefs commit. */
    internal fun commitPortfolioRestore(prepared: PreparedPortfolioRestore): Boolean = synchronized(STORE_LOCK) {
        if (portfolioRestoreToken() != prepared.expected) return@synchronized false
        check(!prefs.getBoolean(RESTORE_RECOVERY_REQUIRED, false)) { "前回の復元前バックアップの確認が必要です" }
        val checkpoint = prepared.encryptedRecovery.toByteArray(Charsets.UTF_8)
        val stream = previousRestore.startWrite()
        try {
            stream.write(checkpoint)
            stream.fd.sync()
            previousRestore.finishWrite(stream)
        } catch (failure: Throwable) {
            previousRestore.failWrite(stream)
            throw failure
        }
        check(previousRestore.openRead().use { it.readBytes().contentEquals(checkpoint) }) { "復元前のバックアップを確認できませんでした" }
        val editor = prefs.edit().putBoolean(AUTO_BACKUP_PENDING, true)
        prepared.replacement.forEach { (key, value) -> editor.putString(key, value) }
        if (!editor.commit()) {
            // commit() may already have changed the process-local values. Restore the exact previous primary keys.
            // If the rollback also fails, leave the independent checkpoint for explicit recovery.
            val rollback = prefs.edit().putBoolean(AUTO_BACKUP_PENDING, true)
            prepared.replacement.keys.forEach { key ->
                prepared.expected[key]?.let { rollback.putString(key, it) } ?: rollback.remove(key)
            }
            if (!rollback.commit()) prefs.edit().putBoolean(RESTORE_RECOVERY_REQUIRED, true).commit()
            error("復元を保存できませんでした。復元前のデータを端末に保護しました。")
        }
        true
    }

    fun hasPreRestoreRecovery(): Boolean = synchronized(STORE_LOCK) { previousRestore.baseFile.isFile || File(previousRestore.baseFile.path + ".bak").isFile }

    /** Explicit recovery only; refuse to overwrite any later independent edit. */
    internal fun recoverPreRestorePortfolio(): Boolean = synchronized(STORE_LOCK) {
        if (!hasPreRestoreRecovery()) return@synchronized false
        val checkpoint = JSONObject(unseal(previousRestore.openRead().use { it.readBytes().toString(Charsets.UTF_8) }).toString(Charsets.UTF_8))
        require(checkpoint.getInt("version") == 1)
        val prior = checkpoint.getJSONObject("prior")
        val before = checkpoint.getJSONObject("before")
        val after = checkpoint.getJSONObject("after")
        fun JSONObject.raw(key: String) = if (isNull(key)) null else getString(key)
        val current = portfolioRestoreToken()
        require(prior.keys().asSequence().all { it in current })
        if (current.filterKeys(prior::has).any { (key,value) ->
                val digest = value?.let { restoreDigest(key, it) }
                digest != before.raw(key) && digest != after.raw(key) && digest != prior.raw(key)?.let { restoreDigest(key, it) }
            }) return@synchronized false
        // Authenticate all prior values before writing. Never delete unlisted keys.
        prior.keys().asSequence().forEach { key -> prior.raw(key)?.let { unseal(it).fill(0) } }
        val editor = prefs.edit().putBoolean(AUTO_BACKUP_PENDING, true).remove(RESTORE_RECOVERY_REQUIRED)
        prior.keys().asSequence().forEach { key -> prior.raw(key)?.let { editor.putString(key, it) } ?: editor.remove(key) }
        check(editor.commit()) { "復元前のデータを保存できませんでした。バックアップは保持されています。" }
        true
    }

    private fun saveWithAutoBackup(key: String, clear: ByteArray) = synchronized(STORE_LOCK) {
        save(key, clear, backupPending = true)
        retryPendingAutoBackup()
    }

    private fun writeAutoBackupSnapshot(holdings: List<Holding>, watchlist: List<WatchlistStock>) {
        // Recover transferred payloads before AtomicFile starts a replacement. In particular,
        // API 26 openRead() must not recover its .bak file in the middle of startWrite().
        DvmBackupKind.entries.filterNot { prefs.contains("dvm_${it.name}") }.forEach { readBackup(it) }
        autoBackup.write(
            JSONArray().apply { holdings.forEach { put(it.toJson()) } },
            JSONArray().apply { watchlist.forEach { put(it.toJson()) } },
            overrides = JSONObject().apply {
                PORTABLE_OVERRIDE_KEYS.forEach { key ->
                    put(key, loadPortableOverride(key)?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: JSONObject())
                }
            },
            backup = { kind -> load("dvm_${kind.name}")?.takeIf { it.isNotEmpty() } }
        )
        BackupManager(appContext).dataChanged()
    }

    private fun loadPortableOverride(key: String): ByteArray? {
        load(key)?.let { return it }
        // Restore the complete optional group before any replacement snapshot is started.
        // Older version-one snapshots without the group intentionally retain empty defaults.
        val transferred = autoBackup.readOverrides() ?: return null
        PORTABLE_OVERRIDE_KEYS.filterNot(prefs::contains).forEach { name ->
            transferred.optJSONObject(name)?.let { json -> save(name, json.toString().toByteArray(Charsets.UTF_8)) }
        }
        return load(key)
    }

    private fun WatchlistStock.toJson() = JSONObject().apply {
        put("code", code); put("name", name); put("market", market); put("sector", sector); put("category", category)
        put("price", price); put("currency", currency); put("dps", dps); put("currentYield", currentYield)
        put("targetYield", targetYield); put("targetPrice", targetPrice); put("dailyChange", dailyChange)
        put("isPositive", isPositive); put("payoutMonths", JSONArray(payoutMonths)); put("payoutTiming", payoutTiming)
        put("desc", desc); put("alertEnabled", alertEnabled); put("badge", badge); put("defaultShares", defaultShares)
        put("isNoDividendConfirmed", isNoDividendConfirmed)
    }

    private fun JSONObject.toWatchlistStock() = WatchlistStock(
        getString("code"), getString("name"), getString("market"), getString("sector"), getString("category"),
        getDouble("price"), optString("currency", if (optString("category") == "us") "$" else "¥"), getDouble("dps"), getDouble("currentYield"), getDouble("targetYield"),
        getDouble("targetPrice"), getString("dailyChange"), getBoolean("isPositive"),
        getJSONArray("payoutMonths").let { months -> (0 until months.length()).map { months.getInt(it) } },
        getString("payoutTiming"), getString("desc"), optBoolean("alertEnabled"),
        if (isNull("badge")) null else optString("badge"), optInt("defaultShares", 100),
        isNoDividendConfirmed = optBoolean("isNoDividendConfirmed", false)
    ).also {
        require(PortfolioMath.validCode(it.code) && listOf(it.price, it.dps, it.targetPrice).all(PortfolioMath::validMoney) &&
            PortfolioMath.hasValidMoneyBasis(it.category, it.currency) &&
            it.currentYield.isFinite() && it.targetYield.isFinite() && it.targetYield > 0) { "監視銘柄の保存データが正しくありません" }
    }

    private fun seal(clear: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        return Base64.encodeToString(cipher.iv + cipher.processChunks(clear), Base64.NO_WRAP)
    }
    private fun save(key: String, clear: ByteArray, backupPending: Boolean = false) {
        val edit = prefs.edit().putString(key, seal(clear))
        if (backupPending) edit.putBoolean(AUTO_BACKUP_PENDING, true)
        check(edit.commit()) { "端末にデータを保存できませんでした" }
    }
    private fun load(key: String): ByteArray? = prefs.getString(key, null)?.let(::unseal)
    private fun unseal(encoded: String): ByteArray {
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        require(data.size >= 28) { "保存データが破損しています" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(createIfMissing = false), GCMParameterSpec(128, data, 0, 12))
        return cipher.processChunks(data, 12, data.size - 12)
    }

    private fun Cipher.processChunks(input: ByteArray, offset: Int = 0, length: Int = input.size): ByteArray {
        // Android 8.0's Keystore streamer can drop intermediate output when one call
        // spans multiple 64 KiB chunks. Keep the same IV/ciphertext/tag format and
        // collect every update; doFinal still authenticates the complete message.
        val output = ByteArrayOutputStream(length + 16)
        var position = offset
        val end = offset + length
        while (position < end) {
            val count = minOf(64 * 1024, end - position)
            update(input, position, count)?.let(output::write)
            position += count
        }
        output.write(doFinal())
        return output.toByteArray()
    }

    private fun secretKey(createIfMissing: Boolean = true): SecretKey = synchronized(KEY_LOCK) {
        cachedKey?.let { return it }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { cachedKey = it; return it }
        check(createIfMissing && prefs.all.values.none { it is String }) {
            "端末の暗号鍵を読み込めません。保存済みデータを保護するため復元が必要です。"
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return generator.generateKey().also { cachedKey = it }
    }

    private fun Holding.toJson() = JSONObject().apply {
        put("id", id); put("code", code); put("name", name); put("sector", sector); put("market", market); put("category", category.name)
        put("price", price); put("currency", currency); put("shares", shares); put("acqPrice", acqPrice); put("dps", dps)
        put("yieldRate", yieldRate); put("yoc", yoc); put("nextPayoutTiming", nextPayoutTiming); put("nextPayoutAmount", nextPayoutAmount)
        put("dividendMonths", JSONArray(dividendMonths)); put("dividendType", dividendType); put("accountType", accountType)
        put("dailyChange", dailyChange); put("isPositive", isPositive)
        put("isNoDividendConfirmed", isNoDividendConfirmed)
        taxFreeShares?.let { put("taxFreeShares", it) }
        acquisitionJpyBasis?.let { put(AcquisitionJpyBasisCodec.KEY, AcquisitionJpyBasisCodec.encode(it)) }
    }
    private fun JSONObject.toHolding() = Holding(
        id = optString("id"), code = optString("code"), name = optString("name"), sector = optString("sector"), market = optString("market"),
        category = Category.valueOf(getString("category")), price = getDouble("price"),
        currency = optString("currency", "¥"), shares = requireNotNull(PortfolioMath.wholeShares(getDouble("shares"))), acqPrice = getDouble("acqPrice"), dps = getDouble("dps"),
        yieldRate = optDouble("yieldRate"), yoc = optDouble("yoc"), nextPayoutTiming = optString("nextPayoutTiming"), nextPayoutAmount = optString("nextPayoutAmount"),
        dividendMonths = optJSONArray("dividendMonths")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList(),
        dividendType = optString("dividendType"), accountType = optString("accountType"), dailyChange = optString("dailyChange"), isPositive = optBoolean("isPositive"),
        taxFreeShares = if (has("taxFreeShares")) getInt("taxFreeShares") else null,
        isNoDividendConfirmed = optBoolean("isNoDividendConfirmed", false),
        acquisitionJpyBasis = AcquisitionJpyBasisCodec.decode(this)
    ).reconcileAcquisitionJpyBasis().also {
        require(PortfolioMath.validCode(it.code) && it.name.isNotBlank() && it.shares >= 0 &&
            listOf(it.price, it.acqPrice, it.dps).all(PortfolioMath::validMoney) &&
            PortfolioMath.hasValidMoneyBasis(it.category, it.currency) &&
            (it.taxFreeShares == null || it.taxFreeShares in 0..it.shares)) { "保存データの保有情報が正しくありません" }
    }
    private companion object {
        const val RESTORE_RECOVERY_REQUIRED = "portfolio_restore_recovery_required"
        val PORTABLE_OVERRIDE_KEYS = listOf("shareholder_benefits", "stock_climate_overrides", "dividend_history_overrides", "yield_excluded_codes")
        const val KEY_ALIAS = "diview.local.import.aes"
        val KEY_LOCK = Any()
        val STORE_LOCK = Any()
        const val AUTO_BACKUP_PENDING = "auto_backup_pending"
        const val AUTO_BACKUP_LAST_VERIFIED = "auto_backup_last_verified_at_ms"
        const val AUTO_BACKUP_RECOVERY_REQUIRED = "auto_backup_recovery_required"
        val BACKUP_STATUS_KEYS = setOf(AUTO_BACKUP_PENDING, AUTO_BACKUP_LAST_VERIFIED, AUTO_BACKUP_RECOVERY_REQUIRED)
    }
}
