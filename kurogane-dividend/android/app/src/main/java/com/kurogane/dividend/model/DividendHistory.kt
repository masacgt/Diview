package com.kurogane.dividend.model

import com.kurogane.dividend.data.FinancialData

data class PortfolioDividendYear(
    val year: Int, val amount: Double?, val covered: Int, val expected: Int, val pending: Int = 0,
    val referenceCount: Int = 0, val forecast: Boolean = false
) {
    val completeCoverage: Boolean get() = expected > 0 && covered == expected && pending == 0 && amount?.isFinite() == true
    val comparable: Boolean get() = completeCoverage && referenceCount == 0
}

data class PortfolioDividendTrend(
    val first: PortfolioDividendYear?, val last: PortfolioDividendYear?,
    val increaseAmount: Double?, val increaseRate: Double?, val cagr: Double?, val averageAnnualIncrease: Double?
)

object DividendHistory {
    private fun eligible(holdings: List<Holding>) = holdings.filter { it.category == Category.JAPAN && it.shares > 0 }

    fun calculate(holdings: List<Holding>, data: Map<String, FinancialData>, years: IntRange, taxMode: String): List<PortfolioDividendYear> {
        val domestic = eligible(holdings)
        return years.map { year ->
            var covered = 0
            var pending = 0
            var references = 0
            var amount = 0.0
            domestic.forEach { holding ->
                val financial = data[holding.code] ?: return@forEach
                val marker = financial.completedCalendarYear?.takeIf { it.year == year }
                val basisUnverified = financial.dividendShareBasisStatus == "unverified_incomplete_corporate_action_history"
                val calendarDps = financial.dividends.firstOrNull { it.year == year }?.dps
                    ?.takeUnless { basisUnverified || (it == 0.0 && marker?.status in setOf("pending", "unverified")) }
                if (marker?.status == "pending" && !basisUnverified) pending++
                // Keep reported positive values and explicitly labelled fiscal
                // references, but do not compare them as verified calendar totals.
                val dps = calendarDps ?: financial.fiscalHistoryReferences[year]
                    ?.takeUnless { it == 0.0 && marker?.status in setOf("pending", "unverified") } ?: return@forEach
                val value = holding.copy(dps = dps).getEffectiveAnnualDividendJpy(taxMode)?.value ?: return@forEach
                covered++
                if (calendarDps == null || marker?.status == "unverified" || basisUnverified ||
                    financial.dividendHistoryBasis != "calendar_year_observed_distributions") references++
                amount += value
            }
            PortfolioDividendYear(year, amount.takeIf { covered > 0 && it.isFinite() }, covered, domestic.size, pending, references)
        }
    }

    /** Current estimate uses exactly the same eligible domestic positions as the
     * historical model, rather than mixing foreign stocks/funds into its total. */
    fun currentEstimate(holdings: List<Holding>, year: Int, taxMode: String): PortfolioDividendYear {
        val domestic = eligible(holdings)
        val known = domestic.mapNotNull { holding ->
            if (!holding.hasKnownAnnualDividend) null else holding.getEffectiveAnnualDividendJpy(taxMode)?.value
        }
        return PortfolioDividendYear(year, known.sum().takeIf { known.isNotEmpty() && it.isFinite() },
            known.size, domestic.size, forecast = true)
    }

    fun yearChange(previous: PortfolioDividendYear?, current: PortfolioDividendYear): Double? {
        if (previous == null || !previous.comparable || !current.comparable || previous.forecast ||
            current.year != previous.year + 1 || current.expected != previous.expected) return null
        return (current.amount!! - previous.amount!!).takeIf(Double::isFinite)
    }

    /** Refuse a precise historical CAGR when any requested year is incomplete;
     * never silently choose a different start/end or treat the outlook as history. */
    fun historicalTrend(points: List<PortfolioDividendYear>): PortfolioDividendTrend {
        val history = points.filterNot { it.forecast }
        val first = history.firstOrNull()
        val last = history.lastOrNull()
        val complete = history.size >= 2 && history.all { it.comparable && it.expected == first?.expected } &&
            history.zipWithNext().all { (a, b) -> b.year == a.year + 1 }
        if (!complete || first == null || last == null) return PortfolioDividendTrend(first, last, null, null, null, null)
        val base = first.amount!!
        val current = last.amount!!
        val span = (last.year - first.year).toDouble()
        val increase = (current - base).takeIf(Double::isFinite)
        val ratio = (current / base).takeIf { base > 0.0 && it.isFinite() }
        return PortfolioDividendTrend(first, last, increase,
            ratio?.let { ((it - 1.0) * 100).takeIf(Double::isFinite) },
            ratio?.let { ((Math.pow(it, 1.0 / span) - 1.0) * 100).takeIf(Double::isFinite) },
            increase?.div(span)?.takeIf(Double::isFinite))
    }
}
