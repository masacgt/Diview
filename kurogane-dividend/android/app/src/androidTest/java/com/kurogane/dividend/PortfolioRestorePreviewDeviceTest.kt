package com.kurogane.dividend

import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kurogane.dividend.data.*
import com.kurogane.dividend.model.*
import com.kurogane.dividend.viewmodel.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class PortfolioRestorePreviewDeviceTest {
    private val app = AuditApplication()
    private val store = LocalImportStore(app)
    private val models = ViewModelStore()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val code = "7203"
    private val source = RestoreSource("fixture", "2026-12-31", "fixture-generation")

    @Before fun prepare() = seedReviewPortfolio(app)
    @After fun cleanup() {
        instrumentation.runOnMainSync { models.clear() }
        app.cleanUp()
    }

    private suspend fun model(): DividendViewModel = withContext(Dispatchers.Main) {
        DividendViewModel(app, false, CloudflareMarketRepository("https://example.com") { throw IOException("offline fixture") },
            notificationScheduler = { _, _ -> }).also { models.put("restore-preview", it); it.awaitRestoration() }
    }
    private fun currentState() = RestorePortfolioState(store.loadHoldings().orEmpty(), store.loadWatchlist().orEmpty(),
        store.loadShareholderBenefits(), store.loadYieldExcludedCodes(), store.loadStockClimateOverrides(), store.loadDividendHistoryOverrides())
    private fun incoming(shares: Int): DvmBackupPreview {
        val old = store.loadHoldings()!!.single { it.code == code }
        return DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, DvmBackupExporter.export(listOf(old.copy(shares = shares))))
    }

    @Test fun previewIsReadOnlyAndConfirmedMergePreservesAbsentAndManualData() = runBlocking {
        val manual = DividendHistoryOverride(2023, 2500.0, 70.0, true, true)
        store.saveDividendHistoryOverrides(mapOf(code to listOf(manual)))
        val vm = model()
        val before = store.portfolioRestoreToken()
        val initial = vm.holdings.value.associateBy { it.code }
        val preview = vm.previewDvmRestore(listOf(incoming(137)), source)
        assertEquals(RestoreCounts(replaced = 1, retained = 2), preview.holdings)
        assertEquals(before, store.portfolioRestoreToken())
        assertFalse(vm.hasPreRestoreRecovery())
        assertEquals(100, vm.holdings.value.single { it.code == code }.shares)
        // Cancel means discard this plan. Another preview still has no write side effect.
        val confirmed = vm.previewDvmRestore(listOf(incoming(137)), source)
        vm.applyDvmRestore(confirmed)
        assertEquals(137, store.loadHoldings()!!.single { it.code == code }.shares)
        assertEquals(initial.getValue(code).id, store.loadHoldings()!!.single { it.code == code }.id)
        assertEquals(initial.keys, store.loadHoldings()!!.map { it.code }.toSet())
        assertEquals(listOf(manual), store.loadDividendHistoryOverrides().getValue(code))
        assertTrue(vm.hasPreRestoreRecovery())
        val recovery = File(app.noBackupFilesDir, "diview_pre_restore.enc")
        assertTrue(recovery.isFile)
        assertFalse(recovery.readText().contains("トヨタ"))
        assertFalse(recovery.readText().contains("holdings"))
        // VM restoration deliberately saves holdings/watchlist again with fresh AES-GCM nonces.
        val reopened = model()
        assertTrue(reopened.hasPreRestoreRecovery())
        assertTrue(reopened.recoverPreviousDvmRestore())
        assertEquals(100, store.loadHoldings()!!.single { it.code == code }.shares)
        assertEquals(initial.getValue(code).id, store.loadHoldings()!!.single { it.code == code }.id)
        assertEquals(listOf(manual), store.loadDividendHistoryOverrides().getValue(code))
    }

    @Test fun stalePreviewDoesNotOverwriteAnInterveningEdit() = runBlocking {
        val vm = model()
        val preview = vm.previewDvmRestore(listOf(incoming(137)), source)
        withContext(Dispatchers.Main) { assertTrue(vm.updateHolding(code, 125, 2000.0)) }
        try { vm.applyDvmRestore(preview); fail("stale plan must fail") }
        catch (_: StaleRestorePreviewException) {}
        assertEquals(125, vm.holdings.value.single { it.code == code }.shares)
        assertFalse(vm.hasPreRestoreRecovery())
    }

    @Test fun checkpointIsIndependentlyEncryptedAndRecoveryRestoresPreviousPayloadWithoutResurrection() {
        val before = currentState()
        val backup = incoming(137)
        val preview = planRestore(listOf(backup), source, before, store.portfolioRestoreToken())
        val prepared = store.preparePortfolioRestore(preview.token, preview.before, preview.next, preview.backups)
        assertFalse(store.hasPreRestoreRecovery())
        assertTrue(store.commitPortfolioRestore(prepared))
        assertTrue(store.retryPendingAutoBackup())
        assertEquals(137, store.loadHoldings()!!.single { it.code == code }.shares)
        assertNotNull(store.readBackup(DvmBackupKind.STOCKS))
        // Recreate the encrypted store and simulate an unchanged startup save with fresh nonce and derived metrics.
        val reopened = LocalImportStore(app)
        reopened.saveHoldings(reopened.loadHoldings()!!.map { it.copy(nextPayoutTiming = "derived", yieldRate = 0.0) })
        reopened.saveWatchlist(reopened.loadWatchlist()!!.map { it.copy(payoutTiming = "derived") })
        assertTrue(reopened.recoverPreRestorePortfolio())
        assertTrue(store.retryPendingAutoBackup())
        assertEquals(before.holdings, store.loadHoldings())
        assertEquals(before.watchlist, store.loadWatchlist())
        assertNull(store.readBackup(DvmBackupKind.STOCKS))
        assertFalse(store.hasPendingAutoBackup())
    }

    @Test fun checkpointFailureAndStaleStoreTokenLeavePrimaryUnchanged() {
        val before = currentState()
        val preview = planRestore(listOf(incoming(137)), source, before, store.portfolioRestoreToken())
        val prepared = store.preparePortfolioRestore(preview.token, preview.before, preview.next, preview.backups)
        val blocked = File(app.noBackupFilesDir, "diview_pre_restore.enc")
        assertTrue(blocked.mkdir())
        // A nonempty directory blocks even AtomicFile's replacement/rename path.
        File(blocked, "obstruction").writeText("synthetic")
        try { store.commitPortfolioRestore(prepared); fail("checkpoint write should fail") } catch (_: Exception) {}
        assertEquals(before.holdings, store.loadHoldings())
        assertNull(store.readBackup(DvmBackupKind.STOCKS))
        File(blocked, "obstruction").delete(); blocked.delete()
        store.saveYieldExcludedCodes(setOf("2914"))
        assertFalse(store.commitPortfolioRestore(prepared))
        assertEquals(setOf("2914"), store.loadYieldExcludedCodes())
        assertEquals(before.holdings, store.loadHoldings())
    }

    @Test fun recoveryRefusesLaterIndependentPortfolioChanges() {
        val before = currentState()
        val preview = planRestore(listOf(incoming(137)), source, before, store.portfolioRestoreToken())
        assertTrue(store.commitPortfolioRestore(store.preparePortfolioRestore(preview.token, preview.before, preview.next, preview.backups)))
        store.saveHoldings(store.loadHoldings()!!.map { if (it.code == code) it.copy(shares = 155) else it })
        assertFalse(store.recoverPreRestorePortfolio())
        assertEquals(155, store.loadHoldings()!!.single { it.code == code }.shares)
        assertTrue(store.hasPreRestoreRecovery())
    }
}
