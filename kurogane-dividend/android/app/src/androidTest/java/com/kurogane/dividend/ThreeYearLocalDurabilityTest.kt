package com.kurogane.dividend

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kurogane.dividend.data.*
import com.kurogane.dividend.model.*
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.time.Instant
import java.util.UUID

/** A single synthetic three-year storage timeline, using the real app store and restore flow.
 *  Only the backup timestamp advances; Android's wall clock, provider and personal data are untouched. */
@RunWith(AndroidJUnit4::class)
class ThreeYearLocalDurabilityTest {
    @Test fun verifiedBackupSurvivesThreeVirtualYearsAndRestoresOnlyFromExplicitInput() = runBlocking {
        val application = AuditApplication()
        val transferApp = AuditApplication()
        val importApp = AuditApplication()
        val modelStore = ViewModelStore()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val alias = "diview.fixture.endurance.${UUID.randomUUID()}"
        val transferAlias = "diview.fixture.endurance-transfer.${UUID.randomUUID()}"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        var now = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
        fun advance(date: String) { now = Instant.parse("${date}T00:00:00Z").toEpochMilli() }
        fun store() = LocalImportStore(application, alias, { now }) {}
        val prefs = application.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
        val snapshot = File(application.filesDir, "diview_auto_backup.json")
        fun primaryBytes() = prefs.all.filterKeys { !it.startsWith("auto_backup_") }

        val code = "7203"
        var held = Holding(
            id = "endurance-synthetic-7203", code = code, name = "耐久検証銘柄",
            sector = "輸送用機器", market = "東証", category = Category.JAPAN,
            price = 2000.0, shares = 100, acqPrice = 1000.0, dps = 80.0,
            yieldRate = 4.0, yoc = 8.0, nextPayoutTiming = "6月", nextPayoutAmount = "¥4,000",
            dividendMonths = listOf(6, 12), dividendType = "配当金", accountType = "複数口座",
            dailyChange = "—", isPositive = true, taxFreeShares = 20
        )
        var watched = WatchlistStock(
            code = "2914", name = "耐久監視銘柄", market = "東証", sector = "食料品",
            category = "jp", price = 100.0, dps = 0.0, currentYield = 0.0,
            targetYield = 4.0, targetPrice = 0.0, dailyChange = "—", isPositive = true,
            payoutMonths = emptyList(), payoutTiming = "無配", desc = "合成データ",
            alertEnabled = true, defaultShares = 15, isNoDividendConfirmed = true
        )
        val benefits = mapOf(code to listOf(ShareholderBenefit("検証優待", "1000")))
        val climates = mapOf(code to StockClimate.DEFENSIVE)
        val excluded = setOf(code)
        var history = listOf(DividendHistoryOverride(2026, 1900.0, 70.0, true, true))
        var payloads: Map<DvmBackupKind, ByteArray> = emptyMap()

        fun persistPortablePayloads(local: LocalImportStore) {
            val stocks = DvmBackupExporter.export(listOf(held))
            val extras = DvmBackupExporter.exportExtras(benefits, climates, mapOf(code to history), listOf(watched), excluded)
            payloads = DvmBackupKind.entries.associateWith { kind ->
                when (kind) {
                    DvmBackupKind.STOCKS -> DvmBackupImporter.decrypt(stocks)
                    DvmBackupKind.DIVIEW_EXTRAS -> DvmBackupImporter.decrypt(extras)
                    // Legacy auxiliary payloads are opaque in this storage path; retain bytes, not invented data.
                    else -> JSONArray().put(JSONObject().put("synthetic", kind.name)).toString().toByteArray()
                }.also { local.saveBackup(kind, it) }
            }
        }

        fun assertPersisted(local: LocalImportStore) {
            assertEquals(listOf(held), local.loadHoldings())
            assertEquals(listOf(watched), local.loadWatchlist())
            assertEquals(benefits, local.loadShareholderBenefits())
            assertEquals(climates, local.loadStockClimateOverrides())
            assertEquals(excluded, local.loadYieldExcludedCodes())
            assertEquals(mapOf(code to history), local.loadDividendHistoryOverrides())
            payloads.forEach { (kind, bytes) -> assertArrayEquals(kind.name, bytes, local.readBackup(kind)) }
        }

        fun assertVerified(local: LocalImportStore) {
            assertPersisted(local)
            assertEquals(LocalAutoBackupStatus(lastVerifiedAtMillis = now), local.localAutoBackupStatus())
        }

        try {
            // Year 1: normal saves and recreation retain identity, amounts and manual edits.
            store().also { local ->
                local.saveHoldings(listOf(held))
                local.saveWatchlist(listOf(watched))
                local.saveShareholderBenefits(benefits)
                local.saveStockClimateOverrides(climates)
                local.saveYieldExcludedCodes(excluded)
                local.saveDividendHistoryOverrides(mapOf(code to history))
                persistPortablePayloads(local)
            }
            assertVerified(store())
            advance("2027-12-31")
            held = held.copy(shares = 125, taxFreeShares = 25, acqPrice = 1050.0)
            history = history + DividendHistoryOverride(2027, 2100.0, 82.5, true, true)
            watched = watched.copy(targetYield = 4.5)
            store().saveHoldings(listOf(held))
            store().saveWatchlist(listOf(watched))
            store().saveDividendHistoryOverrides(mapOf(code to history))
            assertVerified(store())
            val lastGood = snapshot.readBytes()
            val lastGoodTime = now
            val peerCiphertext = requireNotNull(prefs.getString("watchlist", null))

            // Year 2 leap day: a peer read failure occurs after the primary edit commits.
            advance("2028-02-29")
            assertTrue(prefs.edit().putString("watchlist", "synthetic-unreadable-peer").commit())
            held = held.copy(shares = 137, acqPrice = 1125.0)
            history = history + DividendHistoryOverride(2028, 2300.0, null, true, true)
            store().saveHoldings(listOf(held))
            store().saveDividendHistoryOverrides(mapOf(code to history))
            val stale = store().localAutoBackupStatus()
            assertTrue(stale.pending)
            assertEquals(lastGoodTime, stale.lastVerifiedAtMillis)
            assertEquals(listOf(held), store().loadHoldings())
            assertEquals(mapOf(code to history), store().loadDividendHistoryOverrides())
            assertTrue(lastGood.contentEquals(snapshot.readBytes()))

            // Year 3: long lapse and fresh instances. Retrying never edits or auto-restores primary.
            advance("2029-06-01")
            val recreated = store()
            val damagedPrimary = primaryBytes()
            assertEquals(lastGoodTime, recreated.localAutoBackupStatus().lastVerifiedAtMillis)
            assertFalse(recreated.retryPendingAutoBackupFromSettings())
            assertTrue(recreated.localAutoBackupStatus().recoveryRequired)
            assertEquals(damagedPrimary, primaryBytes())
            assertTrue(lastGood.contentEquals(snapshot.readBytes()))
            // Explicit repair of the synthetic peer, then user-equivalent backup retry.
            assertTrue(prefs.edit().putString("watchlist", peerCiphertext).commit())
            val repairedPrimary = primaryBytes()
            assertTrue(store().retryPendingAutoBackupFromSettings())
            assertEquals(repairedPrimary, primaryBytes())
            assertVerified(store())
            assertEquals(137, AutoBackupSnapshot(snapshot).readHoldings()!!.getJSONObject(0).getInt("shares"))

            advance("2029-12-31")
            held = held.copy(shares = 160, taxFreeShares = 40, acqPrice = 1200.0)
            history = history + DividendHistoryOverride(2029, 2500.0, 95.0, true, true)
            watched = watched.copy(targetYield = 5.0, defaultShares = 25)
            store().saveHoldings(listOf(held))
            store().saveWatchlist(listOf(watched))
            store().saveDividendHistoryOverrides(mapOf(code to history))
            persistPortablePayloads(store())
            assertVerified(store())

            // User-owned portable backup fixture, captured while the local data is healthy.
            val verifiedTransfer = snapshot.readBytes()
            val stocksFile = DvmBackupExporter.export(listOf(held))
            val extrasFile = DvmBackupExporter.exportExtras(benefits, climates, mapOf(code to history), listOf(watched), excluded)

            // Simulated keystore loss: remove ONLY the uniquely named fixture alias.
            keys.deleteEntry(alias)
            assertTrue(prefs.edit().putBoolean("auto_backup_pending", true).commit())
            val keyLossPrimary = primaryBytes()
            assertThrows(IllegalStateException::class.java) { store().loadHoldings() }
            assertThrows(IllegalStateException::class.java) { store().saveHoldings(listOf(held.copy(shares = 999))) }
            assertFalse(store().retryPendingAutoBackupFromSettings())
            assertTrue(store().localAutoBackupStatus().recoveryRequired)
            assertFalse(keys.containsAlias(alias))
            assertEquals(keyLossPrimary, primaryBytes())
            assertTrue(verifiedTransfer.contentEquals(snapshot.readBytes()))

            // Fresh transfer destination with a corrupt portable file: fail closed, no primary writes.
            val transferFile = File(transferApp.filesDir, "diview_auto_backup.json")
            val damagedSnapshot = """{"version":1,"holdings":[""".toByteArray()
            transferFile.writeBytes(damagedSnapshot)
            val transferPrefs = transferApp.getSharedPreferences("local_import_store", Context.MODE_PRIVATE)
            fun transferStore() = LocalImportStore(transferApp, transferAlias, { now }) {}
            assertThrows(IOException::class.java) { transferStore().loadHoldings() }
            assertTrue(transferPrefs.all.isEmpty())
            assertFalse(keys.containsAlias(transferAlias))
            assertTrue(damagedSnapshot.contentEquals(transferFile.readBytes()))

            // Explicit user-choice transfer fixture: select the previous verified file.
            // This is not an automatic recovery or reset of the damaged source store.
            transferFile.writeBytes(verifiedTransfer)
            assertPersisted(transferStore())
            assertEquals(held.id, transferStore().loadHoldings()!!.single().id)
            assertTrue(keys.containsAlias(transferAlias))
            assertNull(transferStore().localAutoBackupStatus().lastVerifiedAtMillis)
            assertEquals(keyLossPrimary, primaryBytes())

            // Explicit DVM import, through the actual ViewModel user entry point into a fresh
            // synthetic app. Its legacy contract preserves holdings/account quantities, cost
            // and portable extras; internal IDs and live quote fields are not imported guarantees.
            lateinit var vm: DividendViewModel
            instrumentation.runOnMainSync {
                vm = DividendViewModel(importApp, false, CloudflareMarketRepository("https://example.com") {
                    throw IOException("offline synthetic fixture")
                }, notificationScheduler = { _, _ -> })
                modelStore.put("explicit-endurance-restore", vm)
            }
            vm.awaitRestoration()
            assertTrue(vm.holdings.value.isEmpty())
            val previews = listOf(
                DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, stocksFile),
                DvmBackupImporter.parse(DvmBackupKind.DIVIEW_EXTRAS.fileName, extrasFile)
            )
            withContext(Dispatchers.Main) { vm.importDvmBackups(previews) }
            val imported = LocalImportStore(importApp)
            val received = imported.loadHoldings()!!.single()
            assertEquals(code, received.code)
            assertEquals(held.shares, received.shares)
            assertEquals(held.acqPrice, received.acqPrice, 0.0)
            assertEquals(held.effectiveTaxFreeShares, received.effectiveTaxFreeShares)
            assertEquals(benefits, imported.loadShareholderBenefits())
            assertEquals(climates, imported.loadStockClimateOverrides())
            assertEquals(excluded, imported.loadYieldExcludedCodes())
            assertEquals(mapOf(code to history), imported.loadDividendHistoryOverrides())
            val receivedWatch = imported.loadWatchlist()!!.single { it.code == watched.code }
            assertEquals(watched.targetYield, receivedWatch.targetYield, 0.0)
            assertEquals(watched.defaultShares, receivedWatch.defaultShares)
            assertEquals(watched.alertEnabled, receivedWatch.alertEnabled)
            assertEquals(watched.isNoDividendConfirmed, receivedWatch.isNoDividendConfirmed)
            assertEquals(keyLossPrimary, primaryBytes())
            assertTrue(verifiedTransfer.contentEquals(snapshot.readBytes()))
        } finally {
            instrumentation.runOnMainSync { modelStore.clear() }
            keys.deleteEntry(alias)
            keys.deleteEntry(transferAlias)
            application.cleanUp()
            transferApp.cleanUp()
            importApp.cleanUp()
        }
    }
}