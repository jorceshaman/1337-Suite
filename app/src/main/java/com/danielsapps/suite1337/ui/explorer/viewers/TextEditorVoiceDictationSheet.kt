package com.danielsapps.suite1337.ui.explorer.viewers

import android.Manifest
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
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
fun TextEditorVoiceDictationSheet(
    documentSourceUri: String?,
    isHiddenOrVault: Boolean,
    dictationEngine: OfflineVoiceDictationEngine?,
    voiceMemoEncoder: VoiceMemoEncoder?,
    onInsertAtCursor: (String) -> Unit,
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

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Offline Dictate, 1 = Voice Note
    var backend by remember { mutableStateOf(DictationBackendChoice.MOONSHINE_BASE) }
    var memoFormat by remember { mutableStateOf(VoiceMemoFormat.M4A) }
    var applyDenoise by remember { mutableStateOf(true) }
    var normalizeLufs by remember { mutableStateOf(true) }
    var recordedClip by remember { mutableStateOf<RecordedAudioClip?>(null) }
    var transcript by remember { mutableStateOf("") }
    var isProcessing by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, recorder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) recorder.abortAndDelete()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            recorder.close()
        }
    }

    val startRecording = {
        permissionDenied = false
        statusMessage = null
        val sr = if (selectedTab == 1 && memoFormat == VoiceMemoFormat.FLAC) 48_000 else 16_000
        if (!recorder.start(sr)) {
            statusMessage = resources.getString(R.string.voice_err_mic_unavailable)
        }
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else permissionDenied = true
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            recorder.close()
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.editor_voice_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { if (!isRecording) selectedTab = 0 },
                    text = { Text(stringResource(R.string.voice_tab_dictate), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { if (!isRecording) selectedTab = 1 },
                    text = { Text(stringResource(R.string.voice_tab_memo), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                )
            }

            if (permissionDenied) {
                Text(
                    text = stringResource(R.string.voice_err_mic_denied),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (selectedTab == 0) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SuiteFilterChip(selected = backend == DictationBackendChoice.MOONSHINE_BASE, onClick = { backend = DictationBackendChoice.MOONSHINE_BASE }, label = { Text(stringResource(R.string.voice_backend_moonshine)) }, modifier = Modifier.heightIn(min = 48.dp))
                    SuiteFilterChip(selected = backend == DictationBackendChoice.WHISPER_SMALL, onClick = { backend = DictationBackendChoice.WHISPER_SMALL }, label = { Text(stringResource(R.string.voice_backend_whisper)) }, modifier = Modifier.heightIn(min = 48.dp))
                    if (!isHiddenOrVault) {
                        SuiteFilterChip(selected = backend == DictationBackendChoice.FASTER_WHISPER_LAN, onClick = { backend = DictationBackendChoice.FASTER_WHISPER_LAN }, label = { Text(stringResource(R.string.voice_backend_faster_whisper)) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    VoiceMemoFormat.entries.forEach { fmt ->
                        SuiteFilterChip(selected = memoFormat == fmt, onClick = { memoFormat = fmt }, label = { Text(fmt.label) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.voice_opt_gtcrn_denoise), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = applyDenoise, onCheckedChange = { applyDenoise = it })
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.voice_opt_loudnorm), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = normalizeLufs, onCheckedChange = { normalizeLufs = it })
                }
            }

            val secs = elapsedMs / 1000L
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (isRecording) stringResource(R.string.voice_recording_active, String.format(Locale.US, "%02d:%02d", secs / 60L, secs % 60L))
                        else stringResource(R.string.voice_ready_prompt),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(progress = { if (isRecording) rmsLevel else 0f }, modifier = Modifier.fillMaxWidth())
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isRecording) {
                    Button(
                        enabled = !isProcessing,
                        onClick = {
                            if (recorder.hasMicrophonePermission()) startRecording()
                            else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Mic, contentDescription = null)
                        Text(" " + stringResource(if (selectedTab == 0) R.string.voice_btn_dictate else R.string.voice_btn_record_memo))
                    }
                } else {
                    Button(
                        onClick = {
                            scope.launch {
                                val clip = recorder.stop()
                                recordedClip = clip
                                if (clip == null) {
                                    statusMessage = resources.getString(R.string.voice_err_clip_too_short)
                                } else if (selectedTab == 0 && dictationEngine != null) {
                                    isProcessing = true
                                    runCatching {
                                        dictationEngine.transcribeRecordedClip(
                                            clip = clip,
                                            backend = backend,
                                            sourcePathOrUri = documentSourceUri,
                                            isHiddenOrVault = isHiddenOrVault
                                        )
                                    }.onSuccess { text ->
                                        transcript = text
                                        statusMessage = if (text.isBlank()) resources.getString(R.string.voice_err_no_speech)
                                        else resources.getString(R.string.voice_status_dictation_ready)
                                    }.onFailure { err ->
                                        statusMessage = err.message ?: resources.getString(R.string.voice_err_failed)
                                    }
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

                if (selectedTab == 0 && transcript.isNotBlank() && !isRecording) {
                    OutlinedButton(
                        onClick = {
                            onInsertAtCursor(transcript)
                            onDismiss()
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.editor_voice_insert_cursor))
                    }
                }

                val clip = recordedClip
                if (selectedTab == 1 && clip != null && !isRecording && !isProcessing && voiceMemoEncoder != null) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                isProcessing = true
                                runCatching {
                                    voiceMemoEncoder.encodeAndSaveMemo(clip, memoFormat, applyDenoise, normalizeLufs)
                                }.onSuccess { savedUri ->
                                    val label = savedUri.lastPathSegment?.substringAfterLast('/') ?: "voice_note.${memoFormat.extension}"
                                    onInsertAtCursor("[Voice Note - $label]($savedUri)")
                                    statusMessage = resources.getString(R.string.voice_status_memo_saved, label)
                                }.onFailure { err ->
                                    statusMessage = err.message ?: resources.getString(R.string.voice_err_failed)
                                }
                                isProcessing = false
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.editor_voice_save_and_link))
                    }
                }
            }

            if (isProcessing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            if (transcript.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Text(transcript, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                }
            }

            statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
