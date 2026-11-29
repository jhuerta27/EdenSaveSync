package com.jotasoft.edensavesync.domain.repository

import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSavesListing
import java.io.File

interface CloudSyncRepository {
    fun isConfigured(): Boolean
    suspend fun listRemoteSaves(): List<RemoteSaveGame>
    suspend fun listRemoteSavesWithDuplicates(): RemoteSavesListing =
        RemoteSavesListing(saves = listRemoteSaves(), staleDuplicateFileIds = emptyList())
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
