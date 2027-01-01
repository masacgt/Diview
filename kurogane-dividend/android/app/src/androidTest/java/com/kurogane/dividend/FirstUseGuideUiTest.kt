package com.kurogane.dividend

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.ui.screens.AssetManagementScreen
import com.kurogane.dividend.ui.screens.SettingsScreen
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class FirstUseGuideUiTest {
    @get:Rule val compose = createComposeRule()
    private val app = ReviewApplication()
    private val models = ViewModelStore()

    @Before fun prepare() = seedReviewPortfolio(app)

    @After fun cleanUp() {
        compose.runOnIdle { models.clear() }
        app.cleanUp()
    }

    private fun model(): DividendViewModel {
        lateinit var vm: DividendViewModel
        compose.runOnIdle {
            vm = DividendViewModel(app, false, CloudflareMarketRepository("https://example.com") {
                throw IOException("offline guide fixture")
            }, notificationScheduler = { _, _ -> })
            models.put("guide", vm)
        }
        runBlocking { vm.awaitRestoration() }
        return vm
    }

    private fun openEmptyGuide() {
        val list = compose.onNodeWithTag("asset_management_list")
        list.performScrollToKey("empty_holdings")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("asset_first_use").fetchSemanticsNodes().isNotEmpty()
        }
        list.performScrollToNode(hasTestTag("asset_first_use"))
        compose.onNodeWithTag("asset_first_use").assertIsDisplayed().performClick()
        compose.onNodeWithTag("first_use_guide").assertExists()
    }

    @Test fun emptyPortfolioDoesNotAutoOpenOrCreateHoldingsAndRegistrationIsExplicit() {
        val store = LocalImportStore(app)
        store.saveHoldings(emptyList())
        val vm = model()
        assertTrue(vm.holdings.value.isEmpty())
        var registrationRequests = 0
        val notifications = vm.notificationSettings.value
        compose.setContent {
            KuroganeDividendTheme {
                AssetManagementScreen(vm, onOpenAddHolding = { code ->
                    assertEquals("", code)
                    registrationRequests++
                })
            }
        }
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        openEmptyGuide()
        compose.onNodeWithTag("first_use_close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, registrationRequests) }
        assertTrue(vm.holdings.value.isEmpty())
        assertEquals(notifications, vm.notificationSettings.value)
        openEmptyGuide()
        compose.onNodeWithTag("first_use_register").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, registrationRequests) }
        assertTrue(vm.holdings.value.isEmpty())
        assertTrue(store.loadHoldings().orEmpty().isEmpty())
    }

    @Test fun failedHoldingsRestoreShowsRecoveryNotFirstUseAndKeepsDamagedPayload() {
        val prefs = app.getSharedPreferences("local_import_store", android.content.Context.MODE_PRIVATE)
        val damaged = "synthetic-corruption"
        assertTrue(prefs.edit().putString("holdings", damaged).commit())
        val snapshot = java.io.File(app.filesDir, "diview_auto_backup.json")
        val before = snapshot.readBytes()
        val vm = model()
        assertTrue(vm.localDataRestored.value)
        assertTrue(vm.holdingsRestoreFailed.value)
        assertFalse(vm.currentAssetHoldingsReadiness().canOpenFirstUse)
        assertTrue(vm.holdings.value.isEmpty())
        compose.setContent { KuroganeDividendTheme { AssetManagementScreen(vm) } }
        compose.onNodeWithTag("asset_management_list").performScrollToKey("empty_holdings")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("保存済みの保有銘柄を読み込めません").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("保存済みの保有銘柄を読み込めません").assertIsDisplayed()
        compose.onNodeWithTag("asset_first_use").assertDoesNotExist()
        compose.onNodeWithText("保有銘柄は未登録です").assertDoesNotExist()
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        assertEquals(damaged, prefs.getString("holdings", null))
        assertArrayEquals(before, snapshot.readBytes())
    }

    @Test fun filteredPortfolioDoesNotShowFirstUseAndClearingFiltersRetainsHoldings() {
        val vm = model()
        val before = vm.holdings.value.map { it.id to it.shares }
        assertTrue(before.isNotEmpty())
        compose.runOnIdle { vm.selectCategory(Category.FUND); vm.selectMonth(1) }
        compose.setContent { KuroganeDividendTheme { AssetManagementScreen(vm) } }
        val list = compose.onNodeWithTag("asset_management_list")
        list.performScrollToKey("empty_holdings")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("asset_clear_empty_filters").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("保有銘柄は未登録です").assertDoesNotExist()
        compose.onNodeWithTag("asset_first_use").assertDoesNotExist()
        list.performScrollToNode(hasTestTag("asset_clear_empty_filters"))
        compose.onNodeWithTag("asset_clear_empty_filters").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertNull(vm.selectedMonth.value)
            assertNull(vm.selectedCategory.value)
            assertEquals(before, vm.holdings.value.map { it.id to it.shares })
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("asset_clear_empty_filters").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
    }

    @Test fun settingsGuideCanReopenAndAllFiveStepsScrollAtLargeFont() {
        val vm = model()
        val holdings = vm.holdings.value.map { it.id to it.shares }
        val notifications = vm.notificationSettings.value
        var csvRequests = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                KuroganeDividendTheme { SettingsScreen(vm, onNavigateToCsv = { csvRequests++ }) }
            }
        }
        fun openSettingsGuide() {
            val entry = hasText("はじめての使い方")
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(entry)
            compose.onNode(entry).performClick()
            compose.onNodeWithTag("first_use_guide").assertExists()
        }
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        openSettingsGuide()
        listOf("1. 保有銘柄を登録する", "2. 口座区分と税金を確認する",
            "3. 必要な通知を選ぶ", "4. バックアップを用意する",
            "5. データの出典と確認日を見る").forEach { title ->
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("first_use_close").assertIsDisplayed().performClick()
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, csvRequests) }
        openSettingsGuide()
        compose.onNodeWithTag("first_use_csv").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("first_use_guide").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, csvRequests)
            assertEquals(holdings, vm.holdings.value.map { it.id to it.shares })
            assertEquals(notifications, vm.notificationSettings.value)
        }
    }
}
