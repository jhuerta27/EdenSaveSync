package com.jotasoft.edensavesync.data.cloud

import android.net.Uri
import android.util.Base64
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleDriveSyncClient @Inject constructor(private val prefs: AppPreferences) {

    companion object {
        private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        private const val OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val OAUTH_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val SYNC_FOLDER_NAME = "EdenSaveSync"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val LIST_PAGE_SIZE = 1000
        private const val TRANSIENT_RETRY_DELAY_MS = 2_000L
        const val MAX_DUPLICATES_TRASHED_PER_PASS = 100
        private const val TRASH_CONCURRENCY = 4
    }

    private class RetryableDriveHttpException(message: String) : IllegalStateException(message)

    private val tokenLock = Any()

    @Volatile
    private var pendingOAuthCallback: CompletableDeferred<Uri>? = null

    fun onOAuthRedirect(uri: Uri): Boolean {
        if (uri.scheme != AppPreferences.OAUTH_REDIRECT_SCHEME) return false
        return pendingOAuthCallback?.complete(uri) ?: false
    }

    suspend fun runCustomSchemeOAuthFlow(
        onOpenBrowserUrl: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clientId = AppPreferences.DEFAULT_GOOGLE_CLIENT_ID
            val redirectUri = AppPreferences.OAUTH_REDIRECT_URI
            require(clientId.isNotBlank()) { "Client ID de Google OAuth no configurado." }

            val codeVerifier = generateCodeVerifier()
            val codeChallenge = generateCodeChallenge(codeVerifier)
            val state = generateCodeVerifier().take(32)

            pendingOAuthCallback?.cancel()
            val callbackDeferred = CompletableDeferred<Uri>()
            pendingOAuthCallback = callbackDeferred

            val authUrl = buildString {
                append(OAUTH_AUTH_URL)
                append("?client_id=").append(urlEncode(clientId))
                append("&redirect_uri=").append(urlEncode(redirectUri))
                append("&response_type=code")
                append("&scope=").append(urlEncode(DRIVE_SCOPE))
                append("&access_type=offline")
                append("&prompt=consent")
                append("&code_challenge=").append(urlEncode(codeChallenge))
                append("&code_challenge_method=S256")
                append("&state=").append(urlEncode(state))
            }

            try {
                onOpenBrowserUrl(authUrl)

                val callbackUri = withTimeout(180_000L) { callbackDeferred.await() }

                if (callbackUri.getQueryParameter("state") != state) {
                    throw IllegalStateException("Estado OAuth inválido. Inténtalo de nuevo.")
                }

                val error = callbackUri.getQueryParameter("error")
                if (!error.isNullOrBlank()) {
                    throw IllegalStateException("Autorización fallida: $error")
                }

                val code = callbackUri.getQueryParameter("code")
                if (code.isNullOrBlank()) {
                    throw IllegalStateException("Autorización fallida: sin código")
                }

                var lastError: Throwable? = null
                for (attempt in 1..15) {
                    val res = runCatching {
                        exchangeCodeForTokens(
                            code = code,
                            clientId = clientId,
                            clientSecret = "",
                            redirectUri = redirectUri,
                            codeVerifier = codeVerifier
                        )
                    }
                    if (res.isSuccess) {
                        lastError = null
                        break
                    }
                    val err = res.exceptionOrNull()
                    lastError = err
                    if (err is IOException) delay(500L) else break
                }
                if (lastError != null) throw lastError
            } finally {
                if (pendingOAuthCallback === callbackDeferred) {
                    pendingOAuthCallback = null
                }
            }
        }
    }

    private fun exchangeCodeForTokens(
        code: String,
        clientId: String,
        clientSecret: String,
        redirectUri: String,
        codeVerifier: String
    ) {
        val bodyParams = mutableListOf(
            "code=${urlEncode(code)}",
            "client_id=${urlEncode(clientId)}",
            "redirect_uri=${urlEncode(redirectUri)}",
            "grant_type=authorization_code",
            "code_verifier=${urlEncode(codeVerifier)}"
        )
        if (clientSecret.isNotBlank()) {
            bodyParams.add("client_secret=${urlEncode(clientSecret)}")
        }

        val conn = openConnection(
            url = OAUTH_TOKEN_URL,
            method = "POST",
            contentType = "application/x-www-form-urlencoded"
        )
        conn.outputStream.use { it.write(bodyParams.joinToString("&").toByteArray(Charsets.UTF_8)) }
        val responseText = readResponse(conn)
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Error al obtener token OAuth (${conn.responseCode}): $responseText")
        }

        prefs.googleClientId = clientId
        prefs.googleClientSecret = clientSecret
        saveOAuthTokensFromResponse(responseText)
    }

    private fun getValidAccessToken(forceRefresh: Boolean = false): String = synchronized(tokenLock) {
        val now = System.currentTimeMillis()
        val currentToken = prefs.googleAccessToken
        val expiry = prefs.googleTokenExpiryMs
        val refreshToken = prefs.googleRefreshToken
        val clientId = prefs.googleClientId

        if (!forceRefresh && currentToken.isNotBlank()) {
            if (!canAutoRefresh() || (expiry > 0L && now < expiry - 60_000L)) {
                return currentToken
            }
        }

        if (!canAutoRefresh()) {
            if (!forceRefresh && currentToken.isNotBlank()) return currentToken
            throw IllegalStateException(
                "El Access Token temporal (1 hora) ha caducado. Configura Login OAuth con Client ID + Refresh Token para que sea permanente."
            )
        }

        val params = mutableListOf(
            "client_id=${urlEncode(clientId)}",
            "refresh_token=${urlEncode(refreshToken)}",
            "grant_type=refresh_token"
        )
        if (prefs.googleClientSecret.isNotBlank()) {
            params.add("client_secret=${urlEncode(prefs.googleClientSecret)}")
        }

        val conn = openConnection(
            url = OAUTH_TOKEN_URL,
            method = "POST",
            contentType = "application/x-www-form-urlencoded"
        )
        conn.outputStream.use { it.write(params.joinToString("&").toByteArray(Charsets.UTF_8)) }
        val resp = readResponse(conn)
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("No se pudo renovar el token de Google Drive (${conn.responseCode}): $resp")
        }

        saveOAuthTokensFromResponse(resp)
    }

    private fun saveOAuthTokensFromResponse(responseText: String): String {
        val json = JSONObject(responseText)
        val newAccessToken = json.getString("access_token")
        val newRefreshToken = json.optString("refresh_token", "")
        val expiresIn = json.optLong("expires_in", 3500L)

        prefs.googleAccessToken = newAccessToken
        if (newRefreshToken.isNotBlank()) {
            prefs.googleRefreshToken = newRefreshToken
        }
        prefs.googleTokenExpiryMs = System.currentTimeMillis() + (expiresIn * 1000L)
        return newAccessToken
    }

    private fun canAutoRefresh(): Boolean =
        prefs.googleRefreshToken.isNotBlank() && prefs.googleClientId.isNotBlank()

    suspend fun ensureSyncFolderId(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        if (!forceRefresh && prefs.driveFolderId.isNotBlank()) {
            return@withContext prefs.driveFolderId
        }

        var token = getValidAccessToken(forceRefresh = false)
        val query = "mimeType = 'application/vnd.google-apps.folder' and name = '$SYNC_FOLDER_NAME' and trashed = false"
        val searchUrl = "$DRIVE_FILES_URL?q=${urlEncode(query)}&fields=files(id,name)&orderBy=createdTime&spaces=drive"
        var searchConn = openConnection(url = searchUrl, method = "GET", token = token)
        var searchResp = readResponse(searchConn)

        if (searchConn.responseCode == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            searchConn = openConnection(url = searchUrl, method = "GET", token = token)
            searchResp = readResponse(searchConn)
        }

        if (DriveListingHelper.isRetryableHttpCode(searchConn.responseCode)) {
            throw RetryableDriveHttpException(
                "Error temporal buscando carpeta en Google Drive (${searchConn.responseCode}): $searchResp"
            )
        }

        val existingFolderId = DriveListingHelper.parseFolderSearchResponse(
            responseCode = searchConn.responseCode,
            responseBody = searchResp
        )
        if (existingFolderId != null) {
            prefs.driveFolderId = existingFolderId
            return@withContext existingFolderId
        }

        val metadata = JSONObject().apply {
            put("name", SYNC_FOLDER_NAME)
            put("mimeType", "application/vnd.google-apps.folder")
        }
        val createConn = openConnection(
            url = DRIVE_FILES_URL,
            method = "POST",
            token = token,
            contentType = "application/json; charset=UTF-8"
        )
        createConn.outputStream.use { it.write(metadata.toString().toByteArray(Charsets.UTF_8)) }
        val createResp = readResponse(createConn)
        if (createConn.responseCode !in 200..299) {
            throw IllegalStateException("Error creando carpeta en Google Drive (${createConn.responseCode}): $createResp")
        }
        val folderId = JSONObject(createResp).getString("id")
        prefs.driveFolderId = folderId
        folderId
    }

    suspend fun listRemoteSaves(): List<RemoteSaveGame> =
        listRemoteSavesWithDuplicates().saves

    suspend fun listRemoteSavesWithDuplicates(): RemoteSavesListing = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            try {
                return@withContext fetchRemoteSavesWithDuplicatesOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) delay(TRANSIENT_RETRY_DELAY_MS)
            } catch (e: RetryableDriveHttpException) {
                lastError = e
                if (attempt == 0) delay(TRANSIENT_RETRY_DELAY_MS)
            }
        }
        throw lastError ?: IllegalStateException("Error consultando Google Drive")
    }

    private suspend fun fetchRemoteSavesWithDuplicatesOnce(): RemoteSavesListing {
        var token = getValidAccessToken()
        var folderId = ensureSyncFolderId()
        var refreshedFolder = false

        fun buildListUrl(targetFolderId: String, pageToken: String?): String {
            val query = "'$targetFolderId' in parents and trashed = false"
            val fields = "nextPageToken,files(id,name,size,modifiedTime,appProperties)"
            val base = "$DRIVE_FILES_URL?q=${urlEncode(query)}&fields=${urlEncode(fields)}&pageSize=$LIST_PAGE_SIZE"
            return if (pageToken.isNullOrBlank()) base else "$base&pageToken=${urlEncode(pageToken)}"
        }

        while (true) {
            var restartFromRefreshedFolder = false
            val allCandidates = DriveListingHelper.collectPaginatedPages { pageToken ->
                var conn = openConnection(url = buildListUrl(folderId, pageToken), method = "GET", token = token)
                var resp = readResponse(conn)
                if (conn.responseCode == 401 && canAutoRefresh()) {
                    token = getValidAccessToken(forceRefresh = true)
                    conn = openConnection(url = buildListUrl(folderId, pageToken), method = "GET", token = token)
                    resp = readResponse(conn)
                }
                if (conn.responseCode == 404 && !refreshedFolder) {
                    refreshedFolder = true
                    folderId = ensureSyncFolderId(forceRefresh = true)
                    restartFromRefreshedFolder = true
                    return@collectPaginatedPages DrivePageResult(items = emptyList(), nextPageToken = null)
                }
                if (DriveListingHelper.isRetryableHttpCode(conn.responseCode)) {
                    throw RetryableDriveHttpException("Error temporal consultando Google Drive (${conn.responseCode}): $resp")
                }
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("Error consultando Google Drive (${conn.responseCode}): $resp")
                }
                DriveListingHelper.parseListingPage(resp)
            }
            if (restartFromRefreshedFolder) continue
            return DriveListingHelper.selectLatestAndDuplicates(allCandidates)
        }
    }

    suspend fun trashRemoteFiles(
        fileIds: List<String>,
        maxCount: Int = MAX_DUPLICATES_TRASHED_PER_PASS
    ): Int = withContext(Dispatchers.IO) {
        val targets = fileIds
            .asSequence()
            .filter { it.isNotBlank() }
            .distinct()
            .take(maxCount.coerceAtLeast(0))
            .toList()
        if (targets.isEmpty()) return@withContext 0

        var trashedCount = 0
        for (chunk in targets.chunked(TRASH_CONCURRENCY)) {
            val shouldStopEarly = AtomicBoolean(false)
            val results = coroutineScope {
                chunk.map { fileId ->
                    async {
                        try {
                            trashSingleFile(fileId)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            shouldStopEarly.set(true)
                            false
                        } catch (_: RetryableDriveHttpException) {
                            shouldStopEarly.set(true)
                            false
                        } catch (_: Exception) {
                            false
                        }
                    }
                }.awaitAll()
            }
            trashedCount += results.count { it }
            if (shouldStopEarly.get()) break
        }
        trashedCount
    }

    private fun trashSingleFile(fileId: String): Boolean {
        val payload = "{\"trashed\":true}".toByteArray(Charsets.UTF_8)
        val url = "$DRIVE_FILES_URL/$fileId"

        fun execute(token: String): Pair<Int, String> {
            val conn = openConnection(
                url = url,
                method = "PATCH",
                token = token,
                contentType = "application/json; charset=UTF-8"
            )
            conn.outputStream.use { it.write(payload) }
            val resp = readResponse(conn)
            return conn.responseCode to resp
        }

        var token = getValidAccessToken()
        var (code, resp) = execute(token)
        if (code == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            val retried = execute(token)
            code = retried.first
            resp = retried.second
        }
        if (DriveListingHelper.isRetryableHttpCode(code)) {
            throw RetryableDriveHttpException("Error temporal moviendo duplicado a papelera ($code): $resp")
        }
        return code in 200..299 || code == 404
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
        var token = getValidAccessToken()
        val folderId = if (existingDriveFileId.isNullOrBlank()) ensureSyncFolderId() else ""
        val titleId = localSave.titleId.uppercase()
        val nowMs = System.currentTimeMillis()

        val appProps = JSONObject().apply {
            put("titleId", titleId)
            put("gameName", gameName.take(80))
            put("lastModifiedMs", localSave.lastModifiedMs.toString())
            put("totalSizeBytes", localSave.totalSizeBytes.toString())
            put("fileCount", localSave.fileCount.toString())
            put("contentHash", localSave.contentHash)
            put("sourceDeviceName", deviceName.take(50))
            put("uploadedAtMs", nowMs.toString())
        }

        val metadata = JSONObject().apply {
            put("name", "$titleId.zip")
            put("mimeType", "application/zip")
            put("appProperties", appProps)
            if (existingDriveFileId.isNullOrBlank()) {
                put("parents", JSONArray().put(folderId))
            }
        }

        val boundary = "EdenSyncBoundary_$nowMs"
        val targetUrl = if (existingDriveFileId.isNullOrBlank()) {
            "$DRIVE_UPLOAD_URL?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        } else {
            "$DRIVE_UPLOAD_URL/$existingDriveFileId?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        }

        fun executeUpload(authToken: String): Pair<Int, String> {
            val conn = openConnection(
                url = targetUrl,
                method = if (existingDriveFileId.isNullOrBlank()) "POST" else "PATCH",
                token = authToken,
                contentType = "multipart/related; boundary=$boundary"
            )

            BufferedOutputStream(conn.outputStream).use { out ->
                val metaPart = buildString {
                    append("--").append(boundary).append("\r\n")
                    append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                    append(metadata.toString()).append("\r\n")
                    append("--").append(boundary).append("\r\n")
                    append("Content-Type: application/zip\r\n\r\n")
                }
                out.write(metaPart.toByteArray(Charsets.UTF_8))

                BufferedInputStream(FileInputStream(zipFile)).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                }

                out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            val resp = readResponse(conn)
            return conn.responseCode to resp
        }

        var (code, resp) = executeUpload(token)
        if (code == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            val retried = executeUpload(token)
            code = retried.first
            resp = retried.second
        }
        if (code !in 200..299) {
            throw IllegalStateException("Error subiendo partida a Google Drive ($code): $resp")
        }

        val createdId = JSONObject(resp).optString("id", existingDriveFileId.orEmpty())
        RemoteSaveGame(
            titleId = titleId,
            gameName = gameName,
            driveFileId = createdId,
            lastModifiedMs = localSave.lastModifiedMs,
            totalSizeBytes = localSave.totalSizeBytes,
            fileCount = localSave.fileCount,
            contentHash = localSave.contentHash,
            sourceDeviceName = deviceName,
            uploadedAtMs = nowMs
        )
    }

    suspend fun downloadSaveZip(driveFileId: String, targetZipFile: File) = withContext(Dispatchers.IO) {
        var token = getValidAccessToken()
        val downloadUrl = "$DRIVE_FILES_URL/$driveFileId?alt=media"
        var conn = openConnection(url = downloadUrl, method = "GET", token = token)
        if (conn.responseCode == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            conn = openConnection(url = downloadUrl, method = "GET", token = token)
        }

        if (conn.responseCode !in 200..299) {
            val err = readResponse(conn)
            throw IllegalStateException("Error descargando de Google Drive (${conn.responseCode}): $err")
        }

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        BufferedInputStream(conn.inputStream).use { input ->
            BufferedOutputStream(FileOutputStream(targetZipFile)).use { out ->
                val buffer = ByteArray(16 * 1024)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        }
    }

    private fun openConnection(
        url: String,
        method: String,
        token: String? = null,
        contentType: String? = null
    ): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = CONNECT_TIMEOUT_MS
        readTimeout = READ_TIMEOUT_MS
        requestMethod = method
        if (method == "POST" || method == "PATCH") {
            doOutput = true
        }
        if (!token.isNullOrBlank()) {
            setRequestProperty("Authorization", "Bearer $token")
        }
        if (!contentType.isNullOrBlank()) {
            setRequestProperty("Content-Type", contentType)
        }
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}
