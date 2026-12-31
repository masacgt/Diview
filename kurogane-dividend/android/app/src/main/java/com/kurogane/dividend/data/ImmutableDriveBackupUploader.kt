package com.kurogane.dividend.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Verified identity of one immutable Drive upload, not the encrypted bundle's manifest. */
data class VerifiedDriveBackupGeneration(
    val id: String,
    val fileName: String,
    val createdAt: Instant,
    val sizeBytes: Long,
    val sha256: String,
    val generationId: String,
)

internal fun interface DriveBackupTransport {
    fun execute(method: String, url: String, accessToken: String, body: ByteArray?,
        contentType: String?, maxResponseBytes: Int): ByteArray
}

/** Creates a new binary file; never searches for, replaces, or deletes a prior backup. */
internal class ImmutableDriveBackupUploader(
    private val transport: DriveBackupTransport,
    private val now: () -> Instant = Instant::now,
    private val newGenerationId: () -> UUID = UUID::randomUUID,
) {
    fun upload(accessToken: String, content: ByteArray): VerifiedDriveBackupGeneration {
        require(accessToken.isNotBlank()) { "Google Driveへの認証が必要です" }
        require(content.isNotEmpty() && content.size <= MAX_FILE_BYTES) { "DVMバックアップのサイズが不正です" }
        val createdAt = now()
        val generationId = newGenerationId().toString()
        val fileName = "Diview_Backup_${FILE_TIMESTAMP.format(createdAt)}_${generationId}.dvm"
        val sha256 = digest("SHA-256", content)
        val boundary = "DiviewDvm${generationId.replace("-", "")}"
        val metadata = JSONObject().put("name", fileName)
            .put("mimeType", "application/octet-stream")
            .put("parents", JSONArray().put("root"))
            .toString()
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(Charsets.UTF_8)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        // Allocate the multipart body once; avoid duplicating a large encrypted file.
        val body = ByteArray(prefix.size + content.size + suffix.size).also {
            prefix.copyInto(it)
            content.copyInto(it, prefix.size)
            suffix.copyInto(it, prefix.size + content.size)
        }
        val response = transport.execute("POST", "$UPLOAD_API?uploadType=multipart&fields=id,name,size,sha256Checksum,md5Checksum",
            accessToken, body, "multipart/related; boundary=$boundary", MAX_METADATA_BYTES)
        // A timeout or malformed response can leave an orphan upload. Never recover by
        // guessing a file name, and never overwrite or delete any earlier generation.
        val row = JSONObject(response.toString(Charsets.UTF_8))
        val id = row.optString("id").takeIf { it != "null" && DRIVE_ID.matches(it) }
            ?: error("Google Driveの保存結果を確認できませんでした")
        check(row.optString("name") == fileName) { "Google Driveの保存ファイル名が一致しません" }
        check(row.optString("size").toLongOrNull() == content.size.toLong()) { "Google Driveの保存サイズが一致しません" }
        val md5 = checksum(row, "md5Checksum", 32)
        if (md5 != null) check(md5 == digest("MD5", content)) { "Google Driveの保存データが一致しません" }
        val remoteSha256 = checksum(row, "sha256Checksum", 64)
        if (remoteSha256 != null) {
            check(remoteSha256 == sha256) { "Google Driveの保存データが一致しません" }
        } else {
            // Some binary Drive files omit SHA-256 metadata. Verify the exact newly
            // created ID by reading it once; no name lookup, older generation or retry.
            val downloaded = transport.execute("GET", "$API/${encodePath(id)}?alt=media", accessToken,
                null, null, content.size)
            check(downloaded.size == content.size && digest("SHA-256", downloaded) == sha256) {
                "Google Driveの保存データが一致しません"
            }
        }
        return VerifiedDriveBackupGeneration(id, fileName, createdAt, content.size.toLong(), sha256, generationId)
    }

    private fun checksum(row: JSONObject, key: String, length: Int): String? {
        if (!row.has(key) || row.isNull(key)) return null
        return row.optString(key).lowercase(Locale.ROOT).also {
            check(it.length == length && it.all { c -> c in '0'..'9' || c in 'a'..'f' }) {
                "Google Driveのチェックサムが不正です"
            }
        }
    }

    private fun encodePath(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    companion object {
        internal const val MAX_FILE_BYTES = 50 * 1024 * 1024
        private const val MAX_METADATA_BYTES = 1024 * 1024
        private const val API = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"
        private val DRIVE_ID = Regex("[A-Za-z0-9_-]{1,256}")
        private val FILE_TIMESTAMP = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssSSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
        internal fun digest(algorithm: String, bytes: ByteArray): String = MessageDigest.getInstance(algorithm)
            .digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }
}
