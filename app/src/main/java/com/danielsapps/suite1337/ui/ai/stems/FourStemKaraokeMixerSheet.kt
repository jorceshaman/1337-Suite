package com.danielsapps.suite1337.ui.ai.stems

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.stems.AudioStemKind
import com.danielsapps.suite1337.core.ai.stems.FourStemMixMath
import com.danielsapps.suite1337.core.ai.stems.FourStemMixdownExporter
import com.danielsapps.suite1337.core.ai.stems.FourStemSyncPreviewPlayer
import com.danielsapps.suite1337.core.ai.stems.StemChannelStrip
import com.danielsapps.suite1337.core.music.lyrics.LyricLine
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FourStemKaraokeMixerSheet(
    displayName: String,
    stemWavFiles: Map<AudioStemKind, File>,
    syncedLyrics: List<LyricLine> = emptyList(),
    exportDestinationManager: ExportDestinationManager,
    editConversionRegistry: UnifiedEditConversionRegistry?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val player = remember(stemWavFiles) { FourStemSyncPreviewPlayer(stemWavFiles) }
    val positionMs by player.positionMs.collectAsStateWithLifecycle()
    val isPlaying by player.isPlaying.collectAsStateWithLifecycle()

    var strips by remember(stemWavFiles) {
        mutableStateOf(
            FourStemMixMath.MIXER_ORDER
                .filter { it in stemWavFiles }
                .map { StemChannelStrip(kind = it, gain = 1f) }
        )
    }
    var loopStartMs by remember { mutableStateOf<Long?>(null) }
    var loopEndMs by remember { mutableStateOf<Long?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isExporting by remember { mutableStateOf(false) }

    LaunchedEffect(strips) { player.updateStrips(strips) }
    LaunchedEffect(loopStartMs, loopEndMs) { player.setAbLoop(loopStartMs, loopEndMs) }

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.close()
        }
    }

    val activeLyric = remember(syncedLyrics, positionMs) {
        syncedLyrics.lastOrNull { it.timestampMs <= positionMs }?.text
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = {
        player.close()
        onDismiss()
    }, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.stems_mixer_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(displayName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (activeLyric != null) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = activeLyric,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Quick presets
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    strips = strips.map { it.copy(muted = it.kind == AudioStemKind.VOCALS, solo = false, gain = 1f) }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_preset_karaoke)) }
                OutlinedButton(onClick = {
                    strips = strips.map { it.copy(muted = false, solo = it.kind == AudioStemKind.VOCALS, gain = 1f) }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_preset_vocals_only)) }
                OutlinedButton(onClick = {
                    strips = strips.map { it.copy(muted = it.kind != AudioStemKind.DRUMS && it.kind != AudioStemKind.BASS, solo = false, gain = 1f) }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_preset_rhythm)) }
                OutlinedButton(onClick = {
                    strips = strips.map { it.copy(muted = false, solo = false, gain = 1f) }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_preset_reset)) }
            }

            // 4 fader strips
            strips.forEachIndexed { idx, strip ->
                val labelRes = when (strip.kind) {
                    AudioStemKind.VOCALS -> R.string.stems_label_vocals
                    AudioStemKind.DRUMS -> R.string.stems_label_drums
                    AudioStemKind.BASS -> R.string.stems_label_bass
                    AudioStemKind.OTHER -> R.string.stems_label_other
                    AudioStemKind.INSTRUMENTAL -> R.string.stems_label_other
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${stringResource(labelRes)} (${(strip.gain * 100f).toInt()}%)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = strip.muted,
                            onClick = { strips = strips.toMutableList().also { it[idx] = strip.copy(muted = !strip.muted) } },
                            label = { Text("M") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = strip.solo,
                            onClick = { strips = strips.toMutableList().also { it[idx] = strip.copy(solo = !strip.solo) } },
                            label = { Text("S") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    SuiteSlider(
                        value = strip.gain,
                        onValueChange = { g -> strips = strips.toMutableList().also { it[idx] = strip.copy(gain = g) } },
                        valueRange = 0f..2f
                    )
                }
            }

            // Transport & A-B Loop
            val totalSec = player.durationMs / 1000L
            val curSec = positionMs / 1000L
            Text(String.format(Locale.US, "%02d:%02d / %02d:%02d", curSec / 60L, curSec % 60L, totalSec / 60L, totalSec % 60L), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(
                value = positionMs.toFloat(),
                onValueChange = { player.seekTo(it.toLong()) },
                valueRange = 0f..player.durationMs.coerceAtLeast(1_000L).toFloat()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { if (isPlaying) player.pause() else player.play() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = null)
                    Text(" " + stringResource(if (isPlaying) R.string.player_action_pause else R.string.player_action_play))
                }
                OutlinedButton(onClick = { loopStartMs = positionMs }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_btn_set_a)) }
                OutlinedButton(onClick = { loopEndMs = positionMs }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.stems_btn_set_b)) }
                if (loopStartMs != null || loopEndMs != null) {
                    OutlinedButton(onClick = { loopStartMs = null; loopEndMs = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_clear)) }
                }
                Button(
                    enabled = !isExporting,
                    onClick = {
                        scope.launch {
                            isExporting = true
                            runCatching {
                                FourStemMixdownExporter.exportMixdown(
                                    context = context,
                                    stemWavFiles = stemWavFiles,
                                    strips = strips,
                                    displayName = displayName,
                                    outputExt = "m4a",
                                    exportDestinationManager = exportDestinationManager,
                                    editConversionRegistry = editConversionRegistry
                                )
                            }.onSuccess {
                                statusText = resources.getString(R.string.stems_mix_exported)
                            }.onFailure { err ->
                                statusText = err.message
                            }
                            isExporting = false
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.SaveAlt, contentDescription = null)
                    Text(" " + stringResource(R.string.stems_btn_export_mix))
                }
            }
            statusText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}
