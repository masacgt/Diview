package com.kurogane.dividend.data

import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.DividendHistory
import com.kurogane.dividend.model.Holding
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Optional explicit offline bridge: run with the untouched actual Worker responses. */
class AnnualRolloverCollectorBridgeTest {
    @Test fun realFinancialResponsesReachThePortfolioCalculationAtAllThreeYearBoundaries() {
        val path = System.getenv("DIVIEW_ROLLOVER_WORKER_FIXTURE")
        // This bridge needs a Python+Node-generated fixture; the ordinary Gradle
        // suite does not generate it. The explicit harness command requires it.
        assumeTrue("Generate the actual collector/Worker fixture first", !path.isNullOrBlank())
        val rows = JSONObject(File(path!!).readText()).getJSONArray("responses")
        assertEquals(9, rows.length())
        for (index in 0 until rows.length()) {
            val snapshot = rows.getJSONObject(index)
            val year = snapshot.getInt("year")
            val stage = snapshot.getString("stage")
            val code = snapshot.getString("code")
            val data = FinancialData.parse(JSONObject(snapshot.getString("response")), code)
            val holding = Holding("id", code, "Fixture", "", "", Category.JAPAN,
                3000.0, currency = "¥", shares = 100, acqPrice = 3000.0, dps = 55.0,
                yieldRate = 0.0, yoc = 0.0, nextPayoutTiming = "", nextPayoutAmount = "",
                dividendMonths = emptyList(), dividendType = "", accountType = "NISA",
                dailyChange = "", isPositive = true)
            val chartYear = if (stage == "before_midnight") year else year + 1
            val years = DividendHistory.calculate(listOf(holding), mapOf(code to data),
                (chartYear - 5)..chartYear, "gross")
            assertEquals(chartYear, years.last().year)
            assertEquals(chartYear - 1, data.completedCalendarYear?.year)
            if (year >= 2027) {
                val retained = years.single { it.year == year - 1 }
                assertEquals(4000.0, retained.amount ?: Double.NaN, 0.0001)
                assertEquals(1, retained.covered)
            }
            if (stage == "after_midnight_before_publication") {
                assertEquals("pending", data.completedCalendarYear?.status)
                val priorActual = years.single { it.year == year }
                assertNull(priorActual.amount)
                assertEquals(0, priorActual.covered)
                assertEquals(1, priorActual.pending)
            }
            if (stage == "after_publication") {
                assertEquals("available", data.completedCalendarYear?.status)
                val priorActual = years.single { it.year == year }
                assertEquals("Prior actual $year", 4000.0, priorActual.amount ?: Double.NaN, 0.0001)
                assertEquals(1, priorActual.covered)
                assertEquals(1, priorActual.expected)
            }
        }
    }
}
