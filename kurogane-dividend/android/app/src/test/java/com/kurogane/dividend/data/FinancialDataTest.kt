package com.kurogane.dividend.data

import com.kurogane.dividend.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FinancialDataTest {
    @Test fun interimDoesNotReplaceAnnualReferenceOrAdjustedHistory() {
        val root = JSONObject("""{"security":{"code":"0001"}, "issuer_dividends":{
            "annual_reference":{"year":2026,"amount":42,"unit":"jpy_per_share"},
            "forecast":{"components":[{"period":"second_quarter"}],"annual_dps_current_share_basis":10,
                "field_units":{"annual_dps_current_share_basis":"jpy_per_share"}},
            "historical_references":[{"year":2025,"amount":2.85714286,"unit":"jpy_per_share"}]}}""")
        val data = FinancialData.parse(root, "0001")
        assertNull(data.forecastAnnualDividend)
        assertEquals(42.0, data.annualReference!!, 0.0)
        assertEquals(2.85714286, data.fiscalHistoryReferences.getValue(2025), 1e-8)
        assertTrue(data.dividends.isEmpty())
    }

    @Test fun unverifiedCalendarAmountsAreNotUsedWithPresentShares() {
        val root = JSONObject("""{"dividends":{"history_basis":"calendar_year_observed_distributions",
            "share_basis_status":"unverified_incomplete_corporate_action_history",
            "records":[{"calendar_year":2023,"calendar_year_distribution_per_share":240000000,
            "field_units":{"calendar_year_distribution_per_share":"jpy_per_share"}}]}}""")
        root.put("security", JSONObject().put("code", "8303"))
        assertTrue(FinancialData.parse(root, "8303").dividends.isEmpty())
        root.getJSONObject("dividends").remove("share_basis_status")
        assertEquals(1, FinancialData.parse(root, "8303").dividends.size)
    }

    @Test fun confirmedNoDividendWithEmptySuccessfulHistoriesUsesOnlyKnownCompletedPeriods() {
        fun fixture(status: String = "empty", current: String = "no_dividend", issuerStatus: String = "empty") = JSONObject("""{
          "security":{"code":"6721"},
          "issuer_dividends":{"edinet_code":"E02083","status":"$issuerStatus","records":[]},
          "dividends":{"records":[],"current":{"dividend_status":"$current"},"field_status":{"dividend_history":"$status"}},
          "financials":{"annual":[{"period_end":"2023-12-31"},{"period_end":"2024-12-31"},
            {"period_end":"2020-07-31"},{"period_end":"2020-12-31"},{"period_end":"2099-12-31"}]}
        }""").apply {
            // The success fixture now includes explicit period-scoped issuer
            // evidence; empty global statuses alone never prove a historical zero.
            if (status == "empty" && current == "no_dividend" && issuerStatus == "empty") {
                getJSONObject("issuer_dividends").put("confirmed_no_dividend_fiscal_years", org.json.JSONArray(
                    listOf("2020-07-31", "2020-12-31", "2023-12-31", "2024-12-31", "2099-12-31").map { day ->
                        JSONObject().put("fiscal_year", day.take(4).toInt()).put("period_end", day)
                            .put("annual_dps", 0).put("unit", "jpy_per_share")
                            .put("source", "IRBANK").put("evidence", "issuer_reported_actual")
                    }
                ))
            }
        }
        val result = FinancialData.parse(fixture(), "6721")
        assertEquals(setOf(2020, 2023, 2024), result.noDividendFiscalYears)
        assertEquals(mapOf(2020 to 0.0, 2023 to 0.0, 2024 to 0.0), AnnualDividendResolver.issuerFiscalHistory(result))
        assertTrue(FinancialData.parse(fixture(status = "failed"), "6721").noDividendFiscalYears.isEmpty())
        assertTrue(FinancialData.parse(fixture(current = "unknown"), "6721").noDividendFiscalYears.isEmpty())
        assertTrue(FinancialData.parse(fixture(issuerStatus = "failed"), "6721").noDividendFiscalYears.isEmpty())
        val noEvidence = fixture().apply { getJSONObject("issuer_dividends").remove("confirmed_no_dividend_fiscal_years") }
        assertTrue(FinancialData.parse(noEvidence, "6721").noDividendFiscalYears.isEmpty())
        val mismatch = fixture().apply {
            getJSONObject("issuer_dividends").getJSONArray("confirmed_no_dividend_fiscal_years")
                .getJSONObject(0).put("period_end", "2020-06-30")
        }
        assertEquals(setOf(2023, 2024), FinancialData.parse(mismatch, "6721").noDividendFiscalYears)
        val contradiction = fixture().apply {
            getJSONObject("issuer_dividends").getJSONArray("confirmed_no_dividend_fiscal_years")
                .put(JSONObject().put("fiscal_year", 2023).put("period_end", "2023-12-31")
                    .put("annual_dps", 50).put("unit", "jpy_per_share").put("source", "IRBANK")
                    .put("evidence", "issuer_reported_actual"))
        }
        assertEquals(setOf(2020, 2024), FinancialData.parse(contradiction, "6721").noDividendFiscalYears)
        val currentUnknown = fixture().apply { getJSONObject("dividends").getJSONObject("current").put("dividend_status", "unknown") }
        assertEquals(setOf(2020, 2023, 2024), FinancialData.parse(currentUnknown, "6721").noDividendFiscalYears)
    }

    @Test fun reitForecastAndProviderFetchDateSurviveTheApiContract() {
        val data = FinancialData.parse(JSONObject("""{
          "security":{"code":"8984"},
          "issuer_dividends":{"edinet_code":"G04516","forecast":{"fiscal_year":2027,
            "period_end":"2027-08-31","first_period_end":"2027-02-28",
            "annual_dps_current_share_basis":7110,"field_units":{"annual_dps_current_share_basis":"jpy_per_share"}}},
          "market":{"statistics_last_fetched_at":"2026-10-25T11:53:03Z",
            "summary":{"dividendRate":6040},"summary_field_units":{"dividendRate":"jpy_per_share"}}
        }"""), "8984")
        assertTrue(data.issuerIsInvestmentFund)
        assertEquals(7110.0, data.forecastAnnualDividend!!, 0.0)
        assertEquals(java.time.LocalDate.of(2027, 2, 28), data.forecastFirstPeriodEnd)
        assertEquals(java.time.LocalDate.of(2026, 10, 25), data.yahooDividendFetchedDate)
        assertEquals(7110.0, AnnualDividendResolver.forecast(Category.JAPAN, data, emptyList(), null,
            java.time.LocalDate.of(2026, 10, 28))!!, 0.0)
    }

    private fun parseFixture(root: JSONObject, expectedCode: String) = FinancialData.parse(
        root.apply {
            fun JSONObject.tagUnits(definitions: Map<String, String>) {
                val units = optJSONObject("field_units") ?: JSONObject()
                definitions.forEach { (field, unit) ->
                    if (has(field) && !isNull(field) && (!units.has(field) || units.isNull(field))) {
                        units.put(field, unit)
                    }
                }
                put("field_units", units)
            }
            val financials = optJSONObject("financials")?.optJSONArray("annual")
            for (index in 0 until (financials?.length() ?: 0)) {
                financials?.optJSONObject(index)?.tagUnits(mapOf(
                    "sales" to "jpy", "operating_profit" to "jpy", "operating_cf" to "jpy", "investing_cf" to "jpy",
                    "operating_margin" to "percent", "fcf_margin" to "percent", "equity_ratio_computed" to "percent",
                    "calculated_doe" to "percent", "net_de_ratio" to "times",
                ))
            }
            val valuation = optJSONObject("valuation")?.optJSONArray("history")
            for (index in 0 until (valuation?.length() ?: 0)) {
                valuation?.optJSONObject(index)?.tagUnits(mapOf(
                    "eps_adjusted" to "jpy_per_share", "bps_adjusted" to "jpy_per_share",
                    "dividend_yield_adjusted" to "percent",
                ))
            }
            val dividends = optJSONObject("dividends")
            dividends?.tagUnits(mapOf("payout_ratio" to "percent"))
            val records = dividends?.optJSONArray("records")
            for (index in 0 until (records?.length() ?: 0)) {
                records?.optJSONObject(index)?.tagUnits(mapOf(
                    "calendar_year_distribution_per_share" to "jpy_per_share",
                    "annual_dps" to "jpy_per_share", "annual_dps_adjusted" to "jpy_per_share",
                    "payout_ratio" to "percent", "doe" to "percent",
                ))
            }
            val issuerDividends = optJSONObject("issuer_dividends")
            val issuerRecords = issuerDividends?.optJSONArray("records")
            for (index in 0 until (issuerRecords?.length() ?: 0)) {
                issuerRecords?.optJSONObject(index)?.tagUnits(mapOf(
                    "annual_dps" to "jpy_per_share", "annual_dps_adjusted" to "jpy_per_share",
                    "payout_ratio" to "percent",
                ))
            }
            issuerDividends?.optJSONObject("forecast")?.tagUnits(mapOf(
                "annual_dps_current_share_basis" to "jpy_per_share",
            ))
            optJSONObject("market")?.tagUnits(mapOf("forwardEps" to "jpy_per_share"))
        },
        expectedCode,
    )

    @Test fun issuerDividendPeriodsInTheSameYearAreNotCollapsed() {
        val data = parseFixture(JSONObject("""{
            "security":{"code":"4502"},
            "issuer_dividends":{"records":[
                {"fiscal_year":2026,"period":"2026/03","annual_dps":10},
                {"fiscal_year":2026,"period":"2026/12","annual_dps":20}
            ]}
        }"""), "4502")
        assertEquals(listOf("2026-03", "2026-12"), data.issuerDividends.map { it.fiscalPeriod })
        assertEquals(listOf(10.0, 20.0), data.issuerDividends.map { it.displayDps })
    }
    private fun periods(annual: String, valuation: String) = parseFixture(
        JSONObject("""{"security":{"code":"7203"},"financials":{"annual":$annual},"valuation":{"history":$valuation}}"""),
        "7203"
    )

    @Test fun latestFullDateWinsAndValuationMatchesDayRegardlessOfArrayOrder() {
        for (reverse in listOf(false, true)) {
            val rows = listOf(
                """{"period_end":"2025-03-20","fiscal_year":"2025/03","net_de_ratio":1}""",
                """{"period_end":"2025-03-31","fiscal_year":"2025/03","net_de_ratio":2}"""
            ).let { if (reverse) it.reversed() else it }
            val data = periods(rows.joinToString(",", "[", "]"), """[
                {"period_end":"2025-03-20","fiscal_year":"2025/03","eps_adjusted":10},
                {"period_end":"2025-03-31","fiscal_year":"2025/03","eps_adjusted":20}
            ]""")
            assertEquals("2025/03", data.period)
            assertEquals("2.00倍", data.profile.netDeRatio)
            assertEquals(20.0, data.profile.eps, 0.0)
        }
    }

    @Test fun dateIsAuthoritativeEvenWithoutOrWithConflictingFiscalLabel() {
        val data = periods("""[
            {"period_end":"2025-03-31","fiscal_year":"2099/12","net_de_ratio":1},
            {"period_end":"2025-04-01","net_de_ratio":2}
        ]""", """[{"period_end":"2025-04-01","eps_adjusted":30}]""")
        assertEquals("2025/04", data.period)
        assertEquals("2.00倍", data.profile.netDeRatio)
        assertEquals(30.0, data.profile.eps, 0.0)
    }

    @Test fun differentDayCannotMatchByMonth() {
        val data = periods("""[{"period_end":"2025-03-31","fiscal_year":"2025/03"}]""",
            """[{"period_end":"2025-03-20","fiscal_year":"2025/03","eps_adjusted":10}]""")
        assertTrue(data.profile.eps.isNaN())
    }

    @Test fun legacyFallbackRequiresOneUnambiguousPeriodAndOneCandidate() {
        val dated = """[{"period_end":"2025-03-31","fiscal_year":"2025/03"}]"""
        val legacy = """[{"fiscal_year":"2025/03","eps_adjusted":10}]"""
        assertEquals(10.0, periods(dated, legacy).profile.eps, 0.0)
        assertEquals(10.0, periods("""[{"fiscal_year":"2025/03"}]""",
            """[{"period_end":"2025-03-31","eps_adjusted":10}]""").profile.eps, 0.0)
        assertTrue(periods("""[
            {"period_end":"2025-03-20"},{"period_end":"2025-03-31"}
        ]""", legacy).profile.eps.isNaN())
        assertTrue(periods(dated, """[
            {"fiscal_year":"2025/03","eps_adjusted":10},
            {"fiscal_year":"2025/03","eps_adjusted":20}
        ]""").profile.eps.isNaN())
    }

    @Test fun invalidExplicitDateDoesNotBecomeLegacyAndLegacyMonthCanStillBeLatest() {
        val data = periods("""[
            {"period_end":"2026-02-30","fiscal_year":"2026/02","net_de_ratio":9},
            {"period_end":"2025-03-31","net_de_ratio":1},
            {"fiscal_year":"2025/04","net_de_ratio":2}
        ]""", """[{"period_end":"invalid","fiscal_year":"2025/04","eps_adjusted":10}]""")
        assertEquals("2025/04", data.period)
        assertEquals("2.00倍", data.profile.netDeRatio)
        assertTrue(data.profile.eps.isNaN())
    }

    private fun document() = JSONObject("""{
      "security":{"code":"7203"},
      "financials":{"annual":[{"fiscal_year":"2025/03","sales":1000,"operating_profit":100,"operating_cf":200,"investing_cf":-50,"equity_ratio_computed":40}]},
      "dividends":{"history_basis":"calendar_year_observed_distributions","records":[{"calendar_year":2023,"calendar_year_distribution_per_share":10},{"calendar_year":2024,"calendar_year_distribution_per_share":20},{"calendar_year":2025,"calendar_year_distribution_per_share":30,"payout_ratio":35,"doe":3,"consecutive_dividend_increase_years":2}]},
      "valuation":{"history":[{"fiscal_year":"2025/03","eps_adjusted":50,"bps_adjusted":200,"dividend_yield_adjusted":3}]}
    }""")
    @Test fun calculatesMarginsAndUsesAdjustedPerShareData() {
        val data = parseFixture(document(), "7203")
        assertEquals("2025/03", data.period)
        assertEquals(10.0, data.profile.operatingMargin, 0.0)
        assertEquals(15.0, data.profile.fcfMargin!!, 0.0)
        assertEquals(35.0, data.profile.payoutRatio, 0.0)
        assertEquals(-1, data.profile.noCutYears)
        assertEquals("10.0倍", data.profile.getPer(500.0))
        assertEquals(30.0, data.dividends.last().dps, 0.0)
    }
    @Test fun usesVerifiedPercentagesAndRejectsYahooNativeMoneyAsYen() {
        val root = JSONObject("""{
          "security":{"code":"7203"},
          "financials":{"annual":[{
            "fiscal_year":"2025/03","sales":1000,"operating_profit":100,
            "operating_cf":200,"investing_cf":-50,"operating_margin":10,
            "fcf_margin":15,"equity_ratio_computed":40,
            "field_units":{
              "sales":"yfinance_native","operating_profit":"yfinance_native",
              "operating_cf":"yfinance_native","investing_cf":"yfinance_native",
              "operating_margin":"percent","fcf_margin":"percent","equity_ratio_computed":"percent"
            }
          }]}
        }""")

        val data = parseFixture(root, "7203")

        assertEquals(10.0, data.profile.operatingMargin, 0.0)
        assertEquals(15.0, data.profile.fcfMargin!!, 0.0)
        assertEquals("フリーキャッシュフロー黒字", data.profile.fcfStatus)
        assertEquals(40.0, data.profile.equityRatio, 0.0)
        assertNull(data.values["sales"])
    }
    @Test fun missingDataDoesNotProduceInventedMetricsOrScores() {
        val data = parseFixture(JSONObject("""{"security":{"code":"7203"}}"""), "7203")
        assertTrue(data.profile.payoutRatio.isNaN())
        assertEquals(-1, data.profile.healthScore)
        assertEquals("未取得", data.profile.getPer(1000.0))
        assertEquals("未取得", data.profile.netDeRatio)
        assertEquals("未取得", data.profile.payoutRatio.financialText())
        assertTrue(data.dividends.isEmpty())
    }
    @Test fun readsCalculatedDoeAndNetDeFromTheLatestAnnualFinancialRecord() {
        val root = document()
        val annual = root.getJSONObject("financials").getJSONArray("annual").getJSONObject(0)
            .put("calculated_doe", 3.25)
            .put("net_de_ratio", -0.22)
            .put("field_status", JSONObject().put("calculated_doe", "available").put("net_de_ratio", "available"))

        val data = parseFixture(root, "7203")

        assertEquals("3.25%", data.profile.calculatedDoe)
        assertEquals("2025/03 計算値", data.profile.calculatedDoeSub)
        assertEquals("-0.22倍", data.profile.netDeRatio)
        assertEquals(-0.22, data.values["net_de_ratio"]!!, 0.0)
        assertEquals("2025/03", annual.getString("fiscal_year"))
    }
    @Test fun readsCanonicalPayoutRatioAsPercentagePoints() {
        val root = JSONObject("""{"security":{"code":"7203"},"dividends":{"payout_ratio":25}}""")
        val data = parseFixture(root, "7203")
        assertEquals(25.0, data.profile.payoutRatio, 0.0)
    }
    @Test fun payoutRatioUsesDeclaredUnitForAnnualAndTopLevelValues() {
        val annualPercent = JSONObject("""{
          "security":{"code":"7203"},
          "financials":{"annual":[{"period_end":"2025-03-31"}]},
          "dividends":{"records":[{"calendar_year":2025,"payout_ratio":25,
            "field_units":{"payout_ratio":"percent"}}]}
        }""")
        val topLevelFraction = JSONObject("""{
          "security":{"code":"7203"},
          "dividends":{"payout_ratio":0.25,"field_units":{"payout_ratio":"ratio"}}
        }""")
        val unknownUnit = JSONObject("""{
          "security":{"code":"7203"},
          "dividends":{"payout_ratio":25,"field_units":{"payout_ratio":"unknown"}}
        }""")

        assertEquals(25.0, parseFixture(annualPercent, "7203").profile.payoutRatio, 0.0)
        assertEquals(25.0, parseFixture(topLevelFraction, "7203").profile.payoutRatio, 0.0)
        assertTrue(parseFixture(unknownUnit, "7203").profile.payoutRatio.isNaN())
    }
    @Test fun identifiesObservedCalendarYearDistributionsAndCalculatesTheirCagr() {
        val root = JSONObject("""{"security":{"code":"1306"},"dividends":{"history_basis":"calendar_year_observed_distributions","records":[{"calendar_year":2024,"calendar_year_distribution_per_share":100},{"calendar_year":2025,"calendar_year_distribution_per_share":110}]}}""")
        val data = parseFixture(root, "1306")
        assertEquals("calendar_year_observed_distributions", data.dividendHistoryBasis)
        assertEquals(110.0, data.dividends.last().dps, 0.0)
        assertEquals(-1, data.profile.noCutYears)
        assertEquals(10.0, data.profile.growthRate, 0.000001)
    }
    @Test fun preservesUnverifiedDividendShareBasisForBothHistorySources() {
        val root = JSONObject("""{
          "security":{"code":"8303"},
          "dividends":{"history_basis":"calendar_year_observed_distributions","share_basis_status":"unverified_incomplete_corporate_action_history"},
          "issuer_dividends":{"status":"available","share_basis_status":"unverified_incomplete_corporate_action_history","records":[{"fiscal_year":2025,"annual_dps":40000000,"annual_dps_adjusted":40000000}]}
        }""")

        val data = parseFixture(root, "8303")

        assertEquals("unverified_incomplete_corporate_action_history", data.dividendShareBasisStatus)
        assertEquals("unverified_incomplete_corporate_action_history", data.issuerDividendShareBasisStatus)
        assertEquals(40000000.0, data.issuerDividends.single().displayDps!!, 0.0)
        assertNull(data.issuerDividends.single().comparableDps)
        assertTrue(AnnualDividendResolver.issuerFiscalHistory(data).isEmpty())
    }
    @Test fun prefersVerifiedCurrentShareBasisDpsAndKeepsReportedIssuerValues() {
        val root = JSONObject("""{
          "security":{"code":"8303"},
          "issuer_dividends":{"status":"available","share_basis_status":"verified_from_issuer_actions","records":[{
            "fiscal_year":2025,"annual_dps":40000000,"annual_dps_adjusted":40000000,
            "annual_dps_current_share_basis":2.857142857142857,
            "field_units":{"annual_dps":"jpy_per_share","annual_dps_adjusted":"jpy_per_share","annual_dps_current_share_basis":"jpy_per_share"}
          }]}
        }""")
        val record = parseFixture(root, "8303").issuerDividends.single()
        assertEquals(40000000.0, record.reportedDps!!, 0.0)
        assertEquals(40000000.0, record.adjustedDps!!, 0.0)
        assertEquals(2.857142857142857, record.displayDps!!, 1e-12)
    }
    @Test fun calendarYearCagrUsesOnlyTheLatestFiveConsecutiveYears() {
        val root = JSONObject("""{"security":{"code":"1306"},"dividends":{"history_basis":"calendar_year_observed_distributions","records":[{"calendar_year":2020,"calendar_year_distribution_per_share":1},{"calendar_year":2021,"calendar_year_distribution_per_share":10},{"calendar_year":2022,"calendar_year_distribution_per_share":20},{"calendar_year":2023,"calendar_year_distribution_per_share":40},{"calendar_year":2024,"calendar_year_distribution_per_share":80},{"calendar_year":2025,"calendar_year_distribution_per_share":160}]}}""")
        assertEquals(100.0, parseFixture(root, "1306").profile.growthRate, 0.000001)
    }
    @Test fun calendarYearCagrRemainsUnknownWhenItsStartingDividendIsZero() {
        val root = JSONObject("""{"security":{"code":"1306"},"dividends":{"history_basis":"calendar_year_observed_distributions","records":[{"calendar_year":2024,"calendar_year_distribution_per_share":0},{"calendar_year":2025,"calendar_year_distribution_per_share":10}]}}""")
        assertTrue(parseFixture(root, "1306").profile.growthRate.isNaN())
    }
    @Test fun duplicateFiscalYearUsesLastPublishedRecordOnlyOnce() {
        val root = JSONObject("""{"security":{"code":"7203"},"dividends":{"history_basis":"calendar_year_observed_distributions","records":[{"calendar_year":2024,"calendar_year_distribution_per_share":10},{"calendar_year":2024,"calendar_year_distribution_per_share":12},{"calendar_year":2025,"calendar_year_distribution_per_share":15}]}}""")
        val data = parseFixture(root, "7203")
        assertEquals(listOf(2024, 2025), data.dividends.map { it.year })
        assertEquals(12.0, data.dividends.first().dps, 0.0)
    }
    @Test fun rejectsOtherSecurityAndIgnoresRowsWithoutDistributionAmounts() {
        assertThrows(IllegalArgumentException::class.java) { parseFixture(document(), "2914") }
        val root = document()
        root.getJSONObject("dividends").getJSONArray("records").getJSONObject(1).remove("calendar_year_distribution_per_share")
        val data = parseFixture(root, "7203")
        assertEquals(2, data.dividends.size)
        assertTrue(data.profile.growthRate.isNaN())
        assertEquals(-1, data.profile.noCutYears)
    }
    @Test fun zeroSalesAndNegativeCashFlowAreHandled() {
        val root = document()
        root.getJSONObject("financials").getJSONArray("annual").getJSONObject(0).put("sales", 0).put("investing_cf", -300)
        val data = parseFixture(root, "7203")
        assertTrue(data.profile.operatingMargin.isNaN())
        assertNull(data.profile.fcfMargin)
        assertEquals("フリーキャッシュフロー赤字", data.profile.fcfStatus)
    }
    @Test fun portfolioHistoryHasMissingGapsAndUsesCurrentAccountAllocation() {
        val data = parseFixture(document(), "7203")
        val h = Holding("id", "7203", "トヨタ", "輸送用機器", "東証", Category.JAPAN, 1000.0, shares = 100, acqPrice = 1000.0, dps = 30.0, yieldRate = 3.0, yoc = 3.0, nextPayoutTiming = "", nextPayoutAmount = "", dividendMonths = emptyList(), dividendType = "", accountType = "特定", dailyChange = "", isPositive = true, taxFreeShares = 50)
        val years = DividendHistory.calculate(listOf(h), mapOf("7203" to data), 2022..2025, "net")
        assertNull(years.first().amount)
        assertEquals(2695.275, years.last().amount!!, .0001)
        val incomplete = DividendHistory.calculate(listOf(h, h.copy(code = "2914")), mapOf("7203" to data), 2025..2025, "gross").single()
        assertEquals(3000.0, incomplete.amount!!, 0.0)
        assertEquals(1, incomplete.covered)
        assertEquals(2, incomplete.expected)
    }
    @Test fun portfolioCompletedYearMarkerKeepsUnknownAndPendingDistinctFromActual() {
        val h = Holding("id", "7203", "Synthetic", "Sector", "Market", Category.JAPAN,
            1000.0, shares = 100, acqPrice = 1000.0, dps = 30.0, yieldRate = 3.0, yoc = 3.0,
            nextPayoutTiming = "", nextPayoutAmount = "", dividendMonths = emptyList(),
            dividendType = "", accountType = "", dailyChange = "", isPositive = true)
        for (year in 2026..2028) {
            fun parse(status: String?, amount: Double?): FinancialData {
                val root = JSONObject().put("security", JSONObject().put("code", "7203"))
                val dividend = JSONObject().put("history_basis", "calendar_year_observed_distributions")
                if (status != null) dividend.put("completed_calendar_year", JSONObject().put("year", year).put("status", status))
                val records = org.json.JSONArray()
                records.put(JSONObject().put("calendar_year", year - 1)
                    .put("calendar_year_distribution_per_share", 20).put("field_units", JSONObject()
                        .put("calendar_year_distribution_per_share", "jpy_per_share")))
                if (amount != null) records.put(JSONObject().put("calendar_year", year)
                    .put("calendar_year_distribution_per_share", amount).put("field_units", JSONObject()
                        .put("calendar_year_distribution_per_share", "jpy_per_share")))
                root.put("dividends", dividend.put("records", records))
                return FinancialData.parse(root, "7203")
            }
            fun point(data: FinancialData) = DividendHistory.calculate(listOf(h), mapOf(h.code to data),
                (year - 1)..year, "gross").also { assertEquals(2000.0, it.first().amount!!, 0.0) }.last()
            val pending = point(parse("pending", null))
            assertNull(pending.amount)
            assertEquals(1, pending.pending)
            val oldWorker = point(parse(null, null))
            assertNull(oldWorker.amount)
            assertEquals(0, oldWorker.pending)
            val ambiguousZero = point(parse("unverified", 0.0))
            assertNull(ambiguousZero.amount)
            assertEquals(0, ambiguousZero.covered)
            val actual = point(parse("available", 35.0))
            assertEquals(3500.0, actual.amount!!, 0.0)
            assertEquals(0, actual.pending)
            val zero = point(parse("available", 0.0))
            assertEquals(0.0, zero.amount!!, 0.0)
            assertEquals(1, zero.covered)
        }
    }

    @Test fun financialYearCheckUsesJstAndDoesNotRepeatAnAttemptWithinYear() {
        for (year in 2026..2028) {
            val at = java.time.Instant.parse("$year-12-31T15:00:00Z").toEpochMilli()
            assertEquals(year, FinancialRolloverPolicy.year(at - 1))
            assertEquals(year + 1, FinancialRolloverPolicy.year(at))
            assertFalse(FinancialRolloverPolicy.needsNewYearCheck(at - 1, "$year-12-31", "$year-12-31"))
            assertTrue(FinancialRolloverPolicy.needsNewYearCheck(at, "$year-12-31", "$year-12-31"))
            assertFalse(FinancialRolloverPolicy.needsNewYearCheck(at, "$year-12-31", "${year + 1}-01-01"))
        }
        val leap = java.time.Instant.parse("2028-02-29T14:59:59Z").toEpochMilli()
        assertEquals(2028, FinancialRolloverPolicy.year(leap))
        assertFalse(FinancialRolloverPolicy.needsNewYearCheck(leap, "2028-02-28", "2028-02-28"))
    }

    @Test fun zeroDividendRecordCountsAsCoveredAndMissingHoldingsAreExcluded() {
        val zeroDocument = document()
        zeroDocument.getJSONObject("dividends").getJSONArray("records").put(
            JSONObject().put("calendar_year", 2022).put("calendar_year_distribution_per_share", 0)
        )
        val zeroData = parseFixture(zeroDocument, "7203")
        val h = Holding("id", "7203", "トヨタ", "輸送用機器", "東証", Category.JAPAN, 1000.0, shares = 100, acqPrice = 1000.0, dps = 30.0, yieldRate = 3.0, yoc = 3.0, nextPayoutTiming = "", nextPayoutAmount = "", dividendMonths = emptyList(), dividendType = "", accountType = "特定", dailyChange = "", isPositive = true)
        val zeroYear = DividendHistory.calculate(listOf(h, h.copy(code = "2914")), mapOf("7203" to zeroData), 2022..2022, "gross").single()
        assertEquals(0.0, zeroYear.amount!!, 0.0)
        assertEquals(1, zeroYear.covered)
        assertEquals(2, zeroYear.expected)
    }
}
