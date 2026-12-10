package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DriveSaveListingService @Inject constructor(
    private val authManager: DriveAuthManager,
    private val httpClient: DriveHttpClient,
    private val folderManager: DriveFolderManager,
    private val fileOperations: DriveFileOperations
) {

    companion object {
        private const val LIST_PAGE_SIZE = 1000
        private const val TRANSIENT_RETRY_DELAY_MS = 2_000L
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
        var rootFolderId = folderManager.ensureSyncFolderId()

        for (console in consoles) {
            val resolution = folderManager.resolveConsoleFolders(
                console = console,
                createMissing = createMissingConsoleFolders
            )
            rootFolderId = resolution.rootFolderId

            var canonicalFolderId = resolution.matchingFolderIds.firstOrNull()
            val duplicateFolderIds = resolution.matchingFolderIds.drop(1)

            var consoleSaves = if (canonicalFolderId != null) {
                listSavesInFolder(
                    initialFolderId = canonicalFolderId,
                    console = console,
                    refreshFolderId = {
                        canonicalFolderId = folderManager.findConsoleFolderId(console, forceRefresh = true)
                        canonicalFolderId
                    }
                )
            } else {
                emptyList()
            }

            if (canonicalFolderId != null && duplicateFolderIds.isNotEmpty()) {
                consoleSaves = consolidateDuplicateFolders(
                    console = console,
                    canonicalFolderId = canonicalFolderId!!,
                    duplicateFolderIds = duplicateFolderIds,
                    initialSaves = consoleSaves
                )
            }

            if (console == ConsolePlatform.SWITCH) {
                var activeRootId = rootFolderId
                val legacyRootSaves = listSavesInFolder(
                    initialFolderId = activeRootId,
                    console = ConsolePlatform.SWITCH,
                    refreshFolderId = {
                        activeRootId = folderManager.ensureSyncFolderId(forceRefresh = true)
                        activeRootId
                    }
                )
                if (legacyRootSaves.isNotEmpty()) {
                    val switchFolderId =
                        canonicalFolderId ?: folderManager.ensureConsoleFolderId(ConsolePlatform.SWITCH)
                    // Migración no destructiva: mueve únicamente la referencia de carpeta padre en Drive
                    // de EdenSaveSync/ a EdenSaveSync/Switch/ sin borrar nunca ningún archivo.
                    fileOperations.migrateSavesBetweenFolders(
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

    // Si existieran subcarpetas duplicadas del mismo nombre (p. ej. creadas por una carrera
    // concurrente), mover todas sus partidas a la carpeta canónica sin borrar ningún archivo
    // y enviar a la papelera la subcarpeta duplicada solo tras confirmar que quedó vacía.
    private suspend fun consolidateDuplicateFolders(
        console: ConsolePlatform,
        canonicalFolderId: String,
        duplicateFolderIds: List<String>,
        initialSaves: List<RemoteSaveGame>
    ): List<RemoteSaveGame> {
        var mergedSaves = initialSaves
        for (dupFolderId in duplicateFolderIds) {
            val dupSaves = runCatching {
                listSavesInFolder(
                    initialFolderId = dupFolderId,
                    console = console,
                    refreshFolderId = { null }
                )
            }.getOrDefault(emptyList())

            if (dupSaves.isNotEmpty()) {
                fileOperations.migrateSavesBetweenFolders(
                    saves = dupSaves,
                    sourceFolderId = dupFolderId,
                    targetFolderId = canonicalFolderId
                )
                mergedSaves = DriveListingHelper.mergeUniqueByDriveFileId(
                    primary = mergedSaves,
                    secondary = dupSaves
                )
            }

            if (folderManager.isFolderEmpty(dupFolderId)) {
                runCatching { fileOperations.trashSingleFile(dupFolderId) }
            }
        }
        return mergedSaves
    }

    private suspend fun listSavesInFolder(
        initialFolderId: String,
        console: ConsolePlatform,
        refreshFolderId: suspend () -> String?
    ): List<RemoteSaveGame> {
        var folderId = initialFolderId
        var refreshedFolder = false

        while (true) {
            var restartFromRefreshedFolder = false
            var folderMissingAfterRefresh = false
            val items = DriveListingHelper.collectPaginatedPages { pageToken ->
                val response = authManager.executeWithTokenRefresh { token ->
                    httpClient.executeRequest(
                        url = buildListUrl(folderId, pageToken),
                        method = "GET",
                        token = token
                    )
                }
                if (response.code == 404 && !refreshedFolder) {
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
                if (DriveListingHelper.isRetryableHttpCode(response.code)) {
                    throw RetryableDriveHttpException(
                        "Error temporal consultando Google Drive (${response.code}): ${response.body}"
                    )
                }
                if (response.code !in 200..299) {
                    throw IllegalStateException(
                        "Error consultando Google Drive (${response.code}): ${response.body}"
                    )
                }
                DriveListingHelper.parseListingPage(response.body, console)
            }
            if (folderMissingAfterRefresh) return emptyList()
            if (restartFromRefreshedFolder) continue
            return items
        }
    }

    private fun buildListUrl(targetFolderId: String, pageToken: String?): String {
        val query = "'$targetFolderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
        val fields = "nextPageToken,files(id,name,size,modifiedTime,appProperties)"
        val base =
            "${DriveHttpClient.DRIVE_FILES_URL}?q=${httpClient.urlEncode(query)}&fields=${httpClient.urlEncode(fields)}&pageSize=$LIST_PAGE_SIZE"
        return if (pageToken.isNullOrBlank()) base else "$base&pageToken=${httpClient.urlEncode(pageToken)}"
    }
}
