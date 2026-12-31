package com.kurogane.dividend

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kurogane.dividend.ui.screens.StockDetailScreen
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kurogane.dividend.data.*
import com.kurogane.dividend.ui.screens.AssetManagementScreen
import com.kurogane.dividend.ui.theme.KuroganeDividendTheme
import com.kurogane.dividend.viewmodel.DividendViewModel
import com.kurogane.dividend.notifications.NotificationPriceCache
import com.kurogane.dividend.notifications.TseTradingCalendar
import com.kurogane.dividend.model.WatchlistStock
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CopyOnWriteArrayList

/** Uses isolated preferences/files and fake HTTP; never reads or replaces the user's portfolio. */
@RunWith(AndroidJUnit4::class)
class AssetDataRefreshTest {
    @get:Rule val compose = createComposeRule()
    private val app = AuditApplication()
    private val models = ViewModelStore()
    private val requests = CopyOnWriteArrayList<String>()
    private val requestUrls = CopyOnWriteArrayList<String>()
    private val notificationQuoteDate = TseTradingCalendar.latestCompletedSessionDate().toString()
    @Volatile private var monthlyFixture = false
    @Volatile private var monthlyFixtureResponse: String? = null
    @Volatile private var offline = false
    @Volatile private var emptyFinancial = false
    @Volatile private var missingPrice = false
    @Volatile private var forecastDps: Double? = null
    @Volatile private var rolloverFinancialBody: String? = null
    @Volatile private var rolloverRevision: String? = null
    @Volatile private var quoteNoDividend = false
    @Volatile private var quoteUnknown = false
    @Volatile private var eventForecast = false
    @Volatile private var liveQuoteFixture = false
    @Volatile private var carriedQuoteFixture = false
    @Volatile private var omit7203FromMultiCodeSnapshot = false
    @Volatile private var failSecondNotificationPriceBatch = false
    @Volatile private var failFinancialCode: String? = null
    @Volatile private var notFoundFinancialCode: String? = null
    @Volatile private var priceRunSuffix: String = ""
    private var startupProbeEntered: java.util.concurrent.CountDownLatch? = null
    private var releaseStartupProbe: java.util.concurrent.CountDownLatch? = null

    // Version 9 is the current-share-basis payload introduced with the dividend-history fix.
    // Review both migration cases intentionally when the persisted contract changes.
    private val currentFinancialPayloadVersion = 9
    private val prefs get() = app.getSharedPreferences("cloudflare_market_cache", Context.MODE_PRIVATE)

    private fun model(
        refreshOnStart: Boolean = false,
        notificationWatchlistCodes: List<String>? = null,
        priceClock: () -> Long = System::currentTimeMillis,
        elapsedClock: () -> Long = android.os.SystemClock::elapsedRealtime,
        financialClock: () -> Long = System::currentTimeMillis
    ): DividendViewModel {
        seedReviewPortfolio(app)
        notificationWatchlistCodes?.let { codes ->
            LocalImportStore(app).saveWatchlist(codes.map(::notificationTestStock))
        }
        val repository = CloudflareMarketRepository("https://example.com", connectionFactory = { url ->
            object : HttpURLConnection(url) {
                private val requestBody = ByteArrayOutputStream()
                private var retryAfterHeader: String? = null
                override fun getResponseCode(): Int {
                    requests.add(url.path)
                    requestUrls.add(url.toString())
                    if (url.path == "/api/v1/notification-prices" && requests.count { it == url.path } == 1 &&
                        startupProbeEntered != null) {
                        startupProbeEntered?.countDown()
                        check(releaseStartupProbe?.await(15, java.util.concurrent.TimeUnit.SECONDS) == true)
                    }
                    if (offline) throw IOException("test offline")
                    if (failFinancialCode?.let { url.path == "/api/v1/financial-data/$it" } == true) {
                        throw IOException("test financial response unavailable")
                    }
                    if (notFoundFinancialCode?.let { url.path == "/api/v1/financial-data/$it" } == true) return 404
                    if (url.path == "/api/v1/notification-prices" && failSecondNotificationPriceBatch
                        && requests.count { it == url.path } == 2) {
                        retryAfterHeader = "120"
                        return 503
                    }
                    return 200
                }
                override fun getHeaderField(name: String?): String? =
                    if (name.equals("Retry-After", ignoreCase = true)) retryAfterHeader else null
                override fun getOutputStream(): ByteArrayOutputStream = requestBody
                override fun getInputStream(): ByteArrayInputStream {
                    val code = url.path.substringAfterLast('/')
                    val body = when {
                        url.path == "/api/v1/financial-data/revision" && rolloverRevision != null ->
                            """{"revision":"$rolloverRevision"}"""
                        url.path == "/api/v1/financial-data/7203" && rolloverFinancialBody != null ->
                            rolloverFinancialBody!!
                        url.path.contains("financial-data") && forecastDps != null ->
                            """{"security":{"code":"$code"},"issuer_dividends":{"forecast":{"annual_dps_current_share_basis":$forecastDps,"fiscal_year":2027,"field_units":{"annual_dps_current_share_basis":"jpy_per_share"}}}}"""
                        url.path.contains("financial-data") -> if (emptyFinancial) """{"security":{"code":"$code"}}""" else
                            """{"security":{"code":"$code"},"issuer_dividends":{"edinet_code":"E00001"},"dividends":{"records":[{"calendar_year":2024,"calendar_year_distribution_per_share":60},{"calendar_year":2025,"calendar_year_distribution_per_share":75}]}}"""
                        url.path.contains("/securities/") && quoteUnknown ->
                            """{"code":"$code","name":"検証銘柄","market_price":3000,"dividend_status":"unknown","dividend":{"yield_basis":null,"annual_dps":null}}"""
                        url.path.contains("/securities/") && quoteNoDividend ->
                            """{"code":"$code","name":"検証銘柄","market_price":3000,"dividend_status":"no_dividend","dividend":{"yield_basis":"annual","annual_dps":0}}"""
                        url.path.contains("/securities/") ->
                            """{"code":"$code","name":"検証銘柄","market_price":${if (missingPrice) "null" else "3000"},"dividend_status":"available","dividend":{"yield_basis":"annual","annual_dps":75}}"""
                        url.path.endsWith("dividend-months") && eventForecast -> {
                            val date = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))
                            val symbol = if (url.query.contains("2914")) "2914.T" else if (url.query.contains("AAPL")) "AAPL" else "7203.T"
                            """{"as_of":"$date","items":[{"symbol":"$symbol","months":[6,12],"history_status":"available","requested_event_years":[${date.year}],"events":[{"date":"${date.withDayOfYear(1)}","amount":30}],"upcoming_event":{"ex_dividend_date":"${date.withMonth(12).withDayOfMonth(31)}"}}]}"""
                        }
                        url.path == "/api/v1/notification-prices" && liveQuoteFixture -> {
                            val request = org.json.JSONObject(requestBody.toString(Charsets.UTF_8.name()))
                            val requestedCodes = request.optJSONArray("codes")
                            val marketDate = request.optString("market_data_date")
                            val codes = (0 until (requestedCodes?.length() ?: 0))
                                .mapNotNull { requestedCodes?.optString(it)?.takeIf(String::isNotBlank) }
                            val returnedCodes = if (omit7203FromMultiCodeSnapshot && codes.size > 1) {
                                codes.filterNot { it == "7203" }
                            } else {
                                codes
                            }
                            val asOf = if (carriedQuoteFixture) java.time.LocalDate.parse(marketDate).minusDays(1).toString()
                                else marketDate
                            val items = returnedCodes.joinToString(",") { code ->
                                """{"code":"$code","price":3000,"quote_date":"$asOf","previous_close":3021,"currency":"JPY","change":35,"change_percent":1.36,"attribution":{"source_label":"Yahoo Finance via yfinance"}}"""
                            }
                            """{"items":[$items],"market_data_date":"$marketDate","run_id":"$marketDate$priceRunSuffix","complete":true}"""
                        }
                        url.path == "/api/v1/live-quotes" && liveQuoteFixture -> {
                            val encodedCodes = url.query.orEmpty().substringAfter("codes=", "").substringBefore('&')
                            val codes = java.net.URLDecoder.decode(encodedCodes, Charsets.UTF_8.name())
                                .split(',').filter(String::isNotBlank)
                            val items = codes.joinToString(",") { code ->
                                """{"code":"$code","price":3000,"annual_dividend_per_share":75,"dividend_status":"has_dividend","yield_rate":2.5,"yield_source":"irbank","quote_date":"2026-11-04"}"""
                            }
                            """{"items":[$items],"market_data_date":"2026-11-04","run_id":"2026-11-04","complete":true}"""
                        }
                        url.path.endsWith("dividend-months") ->
                            """{"as_of":"2026-10-25","items":[{"symbol":"7203.T","months":[6,12],"events":[]},{"symbol":"2914.T","months":[3,9],"events":[]}]}"""
                        url.path.endsWith("monthly-price-history") && monthlyFixtureResponse != null -> monthlyFixtureResponse!!
                        url.path.endsWith("monthly-price-history") && monthlyFixture ->
                            """{"items":[{"code":"7203","prices":[{"month":"2024-12","date":"2024-12-30","close":2400},{"month":"2025-12","date":"2025-12-30","close":2800}]}]}"""
                        else -> """{"items":[]}"""
                    }
                    return ByteArrayInputStream(body.toByteArray())
                }
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        })
        lateinit var vm: DividendViewModel
        compose.runOnIdle {
            vm = DividendViewModel(app, refreshOnStart, repository, notificationScheduler = { _, _ -> },
                priceClock = priceClock, elapsedClock = elapsedClock, financialClock = financialClock)
            models.put("vm", vm)
        }
        runBlocking { vm.awaitRestoration() }
        return vm
    }

    private fun notificationTestStock(code: String) = WatchlistStock(
        code = code,
        name = "通知取得テスト $code",
        market = "東証",
        sector = "検証",
        category = "jp",
        price = 1_000.0,
        dps = 10.0,
        currentYield = 1.0,
        targetYield = 2.0,
        targetPrice = 500.0,
        dailyChange = "—",
        isPositive = true,
        payoutMonths = emptyList(),
        payoutTiming = "未取得",
        desc = "通知価格更新の検証"
    )

    private fun fill(vm: DividendViewModel) = runBlocking { vm.refreshAssetManagementData().join() }

    private fun awaitFilled(vm: DividendViewModel) {
        compose.waitUntil(10_000) {
            vm.financialDataSnapshot("7203") != null &&
                vm.holdings.value.first { it.code == "7203" }.dividendMonths == listOf(6, 12)
        }
    }

    @Test fun emptyMonthCacheRecoversFromEventsForHoldingsAndDetail() {
        prefs.edit().putString("dividend_months_7203.T", "[]")
            .putString("dividend_events_7203.T", """[{"date":"2026-03-30","amount":51},{"date":"2026-09-29","amount":48}]""")
            .commit()
        val vm = model()
        assertEquals(listOf(3, 9), vm.holdings.value.first { it.code == "7203" }.dividendMonths)
        assertEquals(listOf(3, 9), vm.cachedDividendMonthsFor(com.kurogane.dividend.model.Category.JAPAN, "7203"))
        assertEquals(2, vm.dividendEventsFor("7203").size)
    }

    @Test fun cachedMonthsRemainAvailableWhenEventHistoryIsMissing() {
        prefs.edit().putString("dividend_months_7203.T", "[3,9]").commit()
        val vm = model()
        assertEquals(listOf(3, 9), vm.holdings.value.first { it.code == "7203" }.dividendMonths)
        assertEquals(listOf(3, 9), vm.cachedDividendMonthsFor(com.kurogane.dividend.model.Category.JAPAN, "7203"))
        assertTrue(vm.dividendEventsFor("7203").isEmpty())
    }

    @Test fun missingJapanesePriceRetriesAfterCooldownAndPersists() {
        val vm = model()
        missingPrice = true
        runBlocking { vm.importCsvRows(listOf(CsvHoldingRow("7203", "トヨタ", 100.0, 2000.0, 0.0, "特定口座", false)),
            setOf("shares", "averageCost", "currentPrice", "account")) }
        runBlocking { vm.retryMissingJapaneseHoldingPrices().join() }
        val key = "cloudflare_security_fetch_attempt_at_7203"
        assertEquals(0.0, vm.holdings.value.first { it.code == "7203" }.price, 0.0)
        assertTrue(prefs.getBoolean("${key}_failed", false))
        val count = requests.count { it == "/api/v1/securities/7203" }
        assertTrue(count > 0)
        runBlocking { vm.retryMissingJapaneseHoldingPrices().join() }
        assertEquals(count, requests.count { it == "/api/v1/securities/7203" })
        prefs.edit().putLong(key, System.currentTimeMillis() - 31_000).commit()
        missingPrice = false
        runBlocking { vm.retryMissingJapaneseHoldingPrices().join() }
        assertTrue(requests.count { it == "/api/v1/securities/7203" } > count)
        assertEquals(3000.0, vm.holdings.value.first { it.code == "7203" }.price, 0.0)
        compose.waitUntil(10_000) { LocalImportStore(app).loadHoldings()?.firstOrNull { it.code == "7203" }?.price == 3000.0 }
    }

    @Test fun visibleAssetScreenAutomaticallyRetriesMissingJapanesePrice() {
        val vm = model()
        missingPrice = true
        runBlocking { vm.importCsvRows(listOf(CsvHoldingRow("7203", "トヨタ", 100.0, 2000.0, 0.0, "特定口座", false)),
            setOf("shares", "averageCost", "currentPrice", "account")) }
        runBlocking { vm.retryMissingJapaneseHoldingPrices().join() }
        assertEquals(0.0, vm.holdings.value.first { it.code == "7203" }.price, 0.0)
        val count = requests.count { it == "/api/v1/securities/7203" }
        assertTrue(count > 0)
        missingPrice = false
        prefs.edit()
            .putLong(
                "cloudflare_security_fetch_attempt_at_7203",
                System.currentTimeMillis() - MarketFetchPolicy.FAILURE_RETRY_MILLIS - 1L
            )
            .commit()
        var owner: androidx.lifecycle.LifecycleOwner? = null
        compose.setContent { KuroganeDividendTheme { owner = LocalLifecycleOwner.current; AssetManagementScreen(vm) } }
        try {
            compose.waitUntil(45_000) { vm.holdings.value.first { it.code == "7203" }.price == 3000.0 }
        } catch (error: Throwable) {
            val key = "cloudflare_security_fetch_attempt_at_7203"
            throw AssertionError("lifecycle=${owner?.lifecycle?.currentState}, attempts=${requests.count { it == "/api/v1/securities/7203" }}, failed=${prefs.getBoolean("${key}_failed", false)}, elapsed=${System.currentTimeMillis() - prefs.getLong(key, 0L)}, missing=${vm.hasMissingJapaneseHoldingPrices()}", error)
        }
        assertTrue(requests.count { it == "/api/v1/securities/7203" } > count)
    }

    @After fun cleanup() {
        compose.runOnIdle { models.clear() }
        app.cleanUp()
    }

    @Test fun existingCsvImportStartsMissingDataFetchWithoutNewHolding() {
        val vm = model()
        runBlocking { vm.importCsvRows(listOf(CsvHoldingRow("7203", "トヨタ", 100.0, 2000.0, 2600.0, "特定口座", false)),
            setOf("shares", "averageCost", "currentPrice", "account")) }
        awaitFilled(vm)
        assertEquals(3, vm.holdings.value.size)
        assertTrue(requests.contains("/api/v1/financial-data/7203"))
    }

    @Test fun existingDvmImportStartsMissingDataFetch() {
        val vm = model()
        runBlocking { vm.importDvmBackups(listOf(DvmBackupPreview(DvmBackupKind.STOCKS, 1,
            listOf(DvmStock("7203", "トヨタ", 100.0, 2000.0, 2600.0, "特定口座")), "[]".toByteArray()))) }
        awaitFilled(vm)
        assertEquals(3, vm.holdings.value.size)
    }

    @Test fun openingAssetsUsesCacheWithoutStartingRequests() {
        val vm = model()
        compose.setContent { KuroganeDividendTheme { AssetManagementScreen(vm) } }
        compose.waitForIdle()
        assertTrue(requests.isEmpty())
        fill(vm)
        awaitFilled(vm)
        assertEquals(3000.0, vm.holdings.value.first { it.code == "7203" }.price, 0.0)
        assertTrue(requests.contains("/api/v1/financial-data/AAPL"))
        val count = requests.size
        fill(vm)
        assertEquals(count, requests.size)
    }

    private fun seedStartupRefreshFixture(
        attemptedAt: Long,
        attemptedDate: String,
        toyotaFinancialVersion: Int = currentFinancialPayloadVersion
    ) {
        liveQuoteFixture = true
        prefs.edit()
            .putLong("startup_fetch_attempt_at", attemptedAt)
            .putString("startup_fetch_attempt_jst", attemptedDate)
            .putString("applied_price_run_id", notificationQuoteDate)
            .putInt("financial_contract_version_7203", toyotaFinancialVersion)
            .putInt("financial_contract_version_2914", currentFinancialPayloadVersion)
            .commit()
    }

    @Test fun foregroundResumeCoalescesStartupAndRechecksOnlyNewPublication() {
        val actual = System.currentTimeMillis()
        seedStartupRefreshFixture(actual, PriceRefreshPolicy.japanDate(actual))
        val now = java.util.concurrent.atomic.AtomicLong(actual)
        val elapsed = java.util.concurrent.atomic.AtomicLong(1_000)
        prefs.edit()
            .putInt("financial_contract_version_8306", currentFinancialPayloadVersion)
            .putLong("last_price_fetch_attempt_at", actual)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(actual))
            .putString("last_price_fetch_status", "ok")
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1).commit()
        val vm = model(refreshOnStart = true, notificationWatchlistCodes = listOf("8306"),
            priceClock = now::get, elapsedClock = elapsed::get)
        fun foreground() {
            lateinit var first: kotlinx.coroutines.Job
            lateinit var second: kotlinx.coroutines.Job
            compose.runOnIdle {
                vm.setForegroundPriceActive(true)
                first = vm.refreshForegroundPrices()
                second = vm.refreshForegroundPrices()
            }
            runBlocking { first.join(); second.join() }
        }
        foreground()
        assertEquals(listOf("/api/v1/notification-prices"), requests.toList())
        foreground()
        assertEquals(1, requests.size)
        elapsed.addAndGet(ForegroundPriceRefreshPolicy.PROBE_INTERVAL_MILLIS)
        foreground()
        assertEquals(listOf("/api/v1/notification-prices", "/api/v1/notification-prices"), requests.toList())

        // A new generation is pinned for the targeted batch; no large catalog request.
        prefs.edit().putInt("irbank_yield_contract_version", 0).commit()
        priceRunSuffix = "-" + "b".repeat(32)
        elapsed.addAndGet(ForegroundPriceRefreshPolicy.PROBE_INTERVAL_MILLIS)
        foreground()
        assertEquals(4, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(notificationQuoteDate + priceRunSuffix, prefs.getString("checked_price_run_id", null))
        assertFalse(requests.contains("/api/v1/search-catalog"))
        assertEquals(0, prefs.getInt("irbank_yield_contract_version", -1))
        assertEquals(3000.0, vm.watchlist.value.first { it.code == "8306" }.price, 0.0)
        val count = requests.size
        foreground()
        assertEquals(count, requests.size)
        elapsed.addAndGet(ForegroundPriceRefreshPolicy.PROBE_INTERVAL_MILLIS)
        lateinit var paused: kotlinx.coroutines.Job
        compose.runOnIdle {
            vm.setForegroundPriceActive(false)
            paused = vm.refreshForegroundPrices()
        }
        runBlocking { paused.join() }
        assertEquals(count, requests.size)
        foreground()
        assertEquals(count + 1, requests.size)
        assertEquals("/api/v1/notification-prices", requests.last())
    }

    @Test fun foregroundQueuedDuringStartupDoesNotBeginCommunicationAfterPause() {
        val actual = System.currentTimeMillis()
        seedStartupRefreshFixture(actual, PriceRefreshPolicy.japanDate(actual))
        fun time(value: String) = java.time.ZonedDateTime.parse(value + "+09:00[Asia/Tokyo]").toInstant().toEpochMilli()
        val last = time("2026-12-31T10:00:00")
        val midnight = time("2027-01-01T00:00:00")
        val now = java.util.concurrent.atomic.AtomicLong(time("2026-12-31T20:00:00"))
        val elapsed = java.util.concurrent.atomic.AtomicLong(1_000)
        prefs.edit()
            .putLong("last_price_fetch_attempt_at", last)
            .putString("last_price_fetch_attempt_jst_date", "2026-12-31")
            .putString("last_price_fetch_status", "ok")
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1)
            .commit()
        startupProbeEntered = java.util.concurrent.CountDownLatch(1)
        releaseStartupProbe = java.util.concurrent.CountDownLatch(1)
        val vm = model(refreshOnStart = true, priceClock = now::get, elapsedClock = elapsed::get)
        try {
            assertTrue(startupProbeEntered!!.await(10, java.util.concurrent.TimeUnit.SECONDS))
            lateinit var queued: kotlinx.coroutines.Job
            compose.runOnIdle {
                vm.setForegroundPriceActive(true)
                queued = vm.refreshForegroundPrices()
                assertTrue(queued.isActive)
                vm.setForegroundPriceActive(false)
            }
            // The date changed and regular work became due while the startup probe
            // was in flight; a paused queued callback must not fetch now.
            elapsed.addAndGet(midnight - now.getAndSet(midnight))
            releaseStartupProbe!!.countDown()
            runBlocking { queued.join() }
            assertEquals(listOf("/api/v1/notification-prices"), requests.toList())
            assertEquals(last, prefs.getLong("last_price_fetch_attempt_at", 0))
            lateinit var resumed: kotlinx.coroutines.Job
            compose.runOnIdle {
                vm.setForegroundPriceActive(true)
                resumed = vm.refreshForegroundPrices()
            }
            runBlocking { resumed.join() }
            assertEquals(2, requests.count { it == "/api/v1/notification-prices" })
            assertEquals(midnight, prefs.getLong("last_price_fetch_attempt_at", 0))
        } finally {
            releaseStartupProbe!!.countDown()
        }
    }

    @Test fun foregroundDateTransitionHonorsTwelveHoursAndDoesNotPollFailures() {
        val actual = System.currentTimeMillis()
        seedStartupRefreshFixture(actual, PriceRefreshPolicy.japanDate(actual))
        fun time(value: String) = java.time.ZonedDateTime.parse(value + "+09:00[Asia/Tokyo]").toInstant().toEpochMilli()
        val last = time("2026-12-31T20:00:00")
        val now = java.util.concurrent.atomic.AtomicLong(last)
        val elapsed = java.util.concurrent.atomic.AtomicLong(1_000)
        prefs.edit()
            .putLong("last_price_fetch_attempt_at", last)
            .putString("last_price_fetch_attempt_jst_date", "2026-12-31")
            .putString("last_price_fetch_status", "ok")
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1).commit()
        val vm = model(refreshOnStart = true, priceClock = now::get, elapsedClock = elapsed::get)
        fun foreground(value: Long) {
            elapsed.addAndGet(value - now.getAndSet(value))
            lateinit var job: kotlinx.coroutines.Job
            compose.runOnIdle {
                vm.setForegroundPriceActive(true)
                job = vm.refreshForegroundPrices()
            }
            runBlocking { job.join() }
        }
        foreground(last)
        val midnight = time("2027-01-01T00:00:00")
        val eligible = time("2027-01-01T08:00:00")
        assertEquals(midnight, vm.nextForegroundPriceCheckAt())
        foreground(midnight)
        assertEquals(2, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(last, prefs.getLong("last_price_fetch_attempt_at", 0))
        assertEquals(eligible, vm.nextForegroundPriceCheckAt())
        offline = true
        foreground(eligible)
        assertEquals("failed", prefs.getString("last_price_fetch_status", null))
        val failedCount = requests.size
        foreground(eligible + 29_999)
        assertEquals(failedCount, requests.size)
        assertEquals(time("2027-01-02T00:00:00"), vm.nextForegroundPriceCheckAt())
        offline = false
        foreground(eligible + 30_000)
        assertEquals("ok", prefs.getString("last_price_fetch_status", null))
        assertEquals(eligible + 30_000, prefs.getLong("last_price_fetch_attempt_at", 0))
    }

    @Test fun startupSkipsTheSameDayEvenAfterTwelveHours() {
        val now = System.currentTimeMillis()
        seedStartupRefreshFixture(now - 13 * 3_600_000L, PriceRefreshPolicy.japanDate(now))
        model(refreshOnStart = true)
        compose.waitUntil(10_000) { requests.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf("/api/v1/notification-prices"), requests.toList())
    }

    @Test fun globalPortfolioChartRolloverShowsPendingThenActualWithoutRepeatedFetch() {
        val realNow = System.currentTimeMillis()
        seedStartupRefreshFixture(realNow, PriceRefreshPolicy.japanDate(realNow))
        val midnight = java.time.Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()
        val now = java.util.concurrent.atomic.AtomicLong(midnight - 1)
        fun document(status: String?, actual: Double?): String {
            val root = org.json.JSONObject().put("security", org.json.JSONObject().put("code", "7203"))
            val dividends = org.json.JSONObject().put("history_basis", "calendar_year_observed_distributions")
            if (status != null) dividends.put("completed_calendar_year",
                org.json.JSONObject().put("year", 2026).put("status", status))
            val records = org.json.JSONArray()
            fun row(year: Int, value: Double) = org.json.JSONObject().put("calendar_year", year)
                .put("calendar_year_distribution_per_share", value).put("field_units", org.json.JSONObject()
                    .put("calendar_year_distribution_per_share", "jpy_per_share"))
            records.put(row(2025, 20.0))
            if (actual != null) records.put(row(2026, actual))
            return root.put("dividends", dividends.put("records", records)).toString()
        }
        rolloverFinancialBody = document("pending", null)
        rolloverRevision = "aaaaaaaaaaaaaaaa"
        prefs.edit().putString("financial_7203", document(null, null))
            .putString("financial_date_7203", "2026-12-31")
            .putString("financial_fetch_attempt_jst_7203", "2026-12-31")
            .putLong("financial_fetch_attempt_at_7203", now.get())
            .putString("financial_server_revision_7203", rolloverRevision).commit()
        val vm = model(refreshOnStart = true, financialClock = now::get)
        val holdings = vm.holdings.value.filter { it.code == "7203" }
        compose.setContent {
            KuroganeDividendTheme {
                com.kurogane.dividend.ui.screens.CompoundingSimulationSection(
                    vm, holdings, "gross", 7500.0, 200000.0, false, null, true
                )
            }
        }
        compose.waitForIdle()
        val path = "/api/v1/financial-data/7203"
        val before = requests.count { it == path }
        now.set(midnight)
        lateinit var check: kotlinx.coroutines.Job
        compose.runOnIdle {
            vm.setForegroundPriceActive(true)
            check = vm.refreshForegroundFinancialYear()
        }
        runBlocking { check.join() }
        compose.waitUntil(10_000) { vm.financialData.value["7203"]?.completedCalendarYear?.status == "pending" }
        assertEquals(2027, vm.financialCalendarYear.value)
        assertEquals(before + 1, requests.count { it == path })
        compose.onNodeWithText(app.getString(R.string.dividend_history_pending)).assertExists()
        val pending = com.kurogane.dividend.model.DividendHistory.calculate(
            holdings, vm.financialData.value, 2026..2026, "gross"
        ).single()
        assertNull(pending.amount)
        assertEquals(1, pending.pending)
        compose.runOnIdle { check = vm.refreshForegroundFinancialYear() }
        runBlocking { check.join() }
        assertEquals(before + 1, requests.count { it == path })

        now.addAndGet(61_000L) // normal shared financial-revision TTL
        rolloverFinancialBody = document("available", 35.0)
        rolloverRevision = "bbbbbbbbbbbbbbbb"
        assertNotNull(runBlocking { vm.fetchFinancialData("7203") })
        compose.waitUntil(10_000) { vm.financialData.value["7203"]?.completedCalendarYear?.status == "available" }
        val actual = com.kurogane.dividend.model.DividendHistory.calculate(
            holdings, vm.financialData.value, 2026..2026, "gross"
        ).single()
        assertEquals(3500.0, actual.amount!!, 0.0)
        assertEquals(0, actual.pending)
        compose.onAllNodesWithText(app.getString(R.string.dividend_history_pending)).assertCountEquals(0)
        assertEquals(before + 2, requests.count { it == path })

        // Restart from the persisted completed response. The special rollover
        // check must not load the symbol again in the same year.
        compose.runOnIdle { models.clear() }
        val reopened = model(refreshOnStart = true, financialClock = now::get)
        compose.runOnIdle {
            reopened.setForegroundPriceActive(true)
            check = reopened.refreshForegroundFinancialYear()
        }
        runBlocking { check.join() }
        assertEquals(before + 2, requests.count { it == path })
        assertEquals("available", reopened.financialData.value["7203"]?.completedCalendarYear?.status)
    }

    @Test fun yearRolloverFailurePreservesHistoryAndNormalRetryCooldown() {
        val realNow = System.currentTimeMillis()
        seedStartupRefreshFixture(realNow, PriceRefreshPolicy.japanDate(realNow))
        val midnight = java.time.Instant.parse("2027-12-31T15:00:00Z").toEpochMilli()
        val now = java.util.concurrent.atomic.AtomicLong(midnight)
        val old = """{"security":{"code":"7203"},"dividends":{"history_basis":"calendar_year_observed_distributions",
          "records":[{"calendar_year":2026,"calendar_year_distribution_per_share":20,
          "field_units":{"calendar_year_distribution_per_share":"jpy_per_share"}}]}}"""
        rolloverFinancialBody = old
        prefs.edit().putString("financial_7203", old)
            .putString("financial_date_7203", "2027-12-31")
            .putString("financial_fetch_attempt_jst_7203", "2027-12-31")
            .putLong("financial_fetch_attempt_at_7203", midnight - 1).commit()
        failFinancialCode = "7203"
        val vm = model(refreshOnStart = true, financialClock = now::get)
        lateinit var check: kotlinx.coroutines.Job
        compose.runOnIdle {
            vm.setForegroundPriceActive(true)
            check = vm.refreshForegroundFinancialYear()
        }
        runBlocking { check.join() }
        val path = "/api/v1/financial-data/7203"
        assertEquals(1, requests.count { it == path })
        assertTrue(prefs.contains("financial_fetch_failure_7203"))
        assertEquals(old, prefs.getString("financial_7203", null))
        assertEquals(20.0, vm.financialData.value["7203"]!!.dividends.single().dps, 0.0)
        compose.runOnIdle { check = vm.refreshForegroundFinancialYear() }
        runBlocking { check.join() }
        assertEquals(1, requests.count { it == path })
        now.addAndGet(MarketFetchPolicy.FAILURE_RETRY_MILLIS - 1)
        runBlocking { vm.fetchFinancialData("7203") }
        assertEquals(1, requests.count { it == path })
        failFinancialCode = null
        now.addAndGet(2L)
        assertNotNull(runBlocking { vm.fetchFinancialData("7203") })
        assertEquals(2, requests.count { it == path })
        assertFalse(prefs.contains("financial_fetch_failure_7203"))
    }

    @Test fun yearRolloverAuthoritativeMissingDocumentClearsOnlyFinancialCache() {
        val realNow = System.currentTimeMillis()
        seedStartupRefreshFixture(realNow, PriceRefreshPolicy.japanDate(realNow))
        val midnight = java.time.Instant.parse("2028-12-31T15:00:00Z").toEpochMilli()
        val old = """{"security":{"code":"7203"},"dividends":{"history_basis":"calendar_year_observed_distributions",
          "records":[{"calendar_year":2027,"calendar_year_distribution_per_share":20,
          "field_units":{"calendar_year_distribution_per_share":"jpy_per_share"}}]}}"""
        prefs.edit().putString("financial_7203", old)
            .putString("financial_date_7203", "2028-12-31")
            .putString("financial_fetch_attempt_jst_7203", "2028-12-31")
            .putLong("financial_fetch_attempt_at_7203", midnight - 1).commit()
        notFoundFinancialCode = "7203"
        val vm = model(refreshOnStart = true, financialClock = { midnight })
        val holdings = vm.holdings.value.map { it.id to it.shares }
        val edit = DividendHistoryOverride(2027, 2500.0, 21.0, true, true)
        lateinit var check: kotlinx.coroutines.Job
        compose.runOnIdle {
            vm.saveDividendHistoryOverrides("7203", setOf(2027), listOf(edit))
            vm.setForegroundPriceActive(true)
            check = vm.refreshForegroundFinancialYear()
        }
        runBlocking { check.join() }
        assertEquals(1, requests.count { it == "/api/v1/financial-data/7203" })
        assertFalse(prefs.contains("financial_7203"))
        assertFalse(prefs.contains("financial_date_7203"))
        assertNull(vm.financialData.value["7203"])
        assertEquals(holdings, vm.holdings.value.map { it.id to it.shares })
        assertEquals(listOf(edit), vm.dividendHistoryOverrides.value["7203"])
    }

    @Test fun sameDayStartupMigratesStaleFinancialPayloadOnlyOncePerSecurity() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        val oldVersion = currentFinancialPayloadVersion - 1
        seedStartupRefreshFixture(now, today, oldVersion)
        // A same-day successful request for the old contract must not suppress this upgrade.
        prefs.edit()
            .putString("financial_date_7203", today)
            .putLong("financial_fetch_attempt_at_7203", now)
            .putString("financial_fetch_attempt_jst_7203", today)
            .putInt("financial_contract_attempt_version_7203", oldVersion)
            .commit()

        model(refreshOnStart = true)
        compose.waitUntil(10_000) {
            prefs.getInt("financial_contract_version_7203", 0) == currentFinancialPayloadVersion &&
                requests.contains("/api/v1/notification-prices")
        }
        compose.waitForIdle()
        assertEquals(now, prefs.getLong("startup_fetch_attempt_at", 0L))
        // 7203 is present in both the fixture's holdings and watchlist; 2914 is already current.
        assertEquals(
            listOf("/api/v1/financial-data/7203", "/api/v1/financial-data/revision", "/api/v1/notification-prices"),
            requests.sorted()
        )

        compose.runOnIdle { models.clear() }
        requests.clear()
        model(refreshOnStart = true)
        compose.waitUntil(10_000) { requests.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf("/api/v1/notification-prices"), requests.toList())
    }

    @Test fun failedSameDayFinancialMigrationKeepsOldVersionAndHonorsRetryCooldown() {
        val now = System.currentTimeMillis()
        val oldVersion = currentFinancialPayloadVersion - 1
        seedStartupRefreshFixture(now, PriceRefreshPolicy.japanDate(now), oldVersion)
        failFinancialCode = "7203"
        val vm = model(refreshOnStart = true)
        val attemptKey = "financial_fetch_attempt_at_7203"
        val requestPath = "/api/v1/financial-data/7203"
        compose.waitUntil(10_000) { prefs.contains("financial_fetch_failure_7203") }
        assertEquals(oldVersion, prefs.getInt("financial_contract_version_7203", 0))
        assertEquals(1, requests.count { it == requestPath })

        // No real sleep or wall-clock changes: move the stored attempt across the retry boundary.
        prefs.edit().putLong(attemptKey, System.currentTimeMillis()).commit()
        runBlocking { runCatching { vm.fetchFinancialData("7203") } }
        assertEquals(1, requests.count { it == requestPath })

        failFinancialCode = null
        prefs.edit().putLong(attemptKey, System.currentTimeMillis() - MarketFetchPolicy.FAILURE_RETRY_MILLIS - 1).commit()
        assertNotNull(runBlocking { vm.fetchFinancialData("7203") })
        assertEquals(2, requests.count { it == requestPath })
        assertEquals(currentFinancialPayloadVersion, prefs.getInt("financial_contract_version_7203", 0))
        assertFalse(prefs.contains("financial_fetch_failure_7203"))
        assertFalse(requests.contains("/api/v1/financial-data/2914"))
    }

    @Test fun failedPriceRefreshRetriesAfterCooldownWhenStartupRefreshIsSuppressed() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        prefs.edit()
            .putLong("startup_fetch_attempt_at", now)
            .putString("startup_fetch_attempt_jst", today)
            .putLong("last_price_fetch_attempt_at", now - 31_000L)
            .putString("last_price_fetch_attempt_jst_date", today)
            .putString("last_price_fetch_status", "failed")
            .commit()

        model(refreshOnStart = true)

        compose.waitUntil(10_000) { requests.contains("/api/v1/notification-prices") }
    }

    @Test fun startupRechecksStaleSuccessfulPriceAfterDailyStartupWasAlreadyRecorded() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        val lastPriceAttempt = now - 24L * 60 * 60 * 1_000L
        prefs.edit()
            .putLong("startup_fetch_attempt_at", now - 60 * 60 * 1_000L)
            .putString("startup_fetch_attempt_jst", today)
            .putInt("irbank_yield_contract_version", 1)
            .putLong("last_price_fetch_attempt_at", lastPriceAttempt)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(lastPriceAttempt))
            .putString("last_price_fetch_status", "ok")
            .commit()

        model(refreshOnStart = true)

        compose.waitUntil(10_000) { requests.contains("/api/v1/notification-prices") }
    }

    @Test fun startupAppliesRepublishedPricesInsideDailyCooldown() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        prefs.edit().putLong("startup_fetch_attempt_at", now)
            .putString("startup_fetch_attempt_jst", today)
            .putLong("last_price_fetch_attempt_at", now)
            .putString("last_price_fetch_attempt_jst_date", today)
            .putString("last_price_fetch_status", "ok")
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1)
            .putString("applied_price_run_id", notificationQuoteDate + "-" + "a".repeat(32)).commit()
        liveQuoteFixture = true
        val vm = model(refreshOnStart = true, notificationWatchlistCodes = listOf("8306"))
        compose.waitUntil(15_000) {
            prefs.getString("applied_price_run_id", null) == notificationQuoteDate &&
                vm.holdings.value.any { it.code == "7203" && it.price == 3000.0 } &&
                vm.watchlist.value.any { it.code == "8306" && it.price == 3000.0 }
        }
        assertEquals(2, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(notificationQuoteDate, prefs.getString("checked_price_run_id", null))
        assertEquals("−21 (-0.70%)", vm.publishedJapaneseQuotes.value["8306"]?.movement())
        val detail = mutableStateOf(false)
        compose.setContent {
            KuroganeDividendTheme {
                if (detail.value) StockDetailScreen("8306", vm)
                else com.kurogane.dividend.ui.screens.WatchlistScreen(vm)
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("−21 (-0.70%)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("−21 (-0.70%)").assertIsDisplayed()
        compose.runOnIdle { detail.value = true }
        compose.waitUntil(15_000) { compose.onAllNodesWithText("−21 (-0.70%)").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("−21 (-0.70%)").assertIsDisplayed()
    }

    @Test fun startupDoesNotAdvanceAppliedGenerationForCarriedQuoteAndDoesNotRefetchItsGroup() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        val oldRun = notificationQuoteDate + "-" + "a".repeat(32)
        prefs.edit().putLong("startup_fetch_attempt_at", now)
            .putString("startup_fetch_attempt_jst", today)
            .putLong("last_price_fetch_attempt_at", now)
            .putString("last_price_fetch_attempt_jst_date", today)
            .putString("last_price_fetch_status", "ok")
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1)
            .putString("applied_price_run_id", oldRun).commit()
        liveQuoteFixture = true
        carriedQuoteFixture = true
        val vm = model(refreshOnStart = true, notificationWatchlistCodes = listOf("8306"))
        compose.waitUntil(15_000) { prefs.getString("checked_price_run_id", null) == notificationQuoteDate }
        assertEquals(oldRun, prefs.getString("applied_price_run_id", null))
        assertEquals(1000.0, vm.watchlist.value.first { it.code == "8306" }.price, 0.0)
        assertNull(vm.publishedJapaneseQuotes.value["8306"])
        assertEquals(2, requests.count { it == "/api/v1/notification-prices" })
        val beforeRestart = requests.size
        model(refreshOnStart = true, notificationWatchlistCodes = listOf("8306"))
        compose.waitUntil(10_000) { requests.size > beforeRestart }
        compose.waitForIdle()
        assertEquals(listOf("/api/v1/notification-prices"), requests.drop(beforeRestart))
        assertEquals(oldRun, prefs.getString("applied_price_run_id", null))
    }

    @Test fun annualDpsContractRefreshDoesNotReplaceFreshNotificationPriceSnapshot() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        prefs.edit()
            .putInt("annual_dps_contract_version", 2)
            .putInt("irbank_yield_contract_version", 1)
            .putLong("last_price_fetch_attempt_at", now)
            .putString("last_price_fetch_attempt_jst_date", today)
            .putString("last_price_fetch_status", "ok")
            .commit()
        liveQuoteFixture = true
        prefs.edit().putString("applied_price_run_id", notificationQuoteDate).commit()

        model(refreshOnStart = true)

        compose.waitUntil(10_000) { prefs.getInt("annual_dps_contract_version", 0) == 3 }
        assertEquals(1, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(1, requests.count { it == "/api/v1/live-quotes" })
        assertTrue(requests.none { "search-catalog" in it })
        assertEquals(now, prefs.getLong("last_price_fetch_attempt_at", 0L))
        assertEquals("ok", prefs.getString("last_price_fetch_status", null))
        assertTrue(NotificationPriceCache(app).read().isEmpty())
    }

    @Test fun duePriceAndAnnualDpsRefreshShareOneTargetedQuoteSnapshot() {
        val now = System.currentTimeMillis()
        val previousFetchAt = now - 24L * 60 * 60 * 1_000L
        prefs.edit()
            .putInt("annual_dps_contract_version", 2)
            .putInt("irbank_yield_contract_version", 1)
            .putLong("last_price_fetch_attempt_at", previousFetchAt)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(previousFetchAt))
            .putString("last_price_fetch_status", "ok")
            .commit()
        liveQuoteFixture = true

        model(refreshOnStart = true)

        compose.waitUntil(10_000) {
            prefs.getInt("annual_dps_contract_version", 0) == 3 &&
                prefs.getString("last_price_fetch_status", null) == "ok"
        }
        assertEquals(1, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(1, requests.count { it == "/api/v1/live-quotes" })
        assertTrue(requests.none { "search-catalog" in it })
        val cachedPrices = NotificationPriceCache(app).read()
        assertTrue(cachedPrices.containsKey("7203"))
        assertEquals(notificationQuoteDate, cachedPrices.getValue("7203").quoteDate)
    }

    @Test fun missingHeldQuoteFallsBackForDpsButNotForNotificationPrice() {
        val now = System.currentTimeMillis()
        val previousFetchAt = now - 24L * 60 * 60 * 1_000L
        prefs.edit()
            .putInt("annual_dps_contract_version", 2)
            .putInt("irbank_yield_contract_version", 1)
            .putLong("last_price_fetch_attempt_at", previousFetchAt)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(previousFetchAt))
            .putString("last_price_fetch_status", "ok")
            .commit()
        liveQuoteFixture = true
        omit7203FromMultiCodeSnapshot = true

        model(refreshOnStart = true)

        compose.waitUntil(10_000) {
            prefs.getInt("annual_dps_contract_version", 0) == 3 &&
                prefs.getString("last_price_fetch_status", null) == "ok"
        }
        assertEquals(1, requests.count { it == "/api/v1/notification-prices" })
        assertEquals(1, requests.count { it == "/api/v1/live-quotes" })
        val dividends = org.json.JSONObject(prefs.getString("dividend_per_share", "{}") ?: "{}")
        assertEquals(75.0, dividends.getDouble("7203"), 0.0)
        assertFalse(NotificationPriceCache(app).read().containsKey("7203"))
    }

    @Test fun laterNotificationPriceBatchFailurePersistsEarlierQuotesAndHonorsRetryAfter() {
        val now = System.currentTimeMillis()
        val today = PriceRefreshPolicy.japanDate(now)
        val previousFetchAt = now - 24L * 60 * 60 * 1_000L
        val targetCodes = (1000..1008).map(Int::toString)
        prefs.edit()
            .putInt("annual_dps_contract_version", 3)
            .putInt("irbank_yield_contract_version", 1)
            .putLong("startup_fetch_attempt_at", now)
            .putString("startup_fetch_attempt_jst", today)
            .putLong("last_price_fetch_attempt_at", previousFetchAt)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(previousFetchAt))
            .putString("last_price_fetch_status", "ok")
            .commit()
        liveQuoteFixture = true
        failSecondNotificationPriceBatch = true

        model(refreshOnStart = true, notificationWatchlistCodes = targetCodes)

        compose.waitUntil(10_000) {
            prefs.getString("last_price_fetch_status", null) == "failed" &&
                NotificationPriceCache(app).read().size == 10
        }

        val cached = NotificationPriceCache(app).read()
        val firstBatchCodes = setOf("7203", "2914") + (1000..1007).map(Int::toString)
        assertEquals(firstBatchCodes, cached.keys)
        assertEquals(2, requests.count { it == "/api/v1/notification-prices" })
        val attemptedAt = prefs.getLong("last_price_fetch_attempt_at", 0L)
        val retryAfterAt = prefs.getLong("last_price_fetch_retry_after_at", 0L)
        assertTrue("partial response must retain a future retry deadline", retryAfterAt > attemptedAt)
        assertTrue("Retry-After: 120 must be retained", retryAfterAt - attemptedAt in 119_000L..120_000L)
        assertEquals("failed", prefs.getString("last_price_fetch_status", null))

        val notificationRequestCount = requests.count { it == "/api/v1/notification-prices" }
        val gateNow = System.currentTimeMillis()
        prefs.edit()
            .putLong("startup_fetch_attempt_at", gateNow)
            .putString("startup_fetch_attempt_jst", PriceRefreshPolicy.japanDate(gateNow))
            .putLong("last_price_fetch_attempt_at", gateNow - MarketFetchPolicy.FAILURE_RETRY_MILLIS - 1L)
            .putString("last_price_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(gateNow))
            .putString("last_price_fetch_status", "failed")
            .putLong("last_price_fetch_retry_after_at", gateNow + 60_000L)
            .commit()
        model(refreshOnStart = true, notificationWatchlistCodes = targetCodes)
        compose.waitForIdle()
        assertEquals(notificationRequestCount, requests.count { it == "/api/v1/notification-prices"})
    }

    @Test fun startupSkipsRecentFetchEvenAcrossDateBoundary() {
        val now = System.currentTimeMillis()
        seedStartupRefreshFixture(now - 3_600_000L, PriceRefreshPolicy.japanDate(now - 86_400_000L))
        model(refreshOnStart = true)
        compose.waitUntil(10_000) { requests.isNotEmpty() }
        compose.waitForIdle()
        assertEquals(listOf("/api/v1/notification-prices"), requests.toList())
    }

    @Test fun dueStartupFetchesHoldingsWithoutCatalogOrSpeculativeHistory() {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("startup_fetch_attempt_at", now - 86_400_000L)
            .putString("startup_fetch_attempt_jst", PriceRefreshPolicy.japanDate(now - 86_400_000L))
            .putInt("irbank_yield_contract_version", 1)
            .putLong("fx_fetch_attempt_at", now)
            .putString("fx_fetch_attempt_jst_date", PriceRefreshPolicy.japanDate(now)).commit()
        val vm = model(refreshOnStart = true)
        awaitFilled(vm)
        fill(vm)
        assertTrue(prefs.getLong("startup_fetch_attempt_at", 0L) >= now)
        assertTrue(
            "Unexpected startup asset requests: $requests",
            requests.none { "catalog" in it || "monthly-prices" in it || "share-splits" in it },
        )
    }

    @Test fun failedDataRetriesSameDayAfterCooldownAndSuccessStopsFurtherRequests() {
        val vm = model()
        offline = true
        fill(vm)
        val failedCount = requests.size
        fill(vm)
        assertEquals(failedCount, requests.size)
        // Advance the stored attempt times, without sleeping or changing the device clock.
        val editor = prefs.edit()
        prefs.all.filter { (key, value) -> key.contains("attempt_at") && value is Long }.keys.forEach {
            editor.putLong(it, System.currentTimeMillis() - 31_000)
        }
        editor.commit()
        offline = false
        fill(vm)
        awaitFilled(vm)
        assertTrue(requests.size > failedCount)
        val successCount = requests.size
        fill(vm)
        assertEquals(successCount, requests.size)
    }

    @Test fun successfulEmptyFinancialHistoryIsNotRetriedOnEveryVisit() {
        val vm = model()
        emptyFinancial = true
        fill(vm)
        val securityPaths = listOf("7203", "2914", "AAPL").map { "/api/v1/financial-data/$it" }
        val count = requests.count { it in securityPaths }
        val totalRequests = requests.size
        fill(vm)
        assertEquals(3, count)
        securityPaths.forEach { path -> assertEquals(path, 1, requests.count { it == path }) }
        assertEquals(count, requests.count { it in securityPaths })
        assertEquals(totalRequests, requests.size)
    }

    @Test fun forecastReplacesNoDividendQuoteAndSurvivesCachedRefreshForEveryHeldJapaneseCode() {
        forecastDps = 80.0
        quoteNoDividend = true
        val vm = model()
        fill(vm)
        for (code in listOf("7203", "2914")) {
            val held = vm.holdings.value.first { it.code == code }
            assertEquals(80.0, held.dps, 0.0)
            assertFalse(held.isNoDividendConfirmed)
            assertEquals(held.shares * 80.0, held.annualDividend, 0.0)
            assertEquals(80.0 / held.price * 100.0, held.liveYield, 0.00001)
        }
        fill(vm)
        assertEquals(80.0, vm.holdings.value.first { it.code == "7203" }.dps, 0.0)
        val detail = mutableStateOf(false)
        compose.setContent {
            KuroganeDividendTheme {
                if (detail.value) StockDetailScreen("7203", vm) else AssetManagementScreen(vm)
            }
        }
        compose.onNodeWithTag("asset_management_list")
            .performScrollToNode(hasText("¥8,000/年"))
        assertTrue(compose.onAllNodesWithText("¥8,000/年").fetchSemanticsNodes().isNotEmpty())
        compose.runOnIdle { detail.value = true }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("¥80").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("¥80").onFirst().assertIsDisplayed()
        // Stock Detail resolves the zero quote again; its buy signal must keep the issuer forecast.
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("配当利回り 2.67%"))
        compose.onNodeWithText("配当利回り 2.67%").assertIsDisplayed()
        compose.onAllNodesWithText("配当利回り 0.00%（無配）").assertCountEquals(0)

    }

    @Test fun monthlyChartSwitchesBothWaysWithoutChangingHoldings() {
        val vm = model()
        val holdings = vm.holdings.value
        compose.setContent {
            KuroganeDividendTheme {
                com.kurogane.dividend.ui.screens.MonthlyDividendEstimateCard(
                    vm, holdings, "gross", null, false, null, true
                )
            }
        }
        val receipt = compose.onNodeWithText(app.getString(R.string.annual_dividend_month_mode_receipt))
        val rights = compose.onNodeWithText(app.getString(R.string.annual_dividend_month_mode_ex_dividend))
        receipt.assertIsSelected()
        rights.performClick().assertIsSelected()
        receipt.performClick().assertIsSelected()
        assertEquals(holdings, vm.holdings.value)
    }

    @Test fun detailBookmarkCanBeAddedAndRemoved() {
        val vm = model(notificationWatchlistCodes = emptyList())
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        compose.onNodeWithContentDescription("ウォッチリストに登録").performClick()
        compose.onNodeWithContentDescription("ウォッチリスト登録済み").performClick()
        compose.onNodeWithContentDescription("ウォッチリストに登録").assertExists()
        assertTrue(vm.watchlist.value.isEmpty())
    }

    @Test fun watchlistDeleteAndUndoRestoresTheSameStock() {
        val vm = model(notificationWatchlistCodes = listOf("7203"))
        val original = vm.watchlist.value.single()
        compose.setContent { KuroganeDividendTheme { com.kurogane.dividend.ui.screens.WatchlistScreen(vm) } }
        val card = hasTestTag("watchlist_card_7203")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(card)
        compose.onNode(card).performTouchInput { swipeLeft() }
        compose.onNode(hasText("削除") and hasAnyAncestor(card)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("元に戻す").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(vm.watchlist.value.isEmpty())
        compose.onNodeWithText("元に戻す").performClick()
        compose.waitUntil(5_000) { vm.watchlist.value.isNotEmpty() }
        assertEquals(original, vm.watchlist.value.single())
    }

    @Test fun detailBuyUpSimulatorChangesPreviewOnly() {
        val vm = model()
        fill(vm)
        val shares = vm.holdings.value.first { it.code == "7203" }.shares
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        val simulator = app.getString(R.string.stock_detail_text_12)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(simulator))
        compose.onNodeWithText(simulator).performClick()
        fun preview(added: Int) = app.getString(R.string.stock_detail_text_13, added, shares + added)
        compose.onNodeWithText(preview(100)).assertExists()
        compose.onNodeWithText("+100").performScrollTo().performClick()
        compose.onNodeWithText(preview(200)).assertExists()
        compose.onNodeWithText("-100").performClick()
        compose.onNodeWithText(preview(100)).assertExists()
        assertEquals(shares, vm.holdings.value.first { it.code == "7203" }.shares)
    }

    @Test fun noDividendQuoteIsShownAsNoDividendOnAssetAndDetailScreens() {
        quoteNoDividend = true
        val vm = model()
        fill(vm)
        val holding = vm.holdings.value.first { it.code == "7203" }
        assertTrue(holding.isNoDividendConfirmed)
        assertEquals(0.0, holding.dps, 0.0)
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("0.00%（無配）").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("0.00%（無配）").onFirst().assertIsDisplayed()
    }

    @Test fun unknownQuoteDoesNotBecomeNoDividendOnAssetAndDetailScreens() {
        quoteUnknown = true
        val vm = model()
        fill(vm)
        assertFalse(vm.holdings.value.first { it.code == "7203" }.isNoDividendConfirmed)
        assertFalse(vm.holdings.value.first { it.code == "7203" }.hasKnownAnnualDividend)
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("未取得").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("0.00%（無配）").assertCountEquals(0)
    }

    private fun assertEventsPreserveConfirmedZero(vm: DividendViewModel, code: String) {
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"))
        val decemberEnd = today.withMonth(12).withDayOfMonth(31)
        val held = vm.holdings.value.first { it.code == code }
        val events = vm.dividendEventsFor(code)
        val upcoming = vm.upcomingDividendEventFor(code)
        assertEquals(decemberEnd, upcoming?.exDividendDate)
        // Keep the 60-yen forecast assertion even when running on the ex-dividend date.
        assertEquals(60.0, requireNotNull(com.kurogane.dividend.model.AnnualDividendResolver.eventForecast(
            events, upcoming, decemberEnd.minusDays(1)
        )), 0.0)
        // An event estimate must never override an explicit no-dividend quote.
        assertEquals(0.0, held.dps, 0.0)
        assertTrue(held.isNoDividendConfirmed)
    }

    @Test fun eventForecastRefreshesEvenWhenHoldingAlreadyHasDividendMonths() {
        quoteNoDividend = true
        val vm = model()
        fill(vm)
        assertEquals(listOf(6, 12), vm.holdings.value.first { it.code == "7203" }.dividendMonths)
        eventForecast = true
        val editor = prefs.edit()
        prefs.all.filter { (key, value) -> key.contains("attempt_at") && value is Long }.keys.forEach {
            editor.putLong(it, System.currentTimeMillis() - 31_000)
        }
        editor.commit()
        fill(vm)
        for (code in listOf("7203", "2914")) {
            assertEventsPreserveConfirmedZero(vm, code)
        }
    }

    @Test fun japaneseFiscalChartDoesNotTreatCalendarEventsAsIssuerForecast() {
        quoteNoDividend = true
        eventForecast = true
        val vm = model()
        fill(vm)
        assertEventsPreserveConfirmedZero(vm, "7203")
        compose.setContent { KuroganeDividendTheme { StockDetailScreen("7203", vm) } }
        val year = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).year
        val label = "${year}期"
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(label))
        val bar = compose.onNode(hasClickAction() and hasAnyDescendant(hasText(label)), useUnmergedTree = true)
        bar.assert(hasAnyDescendant(hasText("無配")))
        bar.assert(!hasAnyDescendant(hasText("予想")))
    }

    @Test fun monthlyAndSplitFailuresCanRetrySameDay() {
        val vm = model()
        offline = true
        assertThrows(IOException::class.java) { runBlocking { vm.loadMonthlyPriceHistory(listOf("7203"), listOf("2025-12")) } }
        val from = java.time.LocalDate.of(2024, 1, 1)
        val to = java.time.LocalDate.of(2025, 12, 31)
        assertThrows(IOException::class.java) { runBlocking { vm.loadShareSplitHistory("7203", from, to) } }
        val editor = prefs.edit()
        prefs.all.filter { (key, value) -> key.contains("attempt_at") && value is Long }.keys.forEach {
            editor.putLong(it, System.currentTimeMillis() - 31_000)
        }
        editor.commit()
        offline = false
        runBlocking { vm.loadMonthlyPriceHistory(listOf("7203"), listOf("2025-12")) }
        assertEquals(2, requests.count { it.contains("monthly-price-history") })
        // A matching split response is covered by the Repository tests; here verify it reaches HTTP again.
        runCatching { runBlocking { vm.loadShareSplitHistory("7203", from, to) } }
        assertEquals(2, requests.count { it.contains("share-split-history") })
    }

    @Test fun monthlyRefreshRequestsOnlyDueMonthsAndReturnsTheCompleteCachedSeries() {
        monthlyFixture = true
        val vm = model()
        val first = runBlocking { vm.loadMonthlyPriceHistory(listOf("7203"), listOf("2024-12")) }
        assertEquals(2400.0, first.single().prices.single().close, 0.0)
        val result = runBlocking {
            vm.loadMonthlyPriceHistory(listOf("7203"), listOf("2024-12", "2025-12"))
        }.single().prices
        assertEquals(listOf("2024-12", "2025-12"), result.map { it.month })
        assertEquals(listOf(2400.0, 2800.0), result.map { it.close })
        val monthlyRequests = requestUrls.filter { "monthly-price-history" in it }
        assertEquals(2, monthlyRequests.size)
        assertTrue(monthlyRequests.last().endsWith("months=2025-12"))
        runBlocking { vm.loadMonthlyPriceHistory(listOf("7203"), listOf("2024-12", "2025-12")) }
        assertEquals(2, requestUrls.count { "monthly-price-history" in it })
    }

    @Test fun explicitUnverifiedMonthEvictsOnlyThatCachedQuoteAndVerifiedCorrectionRestoresIt() {
        monthlyFixture = true
        val vm = model()
        val months = listOf("2024-12", "2025-12")
        fun refresh(): CloudflareMonthlyPriceSeries {
            val editor = prefs.edit()
            months.forEach { month ->
                editor.remove("monthly_price_fetch_attempt_at_7203_$month")
                    .remove("monthly_price_fetch_attempt_jst_7203_$month")
            }
            editor.commit()
            return runBlocking { vm.loadMonthlyPriceHistory(listOf("7203"), months) }.single()
        }
        assertEquals(months, refresh().prices.map { it.month })
        monthlyFixtureResponse = """{"items":[{"code":"7203","prices":[]}]}"""
        assertEquals(months, refresh().prices.map { it.month })
        monthlyFixtureResponse = """{"items":[{"code":"7203","prices":[{"month":"2025-12","date":"2025-12-30","close":null,"verification_status":"unverified"}]}]}"""
        assertEquals(listOf("2024-12"), refresh().prices.map { it.month })
        assertEquals(setOf("2025-12"), vm.cachedMonthlyPriceHistory(listOf("7203"), months).single().unverifiedMonths)
        monthlyFixtureResponse = """{"items":[{"code":"7203","prices":[{"month":"2025-12","date":"2025-12-30","close":2900,"verification_status":"verified"}]}]}"""
        val corrected = refresh()
        assertEquals(listOf(2400.0, 2900.0), corrected.prices.map { it.close })
        assertTrue(corrected.unverifiedMonths.isEmpty())
    }
}
