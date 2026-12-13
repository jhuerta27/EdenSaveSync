package com.jotasoft.edensavesync.presentation.sync.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jotasoft.edensavesync.R
import com.jotasoft.edensavesync.domain.model.LocalSaveSource
import com.jotasoft.edensavesync.ui.theme.AccentCyan
import com.jotasoft.edensavesync.ui.theme.AccentPurple
import com.jotasoft.edensavesync.ui.theme.DangerRed
import com.jotasoft.edensavesync.ui.theme.gamepadFocusable

private data class FolderDialogResources(
    val titleRes: Int,
    val introRes: Int,
    val optionATitleRes: Int,
    val optionAStepsRes: Int,
    val optionAButtonRes: Int,
    val optionBTitleRes: Int,
    val optionBDescRes: Int,
    val optionBButtonRes: Int
)

@Composable
fun EdenFolderSetupDialog(
    source: LocalSaveSource,
    isLinked: Boolean,
    onDismiss: () -> Unit,
    onPickDirectAndroidData: () -> Unit,
    onPickDocumentsProvider: () -> Unit,
    onUnlink: () -> Unit
) {
    val res = when (source) {
        LocalSaveSource.EDEN -> FolderDialogResources(
            titleRes = R.string.dialog_folder_title,
            introRes = R.string.dialog_folder_intro,
            optionATitleRes = R.string.dialog_folder_option_a_title,
            optionAStepsRes = R.string.dialog_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_folder_option_a_button,
            optionBTitleRes = R.string.dialog_folder_option_b_title,
            optionBDescRes = R.string.dialog_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_folder_option_b_button
        )
        LocalSaveSource.PEANUTS_NATIVE -> FolderDialogResources(
            titleRes = R.string.dialog_peanuts_folder_title,
            introRes = R.string.dialog_peanuts_folder_intro,
            optionATitleRes = R.string.dialog_peanuts_folder_option_a_title,
            optionAStepsRes = R.string.dialog_peanuts_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_peanuts_folder_option_a_button,
            optionBTitleRes = R.string.dialog_peanuts_folder_option_b_title,
            optionBDescRes = R.string.dialog_peanuts_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_peanuts_folder_option_b_button
        )
        LocalSaveSource.BANANA_NATIVE -> FolderDialogResources(
            titleRes = R.string.dialog_banana_folder_title,
            introRes = R.string.dialog_banana_folder_intro,
            optionATitleRes = R.string.dialog_banana_folder_option_a_title,
            optionAStepsRes = R.string.dialog_banana_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_banana_folder_option_a_button,
            optionBTitleRes = R.string.dialog_banana_folder_option_b_title,
            optionBDescRes = R.string.dialog_banana_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_banana_folder_option_b_button
        )
        LocalSaveSource.ASTERWAKE -> FolderDialogResources(
            titleRes = R.string.dialog_asterwake_folder_title,
            introRes = R.string.dialog_asterwake_folder_intro,
            optionATitleRes = R.string.dialog_asterwake_folder_option_a_title,
            optionAStepsRes = R.string.dialog_asterwake_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_asterwake_folder_option_a_button,
            optionBTitleRes = R.string.dialog_asterwake_folder_option_b_title,
            optionBDescRes = R.string.dialog_asterwake_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_asterwake_folder_option_b_button
        )
        LocalSaveSource.ARMSX1 -> FolderDialogResources(
            titleRes = R.string.dialog_armsx1_folder_title,
            introRes = R.string.dialog_armsx1_folder_intro,
            optionATitleRes = R.string.dialog_armsx1_folder_option_a_title,
            optionAStepsRes = R.string.dialog_armsx1_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_armsx1_folder_option_a_button,
            optionBTitleRes = R.string.dialog_armsx1_folder_option_b_title,
            optionBDescRes = R.string.dialog_armsx1_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_armsx1_folder_option_b_button
        )
        LocalSaveSource.ARMSX2 -> FolderDialogResources(
            titleRes = R.string.dialog_armsx2_folder_title,
            introRes = R.string.dialog_armsx2_folder_intro,
            optionATitleRes = R.string.dialog_armsx2_folder_option_a_title,
            optionAStepsRes = R.string.dialog_armsx2_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_armsx2_folder_option_a_button,
            optionBTitleRes = R.string.dialog_armsx2_folder_option_b_title,
            optionBDescRes = R.string.dialog_armsx2_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_armsx2_folder_option_b_button
        )
        LocalSaveSource.ARMSX3 -> FolderDialogResources(
            titleRes = R.string.dialog_armsx3_folder_title,
            introRes = R.string.dialog_armsx3_folder_intro,
            optionATitleRes = R.string.dialog_armsx3_folder_option_a_title,
            optionAStepsRes = R.string.dialog_armsx3_folder_option_a_steps,
            optionAButtonRes = R.string.dialog_armsx3_folder_option_a_button,
            optionBTitleRes = R.string.dialog_armsx3_folder_option_b_title,
            optionBDescRes = R.string.dialog_armsx3_folder_option_b_desc,
            optionBButtonRes = R.string.dialog_armsx3_folder_option_b_button
        )
    }

    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EmulatorLogo(
                        source = source,
                        renderSize = 28.dp,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(res.titleRes),
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                }
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = stringResource(res.introRes),
                        fontSize = 13.sp
                    )
                    HorizontalDivider()
                    Text(
                        text = stringResource(res.optionATitleRes),
                        fontWeight = FontWeight.SemiBold,
                        color = AccentCyan,
                        fontSize = 13.sp
                    )
                    Text(
                        text = stringResource(res.optionAStepsRes),
                        fontSize = 12.sp
                    )
                    Button(
                        onClick = onPickDocumentsProvider,
                        modifier = Modifier
                            .fillMaxWidth()
                            .gamepadFocusable(
                                shape = CircleShape,
                                onClick = onPickDocumentsProvider
                            )
                    ) {
                        Text(stringResource(res.optionAButtonRes))
                    }

                    HorizontalDivider()
                    Text(
                        text = stringResource(res.optionBTitleRes),
                        fontWeight = FontWeight.SemiBold,
                        color = AccentPurple,
                        fontSize = 13.sp
                    )
                    Text(
                        text = stringResource(res.optionBDescRes),
                        fontSize = 12.sp
                    )
                    OutlinedButton(
                        onClick = onPickDirectAndroidData,
                        modifier = Modifier
                            .fillMaxWidth()
                            .gamepadFocusable(
                                shape = CircleShape,
                                onClick = onPickDirectAndroidData
                            )
                    ) {
                        Text(stringResource(res.optionBButtonRes))
                    }

                    if (isLinked) {
                        HorizontalDivider()
                        OutlinedButton(
                            onClick = onUnlink,
                            modifier = Modifier
                                .fillMaxWidth()
                                .gamepadFocusable(
                                    shape = CircleShape,
                                    onClick = onUnlink
                                )
                        ) {
                            Text(
                                text = stringResource(R.string.dialog_folder_unlink_button),
                                color = DangerRed
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.gamepadFocusable(
                        shape = CircleShape,
                        onClick = onDismiss
                    )
                ) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }
}
