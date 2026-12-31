package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.WatchlistStock
import com.kurogane.dividend.data.CloudflareSecurity
import com.kurogane.dividend.data.isIdentityQuarantined
import com.kurogane.dividend.model.HoldingAllocation
import com.kurogane.dividend.model.PortfolioMath
import com.kurogane.dividend.model.reconcileAcquisitionJpyBasis

internal class HoldingAllocator(
    private val watchlist: () -> List<WatchlistStock>,
    private val prices: () -> Map<String, Double>
) {
    fun allocate(
        code: String,
        allocations: List<HoldingAllocation>,
        security: CloudflareSecurity?,
        holdings: List<Holding>,
        replaceExisting: Boolean
    ): Holding? {
        if (isIdentityQuarantined(security?.identityStatus)) return null
        val normalized = PortfolioMath.normalizeCode(code)
        if (!PortfolioMath.validCode(normalized) || allocations.isEmpty() || allocations.none { it.shares > 0 } ||
            allocations.any { it.shares < 0 || !PortfolioMath.validMoney(it.acquisitionPrice) || it.accountType.isBlank() }) return null
        val old = holdings.firstOrNull { it.code.equals(normalized, true) }
        val preset = watchlist().firstOrNull { it.code.equals(normalized, true) }
        if (old == null && preset == null && security == null) return null
        val securityHasDividend = security?.annualDividendPerShare?.let { it > 0.0 } == true
        val noDividendConfirmed = when {
            securityHasDividend -> false
            security?.hasDividendStatus == true -> security.isNoDividendConfirmed
            old?.isNoDividendConfirmed == true || preset?.isNoDividendConfirmed == true -> true
            else -> false
        }
        val dps = when {
            security?.isNoDividendConfirmed == true -> 0.0
            security?.annualDividendPerShare != null -> security.annualDividendPerShare
            security?.hasDividendStatus == true -> 0.0
            noDividendConfirmed -> 0.0
            else -> old?.dps ?: preset?.dps ?: 0.0
        }
        val price = prices()[normalized] ?: security?.marketPrice ?: old?.price ?: preset?.price ?: 0.0
        if (!PortfolioMath.validMoney(dps) || !PortfolioMath.validMoney(price)) return null
        val currency = old?.currency ?: preset?.currency ?: if (normalized.matches(Regex("[A-Z]+"))) "$" else "¥"
        val template = old ?: Holding(
            id = "holding-$normalized", code = normalized, name = security?.name ?: preset?.name.orEmpty(),
            sector = security?.industry ?: preset?.sector ?: "業種未登録",
            market = preset?.market ?: if (currency == "$") "米国株" else "東証", category = if (currency == "$") Category.US else Category.JAPAN,
            price = price, currency = currency, shares = 0, acqPrice = 0.0, dps = dps, yieldRate = 0.0, yoc = 0.0,
            nextPayoutTiming = "配当月未取得", nextPayoutAmount = "—", dividendMonths = emptyList(),
            dividendType = "", accountType = "", dailyChange = "—", isPositive = true
        )
        val mergeBase = if (replaceExisting && old != null) {
            template.copy(shares = 0, acqPrice = 0.0, taxFreeShares = 0, accountType = "").reconcileAcquisitionJpyBasis(forceReview = true)
        } else template
        val merged = runCatching {
            PortfolioMath.mergeAllocations(mergeBase.copy(
                price = price, dps = dps, name = security?.name ?: template.name,
                isNoDividendConfirmed = noDividendConfirmed
            ), allocations)
        }.getOrNull() ?: return null
        // A no-change edit of an aggregate position is not a new purchase.
        // If replacement mixes different account costs we cannot prove that
        // its existing historical yen total still applies, even when averages match.
        if (replaceExisting && old != null &&
            old.acquisitionJpyBasis?.validFor(merged) == true &&
            old.accountType == merged.accountType &&
            allocations.all { it.acquisitionPrice == old.acqPrice }) {
            return merged.copy(acquisitionJpyBasis = old.acquisitionJpyBasis)
        }
        return merged
    }
}
