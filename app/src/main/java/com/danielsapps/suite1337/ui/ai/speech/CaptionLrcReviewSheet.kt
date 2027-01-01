package com.danielsapps.suite1337.ui.ai.speech

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.speech.SpeechExecutionBackend
import com.danielsapps.suite1337.core.ai.speech.SpeechSubtitleCoordinator
import com.danielsapps.suite1337.core.ai.speech.SpeechTranscriptionProgress
import com.danielsapps.suite1337.core.ai.speech.SpeechTranscriptionRequest
import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.ai.speech.SubtitleExportFormat
import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

enum class CaptionReviewContextMode {
    SUBTITLES_VIDEO,
    LYRICS_MUSIC
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptionLrcReviewSheet(
    sourceUri: Uri,
    displayName: String,
    mode: CaptionReviewContextMode,
    coordinator: SpeechSubtitleCoordinator,
    exportDestinationManager: ExportDestinationManager,
    settings: AppSettings,
    isLocalSpeechModelInstalled: Boolean,
    configuredRemoteServices: Set<RemoteServiceId>,
    isHiddenNomedia: Boolean = false,
    trackTitle: String? = null,
    trackArtist: String? = null,
    trackAlbum: String? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onIndexCompletedCues: ((List<TranscriptCue>) -> Unit)? = null,
    onOpenModelManager: (LocalAiCapability) -> Unit,
    onAttachSubtitleFile: ((Uri, String) -> Unit)? = null,
    onSaveSyncedLyrics: ((lrcRaw: String, cues: List<TranscriptCue>) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_speech_review_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.common_cancel)
                    )
                }
            }

            CaptionLrcReviewContent(
                sourceUri = sourceUri,
                displayName = displayName,
                mode = mode,
                coordinator = coordinator,
                exportDestinationManager = exportDestinationManager,
                settings = settings,
                isLocalSpeechModelInstalled = isLocalSpeechModelInstalled,
                configuredRemoteServices = configuredRemoteServices,
                isHiddenNomedia = isHiddenNomedia,
                trackTitle = trackTitle,
                trackArtist = trackArtist,
                trackAlbum = trackAlbum,
                aiTextAssistantEngine = aiTextAssistantEngine,
                onIndexCompletedCues = onIndexCompletedCues,
                onOpenModelManager = {
                    onDismiss()
                    onOpenModelManager(it)
                },
                onAttachSubtitleFile = onAttachSubtitleFile?.let { cb ->
                    { uri, name ->
                        cb(uri, name)
                        onDismiss()
                    }
                },
                onSaveSyncedLyrics = onSaveSyncedLyrics?.let { cb ->
                    { raw, cues ->
                        cb(raw, cues)
                        onDismiss()
                    }
                }
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CaptionLrcReviewContent(
    sourceUri: Uri,
    displayName: String,
    mode: CaptionReviewContextMode,
    coordinator: SpeechSubtitleCoordinator,
    exportDestinationManager: ExportDestinationManager,
    settings: AppSettings,
    isLocalSpeechModelInstalled: Boolean,
    configuredRemoteServices: Set<RemoteServiceId>,
    isHiddenNomedia: Boolean = false,
    trackTitle: String? = null,
    trackArtist: String? = null,
    trackAlbum: String? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onIndexCompletedCues: ((List<TranscriptCue>) -> Unit)? = null,
    onOpenModelManager: (LocalAiCapability) -> Unit,
    onAttachSubtitleFile: ((Uri, String) -> Unit)? = null,
    onSaveSyncedLyrics: ((lrcRaw: String, cues: List<TranscriptCue>) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    val availableBackends = remember(configuredRemoteServices, settings.isExternalCloudByokPermitted) {
        buildList {
            add(SpeechExecutionBackend.ON_DEVICE_ONNX)
            if (RemoteServiceId.FASTER_WHISPER in configuredRemoteServices) {
                add(SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER)
            }
            if (settings.isExternalCloudByokPermitted && RemoteServiceId.OPENAI_COMPATIBLE in configuredRemoteServices) {
                add(SpeechExecutionBackend.CLOUD_OPENAI_BYOK)
            }
        }
    }

    var selectedBackend by remember(availableBackends) {
        mutableStateOf(
            when {
                isLocalSpeechModelInstalled -> SpeechExecutionBackend.ON_DEVICE_ONNX
                SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER in availableBackends ->
                    SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER
                else -> SpeechExecutionBackend.ON_DEVICE_ONNX
            }
        )
    }
    var skipSilentPauses by remember { mutableStateOf(true) }
    var translateToEnglish by remember { mutableStateOf(false) }
    var srtTargetLanguage by remember { mutableStateOf("") }
    var isTranslatingSrt by remember { mutableStateOf(false) }
    var languageInput by remember { mutableStateOf("") }
    var cues by remember(sourceUri) { mutableStateOf<List<TranscriptCue>>(emptyList()) }
    var isRunning by remember { mutableStateOf(false) }
    var progressPercent by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var cancelToken by remember { mutableStateOf<RemoteAiCancellationToken?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            cancelToken?.cancel()
            activeJob?.cancel()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Backend Picker
        Text(
            text = stringResource(R.string.ai_speech_backend_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            availableBackends.forEach { backend ->
                val labelRes = when (backend) {
                    SpeechExecutionBackend.ON_DEVICE_ONNX -> R.string.ai_speech_backend_onnx
                    SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER -> R.string.ai_speech_backend_faster_whisper
                    SpeechExecutionBackend.CLOUD_OPENAI_BYOK -> R.string.ai_speech_backend_cloud_byok
                }
                SuiteFilterChip(
                    selected = selectedBackend == backend,
                    enabled = !isRunning,
                    onClick = { selectedBackend = backend },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (selectedBackend == SpeechExecutionBackend.ON_DEVICE_ONNX && !isLocalSpeechModelInstalled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.ai_speech_model_missing_msg),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    OutlinedButton(
                        onClick = { onOpenModelManager(LocalAiCapability.SPEECH_TO_SUBTITLES) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.ai_speech_btn_open_model_manager),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }

        // Skip Silent Pauses switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(R.string.ai_speech_skip_silent_pauses),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(R.string.ai_speech_skip_silent_pauses_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SuiteSwitch(
                checked = skipSilentPauses,
                enabled = !isRunning,
                onCheckedChange = { skipSilentPauses = it }
            )
        }

        OutlinedTextField(
            value = languageInput,
            onValueChange = { languageInput = it.take(8) },
            enabled = !isRunning && !translateToEnglish,
            label = { Text(stringResource(R.string.ai_speech_language_label)) },
            placeholder = { Text(stringResource(R.string.ai_speech_language_auto)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(R.string.ai_speech_translate_en_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(R.string.ai_speech_translate_en_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SuiteSwitch(
                checked = translateToEnglish,
                enabled = !isRunning,
                onCheckedChange = { translateToEnglish = it }
            )
        }

        // Start / Cancel transcription actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                enabled = !isRunning && (selectedBackend != SpeechExecutionBackend.ON_DEVICE_ONNX || isLocalSpeechModelInstalled),
                onClick = {
                    errorText = null
                    statusText = resources.getString(R.string.ai_speech_status_extracting)
                    progressPercent = 0
                    isRunning = true
                    val token = RemoteAiCancellationToken()
                    cancelToken = token
                    activeJob?.cancel()
                    activeJob = scope.launch {
                        try {
                            coordinator.transcribe(
                                request = SpeechTranscriptionRequest(
                                    sourceUriString = sourceUri.toString(),
                                    displayName = displayName,
                                    backend = selectedBackend,
                                    skipSilentPauses = skipSilentPauses,
                                    languageCode = if (translateToEnglish) null else languageInput.trim().takeIf { it.isNotEmpty() },
                                    translateToEnglish = translateToEnglish,
                                    isHiddenNomedia = isHiddenNomedia
                                ),
                                cancellationToken = token
                            ).collect { progress ->
                                when (progress) {
                                    SpeechTranscriptionProgress.ExtractingAudio -> {
                                        statusText = resources.getString(R.string.ai_speech_status_extracting)
                                    }
                                    is SpeechTranscriptionProgress.Transcribing -> {
                                        progressPercent = progress.percent
                                        statusText = resources.getString(R.string.ai_speech_status_transcribing, progress.percent)
                                        if (progress.partialCues.isNotEmpty()) {
                                            cues = progress.partialCues
                                        }
                                    }
                                    is SpeechTranscriptionProgress.Completed -> {
                                        cues = progress.result.cues
                                        progressPercent = 100
                                        if (progress.result.cues.isNotEmpty()) {
                                            onIndexCompletedCues?.invoke(progress.result.cues)
                                        }
                                        statusText = if (progress.result.cues.isEmpty()) {
                                            resources.getString(R.string.ai_speech_no_speech_detected)
                                        } else {
                                            resources.getString(
                                                R.string.ai_speech_status_done,
                                                progress.result.cues.size,
                                                progress.result.engineLabel
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (_: ModelRequiredException) {
                            errorText = resources.getString(R.string.ai_speech_model_missing_msg)
                        } catch (_: RemoteAiPrivacyBlockedException) {
                            errorText = resources.getString(R.string.ai_speech_privacy_blocked)
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            errorText = UserFriendlyErrorMapper.map(t).asString(context)
                        } finally {
                            isRunning = false
                            cancelToken = null
                        }
                    }
                },
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.ai_speech_btn_transcribe),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            if (isRunning) {
                OutlinedButton(
                    onClick = {
                        cancelToken?.cancel()
                        activeJob?.cancel()
                        isRunning = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.ai_speech_btn_cancel))
                }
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
        }

        statusText?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        errorText?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        // Time-shift controls + Editable Cue List
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (cues.isEmpty()) {
                    stringResource(R.string.ai_speech_empty_cues)
                } else {
                    pluralStringResource(R.plurals.ai_speech_cue_count, cues.size, cues.size)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = {
                    val nextStart = cues.lastOrNull()?.endMs ?: 0L
                    cues = cues + TranscriptCue(
                        id = UUID.randomUUID().toString(),
                        startMs = nextStart,
                        endMs = nextStart + 2_000L,
                        text = ""
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.ai_speech_add_line),
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }

        if (cues.isNotEmpty()) {
            Text(
                text = stringResource(R.string.ai_speech_shift_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    -500L to R.string.ai_speech_shift_minus_500,
                    -100L to R.string.ai_speech_shift_minus_100,
                    100L to R.string.ai_speech_shift_plus_100,
                    500L to R.string.ai_speech_shift_plus_500
                ).forEach { (delta, labelRes) ->
                    SuiteFilterChip(
                        selected = false,
                        onClick = { cues = SubtitleAndLrcFormatter.shiftCues(cues, delta) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (aiTextAssistantEngine != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = srtTargetLanguage,
                        onValueChange = { srtTargetLanguage = it.take(32) },
                        enabled = !isTranslatingSrt && !isRunning,
                        label = { Text(stringResource(R.string.ai_speech_batch_translate_label)) },
                        placeholder = { Text(stringResource(R.string.ai_speech_batch_translate_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        enabled = !isTranslatingSrt && !isRunning && srtTargetLanguage.isNotBlank(),
                        onClick = {
                            val lang = srtTargetLanguage.trim()
                            isTranslatingSrt = true
                            errorText = null
                            scope.launch {
                                try {
                                    val targets = aiTextAssistantEngine.getAvailableTextTargets()
                                    val target = targets.firstOrNull { it == com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget.SELF_HOSTED_LLM }
                                        ?: targets.firstOrNull()
                                    if (target == null) {
                                        errorText = resources.getString(R.string.doc_ai_no_provider_configured)
                                    } else {
                                        val translated = aiTextAssistantEngine.translateSubtitleCuesTimestampLocked(
                                            target = target,
                                            cues = cues,
                                            targetLanguage = lang,
                                            sourcePathOrUri = sourceUri.toString(),
                                            onBatchProgress = { done, total ->
                                                statusText = resources.getString(R.string.ai_speech_batch_translate_progress, done, total)
                                            }
                                        )
                                        cues = translated
                                        statusText = resources.getString(R.string.ai_speech_batch_translate_done, lang)
                                    }
                                } catch (_: RemoteAiPrivacyBlockedException) {
                                    errorText = resources.getString(R.string.ai_speech_privacy_blocked)
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    throw ce
                                } catch (err: Throwable) {
                                    errorText = UserFriendlyErrorMapper.map(err).asString(context)
                                } finally {
                                    isTranslatingSrt = false
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.ai_speech_batch_translate_btn))
                    }
                }
            }

            cues.forEachIndexed { idx, cue ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = cue.text,
                            onValueChange = { updated ->
                                cues = SubtitleAndLrcFormatter.updateCue(cues, cue.id, newText = updated)
                            },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.ai_speech_cue_text_label,
                                        idx + 1,
                                        SubtitleAndLrcFormatter.formatCompactTime(cue.startMs),
                                        SubtitleAndLrcFormatter.formatCompactTime(cue.endMs)
                                    )
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { cues = cues.filterNot { it.id == cue.id } }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.ai_speech_delete_line)
                            )
                        }
                    }
                }
            }

            // Export & Contextual Primary Actions
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (mode == CaptionReviewContextMode.SUBTITLES_VIDEO && onAttachSubtitleFile != null) {
                    Button(
                        onClick = {
                            scope.launch {
                                val srt = SubtitleAndLrcFormatter.formatSrt(cues)
                                val baseName = displayName.substringBeforeLast('.').ifBlank { "captions" }
                                val cachedFile = withContext(Dispatchers.IO) {
                                    val dir = File(context.cacheDir, "generated_subtitles").apply { mkdirs() }
                                    val f = File(dir, "${baseName}_auto.srt")
                                    f.writeText(srt, StandardCharsets.UTF_8)
                                    f
                                }
                                onAttachSubtitleFile(Uri.fromFile(cachedFile), cachedFile.name)
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.ai_speech_attach_to_video),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
                if (mode == CaptionReviewContextMode.LYRICS_MUSIC && onSaveSyncedLyrics != null) {
                    Button(
                        onClick = {
                            val rawLrc = SubtitleAndLrcFormatter.formatLrc(cues, trackTitle, trackArtist, trackAlbum)
                            onSaveSyncedLyrics(rawLrc, cues)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.ai_speech_save_synced_lyrics),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }

                listOf(
                    SubtitleExportFormat.SRT to R.string.ai_speech_export_srt,
                    SubtitleExportFormat.VTT to R.string.ai_speech_export_vtt,
                    SubtitleExportFormat.LRC to R.string.ai_speech_export_lrc
                ).forEach { (fmt, labelRes) ->
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val text = SubtitleAndLrcFormatter.format(cues, fmt, trackTitle, trackArtist, trackAlbum)
                                val baseName = displayName.substringBeforeLast('.').ifBlank { "transcript" }
                                val outName = "${baseName}_captions.${fmt.extension}"
                                val saved = runCatching {
                                    withContext(Dispatchers.IO) {
                                        val tmp = File(context.cacheDir, outName)
                                        tmp.writeText(text, StandardCharsets.UTF_8)
                                        try {
                                            exportDestinationManager.exportFile(
                                                sourceFile = tmp,
                                                extension = fmt.extension,
                                                mimeType = fmt.mimeType,
                                                filenameContext = ExportFilenameContext(
                                                    originalName = displayName,
                                                    tool = "captions"
                                                ),
                                                useDirectDisplayName = outName
                                            )
                                        } finally {
                                            runCatching { tmp.delete() }
                                        }
                                    }
                                }
                                saved.onSuccess {
                                    statusText = resources.getString(R.string.ai_speech_saved_ok, outName)
                                }.onFailure { err ->
                                    errorText = UserFriendlyErrorMapper.map(err).asString(context)
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(labelRes))
                    }
                }
            }
        }
    }
}
