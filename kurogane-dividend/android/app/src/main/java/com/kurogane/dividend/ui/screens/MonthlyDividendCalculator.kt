package com.kurogane.dividend.ui.screens

import com.kurogane.dividend.data.CloudflareDividendEvent
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import java.time.LocalDate

internal enum class MonthlyDividendChartBasis {
    EX_DIVIDEND_MONTH,
    RECEIPT_MONTH,
}

internal fun calculateMonthlyDividends(
    holdings: List<Holding>,
    taxRateMode: String,
    forecastStartDate: LocalDate,
    forecastEndDate: LocalDate,
    eventsFor: (String) -> List<CloudflareDividendEvent>
): Map<MonthlyDividendChartBasis, List<List<Double>>> {
    val categories = listOf(Category.JAPAN, Category.US, Category.FUND)
    val rights = Array(12) { DoubleArray(categories.size) }
    val receipts = Array(12) { DoubleArray(categories.size) }
    for (holding in holdings) {
        val column = categories.indexOf(holding.category)
        if (column < 0) continue
        // Preserve the original floating-point addition order within each holding.
        val rightsByMonth = DoubleArray(12)
        val receiptsByMonth = DoubleArray(12)
        for (event in eventsFor(holding.code)) {
            if (event.date !in forecastStartDate..forecastEndDate) continue
            val receiptDate = if (holding.category == Category.JAPAN) {
                event.paymentStartDate ?: (event.recordDate ?: event.date).plusMonths(3)
            } else event.date
            val amount = holding.copy(dps = event.amountPerShare).getEffectiveAnnualDividend(taxRateMode)
            rightsByMonth[event.date.monthValue - 1] += amount
            receiptsByMonth[receiptDate.monthValue - 1] += amount
        }
        for (month in rights.indices) {
            rights[month][column] += rightsByMonth[month]
            receipts[month][column] += receiptsByMonth[month]
        }
    }
    return mapOf(
        MonthlyDividendChartBasis.EX_DIVIDEND_MONTH to rights.map { it.toList() },
        MonthlyDividendChartBasis.RECEIPT_MONTH to receipts.map { it.toList() }
    )
}
