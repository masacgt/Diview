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
}
