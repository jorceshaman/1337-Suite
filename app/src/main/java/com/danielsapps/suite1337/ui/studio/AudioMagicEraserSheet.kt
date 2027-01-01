package com.danielsapps.suite1337.ui.studio

import android.net.Uri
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserEngine
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserGains
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserMixer
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserOutputCodec
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserPreset
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserSession
import com.danielsapps.suite1337.core.studio.audio.LiveStemPreviewPlayer
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioMagicEraserSheet(
    engine: AudioMagicEraserEngine,
    sourceUri: Uri,
    displayName: String,
    isVideoSource: Boolean,
    videoParametersAreOriginal: Boolean,
    onOpenModelManager: ((LocalAiCapability) -> Unit)? = null,
    onExported: (Uri) -> Unit = {},
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var hasGtcrn by remember { mutableStateOf(false) }
    var hasStems by remember { mutableStateOf(false) }
    var session by remember { mutableStateOf<AudioMagicEraserSession?>(null) }
    var previewPlayer by remember { mutableStateOf<LiveStemPreviewPlayer?>(null) }
    var isPreviewPlaying by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    var progressPct by remember { mutableIntStateOf(0) }
    var statusRes by remember { mutableStateOf<Int?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var exportedUri by remember { mutableStateOf<Uri?>(null) }

    var gains by remember { mutableStateOf(AudioMagicEraserGains()) }
    var activePreset by remember { mutableStateOf<AudioMagicEraserPreset?>(AudioMagicEraserPreset.ORIGINAL) }
    var outputCodec by remember { mutableStateOf(AudioMagicEraserOutputCodec.AAC) }

    LaunchedEffect(engine) {
        hasGtcrn = engine.hasGtcrnModel()
        hasStems = engine.hasStemModel()
    }

    LaunchedEffect(gains) {
        previewPlayer?.updateGains(gains)
    }

    DisposableEffect(Unit) {
        onDispose {
            previewPlayer?.close()
            previewPlayer = null
            session?.close()
            session = null
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.audio_magic_eraser_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.audio_magic_eraser_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Model readiness badges & shortcut
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusBadgeChip(
                    text = stringResource(R.string.audio_magic_eraser_model_gtcrn) +
                        if (hasGtcrn) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                )
                StatusBadgeChip(
                    text = stringResource(R.string.audio_magic_eraser_model_stems) +
                        if (hasStems) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                )
                if (isVideoSource && videoParametersAreOriginal) {
                    StatusBadgeChip(text = stringResource(R.string.audio_magic_eraser_remux_badge))
                }
            }
            if ((!hasGtcrn || !hasStems) && onOpenModelManager != null) {
                OutlinedButton(
                    onClick = {
                        onOpenModelManager(
                            if (!hasGtcrn) LocalAiCapability.SPEECH_DENOISING else LocalAiCapability.AUDIO_STEM_SEPARATION
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Text(" " + stringResource(R.string.audio_magic_eraser_download_models))
                }
            }

            // Analyze button
            Button(
                onClick = {
                    if (isBusy) return@Button
                    previewPlayer?.close(); previewPlayer = null; isPreviewPlaying = false
                    session?.close(); session = null
                    isBusy = true; errorText = null; exportedUri = null
                    scope.launch {
                        runCatching {
                            engine.analyzeMedia(sourceUri, displayName, isVideoSource) { res, pct ->
                                statusRes = res; progressPct = pct
                            }
                        }.onSuccess { analyzed ->
                            session = analyzed
                            statusRes = R.string.audio_magic_eraser_status_ready
                            progressPct = 100
                        }.onFailure { err ->
                            errorText = err.message
                        }
                        isBusy = false
                    }
                },
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(
                    stringResource(
                        if (session == null) R.string.audio_magic_eraser_analyze_btn
                        else R.string.audio_magic_eraser_reanalyze_btn
                    )
                )
            }

            if (isBusy) {
                LinearProgressIndicator(progress = { (progressPct / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
            statusRes?.let { res ->
                Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            session?.let { s ->
                Text(
                    text = stringResource(R.string.audio_magic_eraser_engine_fmt, s.engineLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            errorText?.let { msg ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.audio_magic_eraser_err_failed, msg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            val currentSession = session
            if (currentSession != null) {
                HorizontalDivider()
                // 1-Tap Presets
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AudioMagicEraserPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = activePreset == preset,
                            onClick = {
                                activePreset = preset
                                gains = preset.gains
                            },
                            label = { Text(stringResource(preset.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                // 3 Independent Stem Faders (-∞ dB Mute .. +6 dB Boost)
                StemGainFaderRow(
                    label = stringResource(R.string.audio_magic_eraser_stem_speech),
                    dbValue = gains.speechDb,
                    onChange = { v -> activePreset = null; gains = gains.copy(speechDb = v) }
                )
                StemGainFaderRow(
                    label = stringResource(R.string.audio_magic_eraser_stem_music),
                    dbValue = gains.musicDb,
                    onChange = { v -> activePreset = null; gains = gains.copy(musicDb = v) }
                )
                StemGainFaderRow(
                    label = stringResource(R.string.audio_magic_eraser_stem_ambient),
                    dbValue = gains.ambientDb,
                    onChange = { v -> activePreset = null; gains = gains.copy(ambientDb = v) }
                )

                // Codec selector
                StudioDropdown(
                    label = stringResource(R.string.audio_magic_eraser_codec_label),
                    options = AudioMagicEraserOutputCodec.entries.map {
                        StudioOption(it, stringResource(it.labelRes))
                    },
                    selected = outputCodec,
                    onSelect = { outputCodec = it }
                )

                // Live Preview & Export Row
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (isPreviewPlaying) {
                                previewPlayer?.stop()
                                isPreviewPlaying = false
                            } else {
                                val player = previewPlayer ?: LiveStemPreviewPlayer(currentSession).also { previewPlayer = it }
                                player.updateGains(gains)
                                isPreviewPlaying = true
                                player.start(onStopped = { isPreviewPlaying = false })
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(if (isPreviewPlaying) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null)
                        Text(
                            " " + stringResource(
                                if (isPreviewPlaying) R.string.audio_magic_eraser_preview_stop
                                else R.string.audio_magic_eraser_preview_play
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = {
                            if (isBusy) return@Button
                            previewPlayer?.stop(); isPreviewPlaying = false
                            isBusy = true; errorText = null; statusRes = R.string.audio_magic_eraser_status_remuxing; progressPct = 55
                            scope.launch {
                                runCatching {
                                    engine.exportRemixed(currentSession, gains, outputCodec, videoParametersAreOriginal)
                                }.onSuccess { saved ->
                                    exportedUri = saved
                                    progressPct = 100
                                    onExported(saved)
                                }.onFailure { err ->
                                    errorText = err.message
                                }
                                isBusy = false
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Text(" " + stringResource(R.string.audio_magic_eraser_export_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            exportedUri?.let { uri ->
                Text(
                    text = stringResource(R.string.audio_magic_eraser_status_saved, uri.lastPathSegment ?: "export"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun StemGainFaderRow(
    label: String,
    dbValue: Float,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
            val valText = if (dbValue <= -59.5f) {
                stringResource(R.string.audio_magic_eraser_mute_label)
            } else {
                stringResource(R.string.audio_magic_eraser_db_fmt, AudioMagicEraserMixer.formatGainLabel(dbValue))
            }
            Text(valText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        SuiteSlider(
            value = dbValue,
            onValueChange = { onChange(it) },
            valueRange = AudioMagicEraserGains.MUTE_DB..AudioMagicEraserGains.MAX_BOOST_DB
        )
    }
}
