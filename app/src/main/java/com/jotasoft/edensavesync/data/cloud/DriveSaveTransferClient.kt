package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DriveSaveTransferClient @Inject constructor(
    private val authManager: DriveAuthManager,
    private val httpClient: DriveHttpClient,
    private val folderManager: DriveFolderManager
) {

    companion object {
        internal const val MULTIPART_MAX_BYTES = 5L * 1024L * 1024L
        private const val UPLOAD_FIELDS = "id,name,size,modifiedTime,appProperties"
    }

    suspend fun uploadSaveZip(
        localSave: LocalSaveGame,
        gameName: String,
        deviceName: String,
        zipFile: File,
        existingDriveFileId: String?
    ): RemoteSaveGame = withContext(Dispatchers.IO) {
        require(zipFile.exists() && zipFile.length() > 22L && localSave.fileCount > 0) {
            "No se puede subir una partida vacía sin archivos para ${localSave.titleId}"
        }
        val folderId =
            if (existingDriveFileId.isNullOrBlank()) folderManager.ensureConsoleFolderId(localSave.console) else ""
        val titleId = localSave.titleId.uppercase()
        val nowMs = System.currentTimeMillis()
        val metadata = buildUploadMetadata(
            localSave = localSave,
            titleId = titleId,
            gameName = gameName,
            deviceName = deviceName,
            nowMs = nowMs,
            folderId = folderId,
            existingDriveFileId = existingDriveFileId
        )

        val method = if (existingDriveFileId.isNullOrBlank()) "POST" else "PATCH"
        val useResumable = zipFile.length() > MULTIPART_MAX_BYTES
        val uploadBaseUrl = if (existingDriveFileId.isNullOrBlank()) {
            DriveHttpClient.DRIVE_UPLOAD_URL
        } else {
            "${DriveHttpClient.DRIVE_UPLOAD_URL}/$existingDriveFileId"
        }

        val response = authManager.executeWithTokenRefresh { authToken ->
            if (useResumable) {
                executeResumableUpload(
                    url = "$uploadBaseUrl?uploadType=resumable&fields=$UPLOAD_FIELDS",
                    method = method,
                    authToken = authToken,
                    metadata = metadata,
                    zipFile = zipFile
                )
            } else {
                executeMultipartUpload(
                    url = "$uploadBaseUrl?uploadType=multipart&fields=$UPLOAD_FIELDS",
                    method = method,
                    authToken = authToken,
                    metadata = metadata,
                    zipFile = zipFile,
                    boundary = "EdenSyncBoundary_$nowMs"
                )
            }
        }

        if (response.code !in 200..299) {
            throw IllegalStateException("Error subiendo partida a Google Drive (${response.code}): ${response.body}")
        }

        val createdId = JSONObject(response.body).optString("id", existingDriveFileId.orEmpty())
        RemoteSaveGame(
            titleId = titleId,
            gameName = gameName,
            driveFileId = createdId,
            lastModifiedMs = localSave.lastModifiedMs,
            totalSizeBytes = localSave.totalSizeBytes,
            fileCount = localSave.fileCount,
            contentHash = localSave.contentHash,
            sourceDeviceName = deviceName,
            uploadedAtMs = nowMs,
            console = localSave.console,
            containedTitleIds = localSave.containedTitleIds
        )
    }

    suspend fun downloadSaveZip(driveFileId: String, targetZipFile: File) = withContext(Dispatchers.IO) {
        var token = authManager.getValidAccessToken()
        val downloadUrl = "${DriveHttpClient.DRIVE_FILES_URL}/$driveFileId?alt=media"
        var conn = httpClient.openConnection(
            url = downloadUrl,
            method = "GET",
            token = token,
            readTimeoutMs = DriveHttpClient.LARGE_TRANSFER_READ_TIMEOUT_MS
        )
        if (conn.responseCode == 401 && authManager.canAutoRefresh()) {
            token = authManager.getValidAccessToken(forceRefresh = true)
            conn = httpClient.openConnection(
                url = downloadUrl,
                method = "GET",
                token = token,
                readTimeoutMs = DriveHttpClient.LARGE_TRANSFER_READ_TIMEOUT_MS
            )
        }

        if (conn.responseCode !in 200..299) {
            val err = httpClient.readResponse(conn)
            throw IllegalStateException("Error descargando de Google Drive (${conn.responseCode}): $err")
        }

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        BufferedInputStream(conn.inputStream).use { input ->
            BufferedOutputStream(FileOutputStream(targetZipFile)).use { out ->
                copyStream(input, out)
                out.flush()
            }
        }
    }

    private fun buildUploadMetadata(
        localSave: LocalSaveGame,
        titleId: String,
        gameName: String,
        deviceName: String,
        nowMs: Long,
        folderId: String,
        existingDriveFileId: String?
    ): JSONObject {
        val appProps = JSONObject().apply {
            put("titleId", titleId)
            put("console", localSave.console.storageKey)
            put("gameName", gameName.take(80))
            put("lastModifiedMs", localSave.lastModifiedMs.toString())
            put("totalSizeBytes", localSave.totalSizeBytes.toString())
            put("fileCount", localSave.fileCount.toString())
            put("contentHash", localSave.contentHash)
            put("sourceDeviceName", deviceName.take(50))
            put("uploadedAtMs", nowMs.toString())
            if (localSave.containedTitleIds.isNotEmpty()) {
                val serialized = buildString {
                    for (serial in localSave.containedTitleIds) {
                        val candidate = if (isEmpty()) serial else "$this,$serial"
                        if (candidate.length > 96) break
                        if (isNotEmpty()) append(',')
                        append(serial)
                    }
                }
                if (serialized.isNotEmpty()) {
                    put("containedTitleIds", serialized)
                }
            }
        }

        return JSONObject().apply {
            put("name", "$titleId.zip")
            put("mimeType", "application/zip")
            put("appProperties", appProps)
            if (existingDriveFileId.isNullOrBlank()) {
                put("parents", JSONArray().put(folderId))
            }
        }
    }

    private fun executeMultipartUpload(
        url: String,
        method: String,
        authToken: String,
        metadata: JSONObject,
        zipFile: File,
        boundary: String
    ): DriveHttpResponse {
        val metaPartBytes = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadata.toString()).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/zip\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val endPartBytes = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val totalLength = metaPartBytes.size.toLong() + zipFile.length() + endPartBytes.size.toLong()

        val conn = httpClient.openConnection(
            url = url,
            method = method,
            token = authToken,
            contentType = "multipart/related; boundary=$boundary",
            readTimeoutMs = DriveHttpClient.LARGE_TRANSFER_READ_TIMEOUT_MS
        ).apply {
            setFixedLengthStreamingMode(totalLength)
        }

        BufferedOutputStream(conn.outputStream).use { out ->
            out.write(metaPartBytes)
            BufferedInputStream(FileInputStream(zipFile)).use { input ->
                copyStream(input, out)
            }
            out.write(endPartBytes)
            out.flush()
        }

        val resp = httpClient.readResponse(conn)
        return DriveHttpResponse(code = conn.responseCode, body = resp)
    }

    private fun executeResumableUpload(
        url: String,
        method: String,
        authToken: String,
        metadata: JSONObject,
        zipFile: File
    ): DriveHttpResponse {
        val metadataBytes = metadata.toString().toByteArray(Charsets.UTF_8)
        val initConn = httpClient.openConnection(
            url = url,
            method = method,
            token = authToken,
            contentType = "application/json; charset=UTF-8"
        ).apply {
            setRequestProperty("X-Upload-Content-Type", "application/zip")
            setRequestProperty("X-Upload-Content-Length", zipFile.length().toString())
            setFixedLengthStreamingMode(metadataBytes.size.toLong())
        }
        initConn.outputStream.use { it.write(metadataBytes) }
        val initResp = httpClient.readResponse(initConn)
        val initCode = initConn.responseCode
        if (initCode !in 200..299) {
            return DriveHttpResponse(code = initCode, body = initResp)
        }
        val sessionUri = initConn.getHeaderField("Location")
            ?: initConn.getHeaderField("location")
            ?: throw IllegalStateException("Google Drive no devolvió la URL de sesión resumible.")

        val putConn = httpClient.openConnection(
            url = sessionUri,
            method = "PUT",
            token = authToken,
            contentType = "application/zip",
            readTimeoutMs = DriveHttpClient.LARGE_TRANSFER_READ_TIMEOUT_MS
        ).apply {
            setFixedLengthStreamingMode(zipFile.length())
        }
        BufferedOutputStream(putConn.outputStream).use { out ->
            BufferedInputStream(FileInputStream(zipFile)).use { input ->
                copyStream(input, out)
            }
            out.flush()
        }
        val putResp = httpClient.readResponse(putConn)
        return DriveHttpResponse(code = putConn.responseCode, body = putResp)
    }

    private fun copyStream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(DriveHttpClient.STREAM_BUFFER_SIZE)
        var read: Int
        while (input.read(buffer).also { read = it } != -1) {
            output.write(buffer, 0, read)
        }
    }
}
