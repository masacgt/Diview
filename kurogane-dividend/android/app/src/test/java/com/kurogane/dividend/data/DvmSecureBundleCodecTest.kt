package com.kurogane.dividend.data

import com.kurogane.dividend.model.AcquisitionJpyBasis
import com.kurogane.dividend.model.Category
import com.kurogane.dividend.model.PortfolioMathTest.Companion.holding
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.model.WatchlistStock
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID

class DvmSecureBundleCodecTest {
    // Synthetic test password only; never actual user data.
    private val password get() = "synthetic-日本語-🔐-case".toCharArray()
    private val created = Instant.parse("2026-12-31T15:00:00Z")
    private val id = UUID.fromString("12345678-1111-2222-3333-123456789abc")
    private val extras get() = DvmBackupExporter.extrasPayload(emptyMap(), emptyMap(), emptyMap(), emptyList(), emptySet())
    private fun exportEmpty() = DvmSecureBundleCodec.export(emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyList(), emptySet(), password)
    private fun framed(stocks: ByteArray = "[]".toByteArray(), extras: ByteArray = this.extras) =
        DvmSecureBundleCodec.encodeBody(stocks, extras, created, id)
    private fun reject(file: ByteArray, pass: CharArray = password) =
        assertThrows(IllegalArgumentException::class.java) { DvmSecureBundleCodec.parseBundle(file, pass) }

    @Test fun snapshotRoundTripIncludesBothPartsAndRecordedUsdBasis() {
        val original = holding().copy(code = "BRK.B", category = Category.US, currency = "$",
            shares = 10, acqPrice = 100.0, price = 100.0, taxFreeShares = 4, usdJpyRate = 150.0).let {
            it.copy(acquisitionJpyBasis = AcquisitionJpyBasis.record(it, 100_000.0))
        }
        val benefits = mapOf("7203" to listOf(ShareholderBenefit("Synthetic", "100")))
        val climates = mapOf("7203" to StockClimate.CYCLICAL)
        val history = mapOf("92025" to listOf(DividendHistoryOverride(2025, 100.0, 10.0, true, true)))
        val watchlist = listOf(WatchlistStock("TEST", "Synthetic watch", "US", "Synthetic", "us",
            100.0, "$", 5.0, 5.0, 6.0, 80.0, "+0", true, listOf(6, 12), "", "",
            alertEnabled = true, badge = "manual", defaultShares = 10, usdJpyRate = 150.0))
        val excluded = setOf("7203")
        val before = Instant.now().minusMillis(1)
        val file = DvmSecureBundleCodec.export(listOf(original), benefits, climates, history, watchlist, excluded, password)
        val result = DvmSecureBundleCodec.parseBundle(file, password)
        assertTrue(DvmSecureBundleCodec.isSecureBundle(file))
        assertTrue(DvmSecureBundleCodec.hasValidEnvelope(file))
        assertTrue(result.createdAt >= before && result.createdAt <= Instant.now())
        assertNotNull(UUID.fromString(result.generationId))
        assertEquals(listOf(DvmBackupKind.STOCKS, DvmBackupKind.DIVIEW_EXTRAS), result.previews.map { it.kind })
        val stock = result.previews[0].stocks.single()
        assertEquals(original.acquisitionJpyBasis, stock.acquisitionJpyBasis)
        val restored = PortfolioImporter.importStocks(emptyList(), listOf(stock)).single().copy(usdJpyRate = 150.0)
        assertEquals(50_000.0, restored.gainLoss, 0.0)
        assertEquals(4, restored.effectiveTaxFreeShares)
        val savedExtras = result.previews[1].extras
        assertEquals(benefits, savedExtras.shareholderBenefits)
        assertEquals(climates, savedExtras.stockClimateOverrides)
        assertEquals(history, savedExtras.dividendHistoryOverrides)
        assertEquals(watchlist, savedExtras.watchlist)
        assertEquals(excluded, savedExtras.yieldExcludedCodes)
        assertFalse(file.toString(Charsets.ISO_8859_1).contains("Synthetic watch"))
        assertFalse(file.toString(Charsets.ISO_8859_1).contains("BRK.B"))
        assertArrayEquals(DvmBackupExporter.stockPayload(listOf(original)), result.previews[0].payload)
        assertArrayEquals(DvmBackupExporter.extrasPayload(benefits, climates, history, watchlist, excluded), result.previews[1].payload)
    }

    @Test fun emptyPortfolioIsAValidCompleteBackupAndRandomnessPreventsReuse() {
        val first = exportEmpty()
        val second = exportEmpty()
        assertFalse(first.contentEquals(second))
        assertFalse(first.copyOfRange(9, 25).contentEquals(second.copyOfRange(9, 25)))
        assertFalse(first.copyOfRange(25, 37).contentEquals(second.copyOfRange(25, 37)))
        val firstBundle = DvmSecureBundleCodec.parseBundle(first, password)
        val secondBundle = DvmSecureBundleCodec.parseBundle(second, password)
        assertNotEquals(firstBundle.generationId, secondBundle.generationId)
        assertEquals(0, firstBundle.previews[0].itemCount)
        assertEquals(0, firstBundle.previews[1].itemCount)
        assertEquals(emptyList<WatchlistStock>(), firstBundle.previews[1].extras.watchlist)
    }

    @Test fun wrongPasswordTamperedHeaderAndCiphertextCannotReturnAnyPart() {
        val file = exportEmpty()
        reject(file, "different".toCharArray())
        for (index in listOf(9, 25, 37, file.lastIndex)) {
            val altered = file.clone()
            altered[index] = (altered[index].toInt() xor 1).toByte()
            reject(altered)
        }
        reject(file.copyOf(file.size - 1))
        reject(file + 0.toByte())
        // Retrying with the correct unchanged file still works (no mutation).
        assertEquals(2, DvmSecureBundleCodec.parse(file, password).size)
    }

    @Test fun badVersionOrIterationAndOversizeAreRejectedBeforeKdf() {
        val file = exportEmpty()
        val wrongVersion = file.clone().also { it[4] = '3'.code.toByte() }
        assertFalse(DvmSecureBundleCodec.isSecureBundle(wrongVersion))
        assertFalse(DvmSecureBundleCodec.hasValidEnvelope(wrongVersion))
        reject(wrongVersion)
        reject(file.copyOf(10))
        for (iterations in listOf(-1, 0, 1, Int.MAX_VALUE)) {
            val altered = file.clone().also { ByteBuffer.wrap(it).putInt(5, iterations) }
            assertFalse(DvmSecureBundleCodec.hasValidEnvelope(altered))
            reject(altered)
        }
        reject(ByteArray(DvmSecureBundleCodec.MAX_FILE_BYTES + 1))
        assertThrows(IllegalArgumentException::class.java) {
            DvmSecureBundleCodec.encodeBody(ByteArray(DvmSecureBundleCodec.MAX_FILE_BYTES), extras, created, id)
        }
    }

    @Test fun passphraseIsExplicitAndNotTrimmed() {
        for (pass in listOf(charArrayOf(), "   ".toCharArray(), CharArray(1025) { 'a' })) {
            assertThrows(IllegalArgumentException::class.java) {
                DvmSecureBundleCodec.export(emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyList(), emptySet(), pass)
            }
        }
        val pass = " secret with spaces ".toCharArray()
        val file = DvmSecureBundleCodec.export(emptyList(), emptyMap(), emptyMap(), emptyMap(), emptyList(), emptySet(), pass)
        reject(file, "secret with spaces".toCharArray())
        assertEquals(2, DvmSecureBundleCodec.parse(file, pass).size)
    }

    @Test fun authenticatedMalformedSectionTagsLengthsAndTrailingDataFail() {
        val frame = framed()
        for (bad in listOf(
            frame.clone().also { it[24] = 2 },
            frame.clone().also { it[31] = 1 },
            frame.clone().also { ByteBuffer.wrap(it).putInt(25, -1) },
            frame.clone().also { ByteBuffer.wrap(it).putInt(25, Int.MAX_VALUE) },
            frame.copyOf(frame.size - 20),
            frame + byteArrayOf(1, 0, 0, 0, 1, 0)
        )) {
            reject(DvmSecureBundleCodec.seal(bad, password))
        }
    }

    @Test fun authenticatedInvalidPayloadMustNotSilentlyDropRowsOrUseLegacyDefaults() {
        for (frame in listOf(
            framed("{}".toByteArray()),
            framed("[{}]".toByteArray()),
            framed("""[{"code":"TEST","name":"Synthetic"}]""".toByteArray()),
            framed("[null]".toByteArray()),
            framed("[] trailing".toByteArray()),
            framed(("[".repeat(1000) + "]".repeat(1000)).toByteArray()),
            framed(byteArrayOf(0xc3.toByte(), 0x28)),
            framed(extras = "{}".toByteArray()),
            framed(extras = """{"format":"diview-portable-data-v1","watchlist":[], "yieldExcludedCodes":[],"shareholderBenefits":{},"stockClimateOverrides":{"7203":"BAD"},"dividendHistoryOverrides":{}}""".toByteArray())
        )) {
            reject(DvmSecureBundleCodec.seal(frame, password))
        }
    }

    @Test fun independentPythonDotNetFixtureUsesUtf8PassphraseAndCanonicalHeader() {
        // Synthetic fixture: Python hashlib PBKDF2 + .NET AES-GCM, fixed salt/nonce solely for test.
        val file = java.util.Base64.getDecoder().decode("RFZNVjIACSfAAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaG3kSNZnEhmqFkikk5Bckmc3rmIhh/6ebKABVuEzaeyhV9Nv6OfU5nGWVVdyXMyXgVu5Ka7F0WrGd5MXjS4PMzRhnWCv1yQ6fw4Z9pRYSEXjzudNxA9+uLu3wk9m197hpyFmvGoy8bho0i25/JmB5gT70JOhPWzs+V7zxMbUuch5t484R1NKBJCOI9D+ekKtnWZS0RSRpnan1ln9U45Ezf4Pdvsh5BPRiqUUhXJ6Tii1ltpXdb+thlBdjvtrncj6xITUGQus1mePlkWLTOBL/H8C+")
        val result = DvmSecureBundleCodec.parseBundle(file, password)
        assertEquals(created, result.createdAt)
        assertEquals(id.toString(), result.generationId)
        assertEquals(listOf(0, 0), result.previews.map { it.itemCount })
    }
    @Test fun authenticatedGenerationMetadataAndLegacyCompatibility() {
        val secure = DvmSecureBundleCodec.seal(framed(), password)
        val result = DvmSecureBundleCodec.parseBundle(secure, password)
        assertEquals(created, result.createdAt)
        assertEquals(id.toString(), result.generationId)
        val legacy = DvmBackupExporter.export(emptyList())
        assertFalse(DvmSecureBundleCodec.isSecureBundle(legacy))
        assertFalse(DvmSecureBundleCodec.hasValidEnvelope(legacy))
        assertEquals(0, DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, legacy).itemCount)
        reject(legacy)
        assertThrows(IllegalArgumentException::class.java) {
            DvmBackupImporter.parse(DvmBackupKind.STOCKS.fileName, secure)
        }
    }
}
