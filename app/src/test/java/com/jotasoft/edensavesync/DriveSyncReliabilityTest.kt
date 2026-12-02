package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.cloud.DriveListingHelper
import com.jotasoft.edensavesync.data.cloud.DrivePageResult
import com.jotasoft.edensavesync.data.repository.SaveSyncOperations
import com.jotasoft.edensavesync.data.repository.ScanForSyncResult
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.GameSyncItem
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.SyncRecommendation
import com.jotasoft.edensavesync.domain.repository.CloudSyncRepository
import com.jotasoft.edensavesync.domain.repository.EdenStorageRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class DriveSyncReliabilityTest {

    private class FakeStorageRepo : EdenStorageRepository {
        var scanSingleSaveResult: LocalSaveGame? = null

        override fun isFolderConfigured(): Boolean = true
        override fun getConfiguredSources(): Set<LocalSaveSource> = setOf(LocalSaveSource.PEANUTS_NATIVE)
        override fun getFolderUriString(source: LocalSaveSource): String = "shizuku://fake"
        override fun setFolderUriString(uriString: String?, source: LocalSaveSource) {}
        override suspend fun scanLocalSaves(): Pair<String, List<LocalSaveGame>> = "" to emptyList()
        override suspend fun scanSingleSave(titleId: String, console: ConsolePlatform): LocalSaveGame? = scanSingleSaveResult
        override suspend fun exportSaveToZip(titleId: String, destZipFile: File, preferredSource: LocalSaveSource?, console: ConsolePlatform): Boolean = true
        override suspend fun importSaveFromZip(titleId: String, srcZipFile: File, targets: Set<LocalSaveSource>, console: ConsolePlatform): Result<Unit> = Result.success(Unit)
        override suspend fun restoreLatestBackup(titleId: String, console: ConsolePlatform): Result<Unit> = Result.success(Unit)
        override fun getLocalBackupCount(titleId: String, console: ConsolePlatform): Int = 0
    }

    private class FakeCloudRepo : CloudSyncRepository {
        val trashedBatches = mutableListOf<List<String>>()
        var trashError: Throwable? = null

        override fun isConfigured(): Boolean = true
        override suspend fun listRemoteSaves(
            consoles: Set<ConsolePlatform>,
            createMissingConsoleFolders: Boolean
        ): List<RemoteSaveGame> = emptyList()
        override suspend fun trashRemoteFiles(fileIds: List<String>): Int {
            trashError?.let { throw it }
            trashedBatches.add(fileIds)
            return fileIds.size
        }

        override suspend fun uploadSaveZip(
            localSave: LocalSaveGame,
            gameName: String,
            deviceName: String,
            zipFile: File,
            existingDriveFileId: String?
        ): RemoteSaveGame = error("Not used directly in this test")

        override suspend fun downloadSaveZip(driveFileId: String, destZipFile: File) {}
    }

    @Test
    fun collectPaginatedPages_fetchesAllPagesBeyond200Files() = runBlocking {
        val requestedTokens = mutableListOf<String?>()
        val results = DriveListingHelper.collectPaginatedPages { token ->
            requestedTokens.add(token)
            when (token) {
                null -> DrivePageResult(items = (1..120).map { "file_$it" }, nextPageToken = "page_2")
                "page_2" -> DrivePageResult(items = (121..240).map { "file_$it" }, nextPageToken = "page_3")
                "page_3" -> DrivePageResult(items = (241..300).map { "file_$it" }, nextPageToken = null)
                else -> error("Unexpected token: $token")
            }
        }

        assertEquals(listOf(null, "page_2", "page_3"), requestedTokens)
        assertEquals(300, results.size)
        assertEquals("file_1", results.first())
        assertEquals("file_300", results.last())
    }

    @Test
    fun collectPaginatedPages_throwsOnRepeatedPageToken() = runBlocking {
        try {
            DriveListingHelper.collectPaginatedPages {
                DrivePageResult(items = listOf("a"), nextPageToken = "stuck_token")
            }
            fail("Expected IllegalStateException for repeated nextPageToken")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("paginación"))
        }
    }

    @Test
    fun parseListingPage_parsesFilesAndNextPageToken() {
        val body = """
            {
              "nextPageToken": "tok_abc_123",
              "files": [
                {
                  "id": "drive_1",
                  "name": "0100A5C00D162000.zip",
                  "size": "4096",
                  "modifiedTime": "2026-11-28T03:00:00.000Z",
                  "appProperties": {
                    "titleId": "0100A5C00D162000",
                    "gameName": "Game A",
                    "lastModifiedMs": "1795800000000",
                    "totalSizeBytes": "4096",
                    "fileCount": "2",
                    "contentHash": "hash_a",
                    "sourceDeviceName": "Galaxy Z Fold 8",
                    "uploadedAtMs": "1795800010000"
                  }
                }
              ]
            }
        """.trimIndent()

        val page = DriveListingHelper.parseListingPage(body)
        assertEquals("tok_abc_123", page.nextPageToken)
        assertEquals(1, page.items.size)
        assertEquals("drive_1", page.items.first().driveFileId)
        assertEquals("0100A5C00D162000", page.items.first().titleId)
    }

    @Test
    fun selectLatestAndDuplicates_keepsNewestByTimestampThenUploadedAt_andMarksStaleDuplicates() {
        val titleId = "0100A5C00D162000"
        val copies = (1..15).map { idx ->
            RemoteSaveGame(
                titleId = titleId,
                gameName = "Game A",
                driveFileId = "dup_$idx",
                lastModifiedMs = 1_700_000_000_000L, // Mismo guardado subido 15 veces
                totalSizeBytes = 2048L,
                fileCount = 3,
                contentHash = "same_hash",
                sourceDeviceName = "Galaxy Z Fold 8",
                uploadedAtMs = 1_700_000_000_000L + (idx * 60_000L)
            )
        }
        val uniqueTitle = RemoteSaveGame(
            titleId = "0100606026F12000",
            gameName = "Final Fantasy Resonance",
            driveFileId = "unique_ff",
            lastModifiedMs = 1_700_005_000_000L,
            totalSizeBytes = 8192L,
            fileCount = 4,
            contentHash = "ff_hash",
            sourceDeviceName = "Galaxy Z Fold 8",
            uploadedAtMs = 1_700_005_000_000L
        )

        val listing = DriveListingHelper.selectLatestAndDuplicates(copies + uniqueTitle)

        assertEquals(2, listing.saves.size)
        val winnerA = listing.saves.first { it.titleId == titleId }
        assertEquals("dup_15", winnerA.driveFileId)
        assertEquals(14, listing.staleDuplicateFileIds.size)
        assertFalse(listing.staleDuplicateFileIds.contains("dup_15"))
        assertFalse(listing.staleDuplicateFileIds.contains("unique_ff"))
        assertEquals("dup_1", listing.staleDuplicateFileIds.first())
        assertEquals("dup_14", listing.staleDuplicateFileIds.last())
    }

    @Test
    fun parseFolderSearchResponse_returnsIdOrNullOn2xx_andThrowsOnServerErrors() {
        assertEquals(
            "folder_123",
            DriveListingHelper.parseFolderSearchResponse(200, """{"files":[{"id":"folder_123","name":"EdenSaveSync"}]}""")
        )
        assertNull(
            DriveListingHelper.parseFolderSearchResponse(200, """{"files":[]}""")
        )

        for (errorCode in listOf(401, 403, 429, 500, 503)) {
            try {
                DriveListingHelper.parseFolderSearchResponse(errorCode, "error body")
                fail("Expected exception for HTTP $errorCode")
            } catch (_: IllegalStateException) {
                // Expected: must never fall through and create a duplicate folder
            }
        }
    }

    @Test
    fun syncAllRecommended_whenCloudListingFails_abortsWithZeroUploadsAndZeroTrash() = runBlocking {
        val storage = FakeStorageRepo()
        val cloud = FakeCloudRepo()
        var uploadAttempts = 0
        var downloadAttempts = 0

        val summary = SaveSyncOperations.syncAllRecommended(
            ensureLocalStability = true,
            storageRepo = storage,
            cloudRepo = cloud,
            scanForSync = { throw IOException("SocketTimeoutException waking from Doze") },
            uploadGame = {
                uploadAttempts++
                Result.success(Unit)
            },
            downloadGame = {
                downloadAttempts++
                Result.success(Unit)
            },
            delayProvider = {}
        )

        assertEquals(0, uploadAttempts)
        assertEquals(0, downloadAttempts)
        assertEquals(0, summary.uploadedCount)
        assertEquals(0, summary.downloadedCount)
        assertTrue(cloud.trashedBatches.isEmpty())
        assertEquals(1, summary.errors.size)
        assertTrue(summary.errors.first().contains("SocketTimeoutException"))
    }

    @Test
    fun syncAllRecommended_whenAllInSyncWithStaleDuplicates_trashesDuplicatesSilently() = runBlocking {
        val storage = FakeStorageRepo()
        val cloud = FakeCloudRepo()
        var uploadAttempts = 0

        val item = GameSyncItem(
            titleId = "0100A5C00D162000",
            displayName = "Game A",
            localSave = LocalSaveGame("0100A5C00D162000", "", 1_700_000_000_000L, 2048L, 3, "same_hash", LocalSaveSource.PEANUTS_NATIVE),
            remoteSave = RemoteSaveGame("0100A5C00D162000", "Game A", "dup_15", 1_700_000_000_000L, 2048L, 3, "same_hash", "Fold 8", 1_700_001_000_000L),
            recommendation = SyncRecommendation.IN_SYNC,
            localBackupsCount = 0
        )

        val summary = SaveSyncOperations.syncAllRecommended(
            ensureLocalStability = true,
            storageRepo = storage,
            cloudRepo = cloud,
            scanForSync = {
                ScanForSyncResult(
                    profileId = "",
                    games = listOf(item),
                    staleDuplicateFileIds = listOf("dup_1", "dup_2", "dup_3")
                )
            },
            uploadGame = {
                uploadAttempts++
                Result.success(Unit)
            },
            downloadGame = { Result.success(Unit) },
            delayProvider = {}
        )

        assertEquals(0, uploadAttempts)
        assertEquals(0, summary.uploadedCount)
        assertEquals(0, summary.downloadedCount)
        assertTrue(summary.errors.isEmpty())
        assertEquals(listOf(listOf("dup_1", "dup_2", "dup_3")), cloud.trashedBatches)
    }

    @Test
    fun syncAllRecommended_whenDuplicateCleanupFails_doesNotFailSyncResult() = runBlocking {
        val storage = FakeStorageRepo()
        val cloud = FakeCloudRepo().apply {
            trashError = IOException("Temporary network blip during cleanup")
        }

        val summary = SaveSyncOperations.syncAllRecommended(
            ensureLocalStability = false,
            storageRepo = storage,
            cloudRepo = cloud,
            scanForSync = {
                ScanForSyncResult(
                    profileId = "",
                    games = emptyList(),
                    staleDuplicateFileIds = listOf("dup_1")
                )
            },
            uploadGame = { Result.success(Unit) },
            downloadGame = { Result.success(Unit) },
            delayProvider = {}
        )

        assertEquals(0, summary.uploadedCount)
        assertEquals(0, summary.downloadedCount)
        assertTrue(summary.errors.isEmpty())
    }

    @Test
    fun selectLatestAndDuplicates_neverTreatsDifferentConsolesWithSameTitleIdAsDuplicates() {
        val sharedTitleId = "0100A5C00D162000"
        val switchSave = RemoteSaveGame(
            titleId = sharedTitleId,
            gameName = "Game Switch",
            driveFileId = "drive_switch_1",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 2048L,
            fileCount = 2,
            contentHash = "hash_sw1",
            sourceDeviceName = "Odin 2",
            uploadedAtMs = 1_700_000_000_000L,
            console = ConsolePlatform.SWITCH
        )
        val switch2Save = RemoteSaveGame(
            titleId = sharedTitleId,
            gameName = "Game Switch 2",
            driveFileId = "drive_switch2_1",
            lastModifiedMs = 1_700_010_000_000L,
            totalSizeBytes = 4096L,
            fileCount = 3,
            contentHash = "hash_sw2",
            sourceDeviceName = "Z Fold 8",
            uploadedAtMs = 1_700_010_000_000L,
            console = ConsolePlatform.SWITCH_2
        )

        val listing = DriveListingHelper.selectLatestAndDuplicates(listOf(switchSave, switch2Save))

        assertEquals(2, listing.saves.size)
        assertTrue(listing.staleDuplicateFileIds.isEmpty())
        assertTrue(listing.saves.any { it.console == ConsolePlatform.SWITCH && it.driveFileId == "drive_switch_1" })
        assertTrue(listing.saves.any { it.console == ConsolePlatform.SWITCH_2 && it.driveFileId == "drive_switch2_1" })
    }

    @Test
    fun mergeUniqueByDriveFileId_preservesBothSubfolderAndLegacyRootSavesWithoutDataLoss() {
        val inSubfolder = RemoteSaveGame(
            titleId = "0100000000000001",
            gameName = "Game 1",
            driveFileId = "file_1",
            lastModifiedMs = 1_700_000_000_000L,
            totalSizeBytes = 1024L,
            fileCount = 1,
            contentHash = "h1",
            sourceDeviceName = "Fold",
            uploadedAtMs = 1_700_000_000_000L,
            console = ConsolePlatform.SWITCH
        )
        val legacyRoot = RemoteSaveGame(
            titleId = "0100000000000002",
            gameName = "Legacy Game 2",
            driveFileId = "file_legacy_2",
            lastModifiedMs = 1_699_000_000_000L,
            totalSizeBytes = 2048L,
            fileCount = 2,
            contentHash = "h2",
            sourceDeviceName = "Odin",
            uploadedAtMs = 1_699_000_000_000L,
            console = ConsolePlatform.SWITCH
        )

        val merged = DriveListingHelper.mergeUniqueByDriveFileId(
            primary = listOf(inSubfolder),
            secondary = listOf(inSubfolder, legacyRoot)
        )

        assertEquals(2, merged.size)
        assertEquals(setOf("file_1", "file_legacy_2"), merged.map { it.driveFileId }.toSet())
    }

    @Test
    fun parseAllFolderSearchIds_returnsAllDuplicateFolderIdsInOrder() {
        val body = """
            {
              "files": [
                {"id": "switch_folder_oldest", "name": "Switch"},
                {"id": "switch_folder_dup", "name": "Switch"}
              ]
            }
        """.trimIndent()

        val ids = DriveListingHelper.parseAllFolderSearchIds(200, body)
        assertEquals(listOf("switch_folder_oldest", "switch_folder_dup"), ids)
    }
}
