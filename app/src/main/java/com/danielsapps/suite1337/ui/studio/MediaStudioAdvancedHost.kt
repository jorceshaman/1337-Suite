package com.danielsapps.suite1337.ui.studio

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserEngine
import com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine
import com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService
import com.danielsapps.suite1337.core.studio.video.VideoAdvancedToolsEngine
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropOverlay
import kotlinx.coroutines.launch

internal fun openStudioExportUri(context: Context, resources: Resources, uri: Uri) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, resources.getString(R.string.studio_open_export_chooser)))
    }
}

internal fun shareStudioExportUri(context: Context, resources: Resources, uri: Uri) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = context.contentResolver.getType(uri) ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, resources.getString(R.string.studio_share_export_chooser)))
    }
}

@Composable
internal fun MediaStudioPreviewSlot(
    state: MediaStudioUiState,
    previewPlayer: HybridMediaPlayer,
    histogramWorkspace: HistogramWorkspace,
    histogramGen: Long,
    onSurfaceContainerAvailable: (View?) -> Unit,
    onToggleClippingZebra: () -> Unit
) {
    if (state.inputUri != null && state.showVideoControls) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
        ) {
            HybridPlayerSurface(
                player = previewPlayer,
                modifier = Modifier.fillMaxSize(),
                showEngineBadge = true,
                onSurfaceContainerAvailable = onSurfaceContainerAvailable
            )
            if (state.showHistogram && state.showClippingZebra) {
                ClippingZebraCanvasOverlay(histogramWorkspace, histogramGen, Modifier.fillMaxSize())
            }
            if (state.showHistogram) {
                LiveHistogramOverlayCard(
                    histogramWorkspace,
                    histogramGen,
                    state.showClippingZebra,
                    onToggleClippingZebra,
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .fillMaxWidth(0.76f)
                )
            }
        }
    }
}

@Composable
internal fun MediaStudioAdvancedToolsSlot(
    state: MediaStudioUiState,
    viewModel: MediaStudioViewModel,
    videoAdvancedToolsEngine: VideoAdvancedToolsEngine?,
    onOpenVoiceoverSheet: () -> Unit,
    onOpenChapterEditor: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val studioScope = rememberCoroutineScope()
    var isRunningAdvancedTool by remember { mutableStateOf(false) }

    StudioAdvancedVideoToolsCard(
        state = state,
        onOpenVoiceoverSheet = onOpenVoiceoverSheet,
        onClearVoiceover = viewModel::clearVoiceoverTrack,
        onToggleChromaKey = viewModel::setChromaKeyEnabled,
        onSelectChromaKeyHex = viewModel::setChromaKeyColorHex,
        onChromaKeySimilarityChange = viewModel::setChromaKeySimilarity,
        onChromaKeyBlendChange = viewModel::setChromaKeyBlend,
        onToggleOpticalFlowSlowMo = viewModel::setSmoothMotionInterpolate,
        onToggleDeflicker = viewModel::setTimelapseDeflicker,
        onRunAutoTrimHighlights = {
            val eng = videoAdvancedToolsEngine ?: return@StudioAdvancedVideoToolsCard
            val src = state.inputUri ?: return@StudioAdvancedVideoToolsCard
            val dur = state.metadata?.durationMs ?: 0L
            isRunningAdvancedTool = true
            studioScope.launch {
                runCatching { eng.detectAutoTrimHighlights(src, dur) }
                    .onSuccess { segs ->
                        if (segs.isNotEmpty()) {
                            viewModel.applyAutoTrimHighlights(segs)
                            Toast.makeText(
                                context,
                                resources.getString(R.string.studio_highlights_applied_fmt, segs.size),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .onFailure { err ->
                        val msg = UserFriendlyErrorMapper.map(err).asString(context)
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                isRunningAdvancedTool = false
            }
        },
        onExportContactSheet = { cfg ->
            val eng = videoAdvancedToolsEngine ?: return@StudioAdvancedVideoToolsCard
            val src = state.inputUri ?: return@StudioAdvancedVideoToolsCard
            isRunningAdvancedTool = true
            studioScope.launch {
                runCatching { eng.generateContactSheet(src, cfg, state.displayName) }
                    .onSuccess {
                        Toast.makeText(
                            context,
                            resources.getString(R.string.studio_contact_sheet_saved),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .onFailure { err ->
                        val msg = UserFriendlyErrorMapper.map(err).asString(context)
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                isRunningAdvancedTool = false
            }
        },
        onOpenChapterEditor = onOpenChapterEditor,
        isRunningTool = isRunningAdvancedTool
    )
}

@Composable
internal fun MediaStudioOverlaysHost(
    viewModel: MediaStudioViewModel,
    state: MediaStudioUiState,
    settings: AppSettings,
    playerPositionMs: Long,
    onStartPreviewPlayback: () -> Unit,
    onPausePreviewPlayback: () -> Unit,
    showPhotoCropOverlay: Boolean,
    onDismissPhotoCropOverlay: () -> Unit,
    showAudioMagicEraser: Boolean,
    onDismissAudioMagicEraser: () -> Unit,
    showFfmpegConsole: Boolean,
    onDismissFfmpegConsole: () -> Unit,
    showVoiceoverSheet: Boolean,
    onDismissVoiceoverSheet: () -> Unit,
    showChapterEditorSheet: Boolean,
    onDismissChapterEditorSheet: () -> Unit,
    audioMagicEraserEngine: AudioMagicEraserEngine?,
    mediaChapterEditorService: MediaChapterEditorService?,
    voiceMemoEncoder: VoiceMemoEncoder?,
    offlineVoiceDictationEngine: OfflineVoiceDictationEngine?,
    onOpenAiModelManager: ((LocalAiCapability) -> Unit)?,
    mountRegistry: MountRegistry?,
    remoteStorageCoordinator: RemoteStorageCoordinator?
) {
    val customFfmpegPresets by viewModel.customFfmpegPresets.collectAsStateWithLifecycle()

    if (showPhotoCropOverlay && state.isImageSource && state.inputUri != null) {
        QuickPhotoCropOverlay(
            item = null,
            previewUri = state.inputUri,
            displayName = state.displayName,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator,
            initialState = state.photoCropState,
            onDismiss = onDismissPhotoCropOverlay,
            onApplyToStudio = { updatedCrop ->
                viewModel.setPhotoCropState(updatedCrop)
                onDismissPhotoCropOverlay()
            }
        )
    }

    if (showAudioMagicEraser && audioMagicEraserEngine != null && state.inputUri != null) {
        val videoIsOriginal = !state.extractAudioOnly &&
            state.videoCodec == VideoCodecOption.MATCH_SOURCE &&
            state.targetHeightPx == null && state.targetFps == null &&
            state.speedFactor == 1.0f && state.rotationDegrees == 0 &&
            !state.stabilizeVideo && state.lutFilePath == null &&
            state.keptSegments.size <= 1
        AudioMagicEraserSheet(
            engine = audioMagicEraserEngine,
            sourceUri = state.inputUri,
            displayName = state.displayName.ifBlank { state.metadata?.fileName ?: "media" },
            isVideoSource = state.capabilities.hasVideo && !state.extractAudioOnly,
            videoParametersAreOriginal = videoIsOriginal,
            onOpenModelManager = onOpenAiModelManager,
            onDismiss = onDismissAudioMagicEraser
        )
    }

    if (showFfmpegConsole && settings.enableCustomFfmpegConsole && settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE)) {
        FfmpegConsoleSheet(
            presets = customFfmpegPresets,
            hasInputFile = state.inputUri != null,
            isRunning = state.isExporting,
            logPreview = state.lastFfmpegLog,
            onRunNow = { args, container -> onDismissFfmpegConsole(); viewModel.runCustomFfmpegNow(args, container) },
            onQueueJob = { args, container -> onDismissFfmpegConsole(); viewModel.queueCustomFfmpeg(args, container) },
            onSavePreset = viewModel::saveCustomFfmpegPreset,
            onDeletePreset = viewModel::deleteCustomFfmpegPreset,
            onDismiss = onDismissFfmpegConsole
        )
    }

    if (showVoiceoverSheet) {
        StudioVoiceoverAndDictationSheet(
            playheadMs = playerPositionMs,
            voiceMemoEncoder = voiceMemoEncoder,
            dictationEngine = offlineVoiceDictationEngine,
            onStartPreviewPlayback = onStartPreviewPlayback,
            onPausePreviewPlayback = onPausePreviewPlayback,
            onAttachVoiceover = { uri, name, offsetMs, autoDuck, useGtcrn, norm ->
                viewModel.setVoiceoverTrack(uri, name, offsetMs, autoDuck, useGtcrn, norm)
            },
            onDismiss = onDismissVoiceoverSheet
        )
    }

    if (showChapterEditorSheet && mediaChapterEditorService != null && state.inputUri != null) {
        ChapterEditorSheet(
            sourceUri = state.inputUri,
            displayName = state.displayName.ifBlank { state.metadata?.fileName ?: "media" },
            durationMs = state.metadata?.durationMs ?: 0L,
            currentPlayheadMs = playerPositionMs,
            service = mediaChapterEditorService,
            onDismiss = onDismissChapterEditorSheet
        )
    }
}
