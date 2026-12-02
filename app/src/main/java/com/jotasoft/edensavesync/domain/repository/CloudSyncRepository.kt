package com.jotasoft.edensavesync.domain.repository

import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import java.io.File

interface CloudSyncRepository {
    fun isConfigured(): Boolean
    suspend fun listRemoteSaves(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): List<RemoteSaveGame>
    suspend fun listRemoteSavesWithDuplicates(
        consoles: Set<ConsolePlatform> = ConsolePlatform.entries.toSet(),
        createMissingConsoleFolders: Boolean = false
    ): RemoteSavesListing =
        RemoteSavesListing(
            saves = listRemoteSaves(consoles, createMissingConsoleFolders),
            staleDuplicateFileIds = emptyList()
        )
    suspend fun trashRemoteFiles(fileIds: List<String>): Int = 0
    suspend fun uploadSaveZip(
        localSave: LocalSaveGame,
        gameName: String,
        deviceName: String,
        zipFile: File,
        existingDriveFileId: String?
    ): RemoteSaveGame
    suspend fun downloadSaveZip(driveFileId: String, destZipFile: File)
}
