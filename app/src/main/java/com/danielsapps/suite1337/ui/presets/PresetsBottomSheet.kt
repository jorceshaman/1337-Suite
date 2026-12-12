package com.danielsapps.suite1337.ui.presets

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.data.presets.ExportPreset
import com.danielsapps.suite1337.ui.settings.labelRes

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PresetsBottomSheet(
    presets: List<ExportPreset>,
    ffmpegAvailable: Boolean,
    currentVideoCodec: VideoCodecOption,
    currentAudioCodec: AudioCodecOption,
    currentContainer: ContainerFormat,
    currentTargetHeightPx: Int?,
    currentTargetSizeMbInput: String,
    onSelectPreset: (ExportPreset) -> Unit,
    onSaveCustomPreset: (ExportPreset) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var showCreateForm by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }
    var selectedVideo by remember { mutableStateOf(currentVideoCodec) }
    var selectedAudio by remember { mutableStateOf(currentAudioCodec) }
    var selectedHeight by remember { mutableStateOf(currentTargetHeightPx) }
    var targetMbText by remember { mutableStateOf(currentTargetSizeMbInput) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.presets_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                OutlinedButton(
                    onClick = { showCreateForm = !showCreateForm },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (showCreateForm) R.string.presets_hide_form else R.string.presets_new_preset
                        )
                    )
                }
            }

            if (showCreateForm) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.presets_create_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedTextField(
                            value = presetName,
                            onValueChange = { presetName = it },
                            label = { Text(stringResource(R.string.presets_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(stringResource(R.string.presets_video_codec), style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            VideoCodecOption.entries.forEach { v ->
                                FilterChip(
                                    selected = selectedVideo == v,
                                    onClick = { selectedVideo = v },
                                    label = { Text(stringResource(v.labelRes).substringBefore(" (")) }
                                )
                            }
                        }

                        Text(stringResource(R.string.presets_audio_codec), style = MaterialTheme.typography.labelMedium)
                        val audioChoices = buildList {
                            add(AudioCodecOption.MATCH_SOURCE)
                            add(AudioCodecOption.AAC)
                            if (ffmpegAvailable) {
                                add(AudioCodecOption.OPUS)
                                add(AudioCodecOption.MP3)
                            }
                            add(AudioCodecOption.MUTE)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            audioChoices.forEach { a ->
                                FilterChip(
                                    selected = selectedAudio == a,
                                    onClick = { selectedAudio = a },
                                    label = { Text(stringResource(a.labelRes).substringBefore(" (")) }
                                )
                            }
                        }

                        Text(stringResource(R.string.presets_resolution), style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                null to stringResource(R.string.studio_orig_aspect_plain),
                                2160 to stringResource(R.string.studio_res_p, 2160),
                                1080 to stringResource(R.string.studio_res_p, 1080),
                                720 to stringResource(R.string.studio_res_p, 720),
                                480 to stringResource(R.string.studio_res_p, 480)
                            ).forEach { (h, label) ->
                                FilterChip(
                                    selected = selectedHeight == h,
                                    onClick = { selectedHeight = h },
                                    label = { Text(label) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = targetMbText,
                            onValueChange = { targetMbText = it },
                            label = { Text(stringResource(R.string.presets_max_mb_label)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )

                        val defaultCustomName = stringResource(R.string.presets_custom_default_name)
                        Button(
                            onClick = {
                                val cleanName = presetName.trim().ifBlank { defaultCustomName }
                                val container = if (selectedAudio == AudioCodecOption.OPUS) {
                                    ContainerFormat.MKV
                                } else {
                                    currentContainer
                                }
                                val created = ExportPreset(
                                    name = cleanName,
                                    videoCodec = selectedVideo,
                                    audioCodec = selectedAudio,
                                    containerFormat = container,
                                    targetHeightPx = selectedHeight,
                                    targetSizeMb = targetMbText.trim().toDoubleOrNull()
                                        ?.takeIf { it > 0.1 }
                                )
                                onSaveCustomPreset(created)
                                presetName = ""
                                showCreateForm = false
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.presets_save_btn))
                        }
                    }
                }
                HorizontalDivider()
            }

            presets.forEach { preset ->
                val requiresUnavailableFfmpeg = !ffmpegAvailable &&
                    (preset.audioCodec == AudioCodecOption.OPUS ||
                        preset.audioCodec == AudioCodecOption.MP3 ||
                        preset.containerFormat.requiresFfmpeg)

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !requiresUnavailableFfmpeg) {
                            onSelectPreset(preset)
                        },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preset.builtInNameRes()?.let { stringResource(it) } ?: preset.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = preset.summaryUiText().asString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!preset.isBuiltIn) {
                            IconButton(onClick = { onDeleteCustomPreset(preset.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.presets_delete_cd)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
