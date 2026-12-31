package com.kurogane.dividend

import com.kurogane.dividend.notifications.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class NotificationDiagnosticTest {
    @Test fun japanDateChangesIndependentlyOfDeviceTimezone() {
        assertEquals("2026/12/31 23:59", NotificationDiagnostic.jst(Instant.parse("2026-12-31T14:59:59Z").toEpochMilli()))
        assertEquals("2027/01/01 00:00", NotificationDiagnostic.jst(Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()))
    }
    @Test fun schedulesUseExistingAnchoredNamesAndUnknownRemainsUnknown() {
        assertEquals(listOf(NotificationScheduler.PRICE_MORNING, NotificationScheduler.PRICE_EVENING), NotificationDiagnostic.jobNames(NotificationKind.PRICE))
        assertEquals(6, NotificationKind.entries.flatMap(NotificationDiagnostic::jobNames).distinct().size)
        assertNull(NotificationDiagnostic.earliest(listOf(emptyList(), emptyList())))
    }
    @Test fun actualPostWithIncompletePricesRemainsExplicit() {
        val posted = NotificationCheckResult.POSTED
        val partial = NotificationCheckResult.DATA_PARTIAL
        assertEquals(NotificationCheckResult.POSTED_PARTIAL, NotificationDiagnostic.priceCheckpointResult(posted, partial, true, false))
        assertEquals(NotificationCheckResult.POSTED_RETRY_PENDING, NotificationDiagnostic.priceCheckpointResult(posted, partial, true, true))
        assertEquals(posted, NotificationDiagnostic.priceCheckpointResult(posted, NotificationCheckResult.DATA_CHECKED, false, false))
        assertEquals(partial, NotificationDiagnostic.priceCheckpointResult(NotificationCheckResult.NO_PENDING, partial, true, false))
        assertEquals(NotificationCheckResult.RETRY_PENDING, NotificationDiagnostic.priceCheckpointResult(NotificationCheckResult.NO_PENDING, partial, true, true))
    }
    @Test fun pastScheduleIsReportedAsWaitingNotFuture() {
        val at = Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()
        assertEquals("未確定・確認中", NotificationDiagnostic.scheduleDescription(null, at))
        assertEquals("2027/01/01 00:00", NotificationDiagnostic.scheduleDescription(at, at - 1))
        assertEquals("2027/01/01 00:00（予定時刻経過・実行待ち）", NotificationDiagnostic.scheduleDescription(at, at))
        assertEquals("2027/01/01 00:00（予定時刻経過・実行待ち）", NotificationDiagnostic.scheduleDescription(at, at + 60000))
    }
}
