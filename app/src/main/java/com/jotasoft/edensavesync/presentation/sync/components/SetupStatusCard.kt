package com.jotasoft.edensavesync.presentation.sync.components

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jotasoft.edensavesync.R
import com.jotasoft.edensavesync.domain.model.ConsolePlatform
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.ui.theme.AccentAmber
import com.jotasoft.edensavesync.ui.theme.AccentCyan
import com.jotasoft.edensavesync.ui.theme.AccentGreen
import com.jotasoft.edensavesync.ui.theme.AccentPurple
import com.jotasoft.edensavesync.ui.theme.BgDark
import com.jotasoft.edensavesync.ui.theme.CardBorder
import com.jotasoft.edensavesync.ui.theme.CardDark
import com.jotasoft.edensavesync.ui.theme.StatusConnectedBg
import com.jotasoft.edensavesync.ui.theme.StatusDisconnectedBg
import com.jotasoft.edensavesync.ui.theme.TextPrimary
import com.jotasoft.edensavesync.ui.theme.TextSecondary
import com.jotasoft.edensavesync.ui.theme.gamepadFocusable

@Composable
fun SetupStatusCard(
    folderUris: Map<LocalSaveSource, Uri>,
    expandedConsoles: Set<ConsolePlatform>,
    activeProfileId: String,
    driveConnected: Boolean,
    onToggleConsoleExpanded: (ConsolePlatform) -> Unit,
    onConfigureSourceClick: (LocalSaveSource) -> Unit,
    onConfigureDriveClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val linkedCount = folderUris.size

    Card(
        colors = CardDefaults.cardColors(containerColor = CardDark),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, CardBorder, RoundedCornerShape(16.dp))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sección de carpetas remotas (preparada para futuras nubes; ahora Google Drive)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.setup_column_remote),
                        color = AccentPurple,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "·",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = stringResource(
                            if (driveConnected) {
                                R.string.setup_remote_connected_count_one
                            } else {
                                R.string.setup_remote_connected_count_zero
                            }
                        ),
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }

                CloudDriveStrip(
                    isConnected = driveConnected,
                    onClick = onConfigureDriveClick
                )
            }

            HorizontalDivider(color = CardBorder.copy(alpha = 0.7f))

            // Cabecera de carpetas locales
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(start = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.setup_column_local),
                    color = AccentCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "·",
                    color = TextSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = when (linkedCount) {
                        0 -> stringResource(R.string.setup_local_linked_count_zero)
                        1 -> stringResource(R.string.setup_local_linked_count_one)
                        else -> stringResource(R.string.setup_local_linked_count_many, linkedCount)
                    },
                    color = TextSecondary,
                    fontSize = 11.sp
                )
            }

            // Plataformas desplegables con logo propio (Switch, Switch 2, y futuras PS2, PS1, PSP...)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConsolePlatform.entries.forEach { console ->
                    ConsoleAccordionSection(
                        console = console,
                        folderUris = folderUris,
                        isExpanded = console in expandedConsoles,
                        activeProfileId = if (console == ConsolePlatform.SWITCH) activeProfileId else "",
                        onToggleExpanded = { onToggleConsoleExpanded(console) },
                        onConfigureSourceClick = onConfigureSourceClick
                    )
                }
            }
        }
    }
}

@Composable
private fun ConsoleAccordionSection(
    console: ConsolePlatform,
    folderUris: Map<LocalSaveSource, Uri>,
    isExpanded: Boolean,
    activeProfileId: String,
    onToggleExpanded: () -> Unit,
    onConfigureSourceClick: (LocalSaveSource) -> Unit
) {
    val consoleSources = LocalSaveSource.forConsole(console)
    val linkedSources = consoleSources.filter { folderUris[it] != null }
    val hasLinkedSources = linkedSources.isNotEmpty()
    val consoleAccent = console.accentColor()
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        label = "ConsoleChevronRotation"
    )

    val linkedNamesSummary = linkedSources
        .map { stringResource(it.labelRes()) }
        .joinToString(" · ")

    val containerShape = RoundedCornerShape(12.dp)
    val headerShape = RoundedCornerShape(12.dp)
    val borderColor = when {
        isExpanded -> consoleAccent.copy(alpha = 0.55f)
        hasLinkedSources -> AccentGreen.copy(alpha = 0.4f)
        else -> CardBorder
    }

    Surface(
        color = BgDark.copy(alpha = 0.55f),
        shape = containerShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Cabecera clicable de la consola (logo + nombre + resumen + chevron)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(headerShape)
                    .clickable(onClick = onToggleExpanded)
                    .gamepadFocusable(shape = headerShape, onClick = onToggleExpanded)
                    .padding(horizontal = 11.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(consoleAccent.copy(alpha = 0.14f))
                        .border(1.dp, consoleAccent.copy(alpha = 0.4f), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = console.iconRes()),
                        contentDescription = stringResource(console.labelRes()),
                        tint = consoleAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(console.labelRes()),
                        color = TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (hasLinkedSources) {
                            linkedNamesSummary
                        } else {
                            stringResource(R.string.setup_local_linked_count_zero)
                        },
                        color = if (hasLinkedSources) AccentGreen else TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    color = if (hasLinkedSources) {
                        AccentGreen.copy(alpha = 0.14f)
                    } else {
                        CardDark
                    },
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(
                        1.dp,
                        if (hasLinkedSources) AccentGreen.copy(alpha = 0.45f) else CardBorder
                    )
                ) {
                    Text(
                        text = stringResource(
                            R.string.setup_console_linked_ratio,
                            linkedSources.size,
                            consoleSources.size
                        ),
                        color = if (hasLinkedSources) AccentGreen else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (isExpanded) R.string.setup_console_collapse else R.string.setup_console_expand
                    ),
                    tint = if (isExpanded) consoleAccent else TextSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(chevronRotation)
                )
            }

            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = CardBorder.copy(alpha = 0.6f))

                    consoleSources.chunked(2).forEach { rowSources ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowSources.forEach { source ->
                                val uri = folderUris[source]
                                val isConnected = uri != null
                                val isViaShizuku = uri?.scheme.equals("shizuku", ignoreCase = true)
                                SetupStatusTile(
                                    source = source,
                                    isConnected = isConnected,
                                    title = stringResource(source.labelRes()),
                                    subtitle = stringResource(
                                        when {
                                            isConnected && isViaShizuku -> R.string.setup_peanuts_folder_linked_shizuku
                                            isConnected -> R.string.setup_eden_folder_linked
                                            else -> R.string.setup_eden_folder_unlinked
                                        }
                                    ),
                                    onClick = { onConfigureSourceClick(source) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (rowSources.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }

                    if (activeProfileId.isNotBlank()) {
                        Text(
                            text = stringResource(
                                R.string.setup_profile_detected,
                                activeProfileId.take(8),
                                activeProfileId.takeLast(6)
                            ),
                            fontSize = 11.sp,
                            color = TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudDriveStrip(
    isConnected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (isConnected) AccentGreen else AccentAmber
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        color = if (isConnected) StatusConnectedBg else StatusDisconnectedBg,
        shape = shape,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .gamepadFocusable(shape = shape, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(BgDark.copy(alpha = 0.7f))
                        .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_google_drive),
                        contentDescription = stringResource(R.string.setup_drive_title),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = stringResource(R.string.setup_drive_title),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            if (isConnected) {
                                R.string.setup_drive_subtitle_connected
                            } else {
                                R.string.setup_drive_disconnected
                            }
                        ),
                        fontSize = 11.sp,
                        color = if (isConnected) TextSecondary else accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDotBadge(
                    label = stringResource(
                        if (isConnected) R.string.setup_drive_connected else R.string.setup_drive_disconnected
                    ),
                    color = accent
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun StatusDotBadge(
    label: String,
    color: Color
) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Text(
                text = label,
                color = color,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SetupStatusTile(
    source: LocalSaveSource,
    isConnected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (isConnected) AccentGreen else AccentAmber
    val shape = RoundedCornerShape(10.dp)
    Surface(
        onClick = onClick,
        color = if (isConnected) StatusConnectedBg else StatusDisconnectedBg,
        shape = shape,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
        modifier = modifier
            .clip(shape)
            .gamepadFocusable(shape = shape, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(BgDark.copy(alpha = 0.65f))
                    .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                EmulatorLogo(
                    source = source,
                    renderSize = 24.dp,
                    fallbackTint = accent,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
