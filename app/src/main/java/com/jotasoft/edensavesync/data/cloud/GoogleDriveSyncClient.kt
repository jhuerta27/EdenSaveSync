package com.jotasoft.edensavesync.data.cloud

import android.net.Uri
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleDriveSyncClient @Inject constructor(
    private val authManager: DriveAuthManager,
    private val folderManager: DriveFolderManager,
    private val listingService: DriveSaveListingService,
    private val fileOperations: DriveFileOperations,
    private val transferClient: DriveSaveTransferClient
) {

    companion object {
        internal const val MULTIPART_MAX_BYTES = DriveSaveTransferClient.MULTIPART_MAX_BYTES
        const val MAX_DUPLICATES_TRASHED_PER_PASS = DriveFileOperations.MAX_DUPLICATES_TRASHED_PER_PASS
    }

    fun onOAuthRedirect(uri: Uri): Boolean =
        authManager.onOAuthRedirect(uri)

    suspend fun runCustomSchemeOAuthFlow(
        onOpenBrowserUrl: (String) -> Unit
    ): Result<Unit> =
        authManager.runCustomSchemeOAuthFlow(onOpenBrowserUrl)

    suspend fun ensureSyncFolderId(forceRefresh: Boolean = false): String =
        folderManager.ensureSyncFolderId(forceRefresh)

    suspend fun findConsoleFolderId(
        console: ConsolePlatform,
        forceRefresh: Boolean = false
    ): String? =
        folderManager.findConsoleFolderId(console, forceRefresh)

    suspend fun ensureConsoleFolderId(
        console: ConsolePlatform,
        forceRefresh: Boolean = false
    ): String =
        folderManager.ensureConsoleFolderId(console, forceRefresh)

    suspend fun listRemoteSaves(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): List<RemoteSaveGame> =
        listingService.listRemoteSaves(consoles, createMissingConsoleFolders)

    suspend fun listRemoteSavesWithDuplicates(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): RemoteSavesListing =
        listingService.listRemoteSavesWithDuplicates(consoles, createMissingConsoleFolders)

    suspend fun trashRemoteFiles(
        fileIds: List<String>,
        maxCount: Int = MAX_DUPLICATES_TRASHED_PER_PASS
    ): Int =
        fileOperations.trashRemoteFiles(fileIds, maxCount)

    suspend fun uploadSaveZip(
        localSave: LocalSaveGame,
        gameName: String,
        deviceName: String,
        zipFile: File,
        existingDriveFileId: String?
    ): RemoteSaveGame =
        transferClient.uploadSaveZip(
            localSave = localSave,
            gameName = gameName,
            deviceName = deviceName,
            zipFile = zipFile,
            existingDriveFileId = existingDriveFileId
        )

    suspend fun downloadSaveZip(driveFileId: String, targetZipFile: File) =
        transferClient.downloadSaveZip(driveFileId, targetZipFile)
}
