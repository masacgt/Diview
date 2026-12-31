package com.kurogane.dividend

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.CloudflareSearchHit
import com.kurogane.dividend.ui.components.SearchSheet
import com.kurogane.dividend.ui.screens.ConsumeScrollToTopRequest
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Stage3ListStateTest {
    @get:Rule val compose = createComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences get() = app.getSharedPreferences("stock_search_history", android.content.Context.MODE_PRIVATE)
    private var originalRecent: String? = null
    @Before fun rememberHistory() { originalRecent = preferences.getString("recent_candidates", null) }
    @After fun restoreHistory() {
        preferences.edit().apply {
            if (originalRecent == null) remove("recent_candidates") else putString("recent_candidates", originalRecent)
        }.commit()
    }

    @Test fun tabRetapIsConsumedOnceAndNotReplayedOnReturn() {
        val calls = AtomicInteger()
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            var active by remember { mutableStateOf(true) }
            var request by remember { mutableIntStateOf(0) }
            Column {
                Button(onClick = { active = !active }) { Text("Switch") }
                Button(onClick = { request++ }) { Text("Retap") }
                if (active) holder.SaveableStateProvider("screen") {
                    ConsumeScrollToTopRequest(request) { calls.incrementAndGet() }
                }
            }
        }
        compose.onNodeWithText("Retap").performClick()
        compose.waitForIdle()
        assertEquals(1, calls.get())
        compose.onNodeWithText("Switch").performClick()
        compose.onNodeWithText("Switch").performClick()
        compose.waitForIdle()
        assertEquals(1, calls.get())
        compose.onNodeWithText("Retap").performClick()
        compose.waitForIdle()
        assertEquals(2, calls.get())
    }

    @Test fun failedSearchWithoutFallbackDoesNotReportSuccessfulZeroResults() {
        val attempts = AtomicInteger()
        compose.setContent { KuroganeDividendTheme {
            SearchSheet(true, {}, {}, onSearch = {
                attempts.incrementAndGet()
                throw IOException("offline")
            })
        } }
        compose.onNode(hasSetTextAction()).performTextInput("unlikely-no-result")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("検索結果を確認できません").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("検索結果を確認できません").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.search_empty)).assertDoesNotExist()
        assertEquals(1, attempts.get())
    }

    @Test fun searchSheetKeepsQueryAndScrolledResultsWhenDetailReturns() {
        val visible = mutableStateOf(true)
        val selected = mutableStateOf<String?>(null)
        val attempts = AtomicInteger()
        val hits = (1..30).map { CloudflareSearchHit("test-$it", "Synthetic row $it") }
        var cachedHits = emptyList<CloudflareSearchHit>()
        compose.setContent { KuroganeDividendTheme {
            SearchSheet(visible.value, { visible.value = false }, {
                selected.value = it
                visible.value = false
            }, onSearch = {
                attempts.incrementAndGet()
                cachedHits = hits
                hits
            }, onCachedSearch = { cachedHits })
        } }
        compose.onNode(hasSetTextAction()).performTextInput("synthetic")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Synthetic row 1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("stock_search_results").performScrollToIndex(20)
        compose.onNodeWithText("Synthetic row 21").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("test-21", selected.value); visible.value = true }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Synthetic row 21").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Synthetic row 21").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("synthetic")
        compose.waitUntil(10_000) { attempts.get() == 2 }
    }
    @Test fun reopeningAfterCacheInvalidationAndOfflineDoesNotShowOldQuote() {
        val visible = mutableStateOf(true)
        val attempts = AtomicInteger()
        val old = CloudflareSearchHit("TEST", "Old synthetic issuer", cachedPrice = 1234.0, annualDividendPerShare = 50.0)
        var cachedHits = emptyList<CloudflareSearchHit>()
        compose.setContent { KuroganeDividendTheme {
            SearchSheet(visible.value, { visible.value = false }, { visible.value = false }, onSearch = {
                if (attempts.incrementAndGet() == 1) { cachedHits = listOf(old); listOf(old) }
                else throw IOException("offline")
            }, onCachedSearch = { cachedHits })
        } }
        compose.onNode(hasSetTextAction()).performTextInput("synthetic")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Old synthetic issuer").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Old synthetic issuer").performClick()
        compose.waitForIdle()
        compose.runOnIdle { cachedHits = emptyList(); visible.value = true }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("検索結果を確認できません").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Old synthetic issuer").assertDoesNotExist()
        assertEquals(2, attempts.get())
    }
}
