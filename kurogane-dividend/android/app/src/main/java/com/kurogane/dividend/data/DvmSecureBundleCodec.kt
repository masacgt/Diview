package com.kurogane.dividend.data

import com.kurogane.dividend.model.Holding
import com.kurogane.dividend.model.ShareholderBenefit
import com.kurogane.dividend.model.StockClimate
import com.kurogane.dividend.model.WatchlistStock
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Authenticated exporter-device timestamp/ID, not Drive file metadata. */
data class DvmSecureBundle(
    val previews: List<DvmBackupPreview>,
    val createdAt: Instant,
    val generationId: String
)

/**
 * DVMV2 portable backup. No disk, network, preferences or legacy shared key.
 * Header = ASCII DVMV2, int32 iterations, 16-byte salt, 12-byte nonce (all authenticated).
 * Body = AES-256-GCM ciphertext/tag of int64 UTC epoch millis, UUID (2 int64),
 * tagged STOCKS and DIVIEW_EXTRAS length-prefixed UTF-8 JSON sections, exactly once.
 * All integers big endian. Version 2 fixes PBKDF2-HMAC-SHA256 at 600,000 iterations,
 * 256-bit key and 128-bit tag; changed parameters require a new format version.
 */
object DvmSecureBundleCodec {
    const val MAX_FILE_BYTES = 50 * 1024 * 1024
    private const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val MAX_PASSPHRASE_CHARS = 1024
    private const val HEADER_BYTES = 5 + 4 + SALT_BYTES + NONCE_BYTES
    private const val BODY_OVERHEAD = 8 + 16 + 2 * (1 + 4)
    private const val STOCKS_TAG: Byte = 1
    private const val EXTRAS_TAG: Byte = 2
    private val magic = "DVMV2".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    fun isSecureBundle(bytes: ByteArray): Boolean =
        bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }

    /** Cheap structural check for upload boundaries; NOT authentication. */
    fun hasValidEnvelope(bytes: ByteArray): Boolean =
        bytes.size in (HEADER_BYTES + BODY_OVERHEAD + TAG_BYTES + 2)..MAX_FILE_BYTES &&
            isSecureBundle(bytes) && ByteBuffer.wrap(bytes).getInt(magic.size) == ITERATIONS

    fun export(
        holdings: List<Holding>,
        shareholderBenefits: Map<String, List<ShareholderBenefit>>,
        stockClimateOverrides: Map<String, StockClimate>,
        dividendHistoryOverrides: Map<String, List<DividendHistoryOverride>>,
        watchlist: List<WatchlistStock>,
        yieldExcludedCodes: Set<String>,
        passphrase: CharArray
    ): ByteArray {
        validatePassphrase(passphrase)
        val stocks = DvmBackupExporter.stockPayload(holdings)
        try {
            val extras = DvmBackupExporter.extrasPayload(
                shareholderBenefits, stockClimateOverrides, dividendHistoryOverrides, watchlist, yieldExcludedCodes
            )
            try {
                // Never report a successful export of data our own strict restore cannot parse.
                try {
                    decodeSections(stocks, extras)
                } catch (_: Exception) {
                    throw IllegalArgumentException("保存対象に復元できないデータがあります")
                }
                val payload = encodeBody(stocks, extras, Instant.now(), UUID.randomUUID())
                try {
                    return seal(payload, passphrase)
                } finally {
                    payload.fill(0)
                }
            } finally {
                extras.fill(0)
            }
        } finally {
            stocks.fill(0)
        }
    }

    fun parse(bytes: ByteArray, passphrase: CharArray): List<DvmBackupPreview> =
        parseBundle(bytes, passphrase).previews

    fun parseBundle(bytes: ByteArray, passphrase: CharArray): DvmSecureBundle {
        validatePassphrase(passphrase)
        require(bytes.size in (HEADER_BYTES + BODY_OVERHEAD + TAG_BYTES + 2)..MAX_FILE_BYTES) { "バックアップのサイズが正しくありません" }
        require(isSecureBundle(bytes)) { "対応していないバックアップ形式です" }
        val header = bytes.copyOfRange(0, HEADER_BYTES)
        val input = ByteBuffer.wrap(header)
        input.position(magic.size)
        require(input.int == ITERATIONS) { "対応していない暗号パラメータです" }
        val salt = ByteArray(SALT_BYTES).also { input.get(it) }
        val nonce = ByteArray(NONCE_BYTES).also { input.get(it) }
        val plaintext = try {
            cipher(Cipher.DECRYPT_MODE, passphrase, salt, nonce, header)
                .doFinal(bytes, HEADER_BYTES, bytes.size - HEADER_BYTES)
        } catch (_: java.security.GeneralSecurityException) {
            // Never expose a provider error, password or decrypted fragments.
            throw IllegalArgumentException("パスフレーズが違うか、バックアップが破損しています")
        }
        try {
            return decodeBody(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun validatePassphrase(passphrase: CharArray) {
        require(passphrase.size in 1..MAX_PASSPHRASE_CHARS && passphrase.any { !it.isWhitespace() }) {
            "パスフレーズは1〜1024文字で入力してください"
        }
    }

    private fun cipher(mode: Int, passphrase: CharArray, salt: ByteArray, nonce: ByteArray, header: ByteArray): Cipher {
        val spec = PBEKeySpec(passphrase, salt, ITERATIONS, 256)
        val keyBytes = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        try {
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BYTES * 8, nonce))
                updateAAD(header)
            }
        } finally {
            keyBytes.fill(0)
        }
    }

    // Internal seams permit synthetic malformed authenticated frames in offline tests.
    internal fun seal(payload: ByteArray, passphrase: CharArray): ByteArray {
        validatePassphrase(passphrase)
        require(payload.size <= MAX_FILE_BYTES - HEADER_BYTES - TAG_BYTES) { "バックアップが大きすぎます" }
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES).put(magic).putInt(ITERATIONS).put(salt).put(nonce).array()
        return header + cipher(Cipher.ENCRYPT_MODE, passphrase, salt, nonce, header).doFinal(payload)
    }

    internal fun encodeBody(stocks: ByteArray, extras: ByteArray, createdAt: Instant, id: UUID): ByteArray {
        val length = BODY_OVERHEAD.toLong() + stocks.size + extras.size
        require(stocks.isNotEmpty() && extras.isNotEmpty() && length <= MAX_FILE_BYTES - HEADER_BYTES - TAG_BYTES) {
            "バックアップのサイズが正しくありません"
        }
        return ByteBuffer.allocate(length.toInt())
            .putLong(createdAt.toEpochMilli()).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
            .put(STOCKS_TAG).putInt(stocks.size).put(stocks)
            .put(EXTRAS_TAG).putInt(extras.size).put(extras).array()
    }

    private fun decodeBody(plaintext: ByteArray): DvmSecureBundle {
        try {
            val input = ByteBuffer.wrap(plaintext)
            require(input.remaining() >= BODY_OVERHEAD + 2)
            val createdAt = Instant.ofEpochMilli(input.long)
            val id = UUID(input.long, input.long)
            fun section(tag: Byte): ByteArray {
                require(input.remaining() >= 5 && input.get() == tag)
                val length = input.int
                require(length > 0 && length <= input.remaining())
                return ByteArray(length).also { input.get(it) }
            }
            val stocks = section(STOCKS_TAG)
            try {
                val extras = section(EXTRAS_TAG)
                try {
                    require(!input.hasRemaining())
                    val previews = decodeSections(stocks, extras)
                    // Ownership of plaintext section arrays passes to existing preview/restore path.
                    return DvmSecureBundle(previews, createdAt, id.toString())
                } catch (failure: Exception) {
                    extras.fill(0)
                    throw failure
                }
            } catch (failure: Exception) {
                stocks.fill(0)
                throw failure
            }
        } catch (_: Exception) {
            // A valid GCM tag is necessary but not sufficient: validate both sections.
            throw IllegalArgumentException("バックアップの中身が正しくありません")
        }
    }

    private fun strictJson(bytes: ByteArray): Any {
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        // JSONTokener is recursive on Android; cap depth before parsing authenticated input.
        var depth = 0
        var quoted = false
        var escaped = false
        text.forEach { ch ->
            if (quoted) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> quoted = false
                    ch.code < 0x20 -> throw IllegalArgumentException()
                }
            } else {
                when (ch) {
                    '"' -> quoted = true
                    '{', '[' -> require(++depth <= 32)
                    '}', ']' -> require(--depth >= 0)
                    // Android accepts nonstandard single-quoted strings/comments; V2 never emits them.
                    '\'', '/' -> throw IllegalArgumentException()
                }
            }
        }
        require(depth == 0 && !quoted && !escaped)
        val tokener = JSONTokener(text)
        val result = tokener.nextValue()
        require(tokener.nextClean() == '\u0000')
        return result
    }

    private fun decodeSections(stocks: ByteArray, extras: ByteArray): List<DvmBackupPreview> {
        val stockJson = strictJson(stocks) as? JSONArray ?: throw IllegalArgumentException()
        val extraJson = strictJson(extras) as? JSONObject ?: throw IllegalArgumentException()
        require(extraJson.optString("format") == "diview-portable-data-v1")
        listOf("shareholderBenefits", "stockClimateOverrides", "dividendHistoryOverrides").forEach {
            require(extraJson.optJSONObject(it) != null)
        }
        listOf("watchlist", "yieldExcludedCodes").forEach { require(extraJson.optJSONArray(it) != null) }
        for (index in 0 until stockJson.length()) {
            val row = stockJson.getJSONObject(index)
            listOf("code", "corporateCode", "name", "corporateName", "country", "category", "market", "sector",
                "currency", "numOfStocksHeld", "acquisitionUnitPrice", "numOfStocksHeldNisaNew",
                "acquisitionUnitPriceNisaNew", "numOfHaitou", "nenriForSyutoku", "priceOfStock",
                "yield", "yieldRimawari", "monthOfHaitou", "portfolioId").forEach {
                require(row.opt(it) is String)
            }
            require(row.opt("isUSD") is Boolean && row.opt("id") is Number)
            require(row.getString("code") == row.getString("corporateCode"))
            require(row.getString("name") == row.getString("corporateName"))
            listOf("numOfStocksHeld", "acquisitionUnitPrice", "numOfStocksHeldNisaNew",
                "acquisitionUnitPriceNisaNew", "priceOfStock").forEach {
                require(row.getString(it).toDoubleOrNull()?.isFinite() == true)
            }
        }
        val watchlist = extraJson.getJSONArray("watchlist")
        for (index in 0 until watchlist.length()) {
            val row = watchlist.getJSONObject(index)
            listOf("code", "name", "market", "sector", "category", "currency", "dailyChange",
                "payoutTiming", "desc").forEach { require(row.opt(it) is String) }
            listOf("price", "dps", "currentYield", "targetYield", "targetPrice", "defaultShares").forEach {
                require(row.opt(it) is Number)
            }
            listOf("isPositive", "alertEnabled", "isNoDividendConfirmed").forEach { require(row.opt(it) is Boolean) }
            require(row.optJSONArray("payoutMonths") != null && row.has("badge"))
            require(row.isNull("badge") || row.opt("badge") is String)
            require(!row.has("usdJpyRate") || row.opt("usdJpyRate") is Number)
        }
        val stockPreview = DvmBackupImporter.parsePayload(DvmBackupKind.STOCKS.fileName, stocks)
        val extrasPreview = DvmBackupImporter.parsePayload(DvmBackupKind.DIVIEW_EXTRAS.fileName, extras)
        require(stockPreview.stocks.size == stockJson.length())
        require(extrasPreview.extras.watchlist?.size == extraJson.getJSONArray("watchlist").length())
        require(extrasPreview.extras.yieldExcludedCodes.size == extraJson.getJSONArray("yieldExcludedCodes").length())
        // V1 tolerates non-objects and absent fields; V2 was generated here and must not lose rows.
        val parsed = extrasPreview.extras
        require(parsed.stockClimateOverrides.size == extraJson.getJSONObject("stockClimateOverrides").length())
        fun rows(objectName: String, parsedCounts: Collection<Int>) {
            val obj = extraJson.getJSONObject(objectName)
            var count = 0
            obj.keys().forEach { key -> count += obj.getJSONArray(key).length() }
            require(count == parsedCounts.sum())
        }
        rows("shareholderBenefits", parsed.shareholderBenefits.values.map { it.size })
        rows("dividendHistoryOverrides", parsed.dividendHistoryOverrides.values.map { it.size })
        return listOf(stockPreview, extrasPreview)
    }
}
