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
}
