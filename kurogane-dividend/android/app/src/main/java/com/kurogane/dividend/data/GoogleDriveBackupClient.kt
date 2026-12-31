package com.kurogane.dividend.data

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Small Drive v3 REST client. Call from Dispatchers.IO and pass a short-lived OAuth access token. */
object GoogleDriveBackupClient {
    private const val API = "https://www.googleapis.com/drive/v3/files"
    private const val MAX_BYTES = ImmutableDriveBackupUploader.MAX_FILE_BYTES

    /** New backups are always separate immutable files, verified before success. */
    fun uploadGeneration(accessToken: String, content: ByteArray): VerifiedDriveBackupGeneration {
        // Reject cleartext/legacy/truncated inputs before constructing the real transport.
        require(DvmSecureBundleCodec.hasValidEnvelope(content)) { "対応する暗号化バックアップ形式ではありません" }
        return ImmutableDriveBackupUploader(DriveBackupTransport { method, url, token, body, type, maxBytes ->
            execute(method, url, token, body, type, maxBytes, followRedirects = false)
        }).upload(accessToken, content)
    }

    /** Kept only for source compatibility while callers migrate; old files are read-only. */
    @Deprecated("Use uploadGeneration for a verified immutable backup")
    @Suppress("UNUSED_PARAMETER")
    fun upload(accessToken: String, fileName: String, content: ByteArray): Unit =
        error("旧形式の上書き保存は利用できません。新しいバックアップ形式を使用してください")

    fun download(accessToken: String, fileName: String): ByteArray? {
        val fileId = findFile(accessToken, fileName) ?: return null
        return execute(
            "GET", "$API/${encodePath(fileId)}?alt=media", accessToken, null, null, MAX_BYTES
        )
    }

    private fun findFile(accessToken: String, fileName: String): String? {
        val query = "name = '${fileName.replace("'", "\\'")}' and 'root' in parents and trashed = false"
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val response = execute(
            "GET", "$API?q=$encodedQuery&spaces=drive&pageSize=100&orderBy=modifiedTime%20desc&fields=files(id,name,modifiedTime)",
            accessToken, null, null, MAX_BYTES
        )
        val files = JSONObject(response.toString(Charsets.UTF_8)).optJSONArray("files") ?: return null
        return (0 until files.length()).asSequence()
            .mapNotNull { files.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
            .firstOrNull()
    }

    private fun execute(
        method: String,
        url: String,
        accessToken: String,
        body: ByteArray?,
        contentType: String?,
        maxResponseBytes: Int = 1024 * 1024,
        followRedirects: Boolean = true,
    ): ByteArray {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = followRedirects
            connectTimeout = 20_000
            readTimeout = 40_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json, application/octet-stream")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            if (status !in 200..299) {
                connection.errorStream?.close()
                throw IllegalStateException("Google Driveとの通信に失敗しました（HTTP $status）")
            }
            val length = connection.contentLengthLong
            require(length <= maxResponseBytes || length < 0) { "DVMバックアップが大きすぎます" }
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= maxResponseBytes) { "DVMバックアップが大きすぎます" }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun encodePath(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
