package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.data.presets.CustomFfmpegPreset

/**
 * Optional Power-User FFmpeg Console & User Presets sheet.
 * Substitutes `{input}` and `{output}` tokens cleanly and routes through [MediaJob.CustomFfmpegCommand]
 * so all exports still honor [ExportDestinationManager] non-destructively.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FfmpegConsoleSheet(
    presets: List<CustomFfmpegPreset>,
    hasInputFile: Boolean,
    isRunning: Boolean,
    logPreview: String?,
    onRunNow: (argumentsTemplate: String, container: ContainerFormat) -> Unit,
    onQueueJob: (argumentsTemplate: String, container: ContainerFormat) -> Unit,
    onSavePreset: (name: String, argumentsTemplate: String, container: ContainerFormat) -> Unit,
    onDeletePreset: (presetId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var argsText by remember {
        mutableStateOf("-y -i {input} -map 0 -c copy {output}")
    }
    var selectedContainer by remember { mutableStateOf(ContainerFormat.MKV) }
    var presetName by remember { mutableStateOf("") }

    val availableContainers = remember {
        listOf(
            ContainerFormat.MKV,
            ContainerFormat.MP4,
            ContainerFormat.WEBM,
            ContainerFormat.MOV,
            ContainerFormat.M4A,
            ContainerFormat.OPUS,
            ContainerFormat.FLAC,
            ContainerFormat.MP3,
            ContainerFormat.WAV,
            ContainerFormat.GIF,
            ContainerFormat.WEBP
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ffmpeg_console_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.ffmpeg_console_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = stringResource(R.string.ffmpeg_console_presets),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                presets.forEach { preset ->
                    val presetDisplayName = preset.builtInNameRes()?.let { stringResource(it) } ?: preset.name
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = argsText == preset.argumentsTemplate,
                            onClick = {
                                argsText = preset.argumentsTemplate
                                selectedContainer = ContainerFormat.entries.firstOrNull {
                                    it.extension.equals(preset.outputExtension, ignoreCase = true)
                                } ?: ContainerFormat.MKV
                            },
                            label = { Text(presetDisplayName) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        if (!preset.isBuiltIn) {
                            IconButton(onClick = { onDeletePreset(preset.id) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.ffmpeg_console_delete_preset_cd, presetDisplayName)
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.ffmpeg_console_output_container),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableContainers.forEach { format ->
                    FilterChip(
                        selected = selectedContainer == format,
                        onClick = { selectedContainer = format },
                        label = { Text(stringResource(R.string.ffmpeg_console_ext_chip, format.extension)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            OutlinedTextField(
                value = argsText,
                onValueChange = { argsText = it },
                label = { Text(stringResource(R.string.ffmpeg_console_args_label)) },
                minLines = 3,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text(stringResource(R.string.ffmpeg_console_preset_name_label)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        if (presetName.isNotBlank() && argsText.isNotBlank()) {
                            onSavePreset(presetName.trim(), argsText.trim(), selectedContainer)
                            presetName = ""
                        }
                    },
                    enabled = presetName.isNotBlank() && argsText.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = null)
                    Text(" " + stringResource(R.string.ffmpeg_console_save))
                }
            }

            if (!logPreview.isNullOrBlank()) {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.ffmpeg_console_last_output),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = logPreview,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = { onRunNow(argsText.trim(), selectedContainer) },
                    enabled = hasInputFile && argsText.isNotBlank() && !isRunning,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text(
                        " " + stringResource(
                            if (isRunning) R.string.ffmpeg_console_running else R.string.ffmpeg_console_run
                        )
                    )
                }
                OutlinedButton(
                    onClick = { onQueueJob(argsText.trim(), selectedContainer) },
                    enabled = hasInputFile && argsText.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PlaylistAdd, contentDescription = null)
                    Text(" " + stringResource(R.string.ffmpeg_console_queue))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
