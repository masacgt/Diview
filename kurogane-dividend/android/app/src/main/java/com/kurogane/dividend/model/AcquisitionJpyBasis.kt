package com.kurogane.dividend.model

/** Manually recorded yen acquisition total for the currently held USD position. */
data class AcquisitionJpyBasis(
    val totalJpy: Double,
    val code: String,
    val shares: Int,
    val unitCostUsd: Double,
    val taxFreeShares: Int,
    val requiresReview: Boolean = false
) {
    fun matchesPosition(holding: Holding): Boolean =
        holding.category == Category.US && holding.currency == "$" && holding.shares > 0 &&
            holding.code.equals(code, true) && holding.shares == shares &&
            holding.acqPrice == unitCostUsd && holding.effectiveTaxFreeShares == taxFreeShares

    fun validFor(holding: Holding): Boolean = !requiresReview && isValidRecord() && matchesPosition(holding)

    fun isValidRecord(): Boolean = totalJpy.isFinite() && totalJpy >= 0.0 &&
        PortfolioMath.validCode(code) && shares > 0 && PortfolioMath.validMoney(unitCostUsd) &&
        taxFreeShares in 0..shares

    fun checkedFor(holding: Holding): AcquisitionJpyBasis =
        if (matchesPosition(holding)) this else copy(requiresReview = true)

    companion object {
        fun record(holding: Holding, totalJpy: Double): AcquisitionJpyBasis? {
            if (holding.category != Category.US || holding.currency != "$") return null
            return AcquisitionJpyBasis(totalJpy, holding.code, holding.shares, holding.acqPrice, holding.effectiveTaxFreeShares)
                .takeIf { it.validFor(holding) }
        }
    }
}

/** Preserve the previous explicit amount for review, but never reuse an incompatible acquisition basis. */
internal fun Holding.reconcileAcquisitionJpyBasis(forceReview: Boolean = false): Holding {
    val old = acquisitionJpyBasis ?: return this
    val checked = if (forceReview) old.copy(requiresReview = true) else old.checkedFor(this)
    return if (checked == old) this else copy(acquisitionJpyBasis = checked)
}
