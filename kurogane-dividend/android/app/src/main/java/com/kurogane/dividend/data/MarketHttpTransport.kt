package com.kurogane.dividend.data

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** HTTP-only boundary; request scheduling, caching policy and payload validation stay above it. */
internal class MarketHttpTransport(
    private val baseUrl: String,
    private val connectionFactory: (URL) -> HttpURLConnection,
    private val requests: MarketRequestSharing
) {
    fun getJson(path: String, bypassHttpCache: Boolean = false): JSONObject {
        validateBaseUrl()
        val key = "${baseUrl.trimEnd('/')}$path|bypass=$bypassHttpCache"
        // Parse separately for each caller; JSONObject is mutable.
        return JSONObject(requests.read(key) { readJsonBody(path, bypassHttpCache) })
    }

    fun postJson(path: String, body: JSONObject): JSONObject {
        validateBaseUrl()
        val payload = body.toString()
        // Only this POST is a read-only market lookup. Never coalesce writes
        // such as feedback. Preserve the exact session, generation pin and
        // code order, share only overlapping requests, and parse per caller.
        val response = if (path == "/api/v1/notification-prices") {
            val key = "POST|${baseUrl.trimEnd('/')}$path|$payload"
            requests.read(key) { postJsonBody(path, payload) }
        } else {
            postJsonBody(path, payload)
        }
        return JSONObject(response)
    }

    private fun postJsonBody(path: String, payload: String): String {
        val connection = connectionFactory(URL(baseUrl.trimEnd('/') + path))
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            val bytes = payload.toByteArray(Charsets.UTF_8)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.doOutput = true
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val retryAfterSeconds = connection.getHeaderField("Retry-After")
                    ?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                throw MarketHttpException(status, retryAfterSeconds)
            }
            val response = connection.inputStream.use { it.readBoundedBytes(8 * 1024 * 1024).toString(Charsets.UTF_8) }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun readJsonBody(path: String, bypassHttpCache: Boolean): String {
        val connection = connectionFactory(URL(baseUrl.trimEnd('/') + path))
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            if (bypassHttpCache) {
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store")
                connection.setRequestProperty("Pragma", "no-cache")
            }
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) throw MarketHttpException(status)
            val body = connection.inputStream.use { it.readBoundedBytes(8 * 1024 * 1024).toString(Charsets.UTF_8) }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun validateBaseUrl() {
        val base = URI(baseUrl)
        require(base.scheme == "https" && !base.host.isNullOrBlank() && base.userInfo == null && base.query == null && base.fragment == null) { "Cloudflare API URLは認証情報を含まないHTTPSで設定してください" }
    }
}

class MarketHttpException(
    val status: Int,
    val retryAfterSeconds: Long? = null
) : IOException("Cloudflare API HTTP $status")
