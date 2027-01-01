package com.danielsapps.suite1337.ui.camera.pro

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingColor
import com.danielsapps.suite1337.core.camera.pro.FramingGridMode
import com.danielsapps.suite1337.core.camera.pro.ProCaptureFormat
import com.danielsapps.suite1337.core.camera.pro.ProResolutionTier
import com.danielsapps.suite1337.core.camera.pro.ProVideoColorProfile
import com.danielsapps.suite1337.core.camera.pro.ProVideoFps
import com.danielsapps.suite1337.core.camera.pro.ProVideoLutOutputMode
import com.danielsapps.suite1337.core.camera.pro.ProVideoMicSource
import com.danielsapps.suite1337.core.camera.pro.SelfTimerSeconds
import com.danielsapps.suite1337.core.camera.pro.SystemCameraTarget
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProCameraSettingsSheet(
    state: ProCameraUiState,
    onSelectFormat: (ProCaptureFormat) -> Unit,
    onSelectResolutionTier: (ProResolutionTier) -> Unit,
    onSelectSaveTarget: (String) -> Unit,
    onPickCustomFolder: () -> Unit,
    onSelectPeakingColor: (FocusPeakingColor) -> Unit,
    onToggleZebra: (Boolean) -> Unit,
    onToggleHistogram: (Boolean) -> Unit,
    onToggleSpiritLevel: (Boolean) -> Unit,
    onSelectFramingGrid: (FramingGridMode) -> Unit,
    onSelectSelfTimer: (SelfTimerSeconds) -> Unit,
    onTogglePalmGesture: (Boolean) -> Unit,
    onToggleVolumeShutter: (Boolean) -> Unit,
    onSelectVideoProfile: (ProVideoColorProfile) -> Unit,
    onSelectVideoFps: (ProVideoFps) -> Unit,
    onSelectMicSource: (ProVideoMicSource) -> Unit,
    onToggleVideoAudio: (Boolean) -> Unit,
    onSelectLut: (String?) -> Unit,
    onImportLut: () -> Unit,
    onSelectLutOutputMode: (ProVideoLutOutputMode) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.pro_camera_settings_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_format_label),
                options = ProCaptureFormat.entries,
                selectedOption = state.captureFormat,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectFormat
            )

            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_res_label),
                options = ProResolutionTier.entries,
                selectedOption = state.resolutionTier,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectResolutionTier
            )

            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_dest_label),
                options = state.saveTargets,
                selectedOption = state.activeSaveTarget,
                optionLabel = { it.displayLabel },
                onOptionSelected = { onSelectSaveTarget(it.id) }
            )
            OutlinedButton(
                onClick = onPickCustomFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.pro_camera_dest_pick_saf),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.pro_camera_assists_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_peaking_label),
                options = FocusPeakingColor.entries,
                selectedOption = state.peakingColor,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectPeakingColor
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_grid_label),
                options = FramingGridMode.entries,
                selectedOption = state.framingGrid,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectFramingGrid
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_timer_label),
                options = SelfTimerSeconds.entries,
                selectedOption = state.selfTimer,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectSelfTimer
            )

            SheetSwitchRow(stringResource(R.string.pro_camera_zebra_toggle), state.showZebra, onToggleZebra)
            SheetSwitchRow(stringResource(R.string.pro_camera_histogram_toggle), state.showHistogram, onToggleHistogram)
            SheetSwitchRow(stringResource(R.string.pro_camera_level_toggle), state.showSpiritLevel, onToggleSpiritLevel)
            SheetSwitchRow(
                title = stringResource(R.string.pro_camera_palm_toggle),
                checked = state.palmGestureEnabled,
                onCheckedChange = onTogglePalmGesture,
                subtitle = stringResource(R.string.pro_camera_palm_sub)
            )
            SheetSwitchRow(stringResource(R.string.pro_camera_volume_shutter_toggle), state.volumeShutterEnabled, onToggleVolumeShutter)

            HorizontalDivider()

            Text(
                text = stringResource(R.string.pro_camera_video_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_video_profile_label),
                options = ProVideoColorProfile.entries,
                selectedOption = state.videoColorProfile,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectVideoProfile
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_video_fps_label),
                options = ProVideoFps.entries,
                selectedOption = state.videoFps,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectVideoFps
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_video_mic_label),
                options = ProVideoMicSource.entries,
                selectedOption = state.videoMicSource,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectMicSource
            )
            SheetSwitchRow(stringResource(R.string.pro_camera_video_audio_toggle), state.videoAudioEnabled, onToggleVideoAudio)

            val lutOptions: List<LutEntryInfo?> = listOf(null) + state.availableLuts
            val noneLabel = stringResource(R.string.pro_camera_video_lut_none)
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_video_lut_label),
                options = lutOptions,
                selectedOption = state.selectedLut,
                optionLabel = { entry -> entry?.displayName ?: noneLabel },
                onOptionSelected = { entry -> onSelectLut(entry?.id) }
            )
            OutlinedButton(
                onClick = onImportLut,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pro_camera_video_lut_import), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.pro_camera_video_lut_output_label),
                options = ProVideoLutOutputMode.entries,
                selectedOption = state.videoLutOutputMode,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = onSelectLutOutputMode
            )

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.End)
                    .heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pro_camera_close))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SystemCameraIngestSheet(
    state: ProCameraUiState,
    hasSamsungCamera: Boolean,
    hasExpertRaw: Boolean,
    onToggleAutoImport: (Boolean) -> Unit,
    onToggleMoveOriginal: (Boolean) -> Unit,
    onLaunchTarget: (SystemCameraTarget) -> Unit,
    onStopMonitoring: () -> Unit,
    onOpenImportedShot: (android.net.Uri, String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.pro_camera_ingest_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.pro_camera_ingest_sheet_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.ingestSessionActive) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadgeChip(text = stringResource(R.string.pro_camera_ingest_monitoring))
                    TextButton(onClick = onStopMonitoring, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pro_camera_ingest_stop))
                    }
                }
            }

            SheetSwitchRow(stringResource(R.string.pro_camera_ingest_auto_import), state.ingestAutoImport, onToggleAutoImport)
            SheetSwitchRow(stringResource(R.string.pro_camera_ingest_move_original), state.ingestMoveOriginal, onToggleMoveOriginal)

            if (hasSamsungCamera) {
                Button(
                    onClick = { onLaunchTarget(SystemCameraTarget.SAMSUNG_CAMERA_200MP) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.pro_camera_ingest_launch_samsung), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (hasExpertRaw) {
                OutlinedButton(
                    onClick = { onLaunchTarget(SystemCameraTarget.SAMSUNG_EXPERT_RAW) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.pro_camera_ingest_launch_expert_raw), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(
                onClick = { onLaunchTarget(SystemCameraTarget.GENERIC_SYSTEM_CAMERA) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pro_camera_ingest_launch_system), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            if (state.importedShots.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = resources.getQuantityString(
                        R.plurals.pro_camera_ingest_banner_count,
                        state.importedShots.size,
                        state.importedShots.size
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                state.importedShots.takeLast(8).reversed().forEach { shot ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = shot.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        TextButton(
                            onClick = { onOpenImportedShot(shot.importedUri, shot.mimeType, shot.isDng) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (shot.isDng) R.string.pro_camera_develop_raw else R.string.pro_camera_open_capture
                                )
                            )
                        }
                    }
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pro_camera_close))
            }
        }
    }
}

@Composable
private fun SheetSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
