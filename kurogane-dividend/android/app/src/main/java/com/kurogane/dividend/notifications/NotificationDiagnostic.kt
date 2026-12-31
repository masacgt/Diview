package com.kurogane.dividend.notifications

import androidx.work.WorkInfo
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Only fixed categories: no securities, financial values, counts or error messages. */
enum class NotificationCheckResult {
    RUNNING, POSTED, POSTED_PARTIAL, POSTED_RETRY_PENDING, NO_PENDING, NO_TARGETS, OUTSIDE_WINDOW, NOT_AVAILABLE,
    DATA_CHECKED, DATA_PARTIAL, WAITING_FOR_DATA, FAILED, RETRY_PENDING, CANCELLED
}

data class NotificationCheckRecord(val atMillis: Long, val result: NotificationCheckResult)

internal data class NotificationCheckToken(val kind: NotificationKind, val refresh: Boolean,
    val settings: NotificationSettings, val id: String)

internal object NotificationDiagnostic {
    fun jobNames(kind: NotificationKind): List<String> = when (kind) {
        NotificationKind.PRICE -> listOf(NotificationScheduler.PRICE_MORNING, NotificationScheduler.PRICE_EVENING)
        NotificationKind.DIVIDEND -> listOf(NotificationScheduler.DIVIDEND_MORNING, NotificationScheduler.DIVIDEND_EVENING)
        NotificationKind.DIVIDEND_CHANGE -> listOf(NotificationScheduler.DIVIDEND_CHANGE_MORNING, NotificationScheduler.DIVIDEND_CHANGE_EVENING)
    }

    // WorkManager supplies the earliest possible run, not a delivery promise.
    fun earliest(work: List<List<WorkInfo>>): Long? {
        if (work.any { group -> group.count { !it.state.isFinished } != 1 ||
                group.any { !it.state.isFinished && (it.state != WorkInfo.State.ENQUEUED ||
                    it.nextScheduleTimeMillis <= 0 || it.nextScheduleTimeMillis == Long.MAX_VALUE) } }) return null
        return work.flatten().filter { it.state == WorkInfo.State.ENQUEUED }
            .map { it.nextScheduleTimeMillis }.filter { it > 0 && it != Long.MAX_VALUE }.minOrNull()
    }

    /** A successful post for some targets does not imply all requested prices were available. */
    fun priceCheckpointResult(delivery: NotificationCheckResult, data: NotificationCheckResult,
        incomplete: Boolean, retryScheduled: Boolean): NotificationCheckResult = when {
        delivery == NotificationCheckResult.POSTED && retryScheduled -> NotificationCheckResult.POSTED_RETRY_PENDING
        delivery == NotificationCheckResult.POSTED && incomplete -> NotificationCheckResult.POSTED_PARTIAL
        delivery == NotificationCheckResult.POSTED -> delivery
        retryScheduled -> NotificationCheckResult.RETRY_PENDING
        delivery == NotificationCheckResult.NO_PENDING && incomplete -> data
        else -> delivery
    }

    fun scheduleDescription(atMillis: Long?, nowMillis: Long = System.currentTimeMillis()): String =
        if (atMillis == null) "未確定・確認中" else jst(atMillis) +
            if (atMillis <= nowMillis) "（予定時刻経過・実行待ち）" else ""

    fun jst(atMillis: Long): String = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.JAPAN)
        .withZone(NotificationPolicy.japanZone).format(Instant.ofEpochMilli(atMillis))
}
