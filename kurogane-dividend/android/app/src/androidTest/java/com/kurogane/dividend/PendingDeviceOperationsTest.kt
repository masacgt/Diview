package com.kurogane.dividend

import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.ui.components.AddHoldingSheet
import com.kurogane.dividend.ui.screens.AssetManagementScreen
import com.kurogane.dividend.ui.screens.StockDetailScreen
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.ZoneId

/** Exercise the real Compose entry points with an isolated, offline synthetic portfolio. */
@RunWith(AndroidJUnit4::class)
class PendingDeviceOperationsTest {
    @get:Rule val compose = createComposeRule()
    private val app = ReviewApplication()
    private val models = ViewModelStore()
    private var modelCount = 0

    @Before fun prepare() = seedReviewPortfolio(app)

    @After fun cleanUp() {
        compose.runOnIdle { models.clear() }
        app.cleanUp()
    }

    private fun model(): DividendViewModel {
        val repository = CloudflareMarketRepository("https://example.com", connectionFactory = { url ->
            object : HttpURLConnection(url) {
                override fun getResponseCode() = 200
                override fun getInputStream(): ByteArrayInputStream {
                    val json = when {
                        url.path == "/api/v1/financial-data/revision" -> """{"revision":"0123456789abcdef"}"""
                        url.path.contains("/financial-data/") ->
                            """{"security":{"code":"7203","product_category":"stock"},"dividends":{"records":[]}}"""
                        url.path.contains("/securities/") ->
                            """{"code":"7203","name":"トヨタ自動車","market_price":2600,"product_category":"stock"}"""
                        else -> """{"items":[]}"""
                    }
                    return ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))
                }
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        lateinit var model: DividendViewModel
        compose.runOnIdle {
            model = DividendViewModel(app, false, repository, notificationScheduler = { _, _ -> })
            models.put("operation-${modelCount++}", model)
        }
        runBlocking { model.awaitRestoration() }
        return model
    }

    @Test fun manualDividendHistoryEditPersistsAndCancelDoesNotOverwriteIt() {
        val vm = model()
        val year = LocalDate.now(ZoneId.of("Asia/Tokyo")).year - 5
        val editor = hasContentDescription("配当金の推移を編集")
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(editor)
        compose.waitUntil(15_000) { compose.onAllNodes(editor and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(editor).performClick()
        val price = compose.onNodeWithContentDescription("${year}年の株価（¥）")
        val amount = compose.onNodeWithContentDescription("${year}年の年間配当金（1株）")
        price.performTextReplacement("3100")
        amount.performTextReplacement("82.5")
        compose.onNodeWithText("保存").assertIsEnabled().performClick()
        val store = LocalImportStore(app)
        compose.waitUntil(10_000) { store.loadDividendHistoryOverrides()["7203"].orEmpty().any { it.year == year } }
        val saved = model().dividendHistoryOverrides.value.getValue("7203").single { it.year == year }
        assertEquals(3100.0, saved.stockPrice!!, 0.0)
        assertEquals(82.5, saved.annualDividend!!, 0.0)
        assertTrue(saved.hasStockPriceOverride && saved.hasAnnualDividendOverride)
        compose.onNode(editor).performClick()
        price.assertTextEquals("3100")
        amount.assertTextEquals("82.5")
        amount.performTextReplacement("91")
        compose.onNodeWithText("キャンセル").performClick()
        assertEquals(saved, store.loadDividendHistoryOverrides().getValue("7203").single { it.year == year })
    }

    @Test fun portfolioInlineHoldingEditUpdatesExistingSharesWithoutAddingHolding() {
        val code = "7203"
        val uniqueShares = 111
        val store = LocalImportStore(app)
        store.saveHoldings(requireNotNull(store.loadHoldings()).map {
            if (it.code == code) it.copy(shares = uniqueShares) else it
        })
        val vm = model()
        val original = vm.holdings.value.associateBy { it.code }
        val chosen = mutableStateOf<String?>(null)
        compose.setContent { KuroganeDividendTheme {
            val holdings by vm.holdings.collectAsState()
            AssetManagementScreen(vm, onOpenHoldingRegistration = { chosen.value = it })
            AddHoldingSheet(
                visible = chosen.value != null,
                prefilledCode = chosen.value.orEmpty(),
                onDismiss = { chosen.value = null },
                existingHoldings = holdings,
                onSearchSecurities = { emptyList() },
                onResolveSecurity = { null },
                onRegisterCollective = { code, allocations, replaceExisting ->
                    assertTrue(replaceExisting)
                    vm.registerResolvedAllocations(code, allocations, null, replaceExisting)
                        .also { if (it) chosen.value = null }
                }
            )
        } }
        val list = compose.onNodeWithTag("asset_management_list")
        val sharesTile = hasText(app.getString(R.string.csv_import_label_5)) and
            hasText("${uniqueShares}株") and hasClickAction()
        list.performScrollToNode(sharesTile)
        val tile = compose.onNode(sharesTile)
        // The lazy list can stop as soon as an item is partially visible. Scroll the
        // actual target into the viewport before tapping, not another composed card.
        tile.performScrollTo().assertIsDisplayed().assertHasClickAction().assertIsEnabled()
        // Scaffold's floating add button can cover the rightmost metric even when
        // its semantics report it visible. Scroll the whole tile above the FAB.
        val fab = compose.onNodeWithContentDescription(app.getString(R.string.asset_management_add_asset))
        val extraScroll = tile.getUnclippedBoundsInRoot().bottom - fab.getUnclippedBoundsInRoot().top + 8.dp
        if (extraScroll > 0.dp) {
            list.performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, with(compose.density) { extraScroll.toPx() })
            }
        }
        tile.assertIsDisplayed().assertIsEnabled()
        assertTrue(
            "Shares tile must be entirely above the floating add button before tapping",
            tile.getUnclippedBoundsInRoot().bottom <= fab.getUnclippedBoundsInRoot().top
        )
        tile.performTouchInput { click() }
        compose.waitUntil(10_000) { chosen.value != null }
        compose.runOnIdle {
            assertEquals("The shares tile must open registration for the tapped holding", code, chosen.value)
        }
        val account = "特定口座 (源泉徴収あり)"
        fun input(label: Int) = compose.onNodeWithContentDescription(
            app.getString(R.string.account_input_label, account, app.getString(label))
        ).performScrollTo()
        input(R.string.add_holding_text_12).performTextReplacement("137")
        input(R.string.add_holding_text_15).performTextReplacement("1234")
        compose.onNodeWithText(app.getString(R.string.add_holding_label_2)).performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil(10_000) { chosen.value == null }
        val persisted = model().holdings.value
        assertEquals(original.keys, persisted.map { it.code }.toSet())
        assertEquals(original.size, persisted.size)
        val edited = persisted.single { it.code == code }
        assertEquals(137, edited.shares)
        assertEquals(1234.0, edited.acqPrice, 0.0)
        assertEquals(original.getValue(code).id, edited.id)
        assertEquals(original.getValue(code).price, edited.price, 0.0)
        persisted.filter { it.code != code }.forEach { assertEquals(original.getValue(it.code), it) }
    }

    @Test fun stockAnalysisInfoOpensClosesAndCanBeReopened() {
        val vm = model()
        val button = hasContentDescription(app.getString(R.string.stock_detail_indicator_evaluation_info_content_description))
        val title = app.getString(R.string.stock_detail_indicator_evaluation_info_title)
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(button)
        compose.onNode(button).performClick()
        compose.onNodeWithText(title).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        compose.onNode(button).performClick()
        compose.onNodeWithText(title).assertIsDisplayed()
    }
}
