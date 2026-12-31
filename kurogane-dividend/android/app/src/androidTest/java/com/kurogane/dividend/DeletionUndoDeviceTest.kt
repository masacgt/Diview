package com.kurogane.dividend

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.DividendHistoryOverride
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.model.AcquisitionJpyBasis
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.ui.components.DeletionUndoPresenter
import com.kurogane.dividend.ui.components.DiviewSnackbarHost
import com.kurogane.dividend.ui.screens.AssetManagementScreen
import com.kurogane.dividend.ui.screens.StockDetailScreen
import com.kurogane.dividend.ui.screens.WatchlistScreen
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** Real feature screens under a stable root host; all data and market transport are synthetic/offline. */
@RunWith(AndroidJUnit4::class)
class DeletionUndoDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val app = AuditApplication()
    private val models = ViewModelStore()
    private val store = LocalImportStore(app)
    @Before fun prepare() = seedReviewPortfolio(app)
    @After fun cleanup() { compose.runOnIdle { models.clear() }; app.cleanUp() }

    private fun model(marketAttempts: java.util.concurrent.atomic.AtomicInteger? = null): DividendViewModel {
        lateinit var vm: DividendViewModel
        compose.runOnIdle {
            vm = DividendViewModel(app, false, CloudflareMarketRepository("https://example.com") {
                marketAttempts?.incrementAndGet()
                throw IOException("offline deletion fixture")
            }, notificationScheduler = { _, _ -> })
            models.put("deletion-undo", vm)
        }
        runBlocking { vm.awaitRestoration() }
        return vm
    }

    private fun showRoot(vm: DividendViewModel, route: androidx.compose.runtime.MutableState<String>) {
        compose.setContent { KuroganeDividendTheme {
            val host = remember { SnackbarHostState() }
            DeletionUndoPresenter(vm, host)
            Scaffold(snackbarHost = { DiviewSnackbarHost(host) }) { padding ->
                Box(Modifier.padding(padding)) {
                    when (route.value) {
                        "assets" -> AssetManagementScreen(vm, sharedSnackbarHostState = host)
                        "watchlist" -> WatchlistScreen(vm, rootHandlesDeletionUndo = true)
                        "detail" -> StockDetailScreen("7203", vm, rootHandlesDeletionUndo = true)
                        else -> Text("別の画面")
                    }
                }
            }
        } }
    }

    private fun undoAcrossRoute(route: androidx.compose.runtime.MutableState<String>, vm: DividendViewModel) {
        compose.runOnIdle { route.value = "other" }
        compose.onNodeWithText("別の画面").assertExists()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("元に戻す").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("元に戻す").performClick()
        compose.waitUntil(5_000) { vm.pendingDeletionUndo.value.isEmpty() }
    }

    @Test fun confirmedAssetDeletionCanBeUndoneOnAnotherScreenAndCancelDoesNotDelete() {
        val override = DividendHistoryOverride(2023, 2000.0, 75.0, true, true)
        store.saveDividendHistoryOverrides(mapOf("7203" to listOf(override)))
        val vm = model()
        val original = vm.holdings.value.single { it.code == "7203" }
        val route = mutableStateOf("assets")
        showRoot(vm, route)
        val card = hasTestTag("holding_card_${original.id}")
        fun openDelete() {
            compose.onNodeWithTag("asset_management_list").performScrollToNode(card)
            compose.onNode(card).performTouchInput { swipeLeft() }
            compose.onNode(hasText("削除") and hasAnyAncestor(card)).performClick()
            compose.onNodeWithText("保有銘柄を削除しますか？").assertExists()
        }
        openDelete()
        compose.onNodeWithText("キャンセル").performClick()
        assertTrue(vm.pendingDeletionUndo.value.isEmpty())
        assertEquals(original, vm.holdings.value.single { it.code == original.code })
        openDelete()
        compose.onNode(hasText("削除") and hasClickAction() and !hasAnyAncestor(card)).performClick()
        assertTrue(vm.holdings.value.none { it.code == original.code })
        assertEquals(listOf(override), vm.dividendHistoryOverrides.value.getValue(original.code))
        undoAcrossRoute(route, vm)
        val restored = vm.holdings.value.single { it.code == original.code }
        assertEquals(original.id, restored.id)
        assertEquals(original.shares, restored.shares)
        assertEquals(original.taxFreeShares, restored.taxFreeShares)
        compose.waitUntil(10_000) { store.loadHoldings()!!.any { it.id == original.id } }
        assertEquals(listOf(override), store.loadDividendHistoryOverrides().getValue(original.code))
    }

    @Test fun watchlistSwipeUndoSurvivesLeavingWatchlist() {
        val vm = model()
        val original = vm.watchlist.value.single { it.code == "7203" }
        val route = mutableStateOf("watchlist")
        showRoot(vm, route)
        val card = hasTestTag("watchlist_card_7203")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(card)
        compose.onNode(card).performTouchInput { swipeLeft() }
        compose.onNode(hasText("削除") and hasAnyAncestor(card)).performClick()
        assertTrue(vm.watchlist.value.none { it.code == original.code })
        undoAcrossRoute(route, vm)
        assertEquals(original, vm.watchlist.value.single { it.code == original.code })
        compose.waitUntil(10_000) { store.loadWatchlist()!!.any { it.code == original.code } }
    }

    @Test fun detailBookmarkRemovalUsesTheSameRootUndo() {
        val vm = model()
        val original = vm.watchlist.value.single { it.code == "7203" }
        val route = mutableStateOf("detail")
        showRoot(vm, route)
        compose.onNodeWithContentDescription("ウォッチリスト登録済み").performClick()
        assertTrue(vm.watchlist.value.none { it.code == original.code })
        undoAcrossRoute(route, vm)
        assertEquals(original, vm.watchlist.value.single { it.code == original.code })
    }

    @Test fun originalMixedFxHoldingAndManualHistorySurviveUndoAndReAddCollisionIsSafe() {
        val manual = DividendHistoryOverride(2024, 150.0, 1.5, true, true)
        val benefit = ShareholderBenefit("synthetic", "500")
        store.saveHoldings(store.loadHoldings()!!.map { holding ->
            if (holding.code != "AAPL") holding else {
                val mixed = holding.copy(shares = 200, taxFreeShares = 100, accountType = "複数口座")
                mixed.copy(acquisitionJpyBasis = requireNotNull(AcquisitionJpyBasis.record(mixed, 2_900_000.0)))
            }
        })
        store.saveDividendHistoryOverrides(mapOf("AAPL" to listOf(manual)))
        store.saveShareholderBenefits(mapOf("AAPL" to listOf(benefit)))
        val vm = model()
        val original = vm.holdings.value.single { it.code == "AAPL" }
        compose.runOnIdle { assertNotNull(vm.deleteHoldingWithUndo(original)) }
        val token = vm.pendingDeletionUndo.value.single().token
        compose.waitUntil(10_000) { store.loadHoldings()!!.none { it.id == original.id } }
        compose.runOnIdle {
            assertTrue(vm.undoDeletion(token))
            assertFalse(vm.undoDeletion(token))
        }
        compose.waitUntil(10_000) { store.loadHoldings()!!.any { it.id == original.id } }
        val persisted = store.loadHoldings()!!.single { it.id == original.id }
        assertEquals(original.acquisitionJpyBasis, persisted.acquisitionJpyBasis)
        assertEquals(original.taxFreeShares, persisted.taxFreeShares)
        val restored = vm.holdings.value.single { it.code == original.code }
        assertEquals(original.id, restored.id)
        assertEquals(200, restored.shares)
        assertEquals(100, restored.effectiveTaxFreeShares)
        assertEquals(original.acquisitionJpyBasis, restored.acquisitionJpyBasis)
        assertEquals(listOf(manual), vm.dividendHistoryOverrides.value.getValue("AAPL"))
        assertEquals(listOf(benefit), vm.shareholderBenefits.value.getValue("AAPL"))
        // The domestic code can be re-registered from its existing synthetic Watchlist entry.
        compose.runOnIdle {
            val domestic = vm.holdings.value.single { it.code == "7203" }
            assertNotNull(vm.deleteHoldingWithUndo(domestic))
            val token = vm.pendingDeletionUndo.value.single().token
            assertTrue(vm.addOrUpdateHolding("7203", 7, 2222.0, "特定口座"))
            val newer = vm.holdings.value.single { it.code == "7203" }
            assertFalse(vm.undoDeletion(token))
            assertEquals(newer, vm.holdings.value.single { it.code == "7203" })
        }
        assertEquals(7, vm.holdings.value.single { it.code == "7203" }.shares)
    }

    @Test fun undoOnlyRestoresLocalDataAndDoesNotScheduleNewHoldingMarketFetch() {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        val vm = model(attempts)
        val original = vm.holdings.value.single { it.code == "7203" }
        val baseline = attempts.get()
        compose.runOnIdle { assertNotNull(vm.deleteHoldingWithUndo(original)) }
        val token = vm.pendingDeletionUndo.value.single().token
        compose.waitUntil(10_000) { store.loadHoldings()!!.none { it.id == original.id } }
        compose.runOnIdle { assertTrue(vm.undoDeletion(token)) }
        compose.waitUntil(10_000) { store.loadHoldings()!!.any { it.id == original.id } }
        // Allow any incorrectly enqueued market coroutine to start; all transport is fake/offline.
        Thread.sleep(1_000)
        assertEquals(baseline, attempts.get())
        assertEquals(original.id, vm.holdings.value.single { it.code == original.code }.id)
    }

    @Test fun staleConfirmationIsRejectedAndResetInvalidatesQueuedUndo() {
        val vm = model()
        val expected = vm.holdings.value.single { it.code == "7203" }
        compose.runOnIdle {
            assertTrue(vm.updateHolding(expected.code, expected.shares + 1, expected.acqPrice))
            assertNull(vm.deleteHoldingWithUndo(expected))
            assertTrue(vm.pendingDeletionUndo.value.isEmpty())
            assertNotNull(vm.deleteWatchlistWithUndo("7203"))
        }
        val token = vm.pendingDeletionUndo.value.single().token
        runBlocking { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.resetLocalData() } }
        compose.runOnIdle {
            assertTrue(vm.holdings.value.isEmpty())
            assertTrue(vm.watchlist.value.isEmpty())
            assertTrue(vm.pendingDeletionUndo.value.isEmpty())
            assertFalse(vm.undoDeletion(token))
        }
    }
}
