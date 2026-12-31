package com.kurogane.dividend.notifications

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Android persists these jobs across process death and reboot; delivery times are inexact. */
object NotificationScheduler {
    internal const val LEGACY_PRICE_MORNING = "diview.notifications.price.morning"
    internal const val LEGACY_PRICE_EVENING = "diview.notifications.price.evening"
    const val PRICE_MORNING = "diview.notifications.price.morning.v2"
    const val PRICE_EVENING = "diview.notifications.price.evening.v2"
    internal const val ANCHORED_PRICE_WORK = "anchoredPriceWork"
    // Retire unanchored delivery jobs on an update, but retain existing price and
    // data-refresh work names. KEEP thereafter prevents a settings sync from drifting the schedule.
    internal const val LEGACY_DIVIDEND_MORNING = "diview.notifications.dividend.morning"
    internal const val LEGACY_DIVIDEND_EVENING = "diview.notifications.dividend.evening"
    internal const val LEGACY_DIVIDEND_CHANGE_MORNING = "diview.notifications.dividend-change.morning"
    internal const val LEGACY_DIVIDEND_CHANGE_EVENING = "diview.notifications.dividend-change.evening"
    internal const val ANCHORED_DELIVERY_WORK = "anchoredDeliveryWork"
    const val DIVIDEND_MORNING = "diview.notifications.dividend.morning.v2"
    const val DIVIDEND_EVENING = "diview.notifications.dividend.evening.v2"
    const val DIVIDEND_CHANGE_MORNING = "diview.notifications.dividend-change.morning.v2"
    const val DIVIDEND_CHANGE_EVENING = "diview.notifications.dividend-change.evening.v2"
    const val DIVIDEND_CHANGE_REFRESH = "diview.notifications.dividend-change.refresh"
    const val DIVIDEND_CHANGE_REFRESH_MORNING = "diview.notifications.dividend-change.refresh.morning"
    const val DIVIDEND_CHANGE_REFRESH_EVENING = "diview.notifications.dividend-change.refresh.evening"
    const val DIVIDEND_RIGHTS_REFRESH = "diview.notifications.dividend-rights.refresh"
    const val DIVIDEND_RIGHTS_REFRESH_MORNING = "diview.notifications.dividend-rights.refresh.morning"
    const val DIVIDEND_RIGHTS_REFRESH_EVENING = "diview.notifications.dividend-rights.refresh.evening"

    fun sync(context: Context, settings: NotificationSettings) {
        val work = WorkManager.getInstance(context)
        // UPDATE alone preserves the old 17:30 periodic schedule. Retire the old job names.
        work.cancelUniqueWork(LEGACY_PRICE_MORNING)
        work.cancelUniqueWork(LEGACY_PRICE_EVENING)
        listOf(LEGACY_DIVIDEND_MORNING, LEGACY_DIVIDEND_EVENING,
            LEGACY_DIVIDEND_CHANGE_MORNING, LEGACY_DIVIDEND_CHANGE_EVENING).forEach {
            work.cancelUniqueWork(it)
        }
        schedulePrice(work, PRICE_MORNING, true, settings.priceEnabled)
        schedulePrice(work, PRICE_EVENING, false, settings.priceEnabled)
        schedule(work, DIVIDEND_MORNING, NotificationKind.DIVIDEND, true, settings.dividendEnabled)
        schedule(work, DIVIDEND_EVENING, NotificationKind.DIVIDEND, false, settings.dividendEnabled)
        schedule(work, DIVIDEND_CHANGE_MORNING, NotificationKind.DIVIDEND_CHANGE, true, settings.dividendChangeEnabled)
        schedule(work, DIVIDEND_CHANGE_EVENING, NotificationKind.DIVIDEND_CHANGE, false, settings.dividendChangeEnabled)
        scheduleDividendChangeRefresh(work, DIVIDEND_CHANGE_REFRESH_MORNING, settings.dividendChangeEnabled, true)
        scheduleDividendChangeRefresh(work, DIVIDEND_CHANGE_REFRESH_EVENING, settings.dividendChangeEnabled, false)
        scheduleDividendRightsRefresh(work, DIVIDEND_RIGHTS_REFRESH_MORNING, settings.dividendEnabled, true)
        scheduleDividendRightsRefresh(work, DIVIDEND_RIGHTS_REFRESH_EVENING, settings.dividendEnabled, false)
    }

    fun enqueueDividendChangeRefresh(context: Context) {
        val request = OneTimeWorkRequestBuilder<DividendChangeRefreshWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag("diview.notifications")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(DIVIDEND_CHANGE_REFRESH, ExistingWorkPolicy.KEEP, request)
    }

    fun enqueueDividendRightsRefresh(context: Context) {
        val request = OneTimeWorkRequestBuilder<DividendRightsRefreshWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag("diview.notifications")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(DIVIDEND_RIGHTS_REFRESH, ExistingWorkPolicy.KEEP, request)
    }

    private fun scheduleDividendChangeRefresh(work: WorkManager, name: String, enabled: Boolean, morning: Boolean) {
        if (!enabled) { work.cancelUniqueWork(name); return }
        val time = if (morning) java.time.LocalTime.of(8, 0) else java.time.LocalTime.of(17, 0)
        val delay = NotificationPolicy.nextDelay(ZonedDateTime.now(), time)
        val request = PeriodicWorkRequestBuilder<DividendChangeRefreshWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag("diview.notifications")
            .build()
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun scheduleDividendRightsRefresh(work: WorkManager, name: String, enabled: Boolean, morning: Boolean) {
        if (!enabled) { work.cancelUniqueWork(name); return }
        val time = if (morning) java.time.LocalTime.of(8, 0) else java.time.LocalTime.of(17, 0)
        val delay = NotificationPolicy.nextDelay(ZonedDateTime.now(), time)
        val request = PeriodicWorkRequestBuilder<DividendRightsRefreshWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag("diview.notifications")
            .build()
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun schedulePrice(work: WorkManager, name: String, morning: Boolean, enabled: Boolean) {
        if (!enabled) { work.cancelUniqueWork(name); return }
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, priceRequest(morning, ZonedDateTime.now()))
    }

    private fun priceRequest(morning: Boolean, now: ZonedDateTime, id: UUID? = null) =
        PeriodicWorkRequestBuilder<DividendNotificationWorker>(24, TimeUnit.HOURS)
            .apply { if (id != null) setId(id) }
            .setNextScheduleTimeOverride(PriceNotificationTiming.nextRun(now, morning).toInstant().toEpochMilli())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, PriceNotificationTiming.backoffMinutes(morning), TimeUnit.MINUTES)
            // An already cached current quote should work offline.
            .setInputData(workDataOf("kind" to NotificationKind.PRICE.name, "morning" to morning,
                ANCHORED_PRICE_WORK to true))
            .addTag("diview.notifications")
            .build()

    internal fun anchorNextPriceRun(context: Context, id: UUID, morning: Boolean, now: ZonedDateTime) {
        // Update the current spec only; do not recreate it after the user disables notifications.
        WorkManager.getInstance(context).updateWork(priceRequest(morning, now, id)).get(10, TimeUnit.SECONDS)
    }

    private fun schedule(work: WorkManager, name: String, kind: NotificationKind, morning: Boolean, enabled: Boolean) {
        if (!enabled) { work.cancelUniqueWork(name); return }
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.KEEP, deliveryRequest(kind, morning, ZonedDateTime.now()))
    }

    internal fun deliveryRequest(kind: NotificationKind, morning: Boolean, now: ZonedDateTime, id: UUID? = null) =
        PeriodicWorkRequestBuilder<DividendNotificationWorker>(24, TimeUnit.HOURS)
            .apply { if (id != null) setId(id) }
            .setNextScheduleTimeOverride(NotificationPolicy.nextCheckpoint(now, morning).toInstant().toEpochMilli())
            .setConstraints(Constraints.Builder().build())
            .setInputData(workDataOf("kind" to kind.name, "morning" to morning, ANCHORED_DELIVERY_WORK to true))
            .addTag("diview.notifications")
            .build()

    internal fun anchorNextDeliveryRun(context: Context, id: UUID, kind: NotificationKind, morning: Boolean, now: ZonedDateTime) {
        // Update the same work spec only; a cancelled or disabled job is never re-enqueued.
        WorkManager.getInstance(context).updateWork(deliveryRequest(kind, morning, now, id)).get(10, TimeUnit.SECONDS)
    }
}
