package com.danielsapps.suite1337.ui.studio

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.audio.DictationBackendChoice
import com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine
import com.danielsapps.suite1337.core.studio.audio.RecordedAudioClip
import com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder
import com.danielsapps.suite1337.core.studio.audio.VoiceMemoFormat
import com.danielsapps.suite1337.core.studio.audio.VoiceoverAudioRecorder
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StudioVoiceoverAndDictationSheet(
    playheadMs: Long,
    voiceMemoEncoder: VoiceMemoEncoder?,
    dictationEngine: OfflineVoiceDictationEngine?,
    onStartPreviewPlayback: () -> Unit,
    onPausePreviewPlayback: () -> Unit,
    onAttachVoiceover: (Uri, String, Long, Boolean, Boolean, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val recorder = remember(context) { VoiceoverAudioRecorder(context) }

    val isRecording by recorder.isRecording.collectAsStateWithLifecycle()
    val elapsedMs by recorder.elapsedMs.collectAsStateWithLifecycle()
    val rmsLevel by recorder.rmsLevel.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Voiceover, 1 = Voice Memo, 2 = Dictate
    var capturedClip by remember { mutableStateOf<RecordedAudioClip?>(null) }
    var captureOffsetMs by remember { mutableStateOf(playheadMs) }
    var autoDuck by remember { mutableStateOf(true) }
    var useGtcrnDenoise by remember { mutableStateOf(true) }
    var normalizeLufs by remember { mutableStateOf(true) }
    var memoFormat by remember { mutableStateOf(VoiceMemoFormat.M4A) }
    var backendChoice by remember { mutableStateOf(DictationBackendChoice.MOONSHINE_BASE) }
    var isProcessing by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var transcriptText by remember { mutableStateOf("") }
    var permissionDenied by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, recorder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                onPausePreviewPlayback()
                recorder.abortAndDelete()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onPausePreviewPlayback()
            recorder.close()
        }
    }

    val startCaptureNow = {
        permissionDenied = false
        statusText = null
        captureOffsetMs = playheadMs.coerceAtLeast(0L)
        val sr = if (selectedTab == 1 && memoFormat == VoiceMemoFormat.FLAC) 48_000 else 16_000
        if (selectedTab == 0) onStartPreviewPlayback()
        val ok = recorder.start(sampleRateHz = sr)
        if (!ok) {
            onPausePreviewPlayback()
            statusText = resources.getString(R.string.voice_err_mic_unavailable)
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCaptureNow() else permissionDenied = true
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = {
        onPausePreviewPlayback()
        recorder.close()
        onDismiss()
    }, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.studio_voiceover_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
                Tab(selected = selectedTab == 0, onClick = { if (!isRecording) selectedTab = 0 },
                    text = { Text(stringResource(R.string.voice_tab_voiceover), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                Tab(selected = selectedTab == 1, onClick = { if (!isRecording) selectedTab = 1 },
                    text = { Text(stringResource(R.string.voice_tab_memo), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                Tab(selected = selectedTab == 2, onClick = { if (!isRecording) selectedTab = 2 },
                    text = { Text(stringResource(R.string.voice_tab_dictate), maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }

            if (permissionDenied) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                    Text(
                        text = stringResource(R.string.voice_err_mic_denied),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Live recording level + timer
            val secs = elapsedMs / 1000L
            val timerLabel = String.format(Locale.US, "%02d:%02d", secs / 60L, secs % 60L)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (isRecording) stringResource(R.string.voice_recording_active, timerLabel)
                            else capturedClip?.let { stringResource(R.string.voice_clip_ready_fmt, it.durationMs / 1000L) }
                                ?: stringResource(R.string.voice_ready_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        if (selectedTab == 0) {
                            Text(
                                text = String.format(Locale.US, "@ %02d:%02d", (captureOffsetMs / 1000L) / 60L, (captureOffsetMs / 1000L) % 60L),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    LinearProgressIndicator(progress = { if (isRecording) rmsLevel else 0f }, modifier = Modifier.fillMaxWidth())
                }
            }

            if (selectedTab == 0 || selectedTab == 1) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.voice_opt_gtcrn_denoise), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = useGtcrnDenoise, onCheckedChange = { useGtcrnDenoise = it })
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.voice_opt_loudnorm), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = normalizeLufs, onCheckedChange = { normalizeLufs = it })
                }
            }
            if (selectedTab == 0) {
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.voice_opt_auto_duck), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = autoDuck, onCheckedChange = { autoDuck = it })
                }
            }
            if (selectedTab == 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VoiceMemoFormat.entries.forEach { fmt ->
                        SuiteFilterChip(selected = memoFormat == fmt, onClick = { memoFormat = fmt }, label = { Text(fmt.label) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
            }
            if (selectedTab == 2) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SuiteFilterChip(selected = backendChoice == DictationBackendChoice.MOONSHINE_BASE, onClick = { backendChoice = DictationBackendChoice.MOONSHINE_BASE }, label = { Text(stringResource(R.string.voice_backend_moonshine)) }, modifier = Modifier.heightIn(min = 48.dp))
                    SuiteFilterChip(selected = backendChoice == DictationBackendChoice.WHISPER_SMALL, onClick = { backendChoice = DictationBackendChoice.WHISPER_SMALL }, label = { Text(stringResource(R.string.voice_backend_whisper)) }, modifier = Modifier.heightIn(min = 48.dp))
                    SuiteFilterChip(selected = backendChoice == DictationBackendChoice.FASTER_WHISPER_LAN, onClick = { backendChoice = DictationBackendChoice.FASTER_WHISPER_LAN }, label = { Text(stringResource(R.string.voice_backend_faster_whisper)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isRecording) {
                    Button(
                        enabled = !isProcessing,
                        onClick = {
                            if (recorder.hasMicrophonePermission()) startCaptureNow()
                            else permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = null)
                        Text(" " + stringResource(
                            when (selectedTab) {
                                0 -> R.string.voice_btn_record_voiceover
                                1 -> R.string.voice_btn_record_memo
                                else -> R.string.voice_btn_dictate
                            }
                        ))
                    }
                } else {
                    Button(
                        onClick = {
                            onPausePreviewPlayback()
                            scope.launch {
                                val clip = recorder.stop()
                                capturedClip = clip
                                if (clip == null) {
                                    statusText = resources.getString(R.string.voice_err_clip_too_short)
                                } else if (selectedTab == 2 && dictationEngine != null) {
                                    isProcessing = true
                                    runCatching { dictationEngine.transcribeRecordedClip(clip, backendChoice) }
                                        .onSuccess { text ->
                                            transcriptText = text
                                            statusText = if (text.isBlank()) resources.getString(R.string.voice_err_no_speech)
                                            else resources.getString(R.string.voice_status_dictation_ready)
                                        }
                                        .onFailure { err -> statusText = err.message ?: resources.getString(R.string.voice_err_failed) }
                                    isProcessing = false
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null)
                        Text(" " + stringResource(R.string.voice_btn_stop))
                    }
                }

                val readyClip = capturedClip
                if (readyClip != null && !isRecording && !isProcessing && selectedTab == 0) {
                    OutlinedButton(
                        onClick = {
                            onAttachVoiceover(
                                Uri.fromFile(readyClip.wavFile),
                                readyClip.wavFile.name,
                                captureOffsetMs,
                                autoDuck,
                                useGtcrnDenoise,
                                normalizeLufs
                            )
                            onDismiss()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null)
                        Text(" " + stringResource(R.string.voice_btn_attach_timeline))
                    }
                }
                if (readyClip != null && !isRecording && !isProcessing && selectedTab == 1 && voiceMemoEncoder != null) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isProcessing = true
                                runCatching {
                                    voiceMemoEncoder.encodeAndSaveMemo(
                                        clip = readyClip,
                                        format = memoFormat,
                                        applyDenoise = useGtcrnDenoise,
                                        normalizeLufs = normalizeLufs
                                    )
                                }.onSuccess { savedUri ->
                                    statusText = resources.getString(R.string.voice_status_memo_saved, savedUri.lastPathSegment.orEmpty())
                                }.onFailure { err ->
                                    statusText = err.message ?: resources.getString(R.string.voice_err_failed)
                                }
                                isProcessing = false
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.voice_btn_save_memo))
                    }
                }
            }

            if (isProcessing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            if (transcriptText.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(transcriptText, style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("dictation", transcriptText))
                                statusText = resources.getString(R.string.voice_status_copied)
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                            Text(" " + stringResource(R.string.common_copy))
                        }
                    }
                }
            }

            statusText?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
