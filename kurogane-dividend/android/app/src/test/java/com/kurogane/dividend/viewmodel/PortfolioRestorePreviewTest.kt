package com.kurogane.dividend.viewmodel

import com.kurogane.dividend.data.*
import com.kurogane.dividend.model.*
import com.kurogane.dividend.model.PortfolioMathTest.Companion.holding
import org.junit.Assert.*
import org.junit.Test

class PortfolioRestorePreviewTest {
    private val source = RestoreSource("fixture", "2026-12-31", "generation-test")
    private fun stock(code: String, shares: Double, basis: AcquisitionJpyBasis? = null, currency: String? = null) =
        DvmStock(code, "test-$code", shares, 1000.0, 2000.0, "特定口座", 0.0, basis, currency)
    private fun state(holdings: List<Holding> = emptyList(), history: Map<String,List<DividendHistoryOverride>> = emptyMap()) =
        RestorePortfolioState(holdings, emptyList(), emptyMap(), emptySet(), emptyMap(), history)
    private fun preview(stocks: List<DvmStock>) = DvmBackupPreview(DvmBackupKind.STOCKS, stocks.size, stocks, byteArrayOf(1))

    @Test fun countsMatchingChangesUnchangedAddsAndRetainsAbsentWithIdentity() {
        val old = holding().copy(code = "7203", name = "test-7203", accountType = "特定口座", shares = 100, taxFreeShares = 0)
        val unchanged = old.copy(id = "old-unchanged", code = "2914", name = "test-2914")
        val retained = old.copy(id = "old-retained", code = "8306", name = "test-8306")
        val before = state(listOf(old, unchanged, retained))
        val backup = preview(listOf(stock("7203", 200.0), stock("2914", 100.0), stock("9432", 300.0)))
        val result = planRestore(listOf(backup), source, before)
        assertEquals(source, result.source)
        assertEquals(RestoreCounts(1,1,1,1), result.holdings)
        assertEquals(4, result.next.holdings.size)
        assertEquals(old.id, result.next.holdings.single { it.code == old.code }.id)
        assertEquals(200, result.next.holdings.single { it.code == old.code }.shares)
        assertEquals(retained, result.next.holdings.single { it.code == retained.code })
        assertEquals(unchanged, result.next.holdings.single { it.code == unchanged.code })
        assertEquals(before, result.before)
        backup.payload[0] = 42
        assertEquals(1, result.backups.single().payload[0].toInt())
    }

    @Test fun extraHistoryMergesByYearAndPreservesAbsentCategories() {
        val one = DividendHistoryOverride(2024, 1000.0, null, true, false)
        val two = DividendHistoryOverride(2025, 2000.0, null, true, false)
        val old = state(history = mapOf("7203" to listOf(one, two))).copy(
            benefits = mapOf("7203" to listOf(ShareholderBenefit("old", "1"))),
            excludedCodes = setOf("1306"), climates = mapOf("7203" to StockClimate.CYCLICAL))
        val changed = two.copy(stockPrice = 2500.0)
        val extras = DvmPortableExtras(dividendHistoryOverrides = mapOf("7203" to listOf(changed)), yieldExcludedCodes = setOf("9432"))
        val result = planRestore(listOf(DvmBackupPreview(DvmBackupKind.DIVIEW_EXTRAS, 2, emptyList(), byteArrayOf(3), extras)), source, old)
        assertEquals(RestoreCounts(0,1,0,1), result.history)
        assertEquals(listOf(one, changed), result.next.history.getValue("7203"))
        assertEquals(RestoreCounts(1,0,0,1), result.excluded)
        assertEquals(old.benefits, result.next.benefits)
        assertEquals(old.climates, result.next.climates)
        assertEquals(setOf("1306", "9432"), result.next.excludedCodes)
    }

    @Test fun sameYearMissingManualFieldsAreKeptAndExplicitFieldsReplace() {
        val old = DividendHistoryOverride(2025, 1000.0, 50.0, true, true)
        val before = state(history = mapOf("7203" to listOf(old)))
        for (incoming in listOf(
            DividendHistoryOverride(2025, null, 60.0, false, true),
            DividendHistoryOverride(2025, 1100.0, null, true, false),
            DividendHistoryOverride(2025, 1200.0, 70.0, true, true)
        )) {
            val extras = DvmPortableExtras(dividendHistoryOverrides = mapOf("7203" to listOf(incoming)))
            val result = planRestore(listOf(DvmBackupPreview(DvmBackupKind.DIVIEW_EXTRAS, 1, emptyList(), byteArrayOf(1), extras)), source, before)
            val row = result.next.history.getValue("7203").single()
            assertEquals(if (incoming.hasStockPriceOverride) incoming.stockPrice else old.stockPrice, row.stockPrice)
            assertEquals(if (incoming.hasAnnualDividendOverride) incoming.annualDividend else old.annualDividend, row.annualDividend)
            assertTrue(row.hasStockPriceOverride && row.hasAnnualDividendOverride)
            assertEquals(RestoreCounts(replaced = 1), result.history)
        }
    }

    @Test fun discardedPreviewWipesOnlyItsOwnCopyAndCannotSupplyDataToApply() {
        val original = preview(listOf(stock("7203", 100.0)))
        val result = planRestore(listOf(original), source, state())
        val applyCopy = result.copyPayloadsForApply()
        result.discardSensitivePayloads()
        assertFalse(result.isActive())
        assertEquals(0, result.backups.single().payload[0].toInt())
        assertEquals(1, original.payload[0].toInt())
        assertEquals(1, applyCopy.single().payload[0].toInt())
        applyCopy.forEach { it.payload.fill(0) }
        assertThrows(StaleRestorePreviewException::class.java) { result.copyPayloadsForApply() }
    }

    @Test fun fxConflictIsReportedAndPriorBasisIsNotOverwritten() {
        val initial = holding().copy(code = "TEST", name = "test-TEST", category = Category.US, currency = "$", shares = 10, acqPrice = 1000.0, taxFreeShares = 0)
        val old = initial.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(initial, 100_000.0))
        val different = AcquisitionJpyBasis.record(initial, 90_000.0)
        val result = planRestore(listOf(preview(listOf(stock("TEST", 10.0, different, "$")))), source, state(listOf(old)))
        assertEquals(1, result.fxConflicts)
        assertEquals(old, result.next.holdings.single())
        assertEquals(RestoreCounts(retained = 1), result.holdings)
    }

    @Test fun duplicateKindsAreRejectedInsteadOfSummingDifferentBackups() {
        val first = preview(listOf(stock("7203", 100.0)))
        assertThrows(IllegalArgumentException::class.java) { planRestore(listOf(first, first), source, state()) }
        assertThrows(IllegalArgumentException::class.java) { planRestore(emptyList(), source, state()) }
    }
}
