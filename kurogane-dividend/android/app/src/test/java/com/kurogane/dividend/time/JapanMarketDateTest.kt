package com.kurogane.dividend.time

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class JapanMarketDateTest {
    @Test
    fun datesCrossMidnightInJapanNotUtc() {
        assertEquals("Asia/Tokyo", JapanMarketDate.zone.id)
        val boundaries = mapOf(
            "2026-12-31T14:59:59.999Z" to "2026-12-31",
            "2026-12-31T15:00:00Z" to "2027-01-01",
            "2028-02-28T15:00:00Z" to "2028-02-29",
            "2028-02-29T15:00:00Z" to "2028-03-01"
        )
        for ((utc, jst) in boundaries) {
            assertEquals(LocalDate.parse(jst), JapanMarketDate.fromEpochMillis(Instant.parse(utc).toEpochMilli()))
        }
    }
}
