package com.jotasoft.edensavesync.data.cloud

import android.net.Uri
import android.util.Base64
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        private const val LARGE_TRANSFER_READ_TIMEOUT_MS = 120_000
        internal const val MULTIPART_MAX_BYTES = 5L * 1024L * 1024L
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val LIST_PAGE_SIZE = 1000
        private const val TRANSIENT_RETRY_DELAY_MS = 2_000L
        const val MAX_DUPLICATES_TRASHED_PER_PASS = 100
        private const val TRASH_CONCURRENCY = 4
        private const val MIGRATION_CONCURRENCY = 4
    }

    private class RetryableDriveHttpException(message: String) : IllegalStateException(message)

    private val tokenLock = Any()
    private val folderMutex = Mutex()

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
        folderMutex.withLock {
            ensureSyncFolderIdLocked(forceRefresh)
        }
    }

    private fun ensureSyncFolderIdLocked(forceRefresh: Boolean): String {
        if (!forceRefresh && prefs.driveFolderId.isNotBlank()) {
            return prefs.driveFolderId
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
            return existingFolderId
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
        return folderId
    }

    private fun findAllConsoleFolderIdsLocked(
        console: ConsolePlatform,
        rootFolderId: String
    ): List<String> {
        var token = getValidAccessToken(forceRefresh = false)
        val escapedName = console.driveFolderName.replace("'", "\\'")
        val query = "mimeType = 'application/vnd.google-apps.folder' and name = '$escapedName' and '$rootFolderId' in parents and trashed = false"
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
                "Error temporal buscando subcarpeta ${console.driveFolderName} en Google Drive (${searchConn.responseCode}): $searchResp"
            )
        }

        return DriveListingHelper.parseAllFolderSearchIds(
            responseCode = searchConn.responseCode,
            responseBody = searchResp
        )
    }

    private fun createConsoleFolderLocked(
        console: ConsolePlatform,
        rootFolderId: String
    ): String {
        var token = getValidAccessToken(forceRefresh = false)
        val metadata = JSONObject().apply {
            put("name", console.driveFolderName)
            put("mimeType", "application/vnd.google-apps.folder")
            put("parents", JSONArray().put(rootFolderId))
        }
        var createConn = openConnection(
            url = DRIVE_FILES_URL,
            method = "POST",
            token = token,
            contentType = "application/json; charset=UTF-8"
        )
        createConn.outputStream.use { it.write(metadata.toString().toByteArray(Charsets.UTF_8)) }
        var createResp = readResponse(createConn)
        if (createConn.responseCode == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            createConn = openConnection(
                url = DRIVE_FILES_URL,
                method = "POST",
                token = token,
                contentType = "application/json; charset=UTF-8"
            )
            createConn.outputStream.use { it.write(metadata.toString().toByteArray(Charsets.UTF_8)) }
            createResp = readResponse(createConn)
        }
        if (createConn.responseCode !in 200..299) {
            throw IllegalStateException(
                "Error creando subcarpeta ${console.driveFolderName} en Google Drive (${createConn.responseCode}): $createResp"
            )
        }
        val folderId = JSONObject(createResp).getString("id")
        prefs.setDriveConsoleFolderId(console, folderId)
        return folderId
    }

    suspend fun findConsoleFolderId(
        console: ConsolePlatform,
        forceRefresh: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        folderMutex.withLock {
            if (!forceRefresh) {
                val cached = prefs.getDriveConsoleFolderId(console)
                if (cached.isNotBlank()) return@withLock cached
            }
            val rootFolderId = ensureSyncFolderIdLocked(forceRefresh = forceRefresh)
            val existingFolderId = findAllConsoleFolderIdsLocked(console, rootFolderId).firstOrNull()
            if (existingFolderId != null) {
                prefs.setDriveConsoleFolderId(console, existingFolderId)
            }
            existingFolderId
        }
    }

    suspend fun ensureConsoleFolderId(
        console: ConsolePlatform,
        forceRefresh: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        folderMutex.withLock {
            ensureConsoleFolderIdLocked(console, forceRefresh)
        }
    }

    private fun ensureConsoleFolderIdLocked(
        console: ConsolePlatform,
        forceRefresh: Boolean = false
    ): String {
        if (!forceRefresh) {
            val cached = prefs.getDriveConsoleFolderId(console)
            if (cached.isNotBlank()) return cached
        }
        val rootFolderId = ensureSyncFolderIdLocked(forceRefresh = forceRefresh)
        val existingFolderId = findAllConsoleFolderIdsLocked(console, rootFolderId).firstOrNull()
        if (existingFolderId != null) {
            prefs.setDriveConsoleFolderId(console, existingFolderId)
            return existingFolderId
        }
        return createConsoleFolderLocked(console, rootFolderId)
    }

    suspend fun listRemoteSaves(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): List<RemoteSaveGame> =
        listRemoteSavesWithDuplicates(consoles, createMissingConsoleFolders).saves

    suspend fun listRemoteSavesWithDuplicates(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): RemoteSavesListing = withContext(Dispatchers.IO) {
        val targetConsoles = consoles.ifEmpty { ConsolePlatform.entries.toSet() }
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            try {
                return@withContext fetchRemoteSavesWithDuplicatesOnce(
                    consoles = targetConsoles,
                    createMissingConsoleFolders = createMissingConsoleFolders
                )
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

    private suspend fun fetchRemoteSavesWithDuplicatesOnce(
        consoles: Set<ConsolePlatform>,
        createMissingConsoleFolders: Boolean
    ): RemoteSavesListing {
        val allCandidates = mutableListOf<RemoteSaveGame>()
        var rootFolderId = ensureSyncFolderId()

        for (console in consoles) {
            val matchingFolderIds = folderMutex.withLock {
                val activeRootId = ensureSyncFolderIdLocked(forceRefresh = false)
                rootFolderId = activeRootId
                val found = findAllConsoleFolderIdsLocked(console, activeRootId)
                when {
                    found.isNotEmpty() -> {
                        prefs.setDriveConsoleFolderId(console, found.first())
                        found
                    }
                    createMissingConsoleFolders -> listOf(createConsoleFolderLocked(console, activeRootId))
                    else -> emptyList()
                }
            }

            var canonicalFolderId = matchingFolderIds.firstOrNull()
            val duplicateFolderIds = matchingFolderIds.drop(1)

            var consoleSaves = if (canonicalFolderId != null) {
                listSavesInFolder(
                    initialFolderId = canonicalFolderId,
                    console = console,
                    refreshFolderId = {
                        canonicalFolderId = findConsoleFolderId(console, forceRefresh = true)
                        canonicalFolderId
                    }
                )
            } else {
                emptyList()
            }

            // Si existieran subcarpetas duplicadas del mismo nombre (p. ej. creadas por una carrera
            // concurrente), mover todas sus partidas a la carpeta canónica sin borrar ningún archivo
            // y enviar a la papelera la subcarpeta duplicada solo tras confirmar que quedó vacía.
            if (canonicalFolderId != null && duplicateFolderIds.isNotEmpty()) {
                for (dupFolderId in duplicateFolderIds) {
                    val dupSaves = runCatching {
                        listSavesInFolder(
                            initialFolderId = dupFolderId,
                            console = console,
                            refreshFolderId = { null }
                        )
                    }.getOrDefault(emptyList())

                    if (dupSaves.isNotEmpty()) {
                        migrateSavesBetweenFolders(
                            saves = dupSaves,
                            sourceFolderId = dupFolderId,
                            targetFolderId = canonicalFolderId!!
                        )
                        consoleSaves = DriveListingHelper.mergeUniqueByDriveFileId(
                            primary = consoleSaves,
                            secondary = dupSaves
                        )
                    }

                    if (isFolderEmpty(dupFolderId)) {
                        runCatching { trashSingleFile(dupFolderId) }
                    }
                }
            }

            if (console == ConsolePlatform.SWITCH) {
                var activeRootId = rootFolderId
                val legacyRootSaves = listSavesInFolder(
                    initialFolderId = activeRootId,
                    console = ConsolePlatform.SWITCH,
                    refreshFolderId = {
                        activeRootId = ensureSyncFolderId(forceRefresh = true)
                        activeRootId
                    }
                )
                if (legacyRootSaves.isNotEmpty()) {
                    val switchFolderId = canonicalFolderId ?: ensureConsoleFolderId(ConsolePlatform.SWITCH)
                    // Migración no destructiva: mueve únicamente la referencia de carpeta padre en Drive
                    // de EdenSaveSync/ a EdenSaveSync/Switch/ sin borrar nunca ningún archivo.
                    migrateSavesBetweenFolders(
                        saves = legacyRootSaves,
                        sourceFolderId = activeRootId,
                        targetFolderId = switchFolderId
                    )
                }
                allCandidates.addAll(
                    DriveListingHelper.mergeUniqueByDriveFileId(
                        primary = consoleSaves,
                        secondary = legacyRootSaves
                    )
                )
            } else {
                allCandidates.addAll(consoleSaves)
            }
        }

        return DriveListingHelper.selectLatestAndDuplicates(allCandidates)
    }

    private fun isFolderEmpty(folderId: String): Boolean {
        if (folderId.isBlank()) return false
        val query = "'$folderId' in parents and trashed = false"
        val url = "$DRIVE_FILES_URL?q=${urlEncode(query)}&fields=files(id)&pageSize=1"
        var token = getValidAccessToken()
        var conn = openConnection(url = url, method = "GET", token = token)
        var resp = readResponse(conn)
        if (conn.responseCode == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            conn = openConnection(url = url, method = "GET", token = token)
            resp = readResponse(conn)
        }
        if (conn.responseCode !in 200..299) return false
        val files = JSONObject(resp).optJSONArray("files") ?: JSONArray()
        return files.length() == 0
    }

    private suspend fun listSavesInFolder(
        initialFolderId: String,
        console: ConsolePlatform,
        refreshFolderId: suspend () -> String?
    ): List<RemoteSaveGame> {
        var token = getValidAccessToken()
        var folderId = initialFolderId
        var refreshedFolder = false

        fun buildListUrl(targetFolderId: String, pageToken: String?): String {
            val query = "'$targetFolderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
            val fields = "nextPageToken,files(id,name,size,modifiedTime,appProperties)"
            val base = "$DRIVE_FILES_URL?q=${urlEncode(query)}&fields=${urlEncode(fields)}&pageSize=$LIST_PAGE_SIZE"
            return if (pageToken.isNullOrBlank()) base else "$base&pageToken=${urlEncode(pageToken)}"
        }

        while (true) {
            var restartFromRefreshedFolder = false
            var folderMissingAfterRefresh = false
            val items = DriveListingHelper.collectPaginatedPages { pageToken ->
                var conn = openConnection(url = buildListUrl(folderId, pageToken), method = "GET", token = token)
                var resp = readResponse(conn)
                if (conn.responseCode == 401 && canAutoRefresh()) {
                    token = getValidAccessToken(forceRefresh = true)
                    conn = openConnection(url = buildListUrl(folderId, pageToken), method = "GET", token = token)
                    resp = readResponse(conn)
                }
                if (conn.responseCode == 404 && !refreshedFolder) {
                    refreshedFolder = true
                    val refreshedId = refreshFolderId()
                    if (refreshedId.isNullOrBlank()) {
                        folderMissingAfterRefresh = true
                    } else {
                        folderId = refreshedId
                        restartFromRefreshedFolder = true
                    }
                    return@collectPaginatedPages DrivePageResult(items = emptyList(), nextPageToken = null)
                }
                if (DriveListingHelper.isRetryableHttpCode(conn.responseCode)) {
                    throw RetryableDriveHttpException("Error temporal consultando Google Drive (${conn.responseCode}): $resp")
                }
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("Error consultando Google Drive (${conn.responseCode}): $resp")
                }
                DriveListingHelper.parseListingPage(resp, console)
            }
            if (folderMissingAfterRefresh) return emptyList()
            if (restartFromRefreshedFolder) continue
            return items
        }
    }

    private suspend fun migrateSavesBetweenFolders(
        saves: List<RemoteSaveGame>,
        sourceFolderId: String,
        targetFolderId: String
    ) {
        if (sourceFolderId.isBlank() || targetFolderId.isBlank() || sourceFolderId == targetFolderId) return
        val fileIds = saves.map { it.driveFileId }.filter { it.isNotBlank() }.distinct()
        if (fileIds.isEmpty()) return

        for (chunk in fileIds.chunked(MIGRATION_CONCURRENCY)) {
            val shouldStopEarly = AtomicBoolean(false)
            coroutineScope {
                chunk.map { fileId ->
                    async {
                        try {
                            moveFileToFolder(
                                fileId = fileId,
                                targetFolderId = targetFolderId,
                                previousParentId = sourceFolderId
                            )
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
            if (shouldStopEarly.get()) break
        }
    }

    private fun moveFileToFolder(
        fileId: String,
        targetFolderId: String,
        previousParentId: String
    ): Boolean {
        val payload = "{}".toByteArray(Charsets.UTF_8)
        val url = "$DRIVE_FILES_URL/$fileId" +
            "?addParents=${urlEncode(targetFolderId)}" +
            "&removeParents=${urlEncode(previousParentId)}" +
            "&fields=id"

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
            throw RetryableDriveHttpException("Error temporal migrando partida a Switch ($code): $resp")
        }
        return code in 200..299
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
        val folderId = if (existingDriveFileId.isNullOrBlank()) ensureConsoleFolderId(localSave.console) else ""
        val titleId = localSave.titleId.uppercase()
        val nowMs = System.currentTimeMillis()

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

        val metadata = JSONObject().apply {
            put("name", "$titleId.zip")
            put("mimeType", "application/zip")
            put("appProperties", appProps)
            if (existingDriveFileId.isNullOrBlank()) {
                put("parents", JSONArray().put(folderId))
            }
        }

        val method = if (existingDriveFileId.isNullOrBlank()) "POST" else "PATCH"
        val useResumable = zipFile.length() > MULTIPART_MAX_BYTES
        val boundary = "EdenSyncBoundary_$nowMs"
        val multipartUrl = if (existingDriveFileId.isNullOrBlank()) {
            "$DRIVE_UPLOAD_URL?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        } else {
            "$DRIVE_UPLOAD_URL/$existingDriveFileId?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        }
        val resumableInitUrl = if (existingDriveFileId.isNullOrBlank()) {
            "$DRIVE_UPLOAD_URL?uploadType=resumable&fields=id,name,size,modifiedTime,appProperties"
        } else {
            "$DRIVE_UPLOAD_URL/$existingDriveFileId?uploadType=resumable&fields=id,name,size,modifiedTime,appProperties"
        }

        fun executeMultipartUpload(authToken: String): Pair<Int, String> {
            val metaPartBytes = buildString {
                append("--").append(boundary).append("\r\n")
                append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
                append(metadata.toString()).append("\r\n")
                append("--").append(boundary).append("\r\n")
                append("Content-Type: application/zip\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)
            val endPartBytes = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val totalLength = metaPartBytes.size.toLong() + zipFile.length() + endPartBytes.size.toLong()

            val conn = openConnection(
                url = multipartUrl,
                method = method,
                token = authToken,
                contentType = "multipart/related; boundary=$boundary",
                readTimeoutMs = LARGE_TRANSFER_READ_TIMEOUT_MS
            ).apply {
                setFixedLengthStreamingMode(totalLength)
            }

            BufferedOutputStream(conn.outputStream).use { out ->
                out.write(metaPartBytes)
                BufferedInputStream(FileInputStream(zipFile)).use { input ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                }
                out.write(endPartBytes)
                out.flush()
            }

            val resp = readResponse(conn)
            return conn.responseCode to resp
        }

        fun executeResumableUpload(authToken: String): Pair<Int, String> {
            val metadataBytes = metadata.toString().toByteArray(Charsets.UTF_8)
            val initConn = openConnection(
                url = resumableInitUrl,
                method = method,
                token = authToken,
                contentType = "application/json; charset=UTF-8"
            ).apply {
                setRequestProperty("X-Upload-Content-Type", "application/zip")
                setRequestProperty("X-Upload-Content-Length", zipFile.length().toString())
                setFixedLengthStreamingMode(metadataBytes.size.toLong())
            }
            initConn.outputStream.use { it.write(metadataBytes) }
            val initResp = readResponse(initConn)
            val initCode = initConn.responseCode
            if (initCode !in 200..299) {
                return initCode to initResp
            }
            val sessionUri = initConn.getHeaderField("Location")
                ?: initConn.getHeaderField("location")
                ?: throw IllegalStateException("Google Drive no devolvió la URL de sesión resumible.")

            val putConn = openConnection(
                url = sessionUri,
                method = "PUT",
                token = authToken,
                contentType = "application/zip",
                readTimeoutMs = LARGE_TRANSFER_READ_TIMEOUT_MS
            ).apply {
                setFixedLengthStreamingMode(zipFile.length())
            }
            BufferedOutputStream(putConn.outputStream).use { out ->
                BufferedInputStream(FileInputStream(zipFile)).use { input ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                }
                out.flush()
            }
            val putResp = readResponse(putConn)
            return putConn.responseCode to putResp
        }

        fun executeUpload(authToken: String): Pair<Int, String> =
            if (useResumable) executeResumableUpload(authToken) else executeMultipartUpload(authToken)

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
            uploadedAtMs = nowMs,
            console = localSave.console,
            containedTitleIds = localSave.containedTitleIds
        )
    }

    suspend fun downloadSaveZip(driveFileId: String, targetZipFile: File) = withContext(Dispatchers.IO) {
        var token = getValidAccessToken()
        val downloadUrl = "$DRIVE_FILES_URL/$driveFileId?alt=media"
        var conn = openConnection(
            url = downloadUrl,
            method = "GET",
            token = token,
            readTimeoutMs = LARGE_TRANSFER_READ_TIMEOUT_MS
        )
        if (conn.responseCode == 401 && canAutoRefresh()) {
            token = getValidAccessToken(forceRefresh = true)
            conn = openConnection(
                url = downloadUrl,
                method = "GET",
                token = token,
                readTimeoutMs = LARGE_TRANSFER_READ_TIMEOUT_MS
            )
        }

        if (conn.responseCode !in 200..299) {
            val err = readResponse(conn)
            throw IllegalStateException("Error descargando de Google Drive (${conn.responseCode}): $err")
        }

        targetZipFile.parentFile?.mkdirs()
        if (targetZipFile.exists()) targetZipFile.delete()

        BufferedInputStream(conn.inputStream).use { input ->
            BufferedOutputStream(FileOutputStream(targetZipFile)).use { out ->
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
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
