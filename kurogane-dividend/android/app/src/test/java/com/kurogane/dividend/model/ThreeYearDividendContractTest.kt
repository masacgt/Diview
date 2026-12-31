package com.kurogane.dividend.model

import com.kurogane.dividend.data.*
import com.kurogane.dividend.viewmodel.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** Synthetic contract values only. No repository, network, clock or device mutation. */
class ThreeYearDividendContractTest {
    private fun event(year: Int, month: Int, amount: Double) =
        CloudflareDividendEvent(LocalDate.of(year, month, 15), amount)
    private fun manual(year: Int, price: Double) =
        DividendHistoryOverride(year, price, null, true, false)
    private fun fiscal(year: Int, month: String, raw: Double, adjusted: Double?, verified: Boolean) =
        IssuerFiscalYearDividend(year, raw, null, "$year-$month", adjusted, verified)

    @Test fun threeYearsOfFiscalChangesAndUnverifiedEventResponsesRetainManualAndRawValues() {
        val untouched = manual(2019, 100.0)
        var overrides = listOf(untouched, manual(2026, 120.0))
        val original = event(2026, 3, 100.0)
        var events = listOf(original)
        val initial = fiscal(2026, "03", 100.0, 100.0, true)
        var rows = listOf(initial)
        val initialForecast = FinancialData("1301", "2026/03", StockFinancialProfile(), emptyList(), emptyMap(),
            forecastAnnualDividend = 100.0, forecastFiscalYear = 2027,
            forecastPeriodEnd = LocalDate.of(2027, 3, 31), issuerIsKnownEquity = true)
        for (index in 0 until 36) {
            val month = YearMonth.of(2027, 1).plusMonths(index.toLong())
            val today = month.atDay(16)
            val years = (today.year - 7..today.year).toList()
            assertEquals(today.year, selectedHistoryYear(null, years, today.year))
            assertEquals(2026, selectedHistoryYear(2026, years, today.year))
            val before = events
            when (index) {
                3 -> {
                    assertEquals(100.0, AnnualDividendResolver.issuerForecast(initialForecast, LocalDate.of(2027, 3, 31))!!, 0.0)
                    assertNull(AnnualDividendResolver.issuerForecast(initialForecast, today))
                }
                9 -> {
                    rows = listOf(fiscal(2026, "03", 100.0, 50.0, true),
                        fiscal(2027, "03", 100.0, 50.0, true),
                        fiscal(2027, "09", 40.0, null, false))
                    assertFalse(authoritativeHistoryStatus("review_required_amount_basis"))
                    events = mergeFetchedDividendEvents(events, emptyList(), emptySet())
                    assertEquals(before, events)
                }
                10 -> {
                    events = mergeFetchedDividendEvents(events,
                        listOf(event(2026, 3, 50.0), event(2027, 3, 50.0)), setOf(2026, 2027))
                    assertEquals(listOf(event(2026, 3, 50.0), event(2027, 3, 50.0)), events)
                }
                12 -> overrides = mergeDividendHistoryOverrides(overrides, years.toSet(),
                    overrides.filter { it.year in years } + manual(2028, 200.0))
                15 -> {
                    rows = rows + fiscal(2028, "03", 0.0, null, false)
                    assertTrue(authoritativeHistoryStatus("empty"))
                    events = mergeFetchedDividendEvents(events, emptyList(), setOf(2028))
                    assertEquals(before, events)
                }
                20 -> {
                    assertFalse(authoritativeHistoryStatus("partial"))
                    events = mergeFetchedDividendEvents(events, listOf(event(2026, 3, 999.0)), emptySet())
                    assertEquals(before, events)
                }
                24 -> overrides = mergeDividendHistoryOverrides(overrides, setOf(2029), listOf(manual(2029, 300.0)))
                27 -> assertTrue(isIdentityQuarantined("pending"))
                28 -> assertFalse(isIdentityQuarantined("verified"))
                30 -> assertTrue(isIdentityQuarantined("review_required"))
                35 -> {
                    assertTrue(isIdentityQuarantined("review_required"))
                    events = mergeFetchedDividendEvents(events, emptyList(), emptySet())
                    assertEquals(before, events)
                }
            }
            val financial = initialForecast.copy(issuerDividends = rows)
            val history = AnnualDividendResolver.issuerFiscalHistory(financial)
            assertEquals(if (index < 9) 100.0 else 50.0, history.getValue(2026), 0.0)
            if (index >= 9) {
                assertNull(history[2027]) // two distinct fiscal periods must not be added as one year
                assertEquals(40.0, rows.single { it.fiscalPeriod == "2027-09" }.reportedDps!!, 0.0)
                assertNull(rows.single { it.fiscalPeriod == "2027-09" }.comparableDps)
            }
            assertEquals(if (index >= 15) 0.0 else null, history[2028])
            assertNull(history[2029]) // missing is not zero
            assertTrue(untouched in overrides)
        }
        assertEquals(listOf(2019, 2026, 2028, 2029), overrides.map { it.year })
        assertEquals(listOf(event(2026, 3, 50.0), event(2027, 3, 50.0)), events)
    }

    @Test fun repeatedOrIrregularDistributionsDoNotExtrapolateThroughYearRollover() {
        val historical = event(2027, 6, 20.0)
        val current = event(2028, 6, 60.0)
        val forecast = CloudflareUpcomingDividendEvent(LocalDate.of(2028, 12, 20))
        assertNull(AnnualDividendResolver.eventForecast(listOf(historical, current), forecast, LocalDate.of(2028, 7, 1)))
        assertNull(AnnualDividendResolver.eventForecast(listOf(current, event(2028, 6, 80.0)), forecast, LocalDate.of(2028, 7, 1)))
        assertEquals(120.0, AnnualDividendResolver.eventForecast(listOf(current, current), forecast, LocalDate.of(2028, 7, 1))!!, 0.0)
        assertNull(AnnualDividendResolver.eventForecast(listOf(current), forecast, LocalDate.of(2029, 1, 1)))
    }
}
