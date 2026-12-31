package com.kurogane.dividend.model

/**
 * Acquisition JPY basis and quote-currency gain are distinct. A historical
 * JPY cost must be supplied explicitly for the current shares; the current
 * exchange rate alone cannot recover it.
 */
internal object HoldingFxGain {
    enum class Basis { DOMESTIC, CURRENT_RATE_REFERENCE, EXPLICIT_ACQUISITION_JPY }

    data class Result(
        val basis: Basis,
        val acquisitionJpy: Double,
        val valuationJpy: Double,
        val gainJpy: Double,
        val gainPercent: Double?,
        val fxComponentJpy: Double?
    )

    const val PORTFOLIO_REFERENCE_NOTE = "取得円額未登録の米国株を含むため合計は参考値です。未登録分は現在の為替換算（為替差を除く）。"
    const val HOLDING_REFERENCE_NOTE = "参考損益（為替差を除く）"
    const val COST_REFERENCE_NOTE = "取得円額未登録の米国株分は現在の為替換算（参考）です。"

    fun needsAcquisitionFx(holding: Holding): Boolean =
        holding.category == Category.US && holding.currency == "$" && holding.shares > 0 &&
            holding.recordedAcquisitionJpy == null

    fun summarize(holding: Holding, acquisitionJpyCost: Double? = holding.recordedAcquisitionJpy): Result? {
        if (!PortfolioMath.hasValidMoneyBasis(holding.category, holding.currency) ||
            !PortfolioMath.validMoney(holding.acqPrice) || holding.shares < 0) return null
        val valuation = holding.valuationJpy?.value ?: return null
        val referenceCost = holding.referenceCostJpy?.value ?: return null
        val isUs = holding.category == Category.US && holding.currency == "$" && holding.shares > 0
        if (acquisitionJpyCost != null &&
            (!isUs || !acquisitionJpyCost.isFinite() || acquisitionJpyCost < 0.0)) return null
        val basis = when {
            !isUs -> Basis.DOMESTIC
            acquisitionJpyCost == null -> Basis.CURRENT_RATE_REFERENCE
            else -> Basis.EXPLICIT_ACQUISITION_JPY
        }
        val cost = acquisitionJpyCost ?: referenceCost
        val gain = (valuation - cost).takeIf(Double::isFinite) ?: return null
        val fx = when (basis) {
            Basis.DOMESTIC -> 0.0
            Basis.CURRENT_RATE_REFERENCE -> null
            Basis.EXPLICIT_ACQUISITION_JPY -> (referenceCost - cost).takeIf(Double::isFinite)
        }
        return Result(basis, cost, valuation, gain, if (cost > 0.0) (gain / cost * 100.0).takeIf(Double::isFinite) else null, fx)
    }
}
