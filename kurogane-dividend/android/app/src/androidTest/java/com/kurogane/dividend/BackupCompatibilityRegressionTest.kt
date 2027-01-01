package com.kurogane.dividend

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kurogane.dividend.data.DvmBackupExporter
import com.kurogane.dividend.data.DvmBackupImporter
import com.kurogane.dividend.data.DvmBackupKind
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.data.LocalAutoBackupStatus
import com.kurogane.dividend.data.AutoBackupSnapshot
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import org.json.JSONObject
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Only synthetic files in AuditApplication's isolated storage are modified. */
@RunWith(AndroidJUnit4::class)
class BackupCompatibilityRegressionTest {
    private val application = AuditApplication()
    private val snapshot get() = File(application.filesDir, "diview_auto_backup.json")

    @After fun cleanUp() = application.cleanUp()

    private fun holding(index: Int = 0) = Holding(
        id = "backup-$index", code = "ZTEST$index", name = "復元検証銘柄 $index",
        sector = "検証", market = "東証", category = Category.JAPAN,
        price = 2000.0, shares = 100, acqPrice = 1000.0, dps = 80.0,
        yieldRate = 4.0, yoc = 8.0, nextPayoutTiming = "6月", nextPayoutAmount = "¥4,000",
        dividendMonths = listOf(6, 12), dividendType = "配当金", accountType = "特定口座",
        dailyChange = "—", isPositive = true, taxFreeShares = 40
    )

    private fun watchlist() = WatchlistStock(
        code = "ZBACKUP", name = "無配の復元検証", market = "東証", sector = "検証", category = "jp",
        price = 100.0, dps = 0.0, currentYield = 0.0, targetYield = 4.0, targetPrice = 0.0,
        dailyChange = "—", isPositive = true, payoutMonths = emptyList(), payoutTiming = "",
        desc = "", isNoDividendConfirmed = true
    )

    private fun removeDeviceEncryptedPreferences() {
        assertTrue(application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE).edit().clear().commit())
    }

    @Test fun acquisitionYenRecordSurvivesEncryptedSaveAndSnapshotRestore() {
        val initial = holding().copy(code = "TEST", category = Category.US, currency = "$")
        val basis = requireNotNull(com.kurogane.dividend.model.AcquisitionJpyBasis.record(initial, 10_000_000.0))
        val recorded = initial.copy(acquisitionJpyBasis = basis)
        val store = LocalImportStore(application)
        store.saveHoldings(listOf(recorded))
        assertEquals(basis, LocalImportStore(application).loadHoldings()?.single()?.acquisitionJpyBasis)
        removeDeviceEncryptedPreferences()
        val restored = requireNotNull(LocalImportStore(application).loadHoldings()).single()
        assertEquals(basis, restored.acquisitionJpyBasis)
        assertEquals(10_000_000.0, requireNotNull(restored.recordedAcquisitionJpy), 0.0)
    }

    @Test fun noDividendConfirmationSurvivesEncryptedSaveAndSnapshotRestore() {
        val store = LocalImportStore(application)
        store.saveWatchlist(listOf(watchlist()))
        assertEquals(listOf(watchlist()), LocalImportStore(application).loadWatchlist())
        removeDeviceEncryptedPreferences()
        assertEquals(listOf(watchlist()), LocalImportStore(application).loadWatchlist())
    }

    @Test fun snapshotLargerThanTenMiBRestoresHoldingsWatchlistAndLegacyPayload() {
        val store = LocalImportStore(application)
        // A task-local stress run can exercise the accepted maximum without changing the routine fixture.
        val arguments = InstrumentationRegistry.getArguments()
        val payloadSize = arguments.getString("backupStressBytes")?.toInt() ?: (8 * 1024 * 1024 + 1)
        require(payloadSize in (8 * 1024 * 1024 + 1)..(50 * 1024 * 1024 - 33))
        val payload = ByteArray(payloadSize) { ' '.code.toByte() }
        payload[0] = '['.code.toByte()
        payload[payload.lastIndex] = ']'.code.toByte()
        store.saveHoldings(listOf(holding()))
        store.saveWatchlist(listOf(watchlist()))
        store.saveBackup(DvmBackupKind.RECORDS, payload)
        if (arguments.getString("backupStressAllKinds") == "true") {
            DvmBackupKind.entries.filter { it != DvmBackupKind.RECORDS }.forEach { kind ->
                store.saveBackup(kind, payload)
                android.util.Log.i("ReleaseAcceptance", "Saved synthetic ${kind.name}: ${payload.size} bytes")
            }
        }
        assertTrue("Fixture must exceed the previous read limit", snapshot.length() > 10L * 1024 * 1024)
        removeDeviceEncryptedPreferences()
        val restored = LocalImportStore(application)
        assertEquals(listOf(holding()), restored.loadHoldings())
        assertEquals(listOf(watchlist()), restored.loadWatchlist())
        assertTrue("The complete imported payload must be retained", payload.contentEquals(restored.readBackup(DvmBackupKind.RECORDS)))
        if (arguments.getString("backupStressAllKinds") == "true") {
            DvmBackupKind.entries.forEach { kind -> assertTrue(payload.contentEquals(restored.readBackup(kind))) }
        }
    }

    @Test fun malformedSnapshotIsReportedWithoutChangingTheFile() {
        for (json in listOf("{\"version\":1,\"holdings\":[", "{\"version\":2,\"holdings\":[]}")) {
            snapshot.writeText(json, Charsets.UTF_8)
            val original = snapshot.readBytes()
            assertThrows(IOException::class.java) { LocalImportStore(application).loadHoldings() }
            assertTrue(original.contentEquals(snapshot.readBytes()))
        }
    }

    @Test fun manyHoldingsAndTheExistingVersionOneFormatRemainReadable() {
        val holdings = (0 until 2_000).map(::holding)
        LocalImportStore(application).saveHoldings(holdings)
        val json = JSONObject(snapshot.readText(Charsets.UTF_8))
        assertEquals(1, json.getInt("version"))
        assertEquals(holdings.size, json.getJSONArray("holdings").length())
        assertTrue(json.has("watchlist"))
        assertTrue(json.has("dvmBackups"))
        removeDeviceEncryptedPreferences()
        assertEquals(holdings, LocalImportStore(application).loadHoldings())
    }

    @Test fun theExistingEncryptedLegacyFixtureStillImports() {
        val fixture = "44564D5631000102030405060708090A0B7CC569ACA4B657E9E16F8323CF5EBCE45E43"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val preview = DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, fixture)
        assertEquals(0, preview.itemCount)
        assertEquals("[]", preview.payload.toString(Charsets.UTF_8))
    }

    @Test fun aFailedSnapshotReplacementKeepsThePreviousCompleteBackup() {
        val lowSpaceDirectory = InstrumentationRegistry.getArguments().getString("lowSpaceDirectory")
        val target = lowSpaceDirectory?.let {
            require(it == application.baseContext.cacheDir.path + "/release-lowspace")
            File(it, "snapshot.json")
        } ?: snapshot
        val store = AutoBackupSnapshot(target)
        store.write(JSONArray().put(JSONObject().put("id", "original")), JSONArray()) { null }
        val original = target.readBytes()
        val failure = assertThrows(IOException::class.java) {
            store.write(JSONArray(), JSONArray()) {
                if (lowSpaceDirectory != null) ByteArray(2 * 1024 * 1024)
                else throw IOException("synthetic write failure")
            }
        }
        if (lowSpaceDirectory != null) {
            assertTrue("The bounded filesystem must actually be full",
                generateSequence<Throwable>(failure) { it.cause }.any {
                    it.message?.contains("ENOSPC") == true || it.message?.contains("No space left") == true
                })
        }
        assertTrue(original.contentEquals(target.readBytes()))
        assertEquals("original", store.readHoldings()!!.getJSONObject(0).getString("id"))
    }

    @Test fun committedPrimaryRemainsSuccessfulWhenSnapshotCannotBeUpdatedAndRetryRepairsOnlyBackup() {
        var warnings = 0
        val store = LocalImportStore(application) { warnings++ }
        val before = holding()
        val watched = watchlist()
        store.saveHoldings(listOf(before))
        store.saveWatchlist(listOf(watched))
        val originalSnapshot = snapshot.readBytes()
        val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
        val watchlistCiphertext = requireNotNull(prefs.getString("watchlist", null))

        // Simulate a failure after the primary commit, during backup preparation.
        // The previous portable snapshot and the unreadable user record must survive.
        assertTrue(prefs.edit().putString("watchlist", "unreadable-test-ciphertext").commit())
        val edited = before.copy(shares = 175)
        store.saveHoldings(listOf(edited))
        assertEquals(1, warnings)
        assertTrue(store.hasPendingAutoBackup())
        assertTrue(originalSnapshot.contentEquals(snapshot.readBytes()))
        assertEquals("unreadable-test-ciphertext", prefs.getString("watchlist", null))

        val recreated = LocalImportStore(application)
        assertEquals(listOf(edited), recreated.loadHoldings())
        assertTrue(recreated.hasPendingAutoBackup())
        assertFalse(recreated.retryPendingAutoBackup())
        assertTrue(originalSnapshot.contentEquals(snapshot.readBytes()))
        assertEquals(listOf(edited), recreated.loadHoldings())

        // File/keystore recovery happens outside the retry operation. Restore only the
        // synthetic peer ciphertext and retry the backup, not the additive primary edit.
        assertTrue(prefs.edit().putString("watchlist", watchlistCiphertext).commit())
        assertTrue(recreated.retryPendingAutoBackup())
        assertFalse(recreated.hasPendingAutoBackup())
        assertEquals(listOf(edited), recreated.loadHoldings())
        assertEquals(listOf(watched), recreated.loadWatchlist())
        assertEquals(175, AutoBackupSnapshot(snapshot).readHoldings()!!.getJSONObject(0).getInt("shares"))
        assertTrue(recreated.retryPendingAutoBackup())
    }

    @Test fun missingKeystoreAliasReadDoesNotCreateReplacementOrChangeCiphertext() {
        val alias = "diview.fixture.missing-key.${java.util.UUID.randomUUID()}"
        val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val store = LocalImportStore(application, alias) {}
            val fixture = JSONObject().put("message", "synthetic")
            store.saveFeedbackDraft(fixture)
            val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
            val original = requireNotNull(prefs.getString("feedback_draft", null))
            assertTrue(keys.containsAlias(alias))
            // Only this uniquely named fixture key is removed, never the app's real alias.
            keys.deleteEntry(alias)
            assertThrows(IllegalStateException::class.java) {
                LocalImportStore(application, alias) {}.loadFeedbackDraft()
            }
            assertFalse(keys.containsAlias(alias))
            assertEquals(original, prefs.getString("feedback_draft", null))
            assertThrows(IllegalStateException::class.java) {
                LocalImportStore(application, alias) {}.saveDriveImportUris(listOf("content://fixture"))
            }
            assertFalse(keys.containsAlias(alias))
            assertFalse(prefs.contains("drive_import_uris"))
            assertEquals(original, prefs.getString("feedback_draft", null))
            // Explicit reset of the test fixture enables a fresh legitimate save.
            assertTrue(prefs.edit().clear().commit())
            LocalImportStore(application, alias) {}.saveFeedbackDraft(fixture)
            assertEquals("synthetic", LocalImportStore(application, alias) {}.loadFeedbackDraft()!!.getString("message"))
        } finally {
            keys.deleteEntry(alias)
        }
    }

    @Test fun missingKeyCannotBeRecreatedByRestoringAbsentPeerFromPortableSnapshot() {
        val alias = "diview.fixture.transfer-key.${java.util.UUID.randomUUID()}"
        val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            val store = LocalImportStore(application, alias) {}
            val held = holding()
            val watched = watchlist()
            store.saveHoldings(listOf(held))
            store.saveWatchlist(listOf(watched))
            val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
            val original = requireNotNull(prefs.getString("holdings", null))
            val snapshotBytes = snapshot.readBytes()
            assertTrue(prefs.edit().remove("watchlist").commit())
            keys.deleteEntry(alias)
            val damaged = LocalImportStore(application, alias) {}
            assertThrows(IllegalStateException::class.java) { damaged.loadHoldings() }
            assertThrows(IllegalStateException::class.java) { damaged.loadWatchlist() }
            assertFalse(keys.containsAlias(alias))
            assertFalse(prefs.contains("watchlist"))
            assertEquals(original, prefs.getString("holdings", null))
            assertTrue(snapshotBytes.contentEquals(snapshot.readBytes()))

            // Normal Android device transfer excludes the entire encrypted prefs XML.
            // Simulate that transfer, retaining the portable snapshot and no prior key.
            assertTrue(prefs.edit().clear().commit())
            val transferred = LocalImportStore(application, alias) {}
            assertEquals(listOf(held), transferred.loadHoldings())
            assertEquals(listOf(watched), transferred.loadWatchlist())
            assertTrue(keys.containsAlias(alias))
        } finally {
            keys.deleteEntry(alias)
        }
    }

    @Test fun backupStatusTimestampAdvancesOnlyAfterVerifiedSnapshotAndRetryDoesNotEditPrimary() {
        val alias = "diview.fixture.backup-status.${java.util.UUID.randomUUID()}"
        val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
        var now = 1_700_000_000_000L
        fun store() = LocalImportStore(application, alias, { now }) {}
        fun primary() = prefs.all.filterKeys { !it.startsWith("auto_backup_") }
        try {
            assertEquals(LocalAutoBackupStatus(), store().localAutoBackupStatus())
            store().saveHoldings(listOf(holding()))
            store().saveWatchlist(listOf(watchlist()))
            saveOverrides(store())
            DvmBackupKind.entries.forEach { store().saveBackup(it, "fixture-${it.name}".toByteArray()) }
            val priorOverrides = AutoBackupSnapshot(snapshot).readOverrides()!!.toString()
            val verified = store().localAutoBackupStatus()
            assertFalse(verified.pending)
            assertEquals(now, verified.lastVerifiedAtMillis)
            val previous = snapshot.readBytes()
            val originalWatch = requireNotNull(prefs.getString("watchlist", null))
            assertTrue(prefs.edit().putString("watchlist", "synthetic-corruption").commit())
            now += 10_000
            store().saveHoldings(listOf(holding().copy(shares = 175)))
            assertTrue(store().localAutoBackupStatus().pending)
            assertEquals(verified.lastVerifiedAtMillis, store().localAutoBackupStatus().lastVerifiedAtMillis)
            assertTrue(previous.contentEquals(snapshot.readBytes()))

            // Recovery must remain explicit. Failed manual retry changes only status metadata.
            val damaged = primary()
            assertFalse(store().retryPendingAutoBackupFromSettings())
            assertEquals(damaged, primary())
            assertTrue(store().localAutoBackupStatus().recoveryRequired)
            assertEquals(verified.lastVerifiedAtMillis, store().localAutoBackupStatus().lastVerifiedAtMillis)
            assertTrue(previous.contentEquals(snapshot.readBytes()))

            // Repair the synthetic peer explicitly, then retry only the portable backup.
            assertTrue(prefs.edit().putString("watchlist", originalWatch).commit())
            val repairedPrimary = primary()
            now += 10_000
            assertTrue(store().retryPendingAutoBackupFromSettings())
            assertEquals(repairedPrimary, primary())
            assertEquals(LocalAutoBackupStatus(lastVerifiedAtMillis = now), store().localAutoBackupStatus())
            assertEquals(175, AutoBackupSnapshot(snapshot).readHoldings()!!.getJSONObject(0).getInt("shares"))
            assertEquals(1, AutoBackupSnapshot(snapshot).readWatchlist()!!.length())
            assertEquals(priorOverrides, AutoBackupSnapshot(snapshot).readOverrides()!!.toString())
            DvmBackupKind.entries.forEach {
                assertArrayEquals("fixture-${it.name}".toByteArray(), AutoBackupSnapshot(snapshot).readBackup(it))
            }
            val last = now
            now += 10_000
            assertTrue(store().retryPendingAutoBackupFromSettings())
            assertEquals(last, store().localAutoBackupStatus().lastVerifiedAtMillis)
        } finally {
            keys.deleteEntry(alias)
        }
    }

    @Test fun failedStatusCommitRetainsPreviousTimestampAndPendingMarker() {
        val alias = "diview.fixture.status-commit.${java.util.UUID.randomUUID()}"
        val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        var failTimestampCommit = false
        var now = 1_700_000_000_000L
        val context = object : android.content.ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val prefs = application.getSharedPreferences(name, mode)
                if (name != "local_import_store") return prefs
                return object : android.content.SharedPreferences by prefs {
                    override fun edit(): android.content.SharedPreferences.Editor {
                        val editor = prefs.edit()
                        var timestampEdited = false
                        return object : android.content.SharedPreferences.Editor by editor {
                            override fun remove(key: String?): android.content.SharedPreferences.Editor {
                                editor.remove(key)
                                return this
                            }
                            override fun putLong(key: String?, value: Long): android.content.SharedPreferences.Editor {
                                if (key == "auto_backup_last_verified_at_ms") timestampEdited = true
                                editor.putLong(key, value)
                                return this
                            }
                            override fun commit(): Boolean {
                                val result = editor.commit()
                                // Android may update in-memory preferences even when persistence fails.
                                return result && !(timestampEdited && failTimestampCommit)
                            }
                        }
                    }
                }
            }
        }
        try {
            val store = LocalImportStore(context, alias, { now }) {}
            store.saveHoldings(listOf(holding()))
            val previous = now
            now += 10_000
            failTimestampCommit = true
            store.saveHoldings(listOf(holding().copy(shares = 123)))
            assertEquals(LocalAutoBackupStatus(pending = true, lastVerifiedAtMillis = previous), store.localAutoBackupStatus())
            assertEquals(123, store.loadHoldings()!!.single().shares)
            failTimestampCommit = false
            assertTrue(store.retryPendingAutoBackupFromSettings())
            assertEquals(LocalAutoBackupStatus(lastVerifiedAtMillis = now), store.localAutoBackupStatus())
        } finally {
            keys.deleteEntry(alias)
        }
    }

    @Test fun manualBackupRetryRefusesSnapshotOnlyDataAndLegacyTimestampRemainsUnknown() {
        val store = LocalImportStore(application)
        store.saveHoldings(listOf(holding()))
        store.saveWatchlist(listOf(watchlist()))
        store.saveBackup(DvmBackupKind.STOCKS, "synthetic".toByteArray())
        val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
        val first = snapshot.readBytes()
        // Simulate migration from a version that did not store verified timestamps.
        assertTrue(prefs.edit().remove("auto_backup_last_verified_at_ms").commit())
        assertNull(LocalImportStore(application).localAutoBackupStatus().lastVerifiedAtMillis)
        assertTrue(first.contentEquals(snapshot.readBytes()))

        // An absent peer may still exist in the previous portable file. A backup-only
        // retry cannot restore it, nor overwrite the old file with an empty substitute.
        assertTrue(prefs.edit().remove("watchlist").putBoolean("auto_backup_pending", true).commit())
        val primary = prefs.all.filterKeys { !it.startsWith("auto_backup_") }
        val recreated = LocalImportStore(application)
        assertFalse(recreated.retryPendingAutoBackupFromSettings())
        assertEquals(primary, prefs.all.filterKeys { !it.startsWith("auto_backup_") })
        assertFalse(prefs.contains("watchlist"))
        assertTrue(recreated.localAutoBackupStatus().recoveryRequired)
        assertTrue(recreated.localAutoBackupStatus().pending)
        assertNull(recreated.localAutoBackupStatus().lastVerifiedAtMillis)
        assertTrue(first.contentEquals(snapshot.readBytes()))
    }

    @Test fun savingImmediatelyAfterTransferRetainsAllFourLegacyPayloads() {
        val original = LocalImportStore(application)
        original.saveHoldings(listOf(holding()))
        DvmBackupKind.entries.forEach { original.saveBackup(it, "[${it.ordinal}]".toByteArray()) }
        removeDeviceEncryptedPreferences()
        LocalImportStore(application).saveHoldings(listOf(holding(1)))
        removeDeviceEncryptedPreferences()
        val restored = LocalImportStore(application)
        assertEquals(listOf(holding(1)), restored.loadHoldings())
        DvmBackupKind.entries.forEach { kind ->
            assertEquals("[${kind.ordinal}]", restored.readBackup(kind)!!.toString(Charsets.UTF_8))
        }
    }

    @Test fun keystoreRetainsEveryChunkAndStillRejectsTampering() {
        val store = LocalImportStore(application)
        val draft = JSONObject().put("message", "x".repeat(3 * 64 * 1024 + 1))
        store.saveFeedbackDraft(draft)
        val preferences = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
        val sealed = android.util.Base64.decode(preferences.getString("feedback_draft", null), android.util.Base64.NO_WRAP)
        assertEquals("IV plus complete ciphertext plus authentication tag", draft.toString().toByteArray(Charsets.UTF_8).size + 28, sealed.size)
        assertTrue("Every original byte must survive", draft.toString() == store.loadFeedbackDraft()?.toString())
        sealed[sealed.lastIndex] = (sealed.last().toInt() xor 1).toByte()
        assertTrue(preferences.edit().putString("feedback_draft", android.util.Base64.encodeToString(sealed, android.util.Base64.NO_WRAP)).commit())
        assertThrows(javax.crypto.AEADBadTagException::class.java) { store.loadFeedbackDraft() }
    }

    @Test fun interruptedLegacyAtomicWriteRecoversThePreviousSnapshot() {
        LocalImportStore(application).saveHoldings(listOf(holding()))
        val original = snapshot.readBytes()
        File(snapshot.path + ".bak").writeBytes(original)
        snapshot.writeText("{\"version\":1,", Charsets.UTF_8)
        removeDeviceEncryptedPreferences()
        assertEquals(listOf(holding()), LocalImportStore(application).loadHoldings())
        assertTrue(original.contentEquals(snapshot.readBytes()))
    }

    @Test fun invalidTransferredWatchlistIsRejectedBeforeSavingEncryptedData() {
        LocalImportStore(application).saveWatchlist(listOf(watchlist()))
        removeDeviceEncryptedPreferences()
        val invalid = JSONObject(snapshot.readText(Charsets.UTF_8))
        invalid.getJSONArray("watchlist").getJSONObject(0).put("targetYield", -1.0)
        snapshot.writeText(invalid.toString(), Charsets.UTF_8)
        val original = snapshot.readBytes()
        assertThrows(IllegalArgumentException::class.java) { LocalImportStore(application).loadWatchlist() }
        assertFalse(application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE).contains("watchlist"))
        assertTrue(original.contentEquals(snapshot.readBytes()))
    }

    private val benefits = mapOf("1306" to listOf(ShareholderBenefit("検証優待", "1000")))
    private val excludedCodes = setOf("1306", "AAPL")
    private val climate = mapOf("1306" to StockClimate.DEFENSIVE)
    private val history = mapOf(
        "1306" to listOf(DividendHistoryOverride(2025, 1000.0, 80.0, true, true)),
        "9202" to listOf(DividendHistoryOverride(2024, 1234.0, 12.0, true, true)),
        "92025" to listOf(DividendHistoryOverride(2025, 2345.0, null, true, true))
    )

    private fun saveOverrides(store: LocalImportStore) {
        store.saveShareholderBenefits(benefits)
        store.saveStockClimateOverrides(climate)
        store.saveDividendHistoryOverrides(history)
        store.saveYieldExcludedCodes(excludedCodes)
    }

    private fun assertOverrides(store: LocalImportStore) {
        assertEquals(benefits, store.loadShareholderBenefits())
        assertEquals(climate, store.loadStockClimateOverrides())
        assertEquals(history, store.loadDividendHistoryOverrides())
        assertEquals(excludedCodes, store.loadYieldExcludedCodes())
    }

    @Test fun allManualOverridesSurviveDevicePreferenceRemoval() {
        val store = LocalImportStore(application)
        saveOverrides(store)
        store.saveFeedbackDraft(JSONObject().put("email", "fixture@example.invalid").put("message", "検証下書き"))
        val json = JSONObject(snapshot.readText())
        assertEquals(1, json.getInt("version"))
        assertEquals(4, json.getJSONObject("overrides").length())
        assertFalse("Contact drafts must stay out of portable backups", snapshot.readText().contains("fixture@example.invalid"))
        removeDeviceEncryptedPreferences()
        assertOverrides(LocalImportStore(application))
        assertNull(LocalImportStore(application).loadFeedbackDraft())
    }

    @Test fun yieldExclusionsSurvivePortableBackupRoundTrip() {
        val exported = DvmBackupExporter.exportExtras(benefits, climate, history, yieldExcludedCodes = excludedCodes)
        val preview = DvmBackupImporter.parse(DvmBackupKind.DIVIEW_EXTRAS.fileName, exported)
        assertEquals(excludedCodes, preview.extras.yieldExcludedCodes)
    }

    @Test fun savingHoldingsImmediatelyAfterTransferKeepsEveryManualOverride() {
        saveOverrides(LocalImportStore(application))
        removeDeviceEncryptedPreferences()
        LocalImportStore(application).saveHoldings(listOf(holding()))
        removeDeviceEncryptedPreferences()
        assertOverrides(LocalImportStore(application))
    }

    @Test fun editingOneOverrideAfterTransferKeepsTheOtherTwo() {
        saveOverrides(LocalImportStore(application))
        removeDeviceEncryptedPreferences()
        val replacement = mapOf("1306" to StockClimate.CYCLICAL)
        LocalImportStore(application).saveStockClimateOverrides(replacement)
        removeDeviceEncryptedPreferences()
        val restored = LocalImportStore(application)
        assertEquals(benefits, restored.loadShareholderBenefits())
        assertEquals(replacement, restored.loadStockClimateOverrides())
        assertEquals(history, restored.loadDividendHistoryOverrides())
        assertEquals(excludedCodes, restored.loadYieldExcludedCodes())
    }

    @Test fun olderVersionOneWithoutOptionalOverridesRetainsItsData() {
        LocalImportStore(application).saveHoldings(listOf(holding()))
        LocalImportStore(application).saveWatchlist(listOf(watchlist()))
        val old = JSONObject(snapshot.readText()).apply { remove("overrides") }
        snapshot.writeText(old.toString())
        removeDeviceEncryptedPreferences()
        val restored = LocalImportStore(application)
        assertEquals(listOf(holding()), restored.loadHoldings())
        assertEquals(listOf(watchlist()), restored.loadWatchlist())
        assertTrue(restored.loadShareholderBenefits().isEmpty())
        assertTrue(restored.loadStockClimateOverrides().isEmpty())
        assertTrue(restored.loadDividendHistoryOverrides().isEmpty())
        assertTrue(restored.loadYieldExcludedCodes().isEmpty())
    }

    @Test fun missingRequiredFieldsAndWrongRootTypesNeverBecomeEmptyRestores() {
        LocalImportStore(application).saveHoldings(listOf(holding()))
        val valid = snapshot.readText()
        removeDeviceEncryptedPreferences()
        for (field in listOf("holdings", "watchlist", "dvmBackups")) {
            for (wrongType in listOf(false, true)) {
                val invalid = JSONObject(valid).apply { if (wrongType) put(field, 123) else remove(field) }
                snapshot.writeText(invalid.toString())
                val original = snapshot.readBytes()
                assertThrows(IOException::class.java) { LocalImportStore(application).loadHoldings() }
                assertTrue(original.contentEquals(snapshot.readBytes()))
            }
        }
    }

    @Test fun malformedOverrideGroupsAreNotReplacedWithEmptyMaps() {
        saveOverrides(LocalImportStore(application))
        val valid = snapshot.readText()
        removeDeviceEncryptedPreferences()
        for (key in listOf("shareholder_benefits", "stock_climate_overrides", "dividend_history_overrides", "yield_excluded_codes")) {
            val invalid = JSONObject(valid).apply { getJSONObject("overrides").put(key, "invalid") }
            snapshot.writeText(invalid.toString())
            val original = snapshot.readBytes()
            assertThrows(IOException::class.java) { LocalImportStore(application).loadShareholderBenefits() }
            assertTrue(original.contentEquals(snapshot.readBytes()))
        }
    }

    @Test fun resetDoesNotResurrectTransferredManualOverrides() {
        val store = LocalImportStore(application)
        saveOverrides(store)
        removeDeviceEncryptedPreferences()
        assertOverrides(store)
        store.clear()
        assertTrue(store.loadShareholderBenefits().isEmpty())
        assertTrue(store.loadStockClimateOverrides().isEmpty())
        assertTrue(store.loadDividendHistoryOverrides().isEmpty())
        assertTrue(store.loadYieldExcludedCodes().isEmpty())
        assertFalse(snapshot.exists())
    }
}
