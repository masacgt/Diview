package com.kurogane.dividend

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.kurogane.dividend.data.CloudflareMarketQuote
import com.kurogane.dividend.data.CloudflarePriceCatalogSnapshot
import com.kurogane.dividend.data.CloudflareMarketRepository
import com.kurogane.dividend.data.LocalImportStore
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.notifications.DiviewNotifications
import com.kurogane.dividend.notifications.DividendNotificationWorker
import com.kurogane.dividend.notifications.NotificationKind
import com.kurogane.dividend.notifications.NotificationPriceCache
import com.kurogane.dividend.notifications.NotificationScheduler
import com.kurogane.dividend.notifications.NotificationStore
import com.kurogane.dividend.notifications.PriceNotificationTiming
import com.kurogane.dividend.notifications.TseTradingCalendar
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Opt-in acceptance flow for the production R2 quote catalog and the actual offline WorkManager worker.
 * Invoke individual methods only on the disposable API 35 AVD with
 * -e allowLiveR2NotificationAcceptance true. The host controls the clock and network between phases.
 */
@RunWith(AndroidJUnit4::class)
class ProductionCatalogOfflineWorkerTest {
    @get:Rule(order = 0) val notificationPermission: GrantPermissionRule = GrantPermissionRule.grant(
        *if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
    )

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun requireExplicitDisposableAvdRun() {
        assumeTrue(
            "Live production acceptance requires an explicit opt-in",
            InstrumentationRegistry.getArguments().getString("allowLiveR2NotificationAcceptance") == "true"
        )
        assumeTrue("This acceptance flow is limited to an emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
    }

    @Test fun fetchProductionQuoteAndPersistTheDeviceCache() = runBlocking {
        requireExplicitDisposableAvdRun()
        val work = WorkManager.getInstance(context)
        work.cancelAllWork().result.get(30, TimeUnit.SECONDS)
        listOf("local_import_store", "notification_preferences", "notification_delivery", "notification_price_cache")
            .forEach { name -> context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }

        val snapshot = CloudflareMarketRepository().fetchTargetedPriceSnapshot(listOf("7203"))
        val quote = snapshot.quotes["7203"]
            ?: throw AssertionError("Production R2-backed quote catalog must contain 7203")
        assertNotNull("Quote must carry its market date", quote.quoteDate)
        assertTrue("Quote price must be positive", quote.price.isFinite() && quote.price > 0.0)
        LocalImportStore(context).saveWatchlist(
            listOf(
                WatchlistStock(
                    code = "7203",
                    name = "トヨタ自動車",
                    market = "東証",
                    sector = "輸送用機器",
                    category = "jp",
                    price = quote.price,
                    dps = 100.0,
                    currentYield = 100.0 / quote.price * 100.0,
                    targetYield = 0.1,
                    targetPrice = 0.0,
                    dailyChange = "",
                    isPositive = true,
                    payoutMonths = emptyList(),
                    payoutTiming = "",
                    desc = "",
                    alertEnabled = true
                )
            )
        )
        NotificationStore(context).setEnabled(NotificationKind.PRICE, true)
        val fetchedAtMillis = System.currentTimeMillis()
        assertTrue(
            "Production price cache must finish writing before the app process exits",
            NotificationPriceCache(context).mergeAndCommit(
                snapshot.copy(quotes = mapOf("7203" to quote)),
                fetchedAtMillis
            )
        )

        val cached = NotificationPriceCache(context).read()["7203"]
            ?: throw AssertionError("Production quote and provenance must remain in the device cache")
        assertEquals(quote.price, cached.price, 0.0)
        assertEquals(quote.quoteDate, cached.quoteDate)
        assertEquals(fetchedAtMillis, cached.fetchedAtMillis)
        assertEquals(snapshot.marketDataDate, cached.marketDataDate)
        assertEquals(snapshot.generation, cached.generation)
        assertTrue("Watchlist fixture must persist", LocalImportStore(context).loadWatchlist()?.single()?.alertEnabled == true)
        val notifications = DiviewNotifications(context)
        notifications.createChannels()
        assertTrue("Notification permission and channel must allow posting", notifications.canPost(DiviewNotifications.PRICE_CHANNEL))
    }

    @Test fun morningWorkerAppliesProductionQuoteFreshnessWithoutNetwork() =
        assertProductionQuoteAtCheckpoint(morning = true)

    @Test fun eveningWorkerHonorsProductionQuoteFreshnessWithoutNetwork() =
        assertProductionQuoteAtCheckpoint(morning = false)

    private fun assertProductionQuoteAtCheckpoint(morning: Boolean) {
        requireExplicitDisposableAvdRun()
        assertOffline()
        val now = ZonedDateTime.now()
        assertTrue("Run this phase inside the selected price notification window",
            PriceNotificationTiming.withinWindow(now, morning))
        val quote = NotificationPriceCache(context).read()["7203"]
            ?: throw AssertionError("Production quote must remain in the device cache")
        val expected = TseTradingCalendar.latestCompletedSessionDate(now)
        val isCurrent = quote.quoteDate == expected.toString()
        context.getSharedPreferences("notification_delivery", Context.MODE_PRIVATE).edit().clear().commit()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(DiviewNotifications.PRICE_ID)
        val info = enqueuePriceWorker(morning)
        if (isCurrent) {
            assertEquals(WorkInfo.State.SUCCEEDED, info.state)
            assertAlertNotification(requireNotNull(awaitPriceNotification(manager)).notification)
            assertTrue(NotificationStore(context).priceStates().getValue("7203").ready)
        } else {
            assertTrue("A stale production quote must not post", awaitPriceNotification(manager) == null)
            assertFalse(NotificationStore(context).priceStates()["7203"]?.ready == true)
        }
        assertTrue(NotificationStore(context).pendingPriceAlerts().isEmpty())
    }

    @Test fun seedFreshLocalQuoteForOfflineWorkerDelivery() {
        requireExplicitDisposableAvdRun()
        clearAcceptancePreferences()
        seedFreshLocalQuote()
    }

    @Test fun morningWorkerPostsFreshLocalFixtureWithoutNetwork() =
        assertFreshFixturePostsAtCheckpoint(morning = true)

    @Test fun eveningWorkerPostsFreshLocalFixtureWithoutNetwork() =
        assertFreshFixturePostsAtCheckpoint(morning = false)

    private fun assertFreshFixturePostsAtCheckpoint(morning: Boolean) {
        requireExplicitDisposableAvdRun()
        assertOffline()
        assertTrue(PriceNotificationTiming.withinWindow(ZonedDateTime.now(), morning))
        clearAcceptancePreferences()
        seedFreshLocalQuote()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(DiviewNotifications.PRICE_ID)
        try {
            assertEquals(WorkInfo.State.SUCCEEDED, enqueuePriceWorker(morning).state)
            assertAlertNotification(requireNotNull(awaitPriceNotification(manager)).notification)
            val store = NotificationStore(context)
            assertTrue(store.pendingPriceAlerts().isEmpty())
            assertEquals(
                LocalDate.now(com.kurogane.dividend.notifications.NotificationPolicy.japanZone).toString(),
                store.priceStates().getValue("7203").notifiedDate,
            )
            manager.cancel(DiviewNotifications.PRICE_ID)
            assertEquals(WorkInfo.State.SUCCEEDED, enqueuePriceWorker(morning).state)
            assertTrue("A second job must not duplicate the same alert", awaitPriceNotification(manager) == null)
        } finally {
            clearAcceptancePreferences()
            manager.cancel(DiviewNotifications.PRICE_ID)
        }
    }

    @Test fun scheduledMorningWorkPostsFreshLocalFixtureWithoutNetwork() =
        assertScheduledFixturePostsAndReanchors(morning = true)

    @Test fun scheduledEveningWorkPostsFreshLocalFixtureWithoutNetwork() =
        assertScheduledFixturePostsAndReanchors(morning = false)

    private fun assertScheduledFixturePostsAndReanchors(morning: Boolean) {
        requireExplicitDisposableAvdRun()
        assertOffline()
        assertBeforeCheckpoint(if (morning) com.kurogane.dividend.notifications.NotificationPolicy.morning
            else PriceNotificationTiming.evening)

        val manager = context.getSystemService(NotificationManager::class.java)
        val work = WorkManager.getInstance(context)
        val store = NotificationStore(context)
        val originalSettings = store.settings()
        assertTrue("Use an empty disposable AVD app store", snapshotAcceptancePreferences().values.all { it.isEmpty() })
        assertTrue(manager.activeNotifications.none { it.id == DiviewNotifications.PRICE_ID })
        val name = if (morning) NotificationScheduler.PRICE_MORNING else NotificationScheduler.PRICE_EVENING

        try {
            seedFreshLocalQuote()
            NotificationScheduler.sync(context, store.settings())
            val active = awaitPriceNotification(manager, TimeUnit.MINUTES.toMillis(3))
            assertAlertNotification(requireNotNull(active).notification)
            assertTrue(store.pendingPriceAlerts().isEmpty())
            val expectedNext = PriceNotificationTiming.nextRun(ZonedDateTime.now(), morning).toInstant().toEpochMilli()
            val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(15)
            var info: WorkInfo? = null
            while (SystemClock.elapsedRealtime() < deadline) {
                info = work.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS).single { !it.state.isFinished }
                if (info.state == WorkInfo.State.ENQUEUED) break
                SystemClock.sleep(100)
            }
            assertEquals("The next run should be reanchored after delivery", expectedNext, info?.nextScheduleTimeMillis)
        } finally {
            work.cancelUniqueWork(NotificationScheduler.PRICE_MORNING).result.get(30, TimeUnit.SECONDS)
            work.cancelUniqueWork(NotificationScheduler.PRICE_EVENING).result.get(30, TimeUnit.SECONDS)
            clearAcceptancePreferences()
            NotificationScheduler.sync(context, originalSettings)
            manager.cancel(DiviewNotifications.PRICE_ID)
        }
    }

    @Test fun scheduledEveningRetriesOfflineWithoutSendingThePreviousClose() = runBlocking {
        requireExplicitDisposableAvdRun()
        assertOffline()
        assertBeforeCheckpoint(PriceNotificationTiming.evening)
        val work = WorkManager.getInstance(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val store = NotificationStore(context)
        assertTrue("Use an empty disposable AVD app store", snapshotAcceptancePreferences().values.all { it.isEmpty() })
        val now = ZonedDateTime.now(com.kurogane.dividend.notifications.NotificationPolicy.japanZone)
        val start = PriceNotificationTiming.nextRun(now, morning = false)
        val previousSession = TseTradingCalendar.latestCompletedSessionDate(start.minusDays(1))
        try {
            seedWatchlistAndCache(price = 2_500.0, quoteDate = previousSession.toString())
            NotificationScheduler.sync(context, store.settings())
            val deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(3)
            var info: WorkInfo? = null
            while (SystemClock.elapsedRealtime() < deadline) {
                info = work.getWorkInfosForUniqueWork(NotificationScheduler.PRICE_EVENING)
                    .get(5, TimeUnit.SECONDS).single { !it.state.isFinished }
                if (info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount == 1) break
                SystemClock.sleep(100)
            }
            val retry = requireNotNull(info)
            assertEquals(WorkInfo.State.ENQUEUED, retry.state)
            assertEquals(1, retry.runAttemptCount)
            val retryTime = java.time.Instant.ofEpochMilli(retry.nextScheduleTimeMillis)
            val earliest = start.plusMinutes(PriceNotificationTiming.backoffMinutes(morning = false)).toInstant()
            assertFalse("The retry must honor the configured backoff", retryTime.isBefore(earliest))
            assertTrue("The retry must be scheduled before the evening window closes",
                PriceNotificationTiming.withinWindow(retryTime.atZone(start.zone), morning = false))
            assertTrue(store.pendingPriceAlerts().isEmpty())
            assertTrue(manager.activeNotifications.none { it.id == DiviewNotifications.PRICE_ID })
            assertEquals(previousSession.toString(), NotificationPriceCache(context).read()["7203"]?.quoteDate)
        } finally {
            work.cancelUniqueWork(NotificationScheduler.PRICE_MORNING).result.get(30, TimeUnit.SECONDS)
            work.cancelUniqueWork(NotificationScheduler.PRICE_EVENING).result.get(30, TimeUnit.SECONDS)
            clearAcceptancePreferences()
            manager.cancel(DiviewNotifications.PRICE_ID)
        }
    }

    private suspend fun seedWatchlistAndCache(price: Double, quoteDate: String) {
        LocalImportStore(context).saveWatchlist(
            listOf(
                WatchlistStock(
                    code = "7203",
                    name = "トヨタ自動車",
                    market = "東証",
                    sector = "輸送用機器",
                    category = "jp",
                    price = price,
                    dps = 100.0,
                    currentYield = 100.0 / price * 100.0,
                    targetYield = 0.1,
                    targetPrice = 0.0,
                    dailyChange = "",
                    isPositive = true,
                    payoutMonths = emptyList(),
                    payoutTiming = "",
                    desc = "",
                    alertEnabled = true
                )
            )
        )
        NotificationStore(context).setEnabled(NotificationKind.PRICE, true)
        val fetchedAtMillis = System.currentTimeMillis()
        val snapshot = CloudflarePriceCatalogSnapshot(
            mapOf("7203" to CloudflareMarketQuote(price, 100.0, quoteDate = quoteDate)),
            quoteDate
        )
        assertTrue(
            NotificationPriceCache(context).mergeAndCommit(snapshot, fetchedAtMillis)
        )
        val cached = NotificationPriceCache(context).read()["7203"]
            ?: throw AssertionError("Durably saved fixture quote must be readable")
        assertEquals(price, cached.price, 0.0)
        assertEquals(quoteDate, cached.quoteDate)
        assertEquals(fetchedAtMillis, cached.fetchedAtMillis)
        assertEquals(snapshot.marketDataDate, cached.marketDataDate)
        assertEquals(snapshot.generation, cached.generation)
        val notifications = DiviewNotifications(context)
        notifications.createChannels()
        assertTrue("Notification permission and channel must allow posting", notifications.canPost(DiviewNotifications.PRICE_CHANNEL))
    }

    private fun seedFreshLocalQuote() {
        val marketDate = TseTradingCalendar.latestCompletedSessionDate(ZonedDateTime.now())
        runBlocking { seedWatchlistAndCache(price = 2_500.0, quoteDate = marketDate.toString()) }
    }

    private fun snapshotAcceptancePreferences(): Map<String, Map<String, Any?>> =
        listOf("local_import_store", "notification_preferences", "notification_delivery", "notification_price_cache")
            .associateWith { name ->
                context.getSharedPreferences(name, Context.MODE_PRIVATE).all.mapValues { (_, value) -> value }
            }

    private fun clearAcceptancePreferences() {
        listOf("local_import_store", "notification_preferences", "notification_delivery", "notification_price_cache")
            .forEach { name -> context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
    }

    private fun assertBeforeCheckpoint(checkpoint: java.time.LocalTime) {
        val japanTime = ZonedDateTime.now()
            .withZoneSameInstant(com.kurogane.dividend.notifications.NotificationPolicy.japanZone)
            .toLocalTime()
        assertTrue(
            "Start shortly before $checkpoint JST",
            japanTime >= checkpoint.minusMinutes(2) && japanTime < checkpoint
        )
    }

    private fun assertAlertNotification(notification: Notification) {
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        val body = (notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: notification.extras.getCharSequence(Notification.EXTRA_TEXT)).toString()
        assertTrue(title.contains("目標利回り"))
        assertTrue(body.contains("7203"))
        assertTrue(body.contains("取得株価"))
    }

    private fun awaitPriceNotification(
        manager: NotificationManager,
        timeoutMillis: Long = TimeUnit.SECONDS.toMillis(5)
    ): StatusBarNotification? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var active = manager.activeNotifications.firstOrNull { it.id == DiviewNotifications.PRICE_ID }
        while (active == null && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50)
            active = manager.activeNotifications.firstOrNull { it.id == DiviewNotifications.PRICE_ID }
        }
        return active
    }

    private fun assertOffline() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        assertTrue("Disable airplane mode / all network interfaces before this worker phase", connectivity.activeNetwork == null)
    }

    private fun enqueuePriceWorker(morning: Boolean): WorkInfo {
        val request = OneTimeWorkRequestBuilder<DividendNotificationWorker>()
            .setInputData(workDataOf("kind" to NotificationKind.PRICE.name, "morning" to morning))
            .addTag("diview.offline-catalog-acceptance")
            .build()
        val work = WorkManager.getInstance(context)
        work.enqueue(request).result.get(15, TimeUnit.SECONDS)
        val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(60)
        var info = work.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS)
        while (!info.state.isFinished && !(info.state == WorkInfo.State.ENQUEUED && info.runAttemptCount > 0) &&
            SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(200)
            info = work.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS)
        }
        if (!info.state.isFinished) work.cancelWorkById(request.id).result.get(15, TimeUnit.SECONDS)
        return info
    }
}
