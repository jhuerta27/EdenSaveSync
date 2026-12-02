package com.jotasoft.edensavesync.domain.repository

import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import java.io.File

interface EdenStorageRepository {
    fun isFolderConfigured(): Boolean
    fun getConfiguredSources(): Set<LocalSaveSource>
    fun getConfiguredSources(console: ConsolePlatform): Set<LocalSaveSource> =
        getConfiguredSources().filter { it.console == console }.toSet()
    fun getConfiguredConsoles(): Set<ConsolePlatform> =
        getConfiguredSources().map { it.console }.toSet()
    fun getFolderUriString(source: LocalSaveSource = LocalSaveSource.EDEN): String?
    fun setFolderUriString(uriString: String?, source: LocalSaveSource = LocalSaveSource.EDEN)
    suspend fun scanLocalSaves(): Pair<String, List<LocalSaveGame>>
    suspend fun scanSingleSave(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): LocalSaveGame?
    suspend fun exportSaveToZip(
        titleId: String,
        destZipFile: File,
        preferredSource: LocalSaveSource? = null,
        console: ConsolePlatform = preferredSource?.console ?: ConsolePlatform.SWITCH
    ): Boolean
    suspend fun importSaveFromZip(
        titleId: String,
        srcZipFile: File,
        targets: Set<LocalSaveSource> = getConfiguredSources(),
        console: ConsolePlatform = targets.firstOrNull()?.console ?: ConsolePlatform.SWITCH
    ): Result<Unit>
    suspend fun restoreLatestBackup(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): Result<Unit>
    fun getLocalBackupCount(
        titleId: String,
        console: ConsolePlatform = ConsolePlatform.SWITCH
    ): Int
    fun consumeLastScanWarning(): String? = null
}
