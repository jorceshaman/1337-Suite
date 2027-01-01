package com.danielsapps.suite1337.ui.ai.stems

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.stems.StemWorkflowPreset
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioStemsPanel(
    hasSelectedMedia: Boolean,
    selectedPreset: StemWorkflowPreset,
    vocalGainDb: Float,
    backgroundGainDb: Float,
    preferRemoteGpu: Boolean,
    isRemoteGpuAvailable: Boolean,
    isLocalStemModelInstalled: Boolean,
    isRunning: Boolean,
    progressPercent: Int,
    statusMessage: String?,
    exportProgress: MediaProgress?,
    onSelectPreset: (StemWorkflowPreset) -> Unit,
    onVocalGainChange: (Float) -> Unit,
    onBackgroundGainChange: (Float) -> Unit,
    onTogglePreferRemoteGpu: (Boolean) -> Unit,
    onOpenModelManager: (LocalAiCapability) -> Unit,
    onRunNow: () -> Unit,
    onCancelRun: () -> Unit,
    onQueueBatch: () -> Unit,
    canOpenKaraokeMixer: Boolean = false,
    onOpenKaraokeMixer: (() -> Unit)? = null,
    onLocalSendOutputs: ((List<Uri>) -> Unit)? = null,
    onDismissProgress: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.ai_stems_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!isLocalStemModelInstalled && !isRemoteGpuAvailable) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.ai_stems_model_missing_msg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    OutlinedButton(
                        onClick = { onOpenModelManager(LocalAiCapability.AUDIO_STEM_SEPARATION) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.ai_stems_btn_open_model_manager),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StemWorkflowPreset.entries.forEach { preset ->
                SuiteFilterChip(
                    selected = selectedPreset == preset,
                    enabled = !isRunning,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (selectedPreset == StemWorkflowPreset.DIALOGUE_CLARITY_VIDEO_REMIX) {
            val vocalText = String.format(Locale.US, "%+.1f", vocalGainDb)
            val bgText = String.format(Locale.US, "%+.1f", backgroundGainDb)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.ai_stems_vocal_gain_label, vocalText),
                    style = MaterialTheme.typography.labelLarge
                )
                SuiteSlider(
                    value = vocalGainDb,
                    onValueChange = onVocalGainChange,
                    valueRange = -12f..12f,
                    enabled = !isRunning
                )
                Text(
                    text = stringResource(R.string.ai_stems_bg_gain_label, bgText),
                    style = MaterialTheme.typography.labelLarge
                )
                SuiteSlider(
                    value = backgroundGainDb,
                    onValueChange = onBackgroundGainChange,
                    valueRange = -24f..6f,
                    enabled = !isRunning
                )
            }
        }

        if (isRemoteGpuAvailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.ai_stems_use_remote_gpu),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.ai_stems_use_remote_gpu_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = preferRemoteGpu,
                    enabled = !isRunning,
                    onCheckedChange = onTogglePreferRemoteGpu
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                enabled = hasSelectedMedia && !isRunning && (isLocalStemModelInstalled || (preferRemoteGpu && isRemoteGpuAvailable)),
                onClick = onRunNow,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.ai_stems_btn_run),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            OutlinedButton(
                enabled = hasSelectedMedia && !isRunning && (isLocalStemModelInstalled || (preferRemoteGpu && isRemoteGpuAvailable)),
                onClick = onQueueBatch,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Queue, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.ai_stems_btn_queue_batch),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }

        if (isRunning) {
            if (progressPercent in 1..99) {
                LinearProgressIndicator(
                    progress = { progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedButton(
                onClick = onCancelRun,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.ai_speech_btn_cancel))
            }
        }

        statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        ExportProgressCard(
            progress = exportProgress,
            onCancel = onCancelRun,
            onDismiss = onDismissProgress,
            onLocalSendOutput = onLocalSendOutputs
        )

        if (canOpenKaraokeMixer && onOpenKaraokeMixer != null) {
            Button(
                onClick = onOpenKaraokeMixer,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.stems_open_karaoke_mixer_btn),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}
