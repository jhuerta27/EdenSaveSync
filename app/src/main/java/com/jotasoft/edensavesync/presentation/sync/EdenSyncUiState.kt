package com.jotasoft.edensavesync.presentation.sync

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.GameSyncItem
import com.jotasoft.edensavesync.domain.model.LocalSaveSource

data class StringResource(
    @StringRes val resId: Int = 0,
    val args: List<Any> = emptyList(),
    val text: String? = null
) {
    companion object {
        operator fun invoke(@StringRes resId: Int, vararg args: Any): StringResource =
            StringResource(resId = resId, args = args.toList())

        operator fun invoke(text: String): StringResource =
            StringResource(text = text)
    }
}

@Composable
fun StringResource.asString(): String? = when {
    resId != 0 && args.isEmpty() -> stringResource(resId)
    resId != 0 -> stringResource(resId, *args.toTypedArray())
    else -> text
}

data class EdenSyncUiState(
    val deviceName: String = "",
    val folderUris: Map<LocalSaveSource, Uri> = emptyMap(),
    val activeProfileId: String = "",
    val isGoogleDriveConnected: Boolean = false,
    val isScanning: Boolean = false,
    val isSyncing: Boolean = false,
    val syncProgressMessage: StringResource? = null,
    val statusBannerMessage: StringResource? = null,
    val isStatusError: Boolean = false,
    val games: List<GameSyncItem> = emptyList(),
    val selectedConsoleFilter: ConsolePlatform? = null
) {
    val hasAnyLocalFolder: Boolean
        get() = folderUris.isNotEmpty()

    val linkedFolderCount: Int
        get() = folderUris.size

    val configuredConsoles: Set<ConsolePlatform>
        get() = folderUris.keys.map { it.console }.toSet()

    fun isSourceLinked(source: LocalSaveSource): Boolean = folderUris[source] != null

    fun isSourceViaShizuku(source: LocalSaveSource): Boolean =
        folderUris[source]?.scheme.equals("shizuku", ignoreCase = true)

    fun hasLocalFolderForConsole(console: ConsolePlatform): Boolean =
        folderUris.keys.any { it.console == console }

    val availableGameConsoles: List<ConsolePlatform>
        get() = ConsolePlatform.entries.filter { console ->
            games.any { it.console == console }
        }

    val filteredGames: List<GameSyncItem>
        get() = selectedConsoleFilter?.let { filter ->
            games.filter { it.console == filter }
        } ?: games
}
