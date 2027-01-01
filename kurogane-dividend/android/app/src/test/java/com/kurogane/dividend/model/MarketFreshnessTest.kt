package com.kurogane.dividend.model

import com.kurogane.dividend.data.CloudflareSecurity
import com.kurogane.dividend.data.FinancialData
import com.kurogane.dividend.data.IssuerFiscalYearDividend
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

class MarketFreshnessTest {
    private val holiday = ZonedDateTime.parse("2027-01-01T12:00:00+09:00[Asia/Tokyo]")
    private val nextClose = ZonedDateTime.parse("2027-01-04T17:00:00+09:00[Asia/Tokyo]")
    private fun quote(date: String = "2026-12-30", value: Double = 100.0) =
        PublishedJapaneseQuote.from("1234", date, value, null, "JPY")!!
    private fun security(status: String? = null) = CloudflareSecurity("1234", "Synthetic", null, 100.0,
        marketPriceDate = "2026-12-30", marketPriceCurrency = "JPY", quoteStatus = status)
    private fun financial(period: String = "2026/03") = FinancialData("1234", period,
        StockFinancialProfile(), emptyList(), emptyMap())

    @Test fun `holiday accepts last trading session while next completed session makes it previous`() {
        val holidayStatus = MarketFreshness.detail(true, 100.0, quote(), security(), null, null, false, false, holiday)
        assertTrue(holidayStatus.lines.first().contains("2026-12-30"))
        assertTrue(holidayStatus.lines.first().contains("直近の確定終値"))
        val later = MarketFreshness.detail(true, 100.0, quote(), security(), null, null, false, false, nextClose)
        assertTrue(later.lines.first().contains("前回の値"))
    }

    @Test fun `explicit unavailable preserves historical date but never claims latest`() {
        val state = MarketFreshness.detail(true, 100.0, quote(), security("unavailable"), null, null, false, false, holiday)
        assertTrue(state.lines.first().contains("2026-12-30"))
        assertTrue(state.lines.first().contains("前回の値"))
        assertFalse(state.lines.first().contains("直近の確定終値"))
    }

    @Test fun `mismatched value future day and non trading day remain unknown`() {
        val limit = LocalDate.parse("2026-12-30")
        assertEquals(QuoteFreshness.Unknown, MarketFreshness.quote(99.0, quote(), null, limit).status)
        assertEquals(QuoteFreshness.Unknown, MarketFreshness.quote(100.0, quote("2027-01-04"), null, limit).status)
        assertEquals(QuoteFreshness.Unknown, MarketFreshness.quote(100.0, quote("2026-12-27"), null, limit).status)
        assertNull(MarketFreshness.quote(100.0, null, null, limit).date)
    }

    @Test fun `portfolio distinguishes mixed latest previous missing and foreign prices`() {
        val summary = MarketFreshness.portfolio(listOf(FreshnessPosition("1234", 100.0),
            FreshnessPosition("5678", 90.0), FreshnessPosition("4321", 80.0)), 1,
            mapOf("1234" to quote(), "5678" to PublishedJapaneseQuote.from("5678", "2026-12-29", 90.0, null, "JPY")!!),
            emptyMap(), mapOf("1234" to financial()), holiday)
        assertTrue(summary.lines.any { it.contains("2026-12-29〜2026-12-30") && it.contains("2/3") })
        assertTrue(summary.lines.any { it.contains("前回の値 1") && it.contains("基準日未確認 1") })
        assertTrue(summary.lines.any { it.contains("国内株以外") })
        assertTrue(summary.lines.any { it.contains("2026-03") && it.contains("1/3") })
    }

    @Test fun `duplicated holdings with inconsistent displayed amounts cannot attach one date`() {
        val summary = MarketFreshness.portfolio(listOf(FreshnessPosition("1234", 100.0), FreshnessPosition("1234", 90.0)),
            0, mapOf("1234" to quote()), emptyMap(), emptyMap(), holiday)
        assertTrue(summary.lines.first().contains("0/1"))
        assertTrue(summary.lines.first().contains("未確認"))
    }

    @Test fun `old cache uses actual fiscal period and separate successful receipt date only`() {
        val summary = MarketFreshness.detail(true, 100.0, null, null, financial(), "2026-12-28", false, true, holiday)
        assertTrue(summary.lines.any { it.contains("財務決算期：2026-03") && it.contains("取得失敗・保存済み資料") })
        assertTrue(summary.lines.any { it.contains("端末保存日：2026-12-28") })
        assertTrue(summary.lines.first().contains("終値基準日：未確認"))
        assertFalse(summary.lines.any { it.contains("2027-01-01") })
        val missing = MarketFreshness.detail(true, 100.0, null, null, null, "2026-12-28", true, false, holiday)
        assertTrue(missing.lines.any { it.contains("財務決算期：未確認（取得中）") })
        assertTrue(missing.lines.any { it.contains("端末保存日：未確認") })
    }

    @Test fun `unconfirmed fiscal period and future receipt cannot imply freshness`() {
        val summary = MarketFreshness.detail(true, 100.0, quote(), security(), financial("2028/03"), "2028-03-01", false, false, holiday)
        assertTrue(summary.lines.any { it.contains("財務決算期：未確認") })
        assertTrue(summary.lines.any { it.contains("端末保存日：未確認") })
    }

    @Test fun `company forecast and historical actual sources are distinguished from missing evidence`() {
        val forecast = financial().copy(forecastAnnualDividend=50.0, forecastFiscalYear=2027,
            forecastPeriodEnd=LocalDate.parse("2027-03-31"))
        val current = MarketFreshness.detail(true, 100.0, quote(), security(), forecast, null, false, false, holiday)
        assertTrue(current.lines.any { it.contains("IRBANK会社予想") && it.contains("2027-03-31") })
        val actual = financial().copy(issuerDividends=listOf(IssuerFiscalYearDividend(2026, 45.0, 45.0)), issuerDividendHistoryStatus="available")
        val historic = MarketFreshness.detail(true, 100.0, quote(), security(), actual, null, false, false, holiday)
        assertTrue(historic.lines.any { it.contains("IRBANK実績資料") })
        val missing = MarketFreshness.detail(true, 100.0, quote(), security(), financial().copy(forecastAnnualDividend=50.0), null, false, false, holiday)
        assertTrue(missing.lines.any { it == "配当資料：未確認" })
    }

    @Test fun `detail follows displayed published quote instead of different detail date`() {
        val detail = MarketFreshness.detail(true, 100.0, quote("2026-12-29"), security(), null, null, false, false, holiday)
        assertTrue(detail.lines.first().contains("2026-12-29"))
        assertFalse(detail.lines.first().contains("2026-12-30"))
    }
    @Test fun `issuer review retains date but never assigns current company forecast source`() {
        val forecast = financial().copy(forecastAnnualDividend=50.0, forecastFiscalYear=2027,
            forecastPeriodEnd=LocalDate.parse("2027-03-31"))
        val reviewed = security().copy(identityStatus="review_required")
        val state = MarketFreshness.detail(true, 100.0, quote(), reviewed, forecast, "2026-12-30", false, false, holiday)
        assertTrue(state.lines.first().contains("前回の値"))
        assertTrue(state.lines.any { it.contains("銘柄識別・掲載状況要確認・保存済み資料") })
        assertFalse(state.lines.any { it.contains("IRBANK会社予想") })
        val portfolio = MarketFreshness.portfolio(listOf(FreshnessPosition("1234",100.0)), 0,
            mapOf("1234" to quote()), mapOf("1234" to reviewed), mapOf("1234" to forecast), holiday)
        assertTrue(portfolio.lines.any { it.contains("決算期：未確認（0/1") })
        assertTrue(portfolio.lines.any { it.contains("会社予想 0") })
    }
    @Test fun `shared response time is separate from market date even for partial catalog`() {
        val receipt = ZonedDateTime.parse("2027-01-01T09:08:00+09:00[Asia/Tokyo]").toInstant().toEpochMilli()
        val summary = MarketFreshness.portfolio(listOf(FreshnessPosition("1234",100.0),FreshnessPosition("5678",90.0)),
            0,mapOf("1234" to quote()),emptyMap(),emptyMap(),holiday,receipt)
        assertTrue(summary.lines.first().contains("2026-12-30") && summary.lines.first().contains("1/2"))
        assertTrue(summary.lines.any { it == "価格一覧の前回応答：2027-01-01 09:08（日本時間）" })
        val future = MarketFreshness.portfolio(listOf(FreshnessPosition("1234",100.0)),0,
            mapOf("1234" to quote()),emptyMap(),emptyMap(),holiday,Long.MAX_VALUE)
        assertFalse(future.lines.any { it.startsWith("価格一覧の前回応答") })
    }
}
