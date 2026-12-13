package com.jotasoft.edensavesync.presentation.sync.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.jotasoft.edensavesync.R
import com.jotasoft.edensavesync.data.catalog.GameTitleCatalog
import com.jotasoft.edensavesync.data.storage.ArmsX2SaveLayout
import com.jotasoft.edensavesync.data.storage.EdenStorageManager
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.GameSyncItem
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.ui.theme.AccentCyan
import com.jotasoft.edensavesync.ui.theme.ConsolePs2Accent
import com.jotasoft.edensavesync.ui.theme.ConsoleSwitch2Accent
import com.jotasoft.edensavesync.ui.theme.ConsoleSwitchAccent

@StringRes
fun ConsolePlatform.labelRes(): Int = when (this) {
    ConsolePlatform.SWITCH -> R.string.console_name_switch
    ConsolePlatform.SWITCH_2 -> R.string.console_name_switch_2
    ConsolePlatform.PS2 -> R.string.console_name_ps2
}

@DrawableRes
fun ConsolePlatform.iconRes(): Int = when (this) {
    ConsolePlatform.SWITCH -> R.drawable.ic_console_switch
    ConsolePlatform.SWITCH_2 -> R.drawable.ic_console_switch2
    ConsolePlatform.PS2 -> R.drawable.ic_console_ps2
}

fun ConsolePlatform.accentColor(): Color = when (this) {
    ConsolePlatform.SWITCH -> ConsoleSwitchAccent
    ConsolePlatform.SWITCH_2 -> ConsoleSwitch2Accent
    ConsolePlatform.PS2 -> ConsolePs2Accent
}

@StringRes
fun LocalSaveSource.labelRes(): Int = when (this) {
    LocalSaveSource.EDEN -> R.string.source_label_eden
    LocalSaveSource.PEANUTS_NATIVE -> R.string.source_label_peanuts
    LocalSaveSource.BANANA_NATIVE -> R.string.source_label_banana
    LocalSaveSource.ASTERWAKE -> R.string.source_label_asterwake
    LocalSaveSource.ARMSX2 -> R.string.source_label_armsx2
}

fun LocalSaveSource.candidatePackages(): List<String> = when (this) {
    LocalSaveSource.EDEN -> EdenStorageManager.EDEN_PACKAGES
    LocalSaveSource.PEANUTS_NATIVE -> listOf(EdenStorageManager.PEANUTS_PACKAGE)
    LocalSaveSource.BANANA_NATIVE -> listOf(EdenStorageManager.BANANA_PACKAGE)
    LocalSaveSource.ASTERWAKE -> listOf(EdenStorageManager.ASTERWAKE_PACKAGE)
    LocalSaveSource.ARMSX2 -> listOf(EdenStorageManager.ARMSX2_PACKAGE)
}

/**
 * Muestra el icono original de la app del emulador si está instalada en el dispositivo,
 * o el icono estándar de carpeta si no está instalada.
 */
@Composable
fun EmulatorLogo(
    source: LocalSaveSource,
    modifier: Modifier = Modifier,
    renderSize: Dp = 28.dp,
    fallbackTint: Color = AccentCyan
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val pixelSize = remember(density, renderSize) {
        with(density) { renderSize.roundToPx().coerceAtLeast(72) }
    }
    val installedIconBitmap: ImageBitmap? = remember(source, pixelSize) {
        val pm = context.packageManager
        source.candidatePackages().firstNotNullOfOrNull { pkg ->
            runCatching {
                pm.getApplicationIcon(pkg)
                    .toBitmap(width = pixelSize, height = pixelSize)
                    .asImageBitmap()
            }.getOrNull()
        }
    }

    val description = stringResource(source.labelRes())
    if (installedIconBitmap != null) {
        Image(
            bitmap = installedIconBitmap,
            contentDescription = description,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(7.dp))
        )
    } else {
        Icon(
            imageVector = Icons.Default.FolderOpen,
            contentDescription = description,
            tint = fallbackTint,
            modifier = modifier
        )
    }
}

@Composable
fun resolveLocalizedDisplayTitle(item: GameSyncItem): String {
    val catalogTitle = GameTitleCatalog.resolveTitle(item.titleId, item.console)
    return when {
        item.displayName.startsWith("Switch 2 Game (") ||
            item.displayName.startsWith("Juego de Switch 2 (") ->
            stringResource(R.string.switch2_game_fallback, item.titleId)
        item.displayName.startsWith("Switch Game (") ||
            item.displayName.startsWith("Juego de Switch (") ->
            stringResource(
                if (item.console == ConsolePlatform.SWITCH_2) {
                    R.string.switch2_game_fallback
                } else {
                    R.string.switch_game_fallback
                },
                item.titleId
            )
        item.displayName.startsWith("PS2 Memory Card (") ->
            stringResource(
                R.string.ps2_memcard_fallback,
                ArmsX2SaveLayout.extractInnerKey(item.titleId)
            )
        item.displayName.startsWith("PS2 Save States (") ->
            stringResource(
                R.string.ps2_sstate_fallback,
                ArmsX2SaveLayout.extractInnerKey(item.titleId)
            )
        item.displayName.startsWith("PS2 Save (") ->
            stringResource(R.string.ps2_game_fallback, item.titleId)
        item.console == ConsolePlatform.PS2 &&
            catalogTitle == item.displayName &&
            item.displayName.endsWith(" (Memory Card)") ->
            stringResource(
                R.string.ps2_memcard_named,
                item.displayName.removeSuffix(" (Memory Card)")
            )
        item.console == ConsolePlatform.PS2 &&
            catalogTitle == item.displayName &&
            item.displayName.endsWith(" (Save States)") ->
            stringResource(
                R.string.ps2_sstates_named,
                item.displayName.removeSuffix(" (Save States)")
            )
        else -> item.displayName
    }
}
