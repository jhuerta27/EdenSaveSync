package com.jotasoft.edensavesync.domain.model

data class GameSyncItem(
    val titleId: String,
    val displayName: String,
    val localSave: LocalSaveGame?,
    val remoteSave: RemoteSaveGame?,
    val recommendation: SyncRecommendation,
    val localBackupsCount: Int,
    val console: ConsolePlatform = localSave?.console ?: remoteSave?.console ?: ConsolePlatform.SWITCH
) {
    val uniqueKey: String
        get() = "${console.storageKey}:${titleId.uppercase()}"

    val containedTitleIds: List<String>
        get() = localSave?.containedTitleIds?.takeIf { it.isNotEmpty() }
            ?: remoteSave?.containedTitleIds.orEmpty()
}
