package com.danielsapps.suite1337.ui.ai.speech

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.speech.SpeechSubtitleCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.ui.ai.stems.AudioStemsPanel
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSubtitlesAndStemsScreen(
    viewModel: AiSubtitlesAndStemsViewModel,
    speechCoordinator: SpeechSubtitleCoordinator,
    exportDestinationManager: ExportDestinationManager,
    settings: AppSettings,
    availableAiCapabilities: Set<LocalAiCapability>,
    configuredRemoteServices: Set<RemoteServiceId>,
    initialUri: Uri? = null,
    initialTab: String? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onIndexCompletedCues: ((Uri, List<com.danielsapps.suite1337.core.ai.speech.TranscriptCue>) -> Unit)? = null,
    lyricsRepository: com.danielsapps.suite1337.core.music.lyrics.LyricsRepository? = null,
    editConversionRegistry: com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry? = null,
    onOpenModelManager: (LocalAiCapability) -> Unit,
    onOpenActivityHub: () -> Unit,
    onLocalSendOutputs: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle().value
    var showKaraokeMixerSheet by remember { mutableStateOf(false) }
    var mixerLyrics by remember(state.selectedUri) {
        mutableStateOf<List<com.danielsapps.suite1337.core.music.lyrics.LyricLine>>(emptyList())
    }

    LaunchedEffect(initialUri, initialTab) {
        viewModel.initialize(initialUri, initialTab)
    }
    LaunchedEffect(showKaraokeMixerSheet, state.selectedUri, lyricsRepository) {
        val uri = state.selectedUri ?: return@LaunchedEffect
        if (!showKaraokeMixerSheet || lyricsRepository == null) return@LaunchedEffect
        val ext = state.displayName.substringAfterLast('.', "")
        val doc = runCatching {
            lyricsRepository.loadLyricsForTrack(
                trackUri = uri,
                extensionHint = ext,
                titleHint = state.displayName.substringBeforeLast('.')
            )
        }.getOrNull()
        mixerLyrics = doc?.lines.orEmpty()
    }

    val singlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setSingleMedia(uri)
    }
    val batchPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.setBatchMedia(uris)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.feature_ai_subtitles_stems_title),
                subtitle = stringResource(R.string.drawer_sub_ai_subtitles_stems),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // File picker card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (state.displayName.isNotBlank()) {
                        Text(
                            text = if (state.batchItems.size > 1) {
                                "${state.displayName} (+${state.batchItems.size - 1})"
                            } else {
                                state.displayName
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { singlePicker.launch(arrayOf("audio/*", "video/*")) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.ai_speech_pick_media),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                        OutlinedButton(
                            onClick = { batchPicker.launch(arrayOf("audio/*", "video/*")) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.ai_speech_pick_batch),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }

            // Tab chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SuiteFilterChip(
                    selected = state.activeTab == AiSubtitlesAndStemsTab.SUBTITLES,
                    onClick = { viewModel.selectTab(AiSubtitlesAndStemsTab.SUBTITLES) },
                    label = { Text(stringResource(R.string.ai_speech_tab_subtitles)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                SuiteFilterChip(
                    selected = state.activeTab == AiSubtitlesAndStemsTab.STEMS,
                    onClick = { viewModel.selectTab(AiSubtitlesAndStemsTab.STEMS) },
                    label = { Text(stringResource(R.string.ai_speech_tab_stems)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            when (state.activeTab) {
                AiSubtitlesAndStemsTab.SUBTITLES -> {
                    val uri = state.selectedUri
                    if (uri != null) {
                        CaptionLrcReviewContent(
                            sourceUri = uri,
                            displayName = state.displayName,
                            mode = CaptionReviewContextMode.SUBTITLES_VIDEO,
                            coordinator = speechCoordinator,
                            exportDestinationManager = exportDestinationManager,
                            settings = settings,
                            isLocalSpeechModelInstalled = LocalAiCapability.SPEECH_TO_SUBTITLES in availableAiCapabilities,
                            configuredRemoteServices = configuredRemoteServices,
                            aiTextAssistantEngine = aiTextAssistantEngine,
                            onIndexCompletedCues = onIndexCompletedCues?.let { cb -> { cues -> cb(uri, cues) } },
                            onOpenModelManager = onOpenModelManager
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.ai_speech_empty_cues),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                AiSubtitlesAndStemsTab.STEMS -> {
                    AudioStemsPanel(
                        hasSelectedMedia = state.selectedUri != null,
                        selectedPreset = state.stemPreset,
                        vocalGainDb = state.vocalGainDb,
                        backgroundGainDb = state.backgroundGainDb,
                        preferRemoteGpu = state.preferRemoteGpu,
                        isRemoteGpuAvailable = RemoteServiceId.SNAPOTTER in configuredRemoteServices,
                        isLocalStemModelInstalled = LocalAiCapability.AUDIO_STEM_SEPARATION in availableAiCapabilities,
                        isRunning = state.isStemRunning,
                        progressPercent = state.stemProgressPercent,
                        statusMessage = state.stemStatusMessage,
                        exportProgress = state.exportProgress,
                        onSelectPreset = viewModel::setStemPreset,
                        onVocalGainChange = viewModel::setVocalGainDb,
                        onBackgroundGainChange = viewModel::setBackgroundGainDb,
                        onTogglePreferRemoteGpu = viewModel::setPreferRemoteGpu,
                        onOpenModelManager = onOpenModelManager,
                        onRunNow = viewModel::runStemsNow,
                        onCancelRun = viewModel::cancelStems,
                        onQueueBatch = { viewModel.queueBatchJob(onQueued = onOpenActivityHub) },
                        canOpenKaraokeMixer = state.previewStemWavFiles.size >= 2,
                        onOpenKaraokeMixer = { showKaraokeMixerSheet = true },
                        onLocalSendOutputs = onLocalSendOutputs,
                        onDismissProgress = viewModel::dismissProgress
                    )
                }
            }
        }
    }

    if (showKaraokeMixerSheet && state.previewStemWavFiles.size >= 2) {
        com.danielsapps.suite1337.ui.ai.stems.FourStemKaraokeMixerSheet(
            displayName = state.displayName.ifBlank { "audio" },
            stemWavFiles = state.previewStemWavFiles,
            syncedLyrics = mixerLyrics,
            exportDestinationManager = exportDestinationManager,
            editConversionRegistry = editConversionRegistry,
            onDismiss = { showKaraokeMixerSheet = false }
        )
    }
}
