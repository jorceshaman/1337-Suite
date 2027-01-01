package com.danielsapps.suite1337.ui.ai.speech

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.stems.StemAndSubtitleBatchItem
import com.danielsapps.suite1337.core.ai.stems.StemAndSubtitleBatchJobSpec
import com.danielsapps.suite1337.core.ai.stems.StemOrSubtitleTaskKind
import com.danielsapps.suite1337.core.ai.stems.StemSeparationCoordinator
import com.danielsapps.suite1337.core.ai.stems.StemSeparationProgress
import com.danielsapps.suite1337.core.ai.stems.StemSeparationRequest
import com.danielsapps.suite1337.core.ai.stems.StemWorkflowPreset
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AiSubtitlesAndStemsTab {
    SUBTITLES,
    STEMS
}

data class AiSubtitlesAndStemsUiState(
    val activeTab: AiSubtitlesAndStemsTab = AiSubtitlesAndStemsTab.SUBTITLES,
    val selectedUri: Uri? = null,
    val displayName: String = "",
    val batchItems: List<Pair<Uri, String>> = emptyList(),
    val stemPreset: StemWorkflowPreset = StemWorkflowPreset.KARAOKE_INSTRUMENTAL,
    val vocalGainDb: Float = 0f,
    val backgroundGainDb: Float = -6f,
    val preferRemoteGpu: Boolean = false,
    val isStemRunning: Boolean = false,
    val stemProgressPercent: Int = 0,
    val stemStatusMessage: String? = null,
    val exportProgress: MediaProgress? = null,
    val previewStemWavFiles: Map<com.danielsapps.suite1337.core.ai.stems.AudioStemKind, java.io.File> = emptyMap()
)

class AiSubtitlesAndStemsViewModel(
    private val appContext: Context,
    private val stemCoordinator: StemSeparationCoordinator,
    private val jobQueueRepository: JobQueueRepository,
    val localAiModelRepository: LocalAiModelRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiSubtitlesAndStemsUiState())
    val uiState: StateFlow<AiSubtitlesAndStemsUiState> = _uiState.asStateFlow()

    private var activeStemJob: Job? = null

    fun initialize(initialUri: Uri?, initialTab: String?) {
        val tab = if (initialTab.equals("STEMS", ignoreCase = true)) {
            AiSubtitlesAndStemsTab.STEMS
        } else {
            AiSubtitlesAndStemsTab.SUBTITLES
        }
        _uiState.update { cur ->
            val resolvedUri = initialUri ?: cur.selectedUri
            val name = initialUri?.let(::resolveDisplayName) ?: cur.displayName
            cur.copy(activeTab = tab, selectedUri = resolvedUri, displayName = name)
        }
    }

    fun selectTab(tab: AiSubtitlesAndStemsTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setSingleMedia(uri: Uri) {
        val name = resolveDisplayName(uri)
        _uiState.update {
            it.copy(
                selectedUri = uri,
                displayName = name,
                batchItems = listOf(uri to name),
                exportProgress = null,
                stemStatusMessage = null
            )
        }
    }

    fun setBatchMedia(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val pairs = uris.map { it to resolveDisplayName(it) }
        _uiState.update {
            it.copy(
                selectedUri = pairs.first().first,
                displayName = pairs.first().second,
                batchItems = pairs
            )
        }
    }

    fun setStemPreset(preset: StemWorkflowPreset) {
        _uiState.update { it.copy(stemPreset = preset) }
    }

    fun setVocalGainDb(db: Float) {
        _uiState.update { it.copy(vocalGainDb = db) }
    }

    fun setBackgroundGainDb(db: Float) {
        _uiState.update { it.copy(backgroundGainDb = db) }
    }

    fun setPreferRemoteGpu(prefer: Boolean) {
        _uiState.update { it.copy(preferRemoteGpu = prefer) }
    }

    fun runStemsNow() {
        val snap = _uiState.value
        val uri = snap.selectedUri ?: return
        activeStemJob?.cancel()
        activeStemJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isStemRunning = true,
                    stemProgressPercent = 0,
                    stemStatusMessage = appContext.getString(R.string.ai_stems_status_decoding),
                    exportProgress = MediaProgress.Queued
                )
            }
            try {
                stemCoordinator.process(
                    StemSeparationRequest(
                        sourceUriString = uri.toString(),
                        displayName = snap.displayName.ifBlank { "audio" },
                        preset = snap.stemPreset,
                        vocalGainDb = snap.vocalGainDb,
                        backgroundGainDb = snap.backgroundGainDb,
                        preferRemoteGpu = snap.preferRemoteGpu
                    )
                ).collect { prog ->
                    when (prog) {
                        StemSeparationProgress.DecodingAudio -> {
                            val msg = appContext.getString(R.string.ai_stems_status_decoding)
                            _uiState.update {
                                it.copy(
                                    stemStatusMessage = msg,
                                    exportProgress = MediaProgress.Running(percent = 5, engine = EngineType.FFMPEG, statusMessage = msg)
                                )
                            }
                        }
                        is StemSeparationProgress.SeparatingChunk -> {
                            val pct = ((prog.chunkIndex * 85) / prog.totalChunks.coerceAtLeast(1)).coerceIn(5, 90)
                            val msg = appContext.getString(R.string.ai_stems_status_separating, prog.chunkIndex, prog.totalChunks)
                            _uiState.update {
                                it.copy(
                                    stemProgressPercent = pct,
                                    stemStatusMessage = msg,
                                    exportProgress = MediaProgress.Running(percent = pct, engine = EngineType.FFMPEG, statusMessage = msg)
                                )
                            }
                        }
                        StemSeparationProgress.RemixingVideo -> {
                            val msg = appContext.getString(R.string.ai_stems_status_remixing)
                            _uiState.update {
                                it.copy(
                                    stemProgressPercent = 92,
                                    stemStatusMessage = msg,
                                    exportProgress = MediaProgress.Running(percent = 92, engine = EngineType.FFMPEG, statusMessage = msg)
                                )
                            }
                        }
                        StemSeparationProgress.WritingExports -> {
                            val msg = appContext.getString(R.string.ai_stems_status_writing)
                            _uiState.update {
                                it.copy(
                                    stemProgressPercent = 96,
                                    stemStatusMessage = msg,
                                    exportProgress = MediaProgress.Running(percent = 96, engine = EngineType.FFMPEG, statusMessage = msg)
                                )
                            }
                        }
                        is StemSeparationProgress.Completed -> {
                            val uris = prog.result.exportedUriStrings.map(Uri::parse)
                            val first = uris.firstOrNull()
                            val previewFiles = prog.result.previewStemWavPaths.mapValues { java.io.File(it.value) }
                                .filterValues { it.isFile && it.length() > 44L }
                            _uiState.update {
                                it.copy(
                                    isStemRunning = false,
                                    stemProgressPercent = 100,
                                    stemStatusMessage = appContext.getString(R.string.ai_stems_done_msg, uris.size),
                                    previewStemWavFiles = previewFiles,
                                    exportProgress = if (first != null) {
                                        MediaProgress.Success(
                                            outputUri = first,
                                            additionalOutputUris = uris.drop(1),
                                            engineUsed = EngineType.FFMPEG,
                                            wasRemuxed = snap.stemPreset == StemWorkflowPreset.DIALOGUE_CLARITY_VIDEO_REMIX
                                        )
                                    } else null
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(isStemRunning = false, exportProgress = null, stemStatusMessage = null)
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        isStemRunning = false,
                        stemStatusMessage = UserFriendlyErrorMapper.map(t).asString(appContext),
                        exportProgress = MediaProgress.Error(t, EngineType.FFMPEG)
                    )
                }
            }
        }
    }

    fun cancelStems() {
        activeStemJob?.cancel()
        _uiState.update { it.copy(isStemRunning = false, exportProgress = null) }
    }

    fun queueBatchJob(onQueued: () -> Unit = {}) {
        val snap = _uiState.value
        val sourceItems = if (snap.batchItems.isNotEmpty()) {
            snap.batchItems
        } else {
            snap.selectedUri?.let { listOf(it to snap.displayName.ifBlank { "audio" }) }.orEmpty()
        }
        if (sourceItems.isEmpty()) return
        val spec = StemAndSubtitleBatchJobSpec(
            taskKind = if (snap.activeTab == AiSubtitlesAndStemsTab.STEMS) {
                StemOrSubtitleTaskKind.STEM_SEPARATION
            } else {
                StemOrSubtitleTaskKind.SPEECH_SUBTITLES
            },
            items = sourceItems.map { (uri, name) ->
                StemAndSubtitleBatchItem(uriString = uri.toString(), displayName = name)
            },
            stemPreset = snap.stemPreset,
            vocalGainDb = snap.vocalGainDb,
            backgroundGainDb = snap.backgroundGainDb,
            preferRemoteGpu = snap.preferRemoteGpu
        )
        viewModelScope.launch {
            val title = appContext.getString(
                if (spec.taskKind == StemOrSubtitleTaskKind.STEM_SEPARATION) {
                    R.string.ai_stems_title
                } else {
                    R.string.ai_speech_tab_subtitles
                }
            )
            jobQueueRepository.enqueueStemAndSubtitleBatch(spec, title)
            _uiState.update {
                it.copy(stemStatusMessage = appContext.getString(R.string.ai_stems_queued_msg, sourceItems.size))
            }
            onQueued()
        }
    }

    fun dismissProgress() {
        _uiState.update { it.copy(exportProgress = null) }
    }

    fun isCapabilityInstalled(capability: LocalAiCapability): Boolean =
        localAiModelRepository.isCapabilityAvailable(capability)

    override fun onCleared() {
        super.onCleared()
        activeStemJob?.cancel()
        runCatching { java.io.File(appContext.cacheDir, "stems_mixer_preview").deleteRecursively() }
    }

    private fun resolveDisplayName(uri: Uri): String {
        val fromQuery = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return fromQuery?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "media"
    }

    companion object {
        fun factory(
            context: Context,
            stemCoordinator: StemSeparationCoordinator,
            jobQueueRepository: JobQueueRepository,
            localAiModelRepository: LocalAiModelRepository
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AiSubtitlesAndStemsViewModel(
                    appContext = context.applicationContext,
                    stemCoordinator = stemCoordinator,
                    jobQueueRepository = jobQueueRepository,
                    localAiModelRepository = localAiModelRepository
                ) as T
            }
        }
    }
}
