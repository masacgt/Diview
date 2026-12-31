package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class MonthlyDividendCalculatorTest {
    private val start = LocalDate.of(2025, 12, 1)
    private val end = start.plusYears(1)
    private val japan = Holding(
        "1", "7203", "Toyota", "", "", Category.JAPAN, 100.0, "¥", 10, 90.0, 1.0,
        0.0, 0.0, "", "", emptyList(), "", "", dailyChange = "", isPositive = true, taxFreeShares = 3
    )

    @Test fun receiptDatesUsePaymentThenRecordThenExDateAndIncludeBothWindowEdges() {
        val events = listOf(
            CloudflareDividendEvent(start.minusDays(1), 100.0),
            CloudflareDividendEvent(start, 1.0, recordDate = start, paymentStartDate = start.plusMonths(1)),
            CloudflareDividendEvent(start, 2.0, recordDate = start.plusMonths(1)),
            CloudflareDividendEvent(end, 3.0),
            CloudflareDividendEvent(end.plusDays(1), 100.0)
        )
        val result = calculateMonthlyDividends(listOf(japan), "gross", start, end) { events }
        val rights = result.getValue(MonthlyDividendChartBasis.EX_DIVIDEND_MONTH)
        val receipts = result.getValue(MonthlyDividendChartBasis.RECEIPT_MONTH)
        assertEquals(60.0, rights[11][0], 0.0)
        assertEquals(10.0, receipts[0][0], 0.0)
        assertEquals(30.0, receipts[2][0], 0.0)
        assertEquals(20.0, receipts[3][0], 0.0)
    }

    @Test fun bothBasesMatchPreviousMonthlySumsWithOneReadPerHolding() {
        val holdings = listOf(
            japan, japan.copy(id = "2", shares = 23),
            japan.copy(id = "3", code = "US", category = Category.US, currency = "$", usdJpyRate = 151.3),
            japan.copy(id = "4", code = "F", category = Category.FUND, shares = 12345)
        )
        val events = (0..60).map {
            CloudflareDividendEvent(start.plusDays(it * 6L), (it + 1) / 7.0)
        }
        for (mode in listOf("gross", "net")) {
            var reads = 0
            val result = calculateMonthlyDividends(holdings, mode, start, end) { reads++; events }
            assertEquals(holdings.size, reads)
            for (basis in MonthlyDividendChartBasis.entries) {
                val expected = (1..12).map { month ->
                    listOf(Category.JAPAN, Category.US, Category.FUND).map { category ->
                        val offset = if (category == Category.JAPAN &&
                            basis == MonthlyDividendChartBasis.RECEIPT_MONTH) 3L else 0L
                        holdings.filter { it.category == category }.sumOf { holding ->
                            events.sumOf { event ->
                                if (event.date.plusMonths(offset).monthValue == month) {
                                    holding.copy(dps = event.amountPerShare).getEffectiveAnnualDividend(mode)
                                } else 0.0
                            }
                        }
                    }
                }
                assertEquals(expected, result.getValue(basis))
            }
        }
    }
}
