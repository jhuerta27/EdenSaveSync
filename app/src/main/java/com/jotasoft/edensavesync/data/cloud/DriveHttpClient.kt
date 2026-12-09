package com.jotasoft.edensavesync.data.cloud

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

internal class RetryableDriveHttpException(message: String) : IllegalStateException(message)

internal data class DriveHttpResponse(
    val code: Int,
    val body: String
)

@Singleton
class DriveHttpClient @Inject constructor() {

    companion object {
        const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
        const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val LARGE_TRANSFER_READ_TIMEOUT_MS = 120_000
        const val STREAM_BUFFER_SIZE = 64 * 1024
    }

    internal fun openConnection(
        url: String,
        method: String,
        token: String? = null,
        contentType: String? = null,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = readTimeoutMs
        requestMethod = method
        if (method == "POST" || method == "PATCH" || method == "PUT") {
            doOutput = true
        }
        if (!token.isNullOrBlank()) {
            setRequestProperty("Authorization", "Bearer $token")
        }
        if (!contentType.isNullOrBlank()) {
            setRequestProperty("Content-Type", contentType)
        }
    }

    internal fun readResponse(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    internal fun executeRequest(
        url: String,
        method: String,
        token: String? = null,
        contentType: String? = null,
        bodyBytes: ByteArray? = null,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): DriveHttpResponse {
        val conn = openConnection(
            url = url,
            method = method,
            token = token,
            contentType = contentType,
            readTimeoutMs = readTimeoutMs
        )
        if (bodyBytes != null) {
            conn.outputStream.use { it.write(bodyBytes) }
        }
        val body = readResponse(conn)
        return DriveHttpResponse(code = conn.responseCode, body = body)
    }

    internal fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")
}
