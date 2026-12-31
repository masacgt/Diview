package com.kurogane.dividend

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import com.kurogane.dividend.notifications.NotificationBootReceiver
import com.kurogane.dividend.notifications.NotificationKind
import com.kurogane.dividend.notifications.NotificationPolicy
import com.kurogane.dividend.notifications.NotificationStore
import java.time.ZonedDateTime
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.WorkManager
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import com.kurogane.dividend.notifications.DiviewNotifications
import com.kurogane.dividend.notifications.DividendNotificationWorker
import com.kurogane.dividend.notifications.NotificationScheduler
import com.kurogane.dividend.notifications.NotificationSettings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReleaseNotificationPlatformTest {
    @Test fun repeatedSchedulingKeepsOneJobAndDisablingCancelsIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val work = WorkManager.getInstance(context)
        try {
            val legacyNames = listOf(NotificationScheduler.LEGACY_PRICE_MORNING, NotificationScheduler.LEGACY_PRICE_EVENING)
            for (name in legacyNames) {
                val legacyRequest = PeriodicWorkRequestBuilder<DividendNotificationWorker>(24, TimeUnit.HOURS)
                    .setInitialDelay(24, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    )
                    .addTag("diview.notifications")
                    .build()
                work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.REPLACE, legacyRequest)
                    .result.get(15, TimeUnit.SECONDS)
            }
            val activeNames = listOf(NotificationScheduler.PRICE_MORNING, NotificationScheduler.PRICE_EVENING)
            val enabled = NotificationSettings(priceEnabled = true)
            NotificationScheduler.sync(context, enabled)
            val idsBeforeSecondSync = activeNames.associateWith { name ->
                work.getWorkInfosForUniqueWork(name).get(15, TimeUnit.SECONDS).single { !it.state.isFinished }.id
            }
            NotificationScheduler.sync(context, enabled)
            for (name in legacyNames) {
                assertTrue(work.getWorkInfosForUniqueWork(name).get(15, TimeUnit.SECONDS).all { it.state.isFinished })
            }
            for (name in listOf(NotificationScheduler.PRICE_MORNING, NotificationScheduler.PRICE_EVENING)) {
                val unfinished = work.getWorkInfosForUniqueWork(name).get(15, TimeUnit.SECONDS).filterNot { it.state.isFinished }
                assertEquals(1, unfinished.size)
                assertEquals(idsBeforeSecondSync[name], unfinished.single().id)
                assertEquals(NetworkType.NOT_REQUIRED, unfinished.single().constraints.requiredNetworkType)
            }
            NotificationScheduler.sync(context, NotificationSettings())
            for (name in listOf(NotificationScheduler.PRICE_MORNING, NotificationScheduler.PRICE_EVENING)) {
                // Queries and cancellation share WorkManager's serial executor.
                assertTrue(work.getWorkInfosForUniqueWork(name).get(15, TimeUnit.SECONDS).all { it.state.isFinished })
            }
        } finally {
            NotificationScheduler.sync(context, NotificationSettings())
        }
    }

    @Test fun packageReplacementMigratesLegacyDeliveryJobsAndKeepsNewScheduleIds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val work = WorkManager.getInstance(context)
        val store = NotificationStore(context)
        val original = store.settings()
        val legacyNames = listOf(NotificationScheduler.LEGACY_DIVIDEND_MORNING,
            NotificationScheduler.LEGACY_DIVIDEND_EVENING,
            NotificationScheduler.LEGACY_DIVIDEND_CHANGE_MORNING,
            NotificationScheduler.LEGACY_DIVIDEND_CHANGE_EVENING)
        val activeNames = listOf(NotificationScheduler.DIVIDEND_MORNING, NotificationScheduler.DIVIDEND_EVENING,
            NotificationScheduler.DIVIDEND_CHANGE_MORNING, NotificationScheduler.DIVIDEND_CHANGE_EVENING)
        val receiver = NotificationBootReceiver()
        try {
            NotificationScheduler.sync(context, NotificationSettings())
            activeNames.forEach { name -> assertTrue(work.getWorkInfosForUniqueWork(name)
                .get(15, TimeUnit.SECONDS).all { it.state.isFinished }) }
            for (name in legacyNames) {
                val legacy = PeriodicWorkRequestBuilder<DividendNotificationWorker>(24, TimeUnit.HOURS)
                    .setInitialDelay(24, TimeUnit.HOURS).build()
                work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.REPLACE, legacy)
                    .result.get(15, TimeUnit.SECONDS)
            }
            store.setEnabled(NotificationKind.DIVIDEND, true)
            store.setEnabled(NotificationKind.DIVIDEND_CHANGE, true)
            val receiverInfo = context.packageManager.getReceiverInfo(
                ComponentName(context, NotificationBootReceiver::class.java), 0)
            assertFalse(receiverInfo.exported)
            receiver.onReceive(context, Intent("com.kurogane.dividend.WRONG_ACTION"))
            assertTrue(activeNames.all { work.getWorkInfosForUniqueWork(it).get(15, TimeUnit.SECONDS)
                .none { info -> !info.state.isFinished } })
            receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            val ids = activeNames.associateWith { name -> work.getWorkInfosForUniqueWork(name)
                .get(15, TimeUnit.SECONDS).single { !it.state.isFinished }.id }
            receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertTrue(legacyNames.all { work.getWorkInfosForUniqueWork(it).get(15, TimeUnit.SECONDS)
                .all { info -> info.state.isFinished } })
            activeNames.forEach { name ->
                val info = work.getWorkInfosForUniqueWork(name).get(15, TimeUnit.SECONDS).single { !it.state.isFinished }
                assertEquals(ids[name], info.id)
                assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
            }

            // Simulate a Doze-delayed morning checkpoint; the same persisted WorkSpec
            // is updated to tomorrow's JST slot rather than a new relative 24h timer.
            val delayed = ZonedDateTime.now(NotificationPolicy.japanZone).plusDays(2)
                .withHour(12).withMinute(0).withSecond(0).withNano(0)
            assertFalse(NotificationPolicy.withinWindow(delayed, true))
            val id = requireNotNull(ids[NotificationScheduler.DIVIDEND_MORNING])
            NotificationScheduler.anchorNextDeliveryRun(context, id, NotificationKind.DIVIDEND, true, delayed)
            val anchored = work.getWorkInfoById(id).get(15, TimeUnit.SECONDS)
            assertEquals(NotificationPolicy.nextCheckpoint(delayed, true).toInstant().toEpochMilli(),
                anchored.nextScheduleTimeMillis)
            receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertEquals(anchored.nextScheduleTimeMillis,
                work.getWorkInfoById(id).get(15, TimeUnit.SECONDS).nextScheduleTimeMillis)

            store.setEnabled(NotificationKind.DIVIDEND, false)
            store.setEnabled(NotificationKind.DIVIDEND_CHANGE, false)
            receiver.onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
            activeNames.forEach { name -> assertTrue(work.getWorkInfosForUniqueWork(name)
                .get(15, TimeUnit.SECONDS).all { it.state.isFinished }) }
        } finally {
            NotificationKind.entries.forEach { kind -> store.setEnabled(kind, original.enabled(kind)) }
            NotificationScheduler.sync(context, store.settings())
        }
    }

    @Test fun realPlatformPermissionControlsPublication() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = DiviewNotifications(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(DiviewNotifications.TEST_ID)
        try {
            service.createChannels()
            val expected = service.canPost(DiviewNotifications.TEST_CHANNEL)
            val argument = InstrumentationRegistry.getArguments().getString("notificationPermission")
            if (argument != null) assertEquals(argument == "granted", expected)
            assertEquals(expected, service.test())
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
            while (expected && manager.activeNotifications.none { it.id == DiviewNotifications.TEST_ID } &&
                android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertEquals(expected, manager.activeNotifications.any { it.id == DiviewNotifications.TEST_ID })
        } finally {
            manager.cancel(DiviewNotifications.TEST_ID)
        }
    }
}
