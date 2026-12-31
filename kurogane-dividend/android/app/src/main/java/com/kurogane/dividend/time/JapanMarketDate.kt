package com.kurogane.dividend.time

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Dates used by market records, forecasts, and delivery checkpoints are Japan-local. */
internal object JapanMarketDate {
    val zone: ZoneId = ZoneId.of("Asia/Tokyo")

    fun today(): LocalDate = LocalDate.now(zone)

    fun fromEpochMillis(epochMillis: Long): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
}
