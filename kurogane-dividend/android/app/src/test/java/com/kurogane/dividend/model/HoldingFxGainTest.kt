package com.kurogane.dividend.model

import org.junit.Assert.*
import org.junit.Test

class HoldingFxGainTest {
    private fun usd() = Holding(
        id = "fixture", code = "TEST", name = "Synthetic", sector = "",
        market = "", category = Category.US, price = 100.0, currency = "$",
        shares = 1, acqPrice = 100.0, dps = 0.0, yieldRate = 0.0, yoc = 0.0,
        nextPayoutTiming = "", nextPayoutAmount = "", dividendMonths = emptyList(),
        dividendType = "", accountType = "", dailyChange = "", isPositive = true,
        usdJpyRate = 150.0
    )

    @Test fun historicalAcquisitionJpySeparatesFxComponent() {
        val result = requireNotNull(HoldingFxGain.summarize(usd(), acquisitionJpyCost = 10_000.0))
        assertEquals(HoldingFxGain.Basis.EXPLICIT_ACQUISITION_JPY, result.basis)
        assertEquals(15_000.0, result.valuationJpy, 0.0)
        assertEquals(5_000.0, result.gainJpy, 0.0)
        assertEquals(5_000.0, requireNotNull(result.fxComponentJpy), 0.0)
        assertEquals(50.0, requireNotNull(result.gainPercent), 0.0)
    }

    @Test fun missingHistoricalRateIsAnExplicitReferenceNotAnExactFxGain() {
        val result = requireNotNull(HoldingFxGain.summarize(usd()))
        assertEquals(HoldingFxGain.Basis.CURRENT_RATE_REFERENCE, result.basis)
        assertEquals(0.0, result.gainJpy, 0.0)
        assertNull(result.fxComponentJpy)
        assertTrue(HoldingFxGain.needsAcquisitionFx(usd()))
    }

    @Test fun explicitWeightedTotalUsesWholeCurrentPositionAndNoFabricatedHistory() {
        val position = usd().copy(shares = 2, acqPrice = 100.0, price = 120.0)
        val result = requireNotNull(HoldingFxGain.summarize(position, acquisitionJpyCost = 25_000.0))
        assertEquals(36_000.0, result.valuationJpy, 0.0)
        assertEquals(11_000.0, result.gainJpy, 0.0)
        assertEquals(5_000.0, requireNotNull(result.fxComponentJpy), 0.0)
    }

    @Test fun domesticAndFundBasisAreUnchanged() {
        val domestic = usd().copy(category = Category.JAPAN, currency = "¥", acqPrice = 1000.0, price = 1200.0, shares = 10)
        val fund = domestic.copy(category = Category.FUND, shares = 10_000)
        for (holding in listOf(domestic, fund)) {
            val result = requireNotNull(HoldingFxGain.summarize(holding))
            assertEquals(HoldingFxGain.Basis.DOMESTIC, result.basis)
            assertEquals(holding.gainLoss, result.gainJpy, 0.0)
            assertFalse(HoldingFxGain.needsAcquisitionFx(holding))
            assertNull(HoldingFxGain.summarize(holding, 1.0))
        }
    }

    @Test fun invalidOrMissingPriceRateCostDoesNotBecomeZeroOrExactGain() {
        for (rate in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(HoldingFxGain.summarize(usd().copy(usdJpyRate = rate), 10_000.0))
        }
        for (cost in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertNull(HoldingFxGain.summarize(usd(), cost))
        }
        assertNull(HoldingFxGain.summarize(usd().copy(price = 0.0)))
        assertNull(HoldingFxGain.summarize(usd().copy(shares = -1)))
        assertNull(HoldingFxGain.summarize(usd().copy(acqPrice = -1.0)))
        assertNull(requireNotNull(HoldingFxGain.summarize(usd(), 0.0)).gainPercent)
    }
    @Test fun recordedBasisDrivesExistingHoldingAndPortfolioAggregates() {
        val original = usd()
        val actual = original.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(original, 10_000.0))
        assertEquals(10_000.0, actual.totalCost, 0.0)
        assertEquals(5_000.0, actual.gainLoss, 0.0)
        assertEquals(50.0, actual.gainLossPercent, 0.0)
        assertEquals(5_000.0, requireNotNull(HoldingFxGain.summarize(actual)?.fxComponentJpy), 0.0)
        assertFalse(HoldingFxGain.needsAcquisitionFx(actual))
        val refreshed = actual.copy(usdJpyRate = 160.0, price = 105.0, dps = 2.0).reconcileAcquisitionJpyBasis()
        assertEquals(6800.0, refreshed.gainLoss, .0001)
        assertEquals(3.2, refreshed.liveYoc, .0001)
        assertEquals(actual.acquisitionJpyBasis, refreshed.acquisitionJpyBasis)
    }

    @Test fun acquisitionChangesRetainOldAmountForReviewAndNeverResurrectIt() {
        val original = usd().copy(shares = 10, taxFreeShares = 4)
        val actual = original.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(original, 100_000.0))
        val added = PortfolioMath.mergeAllocations(actual, listOf(HoldingAllocation(2, 100.0, "NISA")))
        val sold = actual.copy(shares = 6, taxFreeShares = 2).reconcileAcquisitionJpyBasis()
        val split = actual.copy(shares = 20, acqPrice = 50.0, taxFreeShares = 8).reconcileAcquisitionJpyBasis()
        val altered = actual.copy(code = "NEW").reconcileAcquisitionJpyBasis()
        val currencyChanged = actual.copy(category = Category.JAPAN, currency = "¥").reconcileAcquisitionJpyBasis()
        for (changed in listOf(added, sold, split, altered, currencyChanged)) {
            assertNull(changed.recordedAcquisitionJpy)
            assertEquals(100_000.0, requireNotNull(changed.acquisitionJpyBasis).totalJpy, 0.0)
            assertTrue(changed.acquisitionJpyBasis!!.requiresReview)
        }
        val editedBack = sold.copy(shares = 10, taxFreeShares = 4).reconcileAcquisitionJpyBasis()
        assertNull(editedBack.recordedAcquisitionJpy)
        val renewed = editedBack.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(editedBack, 98_000.0))
        assertEquals(98_000.0, requireNotNull(renewed.recordedAcquisitionJpy), 0.0)
    }

    @Test fun recordedZeroOrMissingCurrentFxCannotClaimAnAcquisitionYield() {
        val zero = usd().copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(usd(), 0.0))
        assertFalse(zero.hasUsableYieldOnCost)
        val actual = usd().copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(usd(), 10000.0))
        val withoutFx = actual.copy(usdJpyRate = null)
        assertEquals(10000.0, requireNotNull(withoutFx.recordedAcquisitionJpy), 0.0)
        assertNull(HoldingFxGain.summarize(withoutFx))
        assertFalse(withoutFx.hasUsableYieldOnCost)
    }

}
