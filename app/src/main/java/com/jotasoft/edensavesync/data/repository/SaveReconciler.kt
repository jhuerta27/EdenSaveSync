package com.jotasoft.edensavesync.data.repository

import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.data.storage.AppPreferences
import com.jotasoft.edensavesync.data.storage.ArmsX1SaveLayout
import com.jotasoft.edensavesync.data.storage.ArmsX3SaveLayout
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.GameSyncItem
import com.jotasoft.edensavesync.domain.model.LocalSaveGame
import com.jotasoft.edensavesync.domain.model.RemoteSaveGame
import com.jotasoft.edensavesync.domain.model.SyncRecommendation
import com.jotasoft.edensavesync.domain.model.SyncedRecord

internal object SaveReconciler {

    fun isFallbackGameName(name: String): Boolean =
        name.startsWith("Juego de Switch") ||
            name.startsWith("Switch Game") ||
            name.startsWith("Switch 2 Game") ||
            name.startsWith("PS1 Memory Card (") ||
            name.startsWith("PS1 Save States (") ||
            name.startsWith("PS1 Save (") ||
            name.startsWith("Juego de PS1 (") ||
            name.startsWith("PS2 Memory Card (") ||
            name.startsWith("PS2 Save States (") ||
            name.startsWith("PS2 Save (") ||
            name.startsWith("Juego de PS2 (") ||
            name.startsWith("PS3 Game (") ||
            name.startsWith("PS3 Save States (") ||
            name.startsWith("PS3 Save (") ||
            name.startsWith("Juego de PS3 (") ||
            name.startsWith("Partida de PS3 (")

    fun resolvePs1SaveStateTitleFromContained(
        console: ConsolePlatform,
        titleId: String,
        containedTitleIds: List<String>
    ): String? {
        if (console != ConsolePlatform.PS1 ||
            ArmsX1SaveLayout.categoryOf(titleId) != ArmsX1SaveLayout.SaveCategory.SAVE_STATE ||
            containedTitleIds.isEmpty()
        ) {
            return null
        }
        val baseTitle = containedTitleIds.firstNotNullOfOrNull { serial ->
            GameTitleCatalog.resolveTitle(serial, ConsolePlatform.PS1)
        } ?: return null
        return "$baseTitle (Save States)"
    }

    fun resolvePs3SaveDataTitleFromContained(
        console: ConsolePlatform,
        titleId: String,
        containedTitleIds: List<String>
    ): String? {
        if (console != ConsolePlatform.PS3 ||
            ArmsX3SaveLayout.categoryOf(titleId) != ArmsX3SaveLayout.SaveCategory.SAVE_DATA ||
            containedTitleIds.isEmpty()
        ) {
            return null
        }
        return containedTitleIds.firstNotNullOfOrNull { serial ->
            GameTitleCatalog.resolveTitle(serial, ConsolePlatform.PS3)
        }
    }

    fun selectLatestLocalSave(
        candidates: List<LocalSaveGame>,
        configuredSourceCount: Int,
        syncedRecord: SyncedRecord?
    ): LocalSaveGame? {
        if (candidates.isEmpty()) return null
        val distinctSourcesCount = candidates.map { it.source }.distinct().size
        val distinctHashes = candidates.map { it.contentHash }.distinct()
        val allSameHash = distinctHashes.size == 1 && distinctHashes.first().isNotBlank()
        val isMirrored = distinctSourcesCount >= configuredSourceCount.coerceAtLeast(1) &&
            (configuredSourceCount <= 1 || allSameHash)

        val winner = when {
            candidates.size == 1 -> candidates.first()
            allSameHash -> candidates.maxByOrNull { it.lastModifiedMs } ?: candidates.first()
            syncedRecord != null && syncedRecord.contentHash.isNotBlank() -> {
                val changed = candidates.filter { it.contentHash != syncedRecord.contentHash }
                val unchanged = candidates.filter { it.contentHash == syncedRecord.contentHash }
                if (changed.isNotEmpty() && unchanged.isNotEmpty()) {
                    changed.maxByOrNull { it.lastModifiedMs } ?: changed.first()
                } else {
                    candidates.maxByOrNull { it.lastModifiedMs } ?: candidates.first()
                }
            }
            else -> candidates.maxByOrNull { it.lastModifiedMs } ?: candidates.first()
        }

        return winner.copy(isMirroredAcrossAllConfiguredSources = isMirrored)
    }

    fun mergeLocalAndRemote(
        locals: List<LocalSaveGame>,
        remotes: List<RemoteSaveGame>,
        syncedRecords: Map<String, SyncedRecord>,
        customNames: Map<String, String>,
        getLocalBackupCount: (String) -> Int
    ): List<GameSyncItem> = mergeLocalAndRemoteByConsole(
        locals = locals,
        remotes = remotes,
        syncedRecords = syncedRecords,
        customNames = customNames,
        getLocalBackupCount = { _, titleId -> getLocalBackupCount(titleId) }
    )

    fun mergeLocalAndRemoteByConsole(
        locals: List<LocalSaveGame>,
        remotes: List<RemoteSaveGame>,
        syncedRecords: Map<String, SyncedRecord>,
        customNames: Map<String, String>,
        getLocalBackupCount: (ConsolePlatform, String) -> Int
    ): List<GameSyncItem> {
        val localMap = locals.associateBy { it.console to it.titleId.uppercase() }
        val remoteMap = remotes.associateBy { it.console to it.titleId.uppercase() }
        val allKeys = (localMap.keys + remoteMap.keys).distinct()

        return allKeys.mapNotNull { (console, titleId) ->
            val local = localMap[console to titleId]
            val remote = remoteMap[console to titleId]

            // Ocultar tarjetas de memoria vacías salvo que en Google Drive exista una versión
            // distinta con partidas reales guardadas desde otro dispositivo.
            if (local != null && local.isEmptyContainer) {
                val remoteHasDifferentContent = remote != null &&
                    (local.contentHash.isBlank() || remote.contentHash != local.contentHash)
                if (!remoteHasDifferentContent) {
                    return@mapNotNull null
                }
            }

            val recordKey = AppPreferences.recordKey(console, titleId)
            val syncedRecord = syncedRecords[recordKey]

            val effectiveContained = local?.containedTitleIds?.ifEmpty { null }
                ?: remote?.containedTitleIds.orEmpty()
            val displayName = customNames[recordKey]?.takeIf { it.isNotBlank() }
                ?: GameTitleCatalog.resolveTitle(titleId, console)
                ?: resolvePs1SaveStateTitleFromContained(console, titleId, effectiveContained)
                ?: resolvePs3SaveDataTitleFromContained(console, titleId, effectiveContained)
                ?: local?.detectedTitle?.takeIf {
                    it.isNotBlank() && !isFallbackGameName(it)
                }
                ?: remote?.gameName?.takeIf {
                    it.isNotBlank() && !isFallbackGameName(it)
                }
                ?: GameTitleCatalog.resolveName(titleId, customNames, console)

            val recommendation = evaluateRecommendation(local, remote, syncedRecord)

            GameSyncItem(
                titleId = titleId,
                displayName = displayName,
                localSave = local,
                remoteSave = remote,
                recommendation = recommendation,
                localBackupsCount = getLocalBackupCount(console, titleId),
                console = console
            )
        }.sortedWith(
            compareBy<GameSyncItem> {
                when (it.recommendation) {
                    SyncRecommendation.DOWNLOAD_FROM_CLOUD -> 0
                    SyncRecommendation.UPLOAD_TO_CLOUD -> 1
                    SyncRecommendation.IN_SYNC -> 2
                }
            }.thenByDescending {
                maxOf(it.localSave?.lastModifiedMs ?: 0L, it.remoteSave?.lastModifiedMs ?: 0L)
            }
        )
    }

    fun evaluateRecommendation(
        local: LocalSaveGame?,
        remote: RemoteSaveGame?,
        syncedRecord: SyncedRecord?
    ): SyncRecommendation {
        val base = when {
            local != null && remote == null -> SyncRecommendation.UPLOAD_TO_CLOUD
            local == null && remote != null -> SyncRecommendation.DOWNLOAD_FROM_CLOUD
            local != null && remote != null -> {
                if (local.contentHash.isNotBlank() && local.contentHash == remote.contentHash) {
                    SyncRecommendation.IN_SYNC
                } else if (local.isEmptyContainer) {
                    // Nunca sobrescribir una tarjeta en la nube con una tarjeta local vacía recién creada
                    SyncRecommendation.DOWNLOAD_FROM_CLOUD
                } else if (
                    syncedRecord != null &&
                    syncedRecord.contentHash.isNotBlank() &&
                    syncedRecord.contentHash == local.contentHash
                ) {
                    // El archivo local no ha cambiado desde la última sincronización
                    if (remote.lastModifiedMs > syncedRecord.remoteTimestampMs + 2_000L) {
                        SyncRecommendation.DOWNLOAD_FROM_CLOUD
                    } else {
                        SyncRecommendation.IN_SYNC
                    }
                } else {
                    val effectiveLocalMs = if (local.lastModifiedMs > 0L) {
                        local.lastModifiedMs
                    } else {
                        syncedRecord?.localTimestampAtSyncMs ?: 0L
                    }

                    when {
                        effectiveLocalMs > remote.lastModifiedMs + 2_000L ->
                            SyncRecommendation.UPLOAD_TO_CLOUD
                        remote.lastModifiedMs > effectiveLocalMs + 2_000L &&
                            (syncedRecord == null || remote.lastModifiedMs > syncedRecord.remoteTimestampMs + 2_000L) ->
                            SyncRecommendation.DOWNLOAD_FROM_CLOUD
                        syncedRecord != null && remote.lastModifiedMs <= syncedRecord.remoteTimestampMs + 2_000L ->
                            SyncRecommendation.UPLOAD_TO_CLOUD
                        else -> SyncRecommendation.IN_SYNC
                    }
                }
            }
            else -> SyncRecommendation.IN_SYNC
        }

        if (base == SyncRecommendation.IN_SYNC &&
            local != null &&
            remote != null &&
            !local.isMirroredAcrossAllConfiguredSources
        ) {
            return SyncRecommendation.DOWNLOAD_FROM_CLOUD
        }
        return base
    }
}
