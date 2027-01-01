package com.kurogane.dividend.model

import com.kurogane.dividend.data.CalendarYearDividend
import com.kurogane.dividend.data.CompletedCalendarYear
import com.kurogane.dividend.data.FinancialData
import org.junit.Assert.*
import org.junit.Test

class PortfolioCoverageTest {
    private fun holding(code: String, dps: Double = 100.0, price: Double = 1000.0,
                        shares: Int = 100, category: Category = Category.JAPAN) = Holding(
        id = code, code = code, name = code, sector = code, market = category.name, category = category,
        price = price, currency = if (category == Category.US) "$" else "¥", shares = shares, acqPrice = 1000.0,
        dps = dps, yieldRate = 0.0, yoc = 0.0, nextPayoutTiming = "", nextPayoutAmount = "",
        dividendMonths = (1..12).toList(), dividendType = "", accountType = "特定", dailyChange = "", isPositive = true,
        usdJpyRate = if (category == Category.US) 150.0 else null,
        financialProfile = StockFinancialProfile(payoutRatio = 35.0, noCutYears = 12, consecutiveYears = 12)
    )
    private fun financial(code: String, vararg rows: Pair<Int, Double>) = FinancialData(
        code, "2026/03", StockFinancialProfile(), rows.map { CalendarYearDividend(it.first, it.second) }, emptyMap(),
        dividendHistoryBasis = "calendar_year_observed_distributions"
    )

    @Test fun missingEarlyHoldingNeverInflatesHistoricGrowthOrYearChange() {
        val a = holding("7203")
        val b = holding("2914")
        val years = DividendHistory.calculate(listOf(a,b), mapOf(
            a.code to financial(a.code, 2024 to 20.0, 2025 to 20.0, 2026 to 20.0),
            b.code to financial(b.code, 2025 to 20.0, 2026 to 20.0)
        ), 2024..2026, "gross")
        assertEquals(2000.0, years.first().amount!!, 0.0)
        assertEquals(1, years.first().covered)
        assertEquals(2, years.first().expected)
        assertFalse(years.first().completeCoverage)
        assertNull(DividendHistory.yearChange(years[0], years[1]))
        assertEquals(0.0, DividendHistory.yearChange(years[1], years[2])!!, 0.0)
        val trend = DividendHistory.historicalTrend(years)
        assertNull(trend.increaseAmount); assertNull(trend.increaseRate); assertNull(trend.cagr)
    }

    @Test fun zerosPendingAndFiscalReferencesStayDistinct() {
        val a = holding("7203")
        val b = holding("2914")
        val knownZero = financial(a.code, 2025 to 0.0, 2026 to 10.0)
        val pending = financial(b.code, 2025 to 15.0).copy(completedCalendarYear = CompletedCalendarYear(2026, "pending"))
        val partial = DividendHistory.calculate(listOf(a,b), mapOf(a.code to knownZero,b.code to pending),2025..2026,"gross")
        assertTrue(partial[0].comparable)
        assertEquals(1500.0, partial[0].amount!!, 0.0)
        assertEquals(1, partial[1].pending)
        assertFalse(partial[1].comparable)
        assertNull(DividendHistory.yearChange(partial[0],partial[1]))
        val reference = pending.copy(completedCalendarYear = null, fiscalHistoryReferences = mapOf(2026 to 5.0))
        val provisional = DividendHistory.calculate(listOf(a,b), mapOf(a.code to knownZero,b.code to reference),2025..2026,"gross")
        assertTrue(provisional[1].completeCoverage)
        assertEquals(1, provisional[1].referenceCount)
        assertFalse(provisional[1].comparable)
        assertNull(DividendHistory.historicalTrend(provisional).cagr)
    }

    @Test fun currentEstimateUsesSameDomesticScopeAndKnownZeroButNotUnknown() {
        val a = holding("7203",dps=10.0)
        val unknown = holding("2914",dps=0.0)
        val foreign = holding("AAPL",dps=300.0,category=Category.US)
        val empty = holding("0000",dps=0.0,shares=0)
        val partial = DividendHistory.currentEstimate(listOf(a,unknown,foreign,empty),2027,"gross")
        assertTrue(partial.forecast)
        assertEquals(1000.0,partial.amount!!,0.0)
        assertEquals(1,partial.covered); assertEquals(2,partial.expected)
        assertFalse(partial.comparable)
        val complete = DividendHistory.currentEstimate(listOf(a,unknown.copy(isNoDividendConfirmed=true),foreign,empty),2027,"gross")
        assertTrue(complete.comparable); assertEquals(2,complete.covered)
        val before = PortfolioDividendYear(2025,500.0,2,2)
        val after = PortfolioDividendYear(2026,1000.0,2,2)
        val trend = DividendHistory.historicalTrend(listOf(before,after,complete))
        assertEquals(2026,trend.last!!.year)
        assertEquals(100.0,trend.cagr!!,0.0)
        assertNull(DividendHistory.yearChange(after,partial))
    }

    @Test fun completeKnownPortfolioKeepsBaselineGradeButOneUnpricedHoldingSuspendsOverallGrade() {
        val known = (1..10).map { i -> if (i <= 5) holding("stock$i")
            else holding("stock$i", dps=1_000_000.0, price=10_000_000.0, category=Category.FUND) }
        val baseline = PortfolioDiagnosisGenerator.generate(known)
        assertTrue(baseline.complete)
        assertEquals("S",baseline.grade)
        assertEquals(94,baseline.score)
        assertEquals(7,baseline.findings.size)
        val incomplete = PortfolioDiagnosisGenerator.generate(known+holding("unpriced",price=0.0))
        assertFalse(incomplete.complete)
        assertEquals(PortfolioDataCoverage(10,11),incomplete.valuationCoverage)
        assertEquals(PortfolioDataCoverage(11,11),incomplete.dividendCoverage)
        assertNull(incomplete.score); assertEquals("-",incomplete.grade)
        assertFalse(incomplete.findings.any { it.key in setOf("largest_holding_weight","largest_sector_weight","largest_market_weight") })
    }

    @Test fun unknownDividendSuspendsDividendMetricsButConfirmedZeroAndNonpositionsDoNot() {
        val known = (1..10).map { holding("stock$it") }
        val unknown = holding("unknown",dps=0.0)
        val data = PortfolioDiagnosisGenerator.generate(known+unknown)
        assertEquals(PortfolioDataCoverage(11,11),data.valuationCoverage)
        assertEquals(PortfolioDataCoverage(10,11),data.dividendCoverage)
        assertNull(data.score)
        assertFalse(data.findings.any { it.key in setOf("top_three_dividend_share","healthy_payout_share","weighted_dividend_history","largest_monthly_dividend_share") })
        val zero = PortfolioDiagnosisGenerator.generate(known+unknown.copy(isNoDividendConfirmed=true)+holding("empty",shares=0,price=0.0,dps=0.0))
        assertTrue(zero.complete)
        assertEquals(PortfolioDataCoverage(11,11),zero.dividendCoverage)
    }

    @Test fun missingFxAndPartialDividendCalendarCannotProduceACompleteGrade() {
        val known = (1..10).map { holding("stock$it") }
        val fxMissing = PortfolioDiagnosisGenerator.generate(known+holding("AAPL",category=Category.US).copy(usdJpyRate=null))
        assertEquals(PortfolioDataCoverage(10,11),fxMissing.valuationCoverage)
        assertEquals(PortfolioDataCoverage(10,11),fxMissing.dividendCoverage)
        assertNull(fxMissing.score)
        val missingMonth = PortfolioDiagnosisGenerator.generate(known.mapIndexed { i,h -> if(i==0) h.copy(dividendMonths=emptyList()) else h })
        assertFalse(missingMonth.complete)
        assertTrue(missingMonth.missingLabels.contains("最大月集中度"))
        assertNull(missingMonth.score)
    }
}
