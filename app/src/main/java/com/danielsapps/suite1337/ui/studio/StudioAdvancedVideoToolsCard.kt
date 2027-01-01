package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.studio.video.ContactSheetConfig
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioAdvancedVideoToolsCard(
    state: MediaStudioUiState,
    onOpenVoiceoverSheet: () -> Unit,
    onClearVoiceover: () -> Unit,
    onToggleChromaKey: (Boolean) -> Unit,
    onSelectChromaKeyHex: (String) -> Unit,
    onChromaKeySimilarityChange: (Float) -> Unit,
    onChromaKeyBlendChange: (Float) -> Unit,
    onToggleOpticalFlowSlowMo: (Boolean) -> Unit,
    onToggleDeflicker: (Boolean) -> Unit,
    onRunAutoTrimHighlights: () -> Unit,
    onExportContactSheet: (ContactSheetConfig) -> Unit,
    onOpenChapterEditor: () -> Unit,
    isRunningTool: Boolean = false
) {
    var showContactDialog by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.studio_adv_video_tools_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            // Voiceover Narration & Quick Actions
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenVoiceoverSheet, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Mic, contentDescription = null)
                    Text(" " + stringResource(R.string.studio_btn_record_voiceover))
                }
                if (state.capabilities.showVideoSection) {
                    OutlinedButton(enabled = !isRunningTool, onClick = onRunAutoTrimHighlights, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_btn_auto_highlights))
                    }
                    OutlinedButton(enabled = !isRunningTool, onClick = { showContactDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.GridOn, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_btn_contact_sheet))
                    }
                }
                OutlinedButton(onClick = onOpenChapterEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Bookmarks, contentDescription = null)
                    Text(" " + stringResource(R.string.chapter_editor_title))
                }
            }

            if (state.voiceoverAudioUri != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            R.string.studio_voiceover_attached_fmt,
                            state.voiceoverDisplayName ?: "voiceover.wav",
                            state.voiceoverOffsetMs / 1000L
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onClearVoiceover) {
                        Text(stringResource(R.string.common_clear))
                    }
                }
            }

            if (state.capabilities.showVideoSection) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.studio_opt_optical_flow_slowmo), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = state.smoothMotionInterpolate, onCheckedChange = onToggleOpticalFlowSlowMo)
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.studio_opt_timelapse_deflicker), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = state.timelapseDeflicker, onCheckedChange = onToggleDeflicker)
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.studio_opt_chroma_key_pip), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = state.chromaKeyEnabled, onCheckedChange = onToggleChromaKey)
                }
                if (state.chromaKeyEnabled) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SuiteFilterChip(
                            selected = state.chromaKeyHexColor.equals("00FF00", ignoreCase = true),
                            onClick = { onSelectChromaKeyHex("00FF00") },
                            label = { Text(stringResource(R.string.studio_chroma_green)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        SuiteFilterChip(
                            selected = state.chromaKeyHexColor.equals("0044FF", ignoreCase = true),
                            onClick = { onSelectChromaKeyHex("0044FF") },
                            label = { Text(stringResource(R.string.studio_chroma_blue)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    Text(stringResource(R.string.studio_chroma_similarity_fmt, String.format(Locale.US, "%.2f", state.chromaKeySimilarity)), style = MaterialTheme.typography.labelMedium)
                    SuiteSlider(value = state.chromaKeySimilarity, onValueChange = onChromaKeySimilarityChange, valueRange = 0.05f..0.60f)
                    Text(stringResource(R.string.studio_chroma_blend_fmt, String.format(Locale.US, "%.2f", state.chromaKeyBlend)), style = MaterialTheme.typography.labelMedium)
                    SuiteSlider(value = state.chromaKeyBlend, onValueChange = onChromaKeyBlendChange, valueRange = 0.0f..0.40f)
                }
            }
        }
    }

    if (showContactDialog) {
        var cols by remember { mutableIntStateOf(4) }
        var rows by remember { mutableIntStateOf(4) }
        var showTs by remember { mutableStateOf(true) }
        var usePng by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showContactDialog = false },
            title = { Text(stringResource(R.string.studio_contact_sheet_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.studio_contact_cols_fmt, cols), style = MaterialTheme.typography.bodyMedium)
                    SuiteSlider(value = cols.toFloat(), onValueChange = { cols = it.toInt().coerceIn(2, 8) }, valueRange = 2f..8f)
                    Text(stringResource(R.string.studio_contact_rows_fmt, rows), style = MaterialTheme.typography.bodyMedium)
                    SuiteSlider(value = rows.toFloat(), onValueChange = { rows = it.toInt().coerceIn(2, 12) }, valueRange = 2f..12f)
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.studio_contact_show_timestamps))
                        SuiteSwitch(checked = showTs, onCheckedChange = { showTs = it })
                    }
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.studio_contact_png_format))
                        SuiteSwitch(checked = usePng, onCheckedChange = { usePng = it })
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showContactDialog = false
                    onExportContactSheet(
                        ContactSheetConfig(
                            columns = cols,
                            rows = rows,
                            showTimestamps = showTs,
                            outputFormat = if (usePng) ImageOutputFormat.PNG else ImageOutputFormat.JPEG
                        )
                    )
                }) {
                    Text(stringResource(R.string.studio_btn_export_now))
                }
            },
            dismissButton = {
                TextButton(onClick = { showContactDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
