package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

internal data class ConsoleFolderResolution(
    val rootFolderId: String,
    val matchingFolderIds: List<String>
)

@Singleton
class DriveFolderManager @Inject constructor(
    private val prefs: AppPreferences,
    private val authManager: DriveAuthManager,
    private val httpClient: DriveHttpClient
) {

    companion object {
        private const val SYNC_FOLDER_NAME = "EdenSaveSync"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    }

    private val folderMutex = Mutex()

    suspend fun ensureSyncFolderId(forceRefresh: Boolean = false): String = withContext(Dispatchers.IO) {
        folderMutex.withLock {
            ensureSyncFolderIdLocked(forceRefresh)
        }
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

    internal suspend fun resolveConsoleFolders(
        console: ConsolePlatform,
        createMissing: Boolean
    ): ConsoleFolderResolution = withContext(Dispatchers.IO) {
        folderMutex.withLock {
            val activeRootId = ensureSyncFolderIdLocked(forceRefresh = false)
            val found = findAllConsoleFolderIdsLocked(console, activeRootId)
            val matchingIds = when {
                found.isNotEmpty() -> {
                    prefs.setDriveConsoleFolderId(console, found.first())
                    found
                }
                createMissing -> listOf(createConsoleFolderLocked(console, activeRootId))
                else -> emptyList()
            }
            ConsoleFolderResolution(
                rootFolderId = activeRootId,
                matchingFolderIds = matchingIds
            )
        }
    }

    internal fun isFolderEmpty(folderId: String): Boolean {
        if (folderId.isBlank()) return false
        val query = "'$folderId' in parents and trashed = false"
        val url = "${DriveHttpClient.DRIVE_FILES_URL}?q=${httpClient.urlEncode(query)}&fields=files(id)&pageSize=1"
        val response = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(url = url, method = "GET", token = token)
        }
        if (response.code !in 200..299) return false
        val files = JSONObject(response.body).optJSONArray("files") ?: JSONArray()
        return files.length() == 0
    }

    private fun ensureSyncFolderIdLocked(forceRefresh: Boolean): String {
        if (!forceRefresh && prefs.driveFolderId.isNotBlank()) {
            return prefs.driveFolderId
        }

        val query = "mimeType = '$FOLDER_MIME_TYPE' and name = '$SYNC_FOLDER_NAME' and trashed = false"
        val searchUrl =
            "${DriveHttpClient.DRIVE_FILES_URL}?q=${httpClient.urlEncode(query)}&fields=files(id,name)&orderBy=createdTime&spaces=drive"
        val searchResponse = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(url = searchUrl, method = "GET", token = token)
        }

        if (DriveListingHelper.isRetryableHttpCode(searchResponse.code)) {
            throw RetryableDriveHttpException(
                "Error temporal buscando carpeta en Google Drive (${searchResponse.code}): ${searchResponse.body}"
            )
        }

        val existingFolderId = DriveListingHelper.parseFolderSearchResponse(
            responseCode = searchResponse.code,
            responseBody = searchResponse.body
        )
        if (existingFolderId != null) {
            prefs.driveFolderId = existingFolderId
            return existingFolderId
        }

        val metadata = JSONObject().apply {
            put("name", SYNC_FOLDER_NAME)
            put("mimeType", FOLDER_MIME_TYPE)
        }
        val createResponse = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(
                url = DriveHttpClient.DRIVE_FILES_URL,
                method = "POST",
                token = token,
                contentType = "application/json; charset=UTF-8",
                bodyBytes = metadata.toString().toByteArray(Charsets.UTF_8)
            )
        }
        if (createResponse.code !in 200..299) {
            throw IllegalStateException(
                "Error creando carpeta en Google Drive (${createResponse.code}): ${createResponse.body}"
            )
        }
        val folderId = JSONObject(createResponse.body).getString("id")
        prefs.driveFolderId = folderId
        return folderId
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

    private fun findAllConsoleFolderIdsLocked(
        console: ConsolePlatform,
        rootFolderId: String
    ): List<String> {
        val escapedName = console.driveFolderName.replace("'", "\\'")
        val query =
            "mimeType = '$FOLDER_MIME_TYPE' and name = '$escapedName' and '$rootFolderId' in parents and trashed = false"
        val searchUrl =
            "${DriveHttpClient.DRIVE_FILES_URL}?q=${httpClient.urlEncode(query)}&fields=files(id,name)&orderBy=createdTime&spaces=drive"
        val searchResponse = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(url = searchUrl, method = "GET", token = token)
        }

        if (DriveListingHelper.isRetryableHttpCode(searchResponse.code)) {
            throw RetryableDriveHttpException(
                "Error temporal buscando subcarpeta ${console.driveFolderName} en Google Drive (${searchResponse.code}): ${searchResponse.body}"
            )
        }

        return DriveListingHelper.parseAllFolderSearchIds(
            responseCode = searchResponse.code,
            responseBody = searchResponse.body
        )
    }

    private fun createConsoleFolderLocked(
        console: ConsolePlatform,
        rootFolderId: String
    ): String {
        val metadata = JSONObject().apply {
            put("name", console.driveFolderName)
            put("mimeType", FOLDER_MIME_TYPE)
            put("parents", JSONArray().put(rootFolderId))
        }
        val createResponse = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(
                url = DriveHttpClient.DRIVE_FILES_URL,
                method = "POST",
                token = token,
                contentType = "application/json; charset=UTF-8",
                bodyBytes = metadata.toString().toByteArray(Charsets.UTF_8)
            )
        }
        if (createResponse.code !in 200..299) {
            throw IllegalStateException(
                "Error creando subcarpeta ${console.driveFolderName} en Google Drive (${createResponse.code}): ${createResponse.body}"
            )
        }
        val folderId = JSONObject(createResponse.body).getString("id")
        prefs.setDriveConsoleFolderId(console, folderId)
        return folderId
    }
}
