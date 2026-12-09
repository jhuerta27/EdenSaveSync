package com.jotasoft.edensavesync.data.cloud

import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DriveFileOperations @Inject constructor(
    private val authManager: DriveAuthManager,
    private val httpClient: DriveHttpClient
) {

    companion object {
        const val MAX_DUPLICATES_TRASHED_PER_PASS = 100
        private const val TRASH_CONCURRENCY = 4
        private const val MIGRATION_CONCURRENCY = 4
    }

    internal suspend fun migrateSavesBetweenFolders(
        saves: List<RemoteSaveGame>,
        sourceFolderId: String,
        targetFolderId: String
    ) {
        if (sourceFolderId.isBlank() || targetFolderId.isBlank() || sourceFolderId == targetFolderId) return
        val fileIds = saves.map { it.driveFileId }.filter { it.isNotBlank() }.distinct()
        if (fileIds.isEmpty()) return

        runChunkedBestEffort(fileIds = fileIds, concurrency = MIGRATION_CONCURRENCY) { fileId ->
            moveFileToFolder(
                fileId = fileId,
                targetFolderId = targetFolderId,
                previousParentId = sourceFolderId
            )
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

        runChunkedBestEffort(fileIds = targets, concurrency = TRASH_CONCURRENCY) { fileId ->
            trashSingleFile(fileId)
        }
    }

    internal fun trashSingleFile(fileId: String): Boolean {
        val payload = "{\"trashed\":true}".toByteArray(Charsets.UTF_8)
        val url = "${DriveHttpClient.DRIVE_FILES_URL}/$fileId"
        val response = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(
                url = url,
                method = "PATCH",
                token = token,
                contentType = "application/json; charset=UTF-8",
                bodyBytes = payload
            )
        }
        if (DriveListingHelper.isRetryableHttpCode(response.code)) {
            throw RetryableDriveHttpException(
                "Error temporal moviendo duplicado a papelera (${response.code}): ${response.body}"
            )
        }
        return response.code in 200..299 || response.code == 404
    }

    private fun moveFileToFolder(
        fileId: String,
        targetFolderId: String,
        previousParentId: String
    ): Boolean {
        val payload = "{}".toByteArray(Charsets.UTF_8)
        val url = "${DriveHttpClient.DRIVE_FILES_URL}/$fileId" +
            "?addParents=${httpClient.urlEncode(targetFolderId)}" +
            "&removeParents=${httpClient.urlEncode(previousParentId)}" +
            "&fields=id"

        val response = authManager.executeWithTokenRefresh { token ->
            httpClient.executeRequest(
                url = url,
                method = "PATCH",
                token = token,
                contentType = "application/json; charset=UTF-8",
                bodyBytes = payload
            )
        }
        if (DriveListingHelper.isRetryableHttpCode(response.code)) {
            throw RetryableDriveHttpException(
                "Error temporal migrando partida a Switch (${response.code}): ${response.body}"
            )
        }
        return response.code in 200..299
    }

    private suspend fun runChunkedBestEffort(
        fileIds: List<String>,
        concurrency: Int,
        operation: (String) -> Boolean
    ): Int {
        var successCount = 0
        for (chunk in fileIds.chunked(concurrency)) {
            val shouldStopEarly = AtomicBoolean(false)
            val results = coroutineScope {
                chunk.map { fileId ->
                    async {
                        try {
                            operation(fileId)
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
            successCount += results.count { it }
            if (shouldStopEarly.get()) break
        }
        return successCount
    }
}
