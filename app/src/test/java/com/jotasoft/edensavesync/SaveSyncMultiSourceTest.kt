package com.jotasoft.edensavesync

import com.jotasoft.edensavesync.data.repository.MultiSourceStorageHelper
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SaveSyncMultiSourceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val ffResonanceTitleId = "0100606026F12000"

    private class FakeStorageRepo(
        initialConfigured: Set<LocalSaveSource>
    ) : EdenStorageRepository {
        val uris = mutableMapOf<LocalSaveSource, String>().apply {
            initialConfigured.forEach { put(it, "content://fake/${it.name.lowercase()}") }
        }
        val exportedFrom = mutableListOf<LocalSaveSource?>()
        val importedTo = mutableListOf<Set<LocalSaveSource>>()
        val restoredTo = mutableListOf<Pair<ConsolePlatform, Set<LocalSaveSource>>>()
        var importResult: Result<Unit> = Result.success(Unit)
        var scanSingleResult: LocalSaveGame? = null

        override fun isFolderConfigured(): Boolean = uris.isNotEmpty()
        override fun getConfiguredSources(): Set<LocalSaveSource> = uris.keys.toSet()
        override fun getFolderUriString(source: LocalSaveSource): String? = uris[source]
        override fun setFolderUriString(uriString: String?, source: LocalSaveSource) {
            if (uriString.isNullOrBlank()) uris.remove(source) else uris[source] = uriString
        }

        override suspend fun scanLocalSaves(): Pair<String, List<LocalSaveGame>> = "" to emptyList()
        override suspend fun scanSingleSave(titleId: String, console: ConsolePlatform): LocalSaveGame? = scanSingleResult

        override suspend fun exportSaveToZip(
            titleId: String,
            destZipFile: File,
            preferredSource: LocalSaveSource?,
            console: ConsolePlatform
        ): Boolean {
            exportedFrom.add(preferredSource)
            destZipFile.writeText("fake-zip-content")
            return true
        }

        override suspend fun importSaveFromZip(
            titleId: String,
            srcZipFile: File,
            targets: Set<LocalSaveSource>,
            console: ConsolePlatform
        ): Result<Unit> {
            importedTo.add(targets)
            return importResult
        }

        override suspend fun restoreLatestBackup(titleId: String, console: ConsolePlatform): Result<Unit> {
            restoredTo.add(console to getConfiguredSources(console))
            return Result.success(Unit)
        }

        override fun getLocalBackupCount(titleId: String, console: ConsolePlatform): Int = 1
    }

    private class FakeCloudRepo : CloudSyncRepository {
        val uploadedSources = mutableListOf<LocalSaveSource>()
        var downloadedCount = 0

        override fun isConfigured(): Boolean = true
        override suspend fun listRemoteSaves(
            consoles: Set<ConsolePlatform>,
            createMissingConsoleFolders: Boolean
        ): List<RemoteSaveGame> = emptyList()

        override suspend fun uploadSaveZip(
            localSave: LocalSaveGame,
            gameName: String,
            deviceName: String,
            zipFile: File,
            existingDriveFileId: String?
        ): RemoteSaveGame {
            uploadedSources.add(localSave.source)
            return RemoteSaveGame(
                titleId = localSave.titleId,
                gameName = gameName,
                driveFileId = existingDriveFileId ?: "drive_new_id",
                lastModifiedMs = localSave.lastModifiedMs,
                totalSizeBytes = localSave.totalSizeBytes,
                fileCount = localSave.fileCount,
                contentHash = localSave.contentHash,
                sourceDeviceName = deviceName,
                uploadedAtMs = localSave.lastModifiedMs
            )
        }

        override suspend fun downloadSaveZip(driveFileId: String, destZipFile: File) {
            downloadedCount++
            destZipFile.writeText("fake-remote-zip")
        }
    }

    @Test
    fun uploadFromPeanutsNative_whenBothConfigured_uploadsToDriveAndMirrorsToEden() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE))
        val cloud = FakeCloudRepo()
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = LocalSaveGame(
                titleId = ffResonanceTitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_005_000_000L,
                totalSizeBytes = 2048L,
                fileCount = 3,
                contentHash = "hash_peanuts_v2",
                source = LocalSaveSource.PEANUTS_NATIVE,
                isMirroredAcrossAllConfiguredSources = false
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0
        )

        var recordedHash = ""
        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, hash, _, _ -> recordedHash = hash }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(LocalSaveSource.PEANUTS_NATIVE), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.PEANUTS_NATIVE), cloud.uploadedSources)
        assertEquals(listOf(setOf(LocalSaveSource.EDEN)), storage.importedTo)
        assertEquals("hash_peanuts_v2", recordedHash)
    }

    @Test
    fun upload_whenDriveSucceedsButLocalMirrorFails_recordsDriveSyncAndReportsPartialError() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE)).apply {
            importResult = Result.failure(IllegalStateException("Eden SAF write failed"))
        }
        val cloud = FakeCloudRepo()
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = LocalSaveGame(
                titleId = ffResonanceTitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_005_000_000L,
                totalSizeBytes = 2048L,
                fileCount = 3,
                contentHash = "hash_peanuts_v3",
                source = LocalSaveSource.PEANUTS_NATIVE,
                isMirroredAcrossAllConfiguredSources = false
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0
        )

        var recordedHash = ""
        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, hash, _, _ -> recordedHash = hash }
        )

        assertTrue(result.isFailure)
        assertEquals("hash_peanuts_v3", recordedHash)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Google Drive"))
    }

    @Test
    fun uploadFromPeanutsOnly_whenEdenNotConfigured_uploadsWithoutLocalMirroring() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.PEANUTS_NATIVE))
        val cloud = FakeCloudRepo()
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = LocalSaveGame(
                titleId = ffResonanceTitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_005_000_000L,
                totalSizeBytes = 2048L,
                fileCount = 3,
                contentHash = "hash_peanuts_only",
                source = LocalSaveSource.PEANUTS_NATIVE,
                isMirroredAcrossAllConfiguredSources = true
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0
        )

        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertTrue(storage.isFolderConfigured())
        assertEquals(listOf(LocalSaveSource.PEANUTS_NATIVE), storage.exportedFrom)
        assertTrue(storage.importedTo.isEmpty())
    }

    @Test
    fun download_whenBothConfiguredAndNoLocal_writesToEdenAndPeanutsNative() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE))
        val cloud = FakeCloudRepo()
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = ffResonanceTitleId,
                gameName = "Final Fantasy Resonance",
                driveFileId = "drive_ff_1",
                lastModifiedMs = 1_700_010_000_000L,
                totalSizeBytes = 4096L,
                fileCount = 4,
                contentHash = "hash_cloud_ff",
                sourceDeviceName = "AYN Odin 2",
                uploadedAtMs = 1_700_010_000_000L
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0
        )

        val result = SaveSyncOperations.downloadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(1, cloud.downloadedCount)
        assertEquals(
            listOf(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE)),
            storage.importedTo
        )
    }

    @Test
    fun download_whenLocalAlreadyMatchesRemoteButNotMirrored_mirrorsLocallyWithoutRedundantCloudDownload() =
        runBlocking {
            val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE))
            val cloud = FakeCloudRepo()
            val item = GameSyncItem(
                titleId = ffResonanceTitleId,
                displayName = "Final Fantasy Resonance",
                localSave = LocalSaveGame(
                    titleId = ffResonanceTitleId,
                    userProfileId = "prof_eden",
                    lastModifiedMs = 1_700_010_000_000L,
                    totalSizeBytes = 4096L,
                    fileCount = 4,
                    contentHash = "hash_cloud_ff",
                    source = LocalSaveSource.EDEN,
                    isMirroredAcrossAllConfiguredSources = false
                ),
                remoteSave = RemoteSaveGame(
                    titleId = ffResonanceTitleId,
                    gameName = "Final Fantasy Resonance",
                    driveFileId = "drive_ff_1",
                    lastModifiedMs = 1_700_010_000_000L,
                    totalSizeBytes = 4096L,
                    fileCount = 4,
                    contentHash = "hash_cloud_ff",
                    sourceDeviceName = "AYN Odin 2",
                    uploadedAtMs = 1_700_010_000_000L
                ),
                recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
                localBackupsCount = 0
            )

            val result = SaveSyncOperations.downloadSingleGame(
                item = item,
                cacheDir = tempFolder.root,
                storageRepo = storage,
                cloudRepo = cloud,
                getCustomGameNames = { emptyMap() },
                setCustomGameName = { _, _ -> },
                onRecordSynced = { _, _, _, _ -> }
            )

            assertTrue(result.isSuccess)
            assertEquals(0, cloud.downloadedCount)
            assertEquals(listOf(LocalSaveSource.EDEN), storage.exportedFrom)
            assertEquals(listOf(setOf(LocalSaveSource.PEANUTS_NATIVE)), storage.importedTo)
        }

    @Test
    fun scanAllSources_whenShizukuFails_preservesEdenSavesAndReturnsWarning() = runBlocking {
        val edenSave = LocalSaveGame(
            titleId = ffResonanceTitleId,
            userProfileId = "00000001000000000000000000000000",
            lastModifiedMs = 1_700_010_000_000L,
            totalSizeBytes = 4096L,
            fileCount = 4,
            contentHash = "hash_eden_only",
            source = LocalSaveSource.EDEN
        )

        val outcome = MultiSourceStorageHelper.scanAllSources(
            configuredSources = setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE),
            syncedRecords = emptyMap()
        ) { source ->
            when (source) {
                LocalSaveSource.EDEN -> "00000001000000000000000000000000" to listOf(edenSave)
                LocalSaveSource.PEANUTS_NATIVE -> throw IllegalStateException("Shizuku is not running")
                LocalSaveSource.BANANA_NATIVE,
                LocalSaveSource.ASTERWAKE,
                LocalSaveSource.ARMSX1,
                LocalSaveSource.ARMSX2,
                LocalSaveSource.ARMSX3 -> "" to emptyList()
            }
        }

        assertEquals("00000001000000000000000000000000", outcome.edenProfileId)
        assertEquals(1, outcome.saves.size)
        assertEquals(ffResonanceTitleId, outcome.saves.first().titleId)
        assertTrue(outcome.saves.first().isMirroredAcrossAllConfiguredSources)
        assertNotNull(outcome.warningMessage)
        assertTrue(outcome.warningMessage!!.contains("Peanuts Native"))
        assertTrue(outcome.warningMessage!!.contains("Shizuku is not running"))
    }

    @Test
    fun restoreLatestBackup_whenBothConfigured_restoresToAllConfiguredSources() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE))
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = null,
            remoteSave = null,
            recommendation = SyncRecommendation.IN_SYNC,
            localBackupsCount = 2
        )

        val result = SaveSyncOperations.restoreLatestBackup(item, storage)

        assertTrue(result.isSuccess)
        assertEquals(
            listOf(ConsolePlatform.SWITCH to setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE)),
            storage.restoredTo
        )
    }

    @Test
    fun unlinkOneSource_preservesOtherConfiguredSource() {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE))
        storage.setFolderUriString(null, LocalSaveSource.PEANUTS_NATIVE)

        assertTrue(storage.isFolderConfigured())
        assertEquals(setOf(LocalSaveSource.EDEN), storage.getConfiguredSources())

        storage.setFolderUriString(null, LocalSaveSource.EDEN)
        assertFalse(storage.isFolderConfigured())
    }

    @Test
    fun uploadSwitch2FromBananaNative_doesNotMirrorToSwitchEmulators() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE, LocalSaveSource.BANANA_NATIVE)
        )
        val cloud = FakeCloudRepo()
        val switch2TitleId = "0400F2C0115B6000"
        val item = GameSyncItem(
            titleId = switch2TitleId,
            displayName = "Switch 2 Game",
            localSave = LocalSaveGame(
                titleId = switch2TitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_020_000_000L,
                totalSizeBytes = 8192L,
                fileCount = 4,
                contentHash = "hash_banana_1",
                source = LocalSaveSource.BANANA_NATIVE,
                isMirroredAcrossAllConfiguredSources = true
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH_2
        )

        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(LocalSaveSource.BANANA_NATIVE), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.BANANA_NATIVE), cloud.uploadedSources)
        assertTrue(storage.importedTo.isEmpty())
    }

    @Test
    fun uploadSwitchFromPeanuts_whenBananaAlsoConfigured_mirrorsOnlyToEden() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE, LocalSaveSource.BANANA_NATIVE)
        )
        val cloud = FakeCloudRepo()
        val item = GameSyncItem(
            titleId = ffResonanceTitleId,
            displayName = "Final Fantasy Resonance",
            localSave = LocalSaveGame(
                titleId = ffResonanceTitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_005_000_000L,
                totalSizeBytes = 2048L,
                fileCount = 3,
                contentHash = "hash_peanuts_only_sw",
                source = LocalSaveSource.PEANUTS_NATIVE,
                isMirroredAcrossAllConfiguredSources = false
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH
        )

        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(setOf(LocalSaveSource.EDEN)), storage.importedTo)
    }

    @Test
    fun downloadSwitch2_whenAllSourcesConfigured_writesOnlyToBananaNative() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(LocalSaveSource.EDEN, LocalSaveSource.PEANUTS_NATIVE, LocalSaveSource.BANANA_NATIVE)
        )
        val cloud = FakeCloudRepo()
        val switch2TitleId = "0400F2C0115B6000"
        val item = GameSyncItem(
            titleId = switch2TitleId,
            displayName = "Switch 2 Game",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = switch2TitleId,
                gameName = "Switch 2 Game",
                driveFileId = "drive_sw2_1",
                lastModifiedMs = 1_700_020_000_000L,
                totalSizeBytes = 4096L,
                fileCount = 2,
                contentHash = "hash_sw2_cloud",
                sourceDeviceName = "Z Fold 8",
                uploadedAtMs = 1_700_020_000_000L,
                console = ConsolePlatform.SWITCH_2
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH_2
        )

        val result = SaveSyncOperations.downloadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(setOf(LocalSaveSource.BANANA_NATIVE)), storage.importedTo)
    }

    @Test
    fun scanAllSources_isolatesSwitchAndSwitch2MirroringStatePerConsole() = runBlocking {
        val sharedId = "0100606026F12000"
        val edenSave = LocalSaveGame(sharedId, "prof", 1_700_000_000_000L, 1024L, 1, "h_sw1", LocalSaveSource.EDEN)
        val bananaSave = LocalSaveGame(sharedId, "", 1_700_010_000_000L, 2048L, 2, "h_sw2", LocalSaveSource.BANANA_NATIVE)

        val outcome = MultiSourceStorageHelper.scanAllSources(
            configuredSources = setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.PEANUTS_NATIVE,
                LocalSaveSource.BANANA_NATIVE
            ),
            syncedRecords = emptyMap()
        ) { source ->
            when (source) {
                LocalSaveSource.EDEN -> "prof" to listOf(edenSave)
                LocalSaveSource.PEANUTS_NATIVE -> "" to emptyList()
                LocalSaveSource.BANANA_NATIVE -> "" to listOf(bananaSave)
                LocalSaveSource.ASTERWAKE,
                LocalSaveSource.ARMSX1,
                LocalSaveSource.ARMSX2,
                LocalSaveSource.ARMSX3 -> "" to emptyList()
            }
        }

        assertEquals(2, outcome.saves.size)
        val sw1 = outcome.saves.first { it.console == ConsolePlatform.SWITCH }
        val sw2 = outcome.saves.first { it.console == ConsolePlatform.SWITCH_2 }
        // Switch tiene 2 fuentes configuradas (Eden + Peanuts) y solo está en Eden -> no replicada
        assertFalse(sw1.isMirroredAcrossAllConfiguredSources)
        // Switch 2 tiene 1 fuente configurada (Banana) y está en Banana -> completamente replicada
        assertTrue(sw2.isMirroredAcrossAllConfiguredSources)
    }

    @Test
    fun syncAllRecommended_skipsRemoteDownloadForUnconfiguredConsoleWithoutError() = runBlocking {
        val storage = FakeStorageRepo(setOf(LocalSaveSource.EDEN))
        val cloud = FakeCloudRepo()
        var downloadAttempts = 0

        val switch2RemoteOnly = GameSyncItem(
            titleId = "0400F2C0115B6000",
            displayName = "Switch 2 Remote Only",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = "0400F2C0115B6000",
                gameName = "Switch 2 Remote Only",
                driveFileId = "drive_sw2_only",
                lastModifiedMs = 1_700_020_000_000L,
                totalSizeBytes = 4096L,
                fileCount = 2,
                contentHash = "hash_sw2",
                sourceDeviceName = "Z Fold 8",
                uploadedAtMs = 1_700_020_000_000L,
                console = ConsolePlatform.SWITCH_2
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH_2
        )

        val summary = SaveSyncOperations.syncAllRecommended(
            ensureLocalStability = false,
            storageRepo = storage,
            cloudRepo = cloud,
            scanForSync = { ScanForSyncResult(profileId = "prof", games = listOf(switch2RemoteOnly)) },
            uploadGame = { Result.success(Unit) },
            downloadGame = {
                downloadAttempts++
                Result.success(Unit)
            }
        )

        assertEquals(0, downloadAttempts)
        assertEquals(0, summary.downloadedCount)
        assertTrue(summary.errors.isEmpty())
    }

    @Test
    fun uploadAndDownloadPs2FromArmsX2_areIsolatedFromSwitchAndSwitch2Sources() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.PEANUTS_NATIVE,
                LocalSaveSource.BANANA_NATIVE,
                LocalSaveSource.ARMSX2
            )
        )
        val cloud = FakeCloudRepo()
        val ps2UploadItem = GameSyncItem(
            titleId = "MEMCARD_MCD001",
            displayName = "PS2 Memory Card (MCD001)",
            localSave = LocalSaveGame(
                titleId = "MEMCARD_MCD001",
                userProfileId = "",
                lastModifiedMs = 1_700_030_000_000L,
                totalSizeBytes = 8_388_608L,
                fileCount = 1,
                contentHash = "hash_ps2_mcd1",
                source = LocalSaveSource.ARMSX2,
                isMirroredAcrossAllConfiguredSources = true
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS2
        )

        val uploadResult = SaveSyncOperations.uploadSingleGame(
            item = ps2UploadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(uploadResult.isSuccess)
        assertEquals(listOf(LocalSaveSource.ARMSX2), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.ARMSX2), cloud.uploadedSources)
        assertTrue(storage.importedTo.isEmpty())

        val ps2DownloadItem = GameSyncItem(
            titleId = "SSTATE_SCUS-97399",
            displayName = "God of War (Save States)",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = "SSTATE_SCUS-97399",
                gameName = "God of War (Save States)",
                driveFileId = "drive_ps2_gow_1",
                lastModifiedMs = 1_700_040_000_000L,
                totalSizeBytes = 20_000_000L,
                fileCount = 2,
                contentHash = "hash_ps2_gow",
                sourceDeviceName = "AYN Odin 2",
                uploadedAtMs = 1_700_040_000_000L,
                console = ConsolePlatform.PS2
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS2
        )

        val downloadResult = SaveSyncOperations.downloadSingleGame(
            item = ps2DownloadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(downloadResult.isSuccess)
        assertEquals(listOf(setOf(LocalSaveSource.ARMSX2)), storage.importedTo)
    }

    @Test
    fun uploadAndDownloadPs1FromArmsX1_areIsolatedFromPs2SwitchAndSwitch2Sources() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.BANANA_NATIVE,
                LocalSaveSource.ARMSX1,
                LocalSaveSource.ARMSX2
            )
        )
        val cloud = FakeCloudRepo()
        val ps1UploadItem = GameSyncItem(
            titleId = "MEMCARD_PSXLAB_CARD1",
            displayName = "PS1 Memory Card (CARD1)",
            localSave = LocalSaveGame(
                titleId = "MEMCARD_PSXLAB_CARD1",
                userProfileId = "",
                lastModifiedMs = 1_700_030_000_000L,
                totalSizeBytes = 131_072L,
                fileCount = 1,
                contentHash = "hash_ps1_card1",
                source = LocalSaveSource.ARMSX1,
                isMirroredAcrossAllConfiguredSources = true
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS1
        )

        val uploadResult = SaveSyncOperations.uploadSingleGame(
            item = ps1UploadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(uploadResult.isSuccess)
        assertEquals(listOf(LocalSaveSource.ARMSX1), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.ARMSX1), cloud.uploadedSources)
        assertTrue(storage.importedTo.isEmpty())

        val ps1DownloadItem = GameSyncItem(
            titleId = "SSTATE_PSXLAB_1234567890ABCDEF",
            displayName = "Metal Gear Solid (Save States)",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = "SSTATE_PSXLAB_1234567890ABCDEF",
                gameName = "Metal Gear Solid (Save States)",
                driveFileId = "drive_ps1_mgs_1",
                lastModifiedMs = 1_700_040_000_000L,
                totalSizeBytes = 4_000_000L,
                fileCount = 2,
                contentHash = "hash_ps1_mgs",
                sourceDeviceName = "AYN Odin 2",
                uploadedAtMs = 1_700_040_000_000L,
                console = ConsolePlatform.PS1,
                containedTitleIds = listOf("SLUS-00594")
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS1
        )

        val downloadResult = SaveSyncOperations.downloadSingleGame(
            item = ps1DownloadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(downloadResult.isSuccess)
        assertEquals(listOf(setOf(LocalSaveSource.ARMSX1)), storage.importedTo)
    }

    @Test
    fun uploadAndDownloadPs3FromArmsX3_areIsolatedFromOtherConsoles() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.ARMSX1,
                LocalSaveSource.ARMSX2,
                LocalSaveSource.ARMSX3
            )
        )
        val cloud = FakeCloudRepo()
        val ps3UploadItem = GameSyncItem(
            titleId = "SAVEDATA_BLUS30732",
            displayName = "Portal 2",
            localSave = LocalSaveGame(
                titleId = "SAVEDATA_BLUS30732",
                userProfileId = "00000001",
                lastModifiedMs = 1_700_030_000_000L,
                totalSizeBytes = 65_536L,
                fileCount = 4,
                contentHash = "hash_ps3_portal2",
                source = LocalSaveSource.ARMSX3,
                isMirroredAcrossAllConfiguredSources = true
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS3
        )

        val uploadResult = SaveSyncOperations.uploadSingleGame(
            item = ps3UploadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(uploadResult.isSuccess)
        assertEquals(listOf(LocalSaveSource.ARMSX3), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.ARMSX3), cloud.uploadedSources)
        assertTrue(storage.importedTo.isEmpty())

        val ps3DownloadItem = GameSyncItem(
            titleId = "SSTATE_BCUS98111",
            displayName = "God of War III (Save States)",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = "SSTATE_BCUS98111",
                gameName = "God of War III (Save States)",
                driveFileId = "drive_ps3_gow3",
                lastModifiedMs = 1_700_040_000_000L,
                totalSizeBytes = 90_000_000L,
                fileCount = 2,
                contentHash = "hash_ps3_gow3",
                sourceDeviceName = "AYN Odin 2",
                uploadedAtMs = 1_700_040_000_000L,
                console = ConsolePlatform.PS3
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.PS3
        )

        val downloadResult = SaveSyncOperations.downloadSingleGame(
            item = ps3DownloadItem,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(downloadResult.isSuccess)
        assertEquals(listOf(setOf(LocalSaveSource.ARMSX3)), storage.importedTo)
    }

    @Test
    fun uploadSwitch2FromAsterwake_whenBananaAlsoConfigured_mirrorsOnlyToBananaNative() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.PEANUTS_NATIVE,
                LocalSaveSource.BANANA_NATIVE,
                LocalSaveSource.ASTERWAKE
            )
        )
        val cloud = FakeCloudRepo()
        val switch2TitleId = "0400F2C0115B6000"
        val item = GameSyncItem(
            titleId = switch2TitleId,
            displayName = "Switch 2 Game",
            localSave = LocalSaveGame(
                titleId = switch2TitleId,
                userProfileId = "",
                lastModifiedMs = 1_700_025_000_000L,
                totalSizeBytes = 8192L,
                fileCount = 4,
                contentHash = "hash_asterwake_1",
                source = LocalSaveSource.ASTERWAKE,
                isMirroredAcrossAllConfiguredSources = false
            ),
            remoteSave = null,
            recommendation = SyncRecommendation.UPLOAD_TO_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH_2
        )

        val result = SaveSyncOperations.uploadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            deviceName = "Z Fold 8",
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(listOf(LocalSaveSource.ASTERWAKE), storage.exportedFrom)
        assertEquals(listOf(LocalSaveSource.ASTERWAKE), cloud.uploadedSources)
        assertEquals(listOf(setOf(LocalSaveSource.BANANA_NATIVE)), storage.importedTo)
    }

    @Test
    fun downloadSwitch2_whenBananaAndAsterwakeConfigured_writesToBothSwitch2Sources() = runBlocking {
        val storage = FakeStorageRepo(
            setOf(
                LocalSaveSource.EDEN,
                LocalSaveSource.BANANA_NATIVE,
                LocalSaveSource.ASTERWAKE,
                LocalSaveSource.ARMSX2
            )
        )
        val cloud = FakeCloudRepo()
        val switch2TitleId = "0400F2C0115B6000"
        val item = GameSyncItem(
            titleId = switch2TitleId,
            displayName = "Switch 2 Game",
            localSave = null,
            remoteSave = RemoteSaveGame(
                titleId = switch2TitleId,
                gameName = "Switch 2 Game",
                driveFileId = "drive_sw2_both",
                lastModifiedMs = 1_700_025_000_000L,
                totalSizeBytes = 4096L,
                fileCount = 2,
                contentHash = "hash_sw2_cloud",
                sourceDeviceName = "AYN Thor",
                uploadedAtMs = 1_700_025_000_000L,
                console = ConsolePlatform.SWITCH_2
            ),
            recommendation = SyncRecommendation.DOWNLOAD_FROM_CLOUD,
            localBackupsCount = 0,
            console = ConsolePlatform.SWITCH_2
        )

        val result = SaveSyncOperations.downloadSingleGame(
            item = item,
            cacheDir = tempFolder.root,
            storageRepo = storage,
            cloudRepo = cloud,
            getCustomGameNames = { emptyMap() },
            setCustomGameName = { _, _ -> },
            onRecordSynced = { _, _, _, _ -> }
        )

        assertTrue(result.isSuccess)
        assertEquals(
            listOf(setOf(LocalSaveSource.BANANA_NATIVE, LocalSaveSource.ASTERWAKE)),
            storage.importedTo
        )
    }
}
