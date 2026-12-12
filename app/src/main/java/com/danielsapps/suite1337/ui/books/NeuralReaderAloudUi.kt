package com.danielsapps.suite1337.ui.books

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudState
import com.danielsapps.suite1337.core.ai.local.tts.NeuralAudiobookCodec
import com.danielsapps.suite1337.core.ai.local.tts.NeuralM4bExportOptions
import com.danielsapps.suite1337.core.ai.local.tts.NeuralTtsVoice
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NeuralAloudControlBar(
    state: LiveReaderAloudState,
    onTogglePlayPause: () -> Unit,
    onPrevSentence: () -> Unit,
    onNextSentence: () -> Unit,
    onStop: () -> Unit,
    onSelectVoice: (NeuralTtsVoice) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onOpenTtsModelManager: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val resources = LocalResources.current

    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (state.isSynthesizing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    val statusText = when {
                        state.isModelMissing -> stringResource(R.string.neural_tts_model_missing)
                        state.errorMessage != null -> stringResource(R.string.neural_tts_error_failed, state.errorMessage)
                        state.isSynthesizing -> stringResource(R.string.neural_tts_status_synthesizing)
                        state.sentences.isNotEmpty() && state.isPlaying -> stringResource(
                            R.string.neural_tts_status_speaking,
                            (state.activeSentenceIndex + 1).coerceAtMost(state.sentences.size),
                            state.sentences.size
                        )
                        state.sentences.isNotEmpty() -> stringResource(
                            R.string.neural_tts_status_paused,
                            (state.activeSentenceIndex + 1).coerceAtMost(state.sentences.size),
                            state.sentences.size
                        )
                        else -> stringResource(R.string.reader_aloud_bar_title)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.errorMessage != null || state.isModelMissing) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    state.activeChunk?.text?.takeIf { !state.isModelMissing && state.errorMessage == null }?.let { snippet ->
                        Text(
                            text = snippet,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = stringResource(R.string.neural_tts_voice_label)
                    )
                }
                IconButton(onClick = onStop, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.reader_aloud_cd_stop)
                    )
                }
            }

            if (state.isModelMissing) {
                OutlinedButton(
                    onClick = onOpenTtsModelManager,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.neural_tts_open_model_manager),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = onPrevSentence, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.reader_aloud_cd_prev)
                        )
                    }
                    IconButton(onClick = onTogglePlayPause, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(
                                if (state.isPlaying) R.string.reader_aloud_cd_pause
                                else R.string.reader_aloud_cd_play
                            )
                        )
                    }
                    IconButton(onClick = onNextSentence, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.reader_aloud_cd_next)
                        )
                    }
                    if (state.sentences.isNotEmpty()) {
                        Text(
                            text = stringResource(
                                R.string.reader_aloud_sentence_counter,
                                (state.activeSentenceIndex + 1).coerceAtMost(state.sentences.size),
                                state.sentences.size
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically).padding(start = 4.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (expanded) {
                SettingsDropdownRow(
                    title = stringResource(R.string.neural_tts_voice_label),
                    options = NeuralTtsVoice.entries,
                    selectedOption = state.selectedVoice,
                    optionLabel = { voice -> resources.getString(voice.labelRes) },
                    onOptionSelected = onSelectVoice
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.neural_tts_speed_label),
                    options = NeuralTtsVoice.SPEED_PRESETS,
                    selectedOption = NeuralTtsVoice.SPEED_PRESETS.minByOrNull { kotlin.math.abs(it - state.speed) } ?: 1.0f,
                    optionLabel = { s -> resources.getString(R.string.neural_tts_speed_value, formatSpeed(s)) },
                    onOptionSelected = onSelectSpeed
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenerateNeuralM4bSheet(
    initialTitle: String,
    initialVoice: NeuralTtsVoice = NeuralTtsVoice.DEFAULT,
    initialSpeed: Float = 1.0f,
    isTtsModelAvailable: Boolean = true,
    onOpenTtsModelManager: () -> Unit = {},
    onDismiss: () -> Unit,
    onConfirm: (NeuralM4bExportOptions) -> Unit
) {
    var titleDraft by remember(initialTitle) {
        mutableStateOf(initialTitle.substringBeforeLast('.').ifBlank { "Audiobook" })
    }
    var selectedVoice by remember { mutableStateOf(initialVoice) }
    var selectedSpeed by remember { mutableFloatStateOf(initialSpeed.coerceIn(0.5f, 2.5f)) }
    var selectedCodec by remember { mutableStateOf(NeuralAudiobookCodec.AAC) }
    var exportSrt by remember { mutableStateOf(false) }
    var exportSmil by remember { mutableStateOf(false) }

    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.reader_m4b_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.reader_m4b_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!isTtsModelAvailable) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.reader_m4b_model_missing_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenTtsModelManager()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.reader_m4b_open_models_btn),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = titleDraft,
                onValueChange = { titleDraft = it },
                label = { Text(stringResource(R.string.reader_m4b_output_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            SettingsDropdownRow(
                title = stringResource(R.string.neural_tts_voice_label),
                options = NeuralTtsVoice.entries,
                selectedOption = selectedVoice,
                optionLabel = { voice -> resources.getString(voice.labelRes) },
                onOptionSelected = { selectedVoice = it }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.neural_tts_speed_label),
                options = NeuralTtsVoice.SPEED_PRESETS,
                selectedOption = NeuralTtsVoice.SPEED_PRESETS.minByOrNull { kotlin.math.abs(it - selectedSpeed) } ?: 1.0f,
                optionLabel = { s -> resources.getString(R.string.neural_tts_speed_value, formatSpeed(s)) },
                onOptionSelected = { selectedSpeed = it }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.reader_m4b_codec_label),
                options = NeuralAudiobookCodec.entries,
                selectedOption = selectedCodec,
                optionLabel = { codec -> resources.getString(codec.labelRes) },
                onOptionSelected = { selectedCodec = it }
            )

            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = exportSrt, onCheckedChange = { exportSrt = it })
                Text(
                    text = stringResource(R.string.reader_m4b_sidecar_srt),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = exportSmil, onCheckedChange = { exportSmil = it })
                Text(
                    text = stringResource(R.string.reader_m4b_sidecar_smil),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(android.R.string.cancel))
                }
                Button(
                    enabled = isTtsModelAvailable,
                    onClick = {
                        onConfirm(
                            NeuralM4bExportOptions(
                                outputTitle = titleDraft.trim().ifBlank { "Audiobook" },
                                voice = selectedVoice,
                                speed = selectedSpeed,
                                codec = selectedCodec,
                                exportSrtSidecar = exportSrt,
                                exportSmilSidecar = exportSmil
                            )
                        )
                        onDismiss()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.reader_m4b_start_btn),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private fun formatSpeed(speed: Float): String {
    val raw = String.format(Locale.US, "%.2f", speed)
    return raw.trimEnd('0').trimEnd('.')
}
