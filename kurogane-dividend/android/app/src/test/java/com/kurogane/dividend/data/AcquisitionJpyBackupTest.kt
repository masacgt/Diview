package com.kurogane.dividend.data

import com.kurogane.dividend.model.AcquisitionJpyBasis
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.PortfolioMathTest.Companion.holding
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcquisitionJpyBackupTest {
    private fun recorded() = holding().copy(code = "TEST", category = Category.US, currency = "$",
        shares = 10, taxFreeShares = 4, acqPrice = 100.0, price = 100.0, usdJpyRate = 150.0).let {
        it.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(it, 100_000.0))
    }

    @Test fun encryptedLegacyCompatibleDvmRoundTripRestoresExplicitCost() {
        val position = recorded()
        val backup = DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, DvmBackupExporter.export(listOf(position)))
        assertEquals(position.acquisitionJpyBasis, backup.stocks.single().acquisitionJpyBasis)
        val restored = PortfolioImporter.importStocks(emptyList(), backup.stocks).single().copy(usdJpyRate = 150.0)
        assertEquals(100_000.0, restored.totalCost, 0.0)
        assertEquals(50_000.0, restored.gainLoss, 0.0)
        assertEquals(4, restored.effectiveTaxFreeShares)
        val reimported = PortfolioImporter.importStocks(listOf(restored), backup.stocks).single()
        assertEquals(restored.acquisitionJpyBasis, reimported.acquisitionJpyBasis)
    }

    @Test fun legacyImportKeepsPriorManualRecordForReviewAndNeverFabricatesCost() {
        val position = recorded()
        val legacy = DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName,
            DvmBackupExporter.export(listOf(position.copy(acquisitionJpyBasis = null))))
        assertNull(legacy.stocks.single().acquisitionJpyBasis)
        val fresh = PortfolioImporter.importStocks(emptyList(), legacy.stocks).single()
        assertNull(fresh.acquisitionJpyBasis)
        val merged = PortfolioImporter.importStocks(listOf(position), legacy.stocks).single()
        assertTrue(requireNotNull(merged.acquisitionJpyBasis).requiresReview)
        assertNull(merged.recordedAcquisitionJpy)
        assertEquals(100_000.0, merged.acquisitionJpyBasis!!.totalJpy, 0.0)
    }

    @Test fun quoteOnlyImportPreservesRecordButAcquisitionImportRequiresReview() {
        val position = recorded()
        val row = CsvHoldingRow("TEST", position.name, 10.0, 100.0, 120.0, "NISA", false, currency = "$")
        val quoteOnly = PortfolioImporter.importRows(listOf(position), listOf(row), setOf("currentPrice")).single()
        assertEquals(position.acquisitionJpyBasis, quoteOnly.acquisitionJpyBasis)
        val changed = PortfolioImporter.importRows(listOf(position), listOf(row), setOf("shares", "averageCost", "account")).single()
        assertTrue(requireNotNull(changed.acquisitionJpyBasis).requiresReview)
        assertNull(changed.recordedAcquisitionJpy)
    }

    @Test fun optionalCodecPreservesExistingAndReviewRecordsAndRejectsMalformedValues() {
        val basis = requireNotNull(recorded().acquisitionJpyBasis)
        for (value in listOf(basis, basis.copy(requiresReview = true))) {
            val root = JSONObject().put(AcquisitionJpyBasisCodec.KEY, AcquisitionJpyBasisCodec.encode(value))
            assertEquals(value, AcquisitionJpyBasisCodec.decode(root))
        }
        assertNull(AcquisitionJpyBasisCodec.decode(JSONObject()))
        assertThrows(Exception::class.java) {
            AcquisitionJpyBasisCodec.decode(JSONObject().put(AcquisitionJpyBasisCodec.KEY, JSONObject()))
        }
    }
    @Test fun nonAlphabeticUsdTickerRestoresRecordedBasisWithoutExistingHolding() {
        val original = recorded().copy(code = "BRK.B", acquisitionJpyBasis = null)
        val position = original.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(original, 100_000.0))
        val parsed = DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, DvmBackupExporter.export(listOf(position)))
        val restored = PortfolioImporter.importStocks(emptyList(), parsed.stocks).single()
        assertEquals(Category.US, restored.category)
        assertEquals("$", restored.currency)
        assertEquals(100_000.0, requireNotNull(restored.recordedAcquisitionJpy), 0.0)
    }

    @Test fun backupConflictCannotSilentlyReplaceExistingExplicitCost() {
        val position = recorded()
        val other = position.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(position, 90_000.0))
        val backup = DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, DvmBackupExporter.export(listOf(other)))
        assertThrows(AcquisitionJpyBasisConflictException::class.java) {
            PortfolioImporter.importStocks(listOf(position), backup.stocks)
        }
        assertEquals(100_000.0, requireNotNull(position.recordedAcquisitionJpy), 0.0)
        val acceptedAfterClear = PortfolioImporter.importStocks(listOf(position.copy(acquisitionJpyBasis = null)), backup.stocks).single()
        assertEquals(90_000.0, requireNotNull(acceptedAfterClear.recordedAcquisitionJpy), 0.0)
    }

}
