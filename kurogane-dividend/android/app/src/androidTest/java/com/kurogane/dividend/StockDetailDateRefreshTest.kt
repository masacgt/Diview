package com.kurogane.dividend

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.PriceRefreshPolicy
import com.kurogane.dividend.ui.screens.StockDetailScreen
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.DividendViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Simulate three years of inactivity without altering the system clock or any real portfolio. */
@RunWith(AndroidJUnit4::class)
class StockDetailDateRefreshTest {
    @get:Rule val compose = createComposeRule()
    private val app = AuditApplication()
    private val models = ViewModelStore()
    private val paths = CopyOnWriteArrayList<String>()
    private val prefs get() = app.getSharedPreferences("cloudflare_market_cache", Context.MODE_PRIVATE)

    private class VisibleDetailOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @After fun tearDown() {
        compose.runOnIdle { models.clear() }
        app.cleanUp()
    }

    @Test fun threeYearResumeRechecksOnlyVisibleStockAndSameDayResumeMakesNoNewRequests() {
        seedReviewPortfolio(app)
        val repository = CloudflareMarketRepository("https://example.com", connectionFactory = { url ->
            object : HttpURLConnection(url) {
                override fun getResponseCode(): Int { paths += url.path; return 200 }
                override fun getInputStream(): ByteArrayInputStream {
                    val response = when (url.path) {
                        "/api/v1/financial-data/revision" -> """{"revision":"0123456789abcdef"}"""
                        "/api/v1/financial-data/7203" -> """{"security":{"code":"7203"},"dividends":{"records":[{"calendar_year":2025,"calendar_year_distribution_per_share":75}]}}"""
                        "/api/v1/analysis/7203" -> """{"values":{"per":12.5,"pbr":1.5}}"""
                        "/api/v1/securities/7203" -> """{"code":"7203","name":"Toyota","market_price":3000,"dividend_status":"has_dividend","dividend":{"yield_basis":"annual","annual_dps":75}}"""
                        else -> """{"items":[]}"""
                    }
                    return ByteArrayInputStream(response.toByteArray(Charsets.UTF_8))
                }
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        lateinit var vm: DividendViewModel
        lateinit var owner: VisibleDetailOwner
        compose.runOnIdle {
            vm = DividendViewModel(app, false, repository, notificationScheduler = { _, _ -> })
            models.put("detail", vm)
            owner = VisibleDetailOwner()
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        runBlocking { vm.awaitRestoration() }

        val jst = ZoneId.of("Asia/Tokyo")
        val today = LocalDate.now(jst)
        val date = AtomicReference(today)
        val provider = { date.get() }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                KuroganeDividendTheme { StockDetailScreen("7203", vm, calendarNow = provider) }
            }
        }
        compose.waitUntil(15_000) {
            prefs.getInt("financial_contract_version_7203", 0) > 0 &&
                prefs.getInt("stock_analysis_contract_version_7203", 0) > 0
        }
        fun financialCalls() = paths.count { it == "/api/v1/financial-data/7203" }
        fun analysisCalls() = paths.count { it == "/api/v1/analysis/7203" }
        val initialFinancial = financialCalls()
        val initialAnalysis = analysisCalls()
        assertEquals(1, initialFinancial)
        assertEquals(1, initialAnalysis)
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        assertEquals(initialFinancial, financialCalls())
        assertEquals(initialAnalysis, analysisCalls())

        // Persistent daily gates still have the real time base; model old data
        // explicitly and advance only the visible screen's calendar provider.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        val old = today.minusYears(3)
        val oldAt = old.atStartOfDay(jst).toInstant().toEpochMilli()
        prefs.edit()
            .putString("financial_date_7203", old.toString())
            .putString("financial_fetch_attempt_jst_7203", old.toString())
            .putLong("financial_fetch_attempt_at_7203", oldAt)
            .putString("stock_analysis_fetch_attempt_jst_7203", old.toString())
            .putLong("stock_analysis_fetch_attempt_at_7203", oldAt).commit()
        date.set(today.plusYears(3))
        compose.waitForIdle()
        assertEquals(initialFinancial, financialCalls())
        assertEquals(initialAnalysis, analysisCalls())
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(15_000) { financialCalls() == initialFinancial + 1 && analysisCalls() == initialAnalysis + 1 }
        assertEquals(PriceRefreshPolicy.japanDate(System.currentTimeMillis()), prefs.getString("financial_date_7203", null))
        assertFalse(paths.any { it.startsWith("/api/v1/financial-data/") &&
            it !in listOf("/api/v1/financial-data/revision", "/api/v1/financial-data/7203") })
        assertFalse(paths.any { it.startsWith("/api/v1/analysis/") && it != "/api/v1/analysis/7203" })
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        assertEquals(initialFinancial + 1, financialCalls())
        assertEquals(initialAnalysis + 1, analysisCalls())
    }
}
