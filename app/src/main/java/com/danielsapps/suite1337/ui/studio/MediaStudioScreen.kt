package com.danielsapps.suite1337.ui.studio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.AudioStreamInfo
import com.danielsapps.suite1337.core.media.CompatibilityQuickFix
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioSection
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.VideoStreamInfo
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.VideoHistogramSamplerEffect
import com.danielsapps.suite1337.ui.merge.MergeViewModel
import com.danielsapps.suite1337.ui.merge.MultiClipMergerPanel
import com.danielsapps.suite1337.ui.queue.QueueBadgeIconButton
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun MediaStudioScreen(
    viewModel: MediaStudioViewModel,
    settings: AppSettings,
    jobQueueRepository: JobQueueRepository,
    initialPanel: StudioPanel = StudioPanel.OVERVIEW,
    initialUri: Uri? = null,
    initialBatchUris: List<Uri> = emptyList(),
    initialLevelingMode: AudioLevelingMode? = null,
    initialVoiceFocusMode: VoiceFocusMode? = null,
    initialExtractAudio: Boolean = false,
    onOpenQueue: () -> Unit,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onOpenLayerEditor: ((Uri) -> Unit)? = null,
    onOpenMaskingCanvas: ((Uri) -> Unit)? = null,
    onOpenRawLutStudio: ((Uri) -> Unit)? = null,
    mergeViewModel: MergeViewModel? = null,
    onOpenMultiClipMerger: (() -> Unit)? = null,
    onAutoGenerateSubtitles: ((Uri, String) -> Unit)? = null,
    onOpenStemsDialogueRemix: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val customFfmpegPresets by viewModel.customFfmpegPresets.collectAsStateWithLifecycle()
    var showFfmpegConsole by remember { mutableStateOf(false) }
    var videoSurfaceContainer by remember { mutableStateOf<View?>(null) }
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }

    // Lifecycle-safe HybridMediaPlayer for live preview & playhead scrubbing
    val previewPlayer = remember(context) {
        HybridMediaPlayer(
            context = context,
            soundFontPathProvider = { settings.midiSoundFontPath },
            initialEnginePreference = settings.defaultPlayerEngine
        )
    }
    DisposableEffect(previewPlayer) {
        onDispose { previewPlayer.release() }
    }
    val playerState by previewPlayer.state.collectAsStateWithLifecycle()

    LaunchedEffect(
        initialPanel,
        initialUri,
        initialBatchUris,
        initialLevelingMode,
        initialVoiceFocusMode,
        initialExtractAudio
    ) {
        viewModel.initializeDeepLink(
            initialPanel = initialPanel,
            initialUri = initialUri,
            initialBatchUris = initialBatchUris,
            initialLevelingMode = initialLevelingMode,
            initialVoiceFocusMode = initialVoiceFocusMode,
            initialExtractAudio = initialExtractAudio
        )
        if (initialPanel == StudioPanel.MERGE && mergeViewModel != null && initialBatchUris.isNotEmpty()) {
            if (mergeViewModel.uiState.value.clips.isEmpty()) {
                mergeViewModel.addClips(initialBatchUris)
            }
        }
    }

    LaunchedEffect(state.inputUri, state.metadata?.containerExtension) {
        val uri = state.inputUri ?: return@LaunchedEffect
        val meta = state.metadata
        // Photos are previewed as a still; only audio/video streams go through the media player.
        if (meta?.isImage == true) return@LaunchedEffect
        previewPlayer.load(
            uri = uri,
            extensionHint = meta?.containerExtension,
            videoMimeTypes = listOfNotNull(meta?.videoStream?.codecMime),
            audioMimeTypes = meta?.audioStreams?.mapNotNull { it.codecMime }.orEmpty(),
            subtitleMimeTypes = meta?.subtitleTracks?.mapNotNull { it.mimeType }.orEmpty(),
            autoPlay = false
        )
    }

    // Poll playhead smoothly while playing
    LaunchedEffect(playerState.isPlaying) {
        while (playerState.isPlaying) {
            previewPlayer.pollPlaybackPosition()
            delay(120L)
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectInputUri(uri)
    }
    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.selectInputUri(uri)
    }
    val coverImageToVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setCoverImageToVideo(uri)
    }
    val watermarkImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setWatermarkImage(uri)
    }
    val secondaryAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setSecondaryAudio(uri)
    }
    val subtitlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setExternalSubtitle(uri)
    }
    val coverArtPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setCoverArt(uri)
    }
    val slideshowPhotosPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.setSlideshowPhotos(uris)
    }
    val slideshowAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.setSlideshowAudio(uri)
    }
    val lutDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importLut(uri)
    }

    LaunchedEffect(state.inputUri, state.showHistogram, state.metadata?.isImage) {
        val uri = state.inputUri
        if (!state.showHistogram || state.metadata?.isImage != true || uri == null) return@LaunchedEffect
        val ok = withContext(Dispatchers.IO) {
            val sample = decodeStudioHistogramSample(context, uri, maxSidePx = 512) ?: return@withContext false
            try {
                LiveHistogramAnalyzer.analyzeBitmap(sample, histogramWorkspace)
            } finally {
                if (!sample.isRecycled) sample.recycle()
            }
        }
        if (ok) {
            histogramGen = histogramWorkspace.generation
        }
    }

    VideoHistogramSamplerEffect(
        enabled = state.showHistogram && state.showVideoControls && state.inputUri != null && state.metadata?.isImage != true,
        isPlaying = playerState.isPlaying,
        positionKey = playerState.positionMs / 150L,
        surfaceContainer = videoSurfaceContainer,
        workspace = histogramWorkspace,
        onFrameAnalyzed = { histogramGen = it }
    )

    MediaStudioScreenContent(
        state = state,
        playheadMs = playerState.positionMs,
        isPlaying = playerState.isPlaying,
        settings = settings,
        showFfmpegConsoleButton = settings.enableCustomFfmpegConsole &&
            settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE),
        histogramWorkspace = histogramWorkspace,
        histogramGen = histogramGen,
        previewSlot = {
            if (state.inputUri != null && state.showVideoControls) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(12.dp))
                ) {
                    HybridPlayerSurface(
                        player = previewPlayer,
                        showEngineBadge = true,
                        onSurfaceContainerAvailable = { videoSurfaceContainer = it },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (state.showHistogram && state.showClippingZebra) {
                        ClippingZebraCanvasOverlay(
                            workspace = histogramWorkspace,
                            generation = histogramGen,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (state.showHistogram) {
                        LiveHistogramOverlayCard(
                            workspace = histogramWorkspace,
                            generation = histogramGen,
                            showClippingZebra = state.showClippingZebra,
                            onToggleClippingZebra = viewModel::toggleClippingZebra,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .fillMaxWidth(0.76f)
                        )
                    }
                }
            }
        },
        mergePanelSlot = if (mergeViewModel != null) {
            {
                MultiClipMergerPanel(
                    viewModel = mergeViewModel,
                    hasBatchQueueSupport = true,
                    onInspectOutput = onInspectOutput,
                    onQueuedFeedback = onOpenQueue
                )
            }
        } else null,
        queueBadgeSlot = {
            QueueBadgeIconButton(
                jobQueueRepository = jobQueueRepository,
                onClick = onOpenQueue
            )
        },
        onOpenFfmpegConsole = { showFfmpegConsole = true },
        onPickFile = { mediaPicker.launch(MediaFormatRegistry.STUDIO_PICKER_MIME_TYPES) },
        onPickFromGallery = {
            galleryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        },
        onOpenRecent = viewModel::selectInputUri,
        onClearInput = viewModel::clearInput,
        onScrollTargetConsumed = viewModel::consumeScrollTarget,
        onSelectPanel = viewModel::setActivePanel,
        onTogglePlayPause = previewPlayer::togglePlayPause,
        onSeekToMs = { ms -> previewPlayer.seekTo(ms) },
        onSetMarkerA = { viewModel.setMarkerA(previewPlayer.currentPositionMs()) },
        onSetMarkerB = { viewModel.setMarkerB(previewPlayer.currentPositionMs()) },
        onNudgeMarkerA = viewModel::nudgeMarkerA,
        onNudgeMarkerB = viewModel::nudgeMarkerB,
        onKeepOnlySelection = viewModel::keepOnlySelection,
        onRippleDeleteSelection = viewModel::rippleDeleteSelection,
        onUndoCut = viewModel::undoLastCut,
        onResetCuts = viewModel::resetCuts,
        onFadeInChange = viewModel::setFadeInMs,
        onFadeOutChange = viewModel::setFadeOutMs,
        onToggleExtractAudioOnly = viewModel::setExtractAudioOnly,
        onPickCoverImageToVideo = { coverImageToVideoPicker.launch(arrayOf("image/*")) },
        onClearCoverImageToVideo = { viewModel.setCoverImageToVideo(null) },
        onApplyQuickFix = viewModel::applyQuickFix,
        onSelectContainerOriginal = viewModel::setContainerOriginal,
        onSelectContainer = viewModel::setContainer,
        onSelectVideoCodec = viewModel::setVideoCodec,
        onSelectAudioCodec = viewModel::setAudioCodec,
        onCrfChange = viewModel::setVideoCrf,
        onQualityOriginal = viewModel::setVideoQualityOriginal,
        onExplicitBitrateChange = viewModel::setExplicitVideoBitrateMbps,
        onSelectHeight = viewModel::setTargetHeightPx,
        onSelectFps = viewModel::setTargetFps,
        onSelectAudioBitrate = viewModel::setAudioBitrateKbps,
        onSelectAudioBitrateOriginal = viewModel::setAudioBitrateOriginal,
        onSelectSampleRate = viewModel::setTargetSampleRateHz,
        onSelectChannels = viewModel::setTargetChannels,
        onToggleTargetSizeMode = viewModel::setUseTargetSizeMode,
        onTargetSizeMbChange = viewModel::setTargetSizeMbInput,
        onToggleStrictCap = viewModel::setStrictSizeCap,
        onToggleLockResolution = viewModel::setLockResolution,
        onToggleHdrToSdr = viewModel::setHdrToSdrToneMap,
        onToggleStabilize = viewModel::setStabilizeVideo,
        onStabilizeSmoothingChange = viewModel::setStabilizeSmoothing,
        onSelectAspect = viewModel::setAspectRatioPreset,
        onSelectFitMode = viewModel::setAspectFitMode,
        onBlurRadiusChange = viewModel::setBlurPadRadius,
        onCropInsetChange = viewModel::setCropInsetPercent,
        onSelectRotation = viewModel::setRotationDegrees,
        onSelectFlip = viewModel::setFlipMode,
        onSelectSpeed = viewModel::setSpeedFactor,
        onToggleSmoothMotion = viewModel::setSmoothMotionInterpolate,
        onSelectReverseMode = viewModel::setReverseMode,
        onWatermarkTextChange = viewModel::setWatermarkText,
        onPickWatermarkImage = { watermarkImagePicker.launch(arrayOf("image/*")) },
        onClearWatermarkImage = { viewModel.setWatermarkImage(null) },
        onSelectWatermarkPosition = viewModel::setWatermarkPosition,
        onWatermarkOpacityChange = viewModel::setWatermarkOpacity,
        onSelectAudioTrack = viewModel::setSelectedAudioTrackIndex,
        onSelectLevelingMode = viewModel::setLevelingMode,
        onSelectVoiceFocus = viewModel::setVoiceFocusMode,
        onToggleNormalizeLufs = viewModel::setNormalizeLufs,
        onToggleDenoise = viewModel::setDenoiseAudio,
        onToggleRemoveSilence = viewModel::setRemoveSilence,
        onPitchChange = viewModel::setPitchSemitones,
        onTempoChange = viewModel::setAudioTempo,
        onSelectEqPreset = viewModel::setEqPreset,
        onOriginalVolumeChange = viewModel::setOriginalAudioVolumePercent,
        onPickSecondaryAudio = { secondaryAudioPicker.launch(MediaFormatRegistry.AUDIO_PICKER_MIME_TYPES) },
        onClearSecondaryAudio = { viewModel.setSecondaryAudio(null) },
        onSecondaryVolumeChange = viewModel::setSecondaryAudioVolumePercent,
        onToggleLoopSecondary = viewModel::setLoopSecondaryAudio,
        onSelectSubtitleAction = viewModel::setSubtitleAction,
        onSelectSubtitleTrack = viewModel::setSelectedSubtitleTrackIndex,
        onSelectSidecarSubtitle = viewModel::selectSidecarSubtitle,
        onPickExternalSubtitle = { subtitlePicker.launch(MediaFormatRegistry.SUBTITLE_PICKER_MIME_TYPES) },
        onClearExternalSubtitle = { viewModel.setExternalSubtitle(null) },
        onAutoGenerateSubtitles = if (onAutoGenerateSubtitles != null && settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
            {
                state.inputUri?.let { uri ->
                    onAutoGenerateSubtitles(uri, state.metadata?.fileName ?: uri.lastPathSegment.orEmpty())
                }
            }
        } else null,
        onOpenStemsDialogueRemix = if (onOpenStemsDialogueRemix != null && settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
            { state.inputUri?.let(onOpenStemsDialogueRemix) }
        } else null,
        onTagTitleChange = viewModel::setTagTitle,
        onTagArtistChange = viewModel::setTagArtist,
        onTagAlbumChange = viewModel::setTagAlbum,
        onTagYearChange = viewModel::setTagYear,
        onTagGenreChange = viewModel::setTagGenre,
        onTagCommentChange = viewModel::setTagComment,
        onPickCoverArt = { coverArtPicker.launch(arrayOf("image/*")) },
        onClearCoverArt = { viewModel.setCoverArt(null) },
        onSelectAnimatedFormat = viewModel::setAnimatedFormat,
        onSelectAnimatedFps = viewModel::setAnimatedFps,
        onSelectAnimatedWidth = viewModel::setAnimatedWidthPx,
        onExportAnimated = viewModel::exportAnimatedNow,
        onSelectFrameFormat = viewModel::setFrameGrabFormat,
        onGrabFrame = { viewModel.grabFrameAt(previewPlayer.currentPositionMs()) },
        onSelectImageFormat = viewModel::setImageFormat,
        onSelectImageMaxDimension = viewModel::setImageMaxDimensionPx,
        onSelectImageQuality = viewModel::setImageQuality,
        onSetImageStripExif = viewModel::setImageStripExif,
        onSetImageDropGainmap = viewModel::setImageDropGainmap,
        onOpenLayerEditor = onOpenLayerEditor?.let { open -> { state.inputUri?.let(open) } },
        onOpenMaskingCanvas = onOpenMaskingCanvas?.let { open -> { state.inputUri?.let(open) } },
        onOpenRawLutStudio = if (onOpenRawLutStudio != null && settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
            { state.inputUri?.let(onOpenRawLutStudio) }
        } else null,
        onOpenMultiClipMerger = onOpenMultiClipMerger,
        onToggleHistogram = viewModel::toggleHistogram,
        onToggleClippingZebra = viewModel::toggleClippingZebra,
        onImportLutClick = { lutDocPicker.launch(arrayOf("*/*")) },
        onSelectLut = viewModel::setLut,
        onLutIntensityChange = viewModel::setLutIntensity,
        onDeleteLut = viewModel::deleteLut,
        onPickSlideshowPhotos = { slideshowPhotosPicker.launch(arrayOf("image/*")) },
        onRemoveSlideshowPhoto = viewModel::removeSlideshowPhoto,
        onSlideshowDurationChange = viewModel::setSlideshowSlideDurationMs,
        onSelectSlideshowTransition = viewModel::setSlideshowTransition,
        onSelectSlideshowAspect = viewModel::setSlideshowAspect,
        onSelectSlideshowHeight = viewModel::setSlideshowHeightPx,
        onPickSlideshowAudio = { slideshowAudioPicker.launch(MediaFormatRegistry.AUDIO_PICKER_MIME_TYPES) },
        onClearSlideshowAudio = { viewModel.setSlideshowAudio(null) },
        onExportSlideshow = viewModel::exportSlideshowNow,
        onQueueSlideshow = viewModel::queueSlideshowJob,
        onExportPrimary = viewModel::exportPrimaryNow,
        onQueuePrimary = viewModel::queuePrimaryJob,
        onOpenExport = { uri ->
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(viewIntent, resources.getString(R.string.studio_open_export_chooser))
                )
            }
        },
        onShareExport = { uri ->
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(share, resources.getString(R.string.studio_share_export_chooser))
                )
            }
        },
        onInspectExport = onInspectOutput,
        onBack = onBack
    )

    if (showFfmpegConsole &&
        settings.enableCustomFfmpegConsole &&
        settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE)
    ) {
        FfmpegConsoleSheet(
            presets = customFfmpegPresets,
            hasInputFile = state.inputUri != null,
            isRunning = state.isExporting,
            logPreview = state.lastFfmpegLog,
            onRunNow = { args, container ->
                showFfmpegConsole = false
                viewModel.runCustomFfmpegNow(args, container)
            },
            onQueueJob = { args, container ->
                showFfmpegConsole = false
                viewModel.queueCustomFfmpeg(args, container)
            },
            onSavePreset = viewModel::saveCustomFfmpegPreset,
            onDeletePreset = viewModel::deleteCustomFfmpegPreset,
            onDismiss = { showFfmpegConsole = false }
        )
    }
}

/** Wraps a form section so deep links ("scroll to Audio") can bring it into view. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SectionAnchor(
    requester: BringIntoViewRequester,
    content: @Composable () -> Unit
) {
    Box(modifier = Modifier.bringIntoViewRequester(requester)) {
        content()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun MediaStudioScreenContent(
    state: MediaStudioUiState,
    playheadMs: Long = 0L,
    isPlaying: Boolean = false,
    settings: AppSettings = AppSettings(),
    showFfmpegConsoleButton: Boolean = false,
    histogramWorkspace: HistogramWorkspace = remember { HistogramWorkspace() },
    histogramGen: Long = 0L,
    previewSlot: @Composable () -> Unit = {},
    mergePanelSlot: (@Composable () -> Unit)? = null,
    queueBadgeSlot: @Composable () -> Unit = {},
    onOpenFfmpegConsole: () -> Unit = {},
    onPickFile: () -> Unit = {},
    onPickFromGallery: () -> Unit = {},
    onOpenRecent: (Uri) -> Unit = {},
    onClearInput: () -> Unit = {},
    onScrollTargetConsumed: () -> Unit = {},
    onSelectPanel: (StudioPanel) -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
    onSeekToMs: (Long) -> Unit = {},
    onSetMarkerA: () -> Unit = {},
    onSetMarkerB: () -> Unit = {},
    onNudgeMarkerA: (Long) -> Unit = {},
    onNudgeMarkerB: (Long) -> Unit = {},
    onKeepOnlySelection: () -> Unit = {},
    onRippleDeleteSelection: () -> Unit = {},
    onUndoCut: () -> Unit = {},
    onResetCuts: () -> Unit = {},
    onFadeInChange: (Long) -> Unit = {},
    onFadeOutChange: (Long) -> Unit = {},
    onToggleExtractAudioOnly: (Boolean) -> Unit = {},
    onPickCoverImageToVideo: () -> Unit = {},
    onClearCoverImageToVideo: () -> Unit = {},
    onApplyQuickFix: (CompatibilityQuickFix) -> Unit = {},
    onSelectContainerOriginal: () -> Unit = {},
    onSelectContainer: (ContainerFormat) -> Unit = {},
    onSelectVideoCodec: (VideoCodecOption) -> Unit = {},
    onSelectAudioCodec: (AudioCodecOption) -> Unit = {},
    onCrfChange: (Int) -> Unit = {},
    onQualityOriginal: () -> Unit = {},
    onExplicitBitrateChange: (String) -> Unit = {},
    onSelectHeight: (Int?) -> Unit = {},
    onSelectFps: (Int?) -> Unit = {},
    onSelectAudioBitrate: (Int) -> Unit = {},
    onSelectAudioBitrateOriginal: () -> Unit = {},
    onSelectSampleRate: (Int?) -> Unit = {},
    onSelectChannels: (Int?) -> Unit = {},
    onToggleTargetSizeMode: (Boolean) -> Unit = {},
    onTargetSizeMbChange: (String) -> Unit = {},
    onToggleStrictCap: (Boolean) -> Unit = {},
    onToggleLockResolution: (Boolean) -> Unit = {},
    onToggleHdrToSdr: (Boolean) -> Unit = {},
    onToggleStabilize: (Boolean) -> Unit = {},
    onStabilizeSmoothingChange: (Int) -> Unit = {},
    onSelectAspect: (AspectRatioPreset) -> Unit = {},
    onSelectFitMode: (AspectFitMode) -> Unit = {},
    onBlurRadiusChange: (Int) -> Unit = {},
    onCropInsetChange: (Int) -> Unit = {},
    onSelectRotation: (Int) -> Unit = {},
    onSelectFlip: (Boolean, Boolean) -> Unit = { _, _ -> },
    onSelectSpeed: (Float) -> Unit = {},
    onToggleSmoothMotion: (Boolean) -> Unit = {},
    onSelectReverseMode: (ReverseMode) -> Unit = {},
    onWatermarkTextChange: (String) -> Unit = {},
    onPickWatermarkImage: () -> Unit = {},
    onClearWatermarkImage: () -> Unit = {},
    onSelectWatermarkPosition: (WatermarkPosition) -> Unit = {},
    onWatermarkOpacityChange: (Float) -> Unit = {},
    onSelectAudioTrack: (Int) -> Unit = {},
    onSelectLevelingMode: (AudioLevelingMode) -> Unit = {},
    onSelectVoiceFocus: (VoiceFocusMode) -> Unit = {},
    onToggleNormalizeLufs: (Boolean) -> Unit = {},
    onToggleDenoise: (Boolean) -> Unit = {},
    onToggleRemoveSilence: (Boolean) -> Unit = {},
    onPitchChange: (Float) -> Unit = {},
    onTempoChange: (Float) -> Unit = {},
    onSelectEqPreset: (AudioEqPreset) -> Unit = {},
    onOriginalVolumeChange: (Int) -> Unit = {},
    onPickSecondaryAudio: () -> Unit = {},
    onClearSecondaryAudio: () -> Unit = {},
    onSecondaryVolumeChange: (Int) -> Unit = {},
    onToggleLoopSecondary: (Boolean) -> Unit = {},
    onSelectSubtitleAction: (StudioSubtitleAction) -> Unit = {},
    onSelectSubtitleTrack: (Int) -> Unit = {},
    onSelectSidecarSubtitle: (Uri) -> Unit = {},
    onPickExternalSubtitle: () -> Unit = {},
    onClearExternalSubtitle: () -> Unit = {},
    onAutoGenerateSubtitles: (() -> Unit)? = null,
    onOpenStemsDialogueRemix: (() -> Unit)? = null,
    onTagTitleChange: (String) -> Unit = {},
    onTagArtistChange: (String) -> Unit = {},
    onTagAlbumChange: (String) -> Unit = {},
    onTagYearChange: (String) -> Unit = {},
    onTagGenreChange: (String) -> Unit = {},
    onTagCommentChange: (String) -> Unit = {},
    onPickCoverArt: () -> Unit = {},
    onClearCoverArt: () -> Unit = {},
    onSelectAnimatedFormat: (AnimatedFormat) -> Unit = {},
    onSelectAnimatedFps: (Int) -> Unit = {},
    onSelectAnimatedWidth: (Int) -> Unit = {},
    onExportAnimated: () -> Unit = {},
    onSelectFrameFormat: (FrameImageFormat) -> Unit = {},
    onGrabFrame: () -> Unit = {},
    onSelectImageFormat: (ImageOutputFormat?) -> Unit = {},
    onSelectImageMaxDimension: (Int?) -> Unit = {},
    onSelectImageQuality: (Int?) -> Unit = {},
    onSetImageStripExif: (Boolean) -> Unit = {},
    onSetImageDropGainmap: (Boolean) -> Unit = {},
    onOpenLayerEditor: (() -> Unit)? = null,
    onOpenMaskingCanvas: (() -> Unit)? = null,
    onOpenRawLutStudio: (() -> Unit)? = null,
    onOpenMultiClipMerger: (() -> Unit)? = null,
    onToggleHistogram: () -> Unit = {},
    onToggleClippingZebra: () -> Unit = {},
    onImportLutClick: (() -> Unit)? = null,
    onSelectLut: (String?) -> Unit = {},
    onLutIntensityChange: (Float) -> Unit = {},
    onDeleteLut: ((LutEntryInfo) -> Unit)? = null,
    onPickSlideshowPhotos: () -> Unit = {},
    onRemoveSlideshowPhoto: (Uri) -> Unit = {},
    onSlideshowDurationChange: (Long) -> Unit = {},
    onSelectSlideshowTransition: (SlideshowTransition) -> Unit = {},
    onSelectSlideshowAspect: (AspectRatioPreset) -> Unit = {},
    onSelectSlideshowHeight: (Int) -> Unit = {},
    onPickSlideshowAudio: () -> Unit = {},
    onClearSlideshowAudio: () -> Unit = {},
    onExportSlideshow: () -> Unit = {},
    onQueueSlideshow: () -> Unit = {},
    onExportPrimary: () -> Unit = {},
    onQueuePrimary: () -> Unit = {},
    onOpenExport: (Uri) -> Unit = {},
    onShareExport: (Uri) -> Unit = {},
    onInspectExport: ((Uri) -> Unit)? = null,
    onBack: () -> Unit = {}
) {
    val caps = state.capabilities
    val isSlideshow = state.activePanel == StudioPanel.SLIDESHOW
    val isMergePanel = state.activePanel == StudioPanel.MERGE && mergePanelSlot != null
    val fileLoaded = state.inputUri != null
    val formReady = fileLoaded && state.metadata != null && !state.isInspecting

    val requesters = remember { StudioSection.entries.associateWith { BringIntoViewRequester() } }
    LaunchedEffect(state.scrollTarget, formReady, state.metadata) {
        val target = state.scrollTarget ?: return@LaunchedEffect
        if (!formReady) return@LaunchedEffect
        val resolved = caps.resolveSection(target)
        // Give the unified form one frame to lay out before scrolling to the section.
        delay(90L)
        resolved?.let { requesters.getValue(it).bringIntoView() }
        onScrollTargetConsumed()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.studio_screen_title),
                onBack = onBack,
                actions = {
                    if (formReady && (state.showVideoControls || caps.isImage) && !isSlideshow && !isMergePanel) {
                        IconButton(onClick = onToggleHistogram) {
                            Icon(
                                Icons.Default.BarChart,
                                contentDescription = stringResource(R.string.hist_toggle_cd),
                                tint = if (state.showHistogram) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (showFfmpegConsoleButton) {
                        IconButton(onClick = onOpenFfmpegConsole) {
                            Icon(
                                Icons.Default.Terminal,
                                contentDescription = stringResource(R.string.studio_open_ffmpeg_console_cd)
                            )
                        }
                    }
                    queueBadgeSlot()
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when {
                // ---- Multi-Clip Video & Audio Merger ----
                isMergePanel -> {
                    mergePanelSlot?.invoke()
                    OutlinedButton(
                        onClick = { onSelectPanel(StudioPanel.OVERVIEW) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.studio_edit_single_instead))
                    }
                }

                // ---- Photo Slideshow Maker (multi-photo -> video; has its own picker) ----
                isSlideshow -> {
                    SlideshowMakerCard(
                        state = state,
                        onPickPhotos = onPickSlideshowPhotos,
                        onRemovePhoto = onRemoveSlideshowPhoto,
                        onSlideDurationChange = onSlideshowDurationChange,
                        onSelectTransition = onSelectSlideshowTransition,
                        onSelectAspect = onSelectSlideshowAspect,
                        onSelectHeight = onSelectSlideshowHeight,
                        onPickAudio = onPickSlideshowAudio,
                        onClearAudio = onClearSlideshowAudio,
                        onExportSlideshow = onExportSlideshow,
                        onQueueSlideshow = onQueueSlideshow
                    )
                    OutlinedButton(
                        onClick = { onSelectPanel(StudioPanel.OVERVIEW) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.studio_edit_single_instead))
                    }
                    if (state.slideshowPhotoUris.isNotEmpty()) {
                        EstimatedSizeSummaryCard(
                            estimate = state.sizeEstimate,
                            useTargetSizeMode = state.useTargetSizeMode,
                            targetSizeMbInput = state.targetSizeMbInput,
                            strictSizeCap = state.strictSizeCap,
                            lockResolution = state.lockResolution,
                            showVideoTargetOptions = true,
                            onToggleTargetSizeMode = onToggleTargetSizeMode,
                            onTargetSizeMbChange = onTargetSizeMbChange,
                            onSelectQuickTargetMb = { mb ->
                                onToggleTargetSizeMode(true)
                                onTargetSizeMbChange(mb.toInt().toString())
                            },
                            onToggleStrictCap = onToggleStrictCap,
                            onToggleLockResolution = onToggleLockResolution
                        )
                    }
                }

                // ---- File first: ONLY the picker + recent items until a file is loaded ----
                !fileLoaded -> {
                    StudioFilePickerPanel(
                        recentItems = state.recentItems,
                        onPickFile = onPickFile,
                        onPickFromGallery = onPickFromGallery,
                        onOpenRecent = onOpenRecent
                    )
                    if (settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW) ||
                        (settings.isFeatureVisible(AppFeature.MERGE) && (mergePanelSlot != null || onOpenMultiClipMerger != null))
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW)) {
                                OutlinedButton(
                                    onClick = { onSelectPanel(StudioPanel.SLIDESHOW) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Slideshow, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_create_slideshow))
                                }
                            }
                            if (settings.isFeatureVisible(AppFeature.MERGE) && (mergePanelSlot != null || onOpenMultiClipMerger != null)) {
                                OutlinedButton(
                                    onClick = {
                                        if (mergePanelSlot != null) onSelectPanel(StudioPanel.MERGE)
                                        else onOpenMultiClipMerger?.invoke()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.CallMerge, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_open_merger_btn))
                                }
                            }
                        }
                    }
                }

                // ---- Loaded: header + preview + trim timeline + one unified single-pass form ----
                else -> {
                    SourceHeaderCard(
                        state = state,
                        onPickFile = onPickFile,
                        onClearInput = onClearInput,
                        onPickCoverImageToVideo = onPickCoverImageToVideo,
                        onClearCoverImageToVideo = onClearCoverImageToVideo,
                        onPickExternalSubtitle = onPickExternalSubtitle,
                        onAutoGenerateSubtitles = onAutoGenerateSubtitles
                    )

                    if (state.isInspecting || state.metadata == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = stringResource(R.string.studio_probing_streams),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        if (caps.isImage) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 160.dp, max = 320.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            ) {
                                AsyncImage(
                                    model = WideFormatImageLoader.coilModelFor(state.inputUri),
                                    contentDescription = state.displayName,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (state.showHistogram && state.showClippingZebra) {
                                    ClippingZebraCanvasOverlay(
                                        workspace = histogramWorkspace,
                                        generation = histogramGen,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                if (state.showHistogram) {
                                    LiveHistogramOverlayCard(
                                        workspace = histogramWorkspace,
                                        generation = histogramGen,
                                        showClippingZebra = state.showClippingZebra,
                                        onToggleClippingZebra = onToggleClippingZebra,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(8.dp)
                                            .fillMaxWidth(0.76f)
                                    )
                                }
                            }
                        } else {
                            previewSlot()
                        }

                        // Trim timeline (video / audio / tracker / MIDI)
                        if (caps.showTrimTimeline) {
                            SectionAnchor(requesters.getValue(StudioSection.TIMELINE)) {
                                WaveformMultiCutTimelineCard(
                                    waveformPeaks = state.waveformPeaks,
                                    durationMs = state.durationMs,
                                    playheadMs = playheadMs,
                                    isPlaying = isPlaying,
                                    selectionStartMs = state.selectionStartMs,
                                    selectionEndMs = state.selectionEndMs,
                                    keptSegments = state.keptSegments,
                                    canUndoCut = state.cutUndoStack.isNotEmpty(),
                                    audioFadeInMs = state.fadeInMs,
                                    audioFadeOutMs = state.fadeOutMs,
                                    onTogglePlayPause = onTogglePlayPause,
                                    onSeekToMs = onSeekToMs,
                                    onSetMarkerA = onSetMarkerA,
                                    onSetMarkerB = onSetMarkerB,
                                    onNudgeMarkerA = onNudgeMarkerA,
                                    onNudgeMarkerB = onNudgeMarkerB,
                                    onKeepOnlySelection = onKeepOnlySelection,
                                    onRippleDeleteSelection = onRippleDeleteSelection,
                                    onUndoCut = onUndoCut,
                                    onResetCuts = onResetCuts,
                                    onFadeInChange = onFadeInChange,
                                    onFadeOutChange = onFadeOutChange
                                )
                            }
                        }

                        // Output Mode: only when both video and audio streams exist
                        if (caps.showOutputMode) {
                            StudioSectionCard(title = stringResource(R.string.studio_output_mode_title)) {
                                StudioDropdown(
                                    label = stringResource(R.string.studio_output_mode_label),
                                    options = listOf(
                                        StudioOption(false, stringResource(R.string.studio_output_mode_video_audio)),
                                        StudioOption(true, stringResource(R.string.studio_output_mode_audio_only))
                                    ),
                                    selected = state.extractAudioOnly,
                                    onSelect = onToggleExtractAudioOnly
                                )
                            }
                        }

                        val showVideo = (caps.showVideoSection && !state.extractAudioOnly) ||
                            (state.isAudioOnlySource && state.coverImageToVideoUri != null)
                        if (showVideo) {
                            SectionAnchor(requesters.getValue(StudioSection.VIDEO)) {
                                VideoTrackExportCard(
                                    state = state,
                                    onSelectContainerOriginal = onSelectContainerOriginal,
                                    onSelectContainer = onSelectContainer,
                                    onSelectVideoCodec = onSelectVideoCodec,
                                    onSelectHeight = onSelectHeight,
                                    onSelectFps = onSelectFps,
                                    onQualityOriginal = onQualityOriginal,
                                    onCrfChange = onCrfChange,
                                    onExplicitBitrateChange = onExplicitBitrateChange,
                                    onToggleHdrToSdr = onToggleHdrToSdr,
                                    onToggleStabilize = onToggleStabilize,
                                    onStabilizeSmoothingChange = onStabilizeSmoothingChange,
                                    onSelectSpeed = onSelectSpeed,
                                    onToggleSmoothMotion = onToggleSmoothMotion,
                                    onSelectReverseMode = onSelectReverseMode,
                                    onWatermarkTextChange = onWatermarkTextChange,
                                    onPickWatermarkImage = onPickWatermarkImage,
                                    onClearWatermarkImage = onClearWatermarkImage,
                                    onSelectWatermarkPosition = onSelectWatermarkPosition,
                                    onWatermarkOpacityChange = onWatermarkOpacityChange,
                                    onImportLutClick = onImportLutClick,
                                    onSelectLut = onSelectLut,
                                    onLutIntensityChange = onLutIntensityChange,
                                    onDeleteLut = onDeleteLut
                                )
                            }
                            SectionAnchor(requesters.getValue(StudioSection.CROP_PAD)) {
                                CropBlurPadCard(
                                    state = state,
                                    onSelectAspect = onSelectAspect,
                                    onSelectFitMode = onSelectFitMode,
                                    onBlurRadiusChange = onBlurRadiusChange,
                                    onCropInsetChange = onCropInsetChange,
                                    onSelectRotation = onSelectRotation,
                                    onSelectFlip = onSelectFlip
                                )
                            }
                        }

                        // Audio section: hidden on silent videos and photos
                        if (caps.showAudioSection) {
                            SectionAnchor(requesters.getValue(StudioSection.AUDIO)) {
                                AudioTrackAndLevelerCard(
                                    state = state,
                                    showAudioOnlyContainerPicker = state.extractAudioOnly ||
                                        (state.isAudioOnlySource && state.coverImageToVideoUri == null),
                                    onSelectContainerOriginal = onSelectContainerOriginal,
                                    onSelectAudioContainer = onSelectContainer,
                                    onSelectAudioCodec = onSelectAudioCodec,
                                    onSelectAudioBitrate = onSelectAudioBitrate,
                                    onSelectAudioBitrateOriginal = onSelectAudioBitrateOriginal,
                                    onSelectSampleRate = onSelectSampleRate,
                                    onSelectChannels = onSelectChannels,
                                    onSelectAudioTrack = onSelectAudioTrack,
                                    onSelectLevelingMode = onSelectLevelingMode,
                                    onSelectVoiceFocus = onSelectVoiceFocus,
                                    onToggleNormalizeLufs = onToggleNormalizeLufs,
                                    onToggleDenoise = onToggleDenoise,
                                    onToggleRemoveSilence = onToggleRemoveSilence,
                                    onPitchChange = onPitchChange,
                                    onTempoChange = onTempoChange,
                                    onSelectEqPreset = onSelectEqPreset,
                                    onFadeInChange = onFadeInChange,
                                    onFadeOutChange = onFadeOutChange,
                                    onOriginalVolumeChange = onOriginalVolumeChange,
                                    onPickSecondaryAudio = onPickSecondaryAudio,
                                    onClearSecondaryAudio = onClearSecondaryAudio,
                                    onSecondaryVolumeChange = onSecondaryVolumeChange,
                                    onToggleLoopSecondary = onToggleLoopSecondary
                                )
                                if (onOpenStemsDialogueRemix != null) {
                                    OutlinedButton(
                                        onClick = onOpenStemsDialogueRemix,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 8.dp)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.studio_action_split_stems_dialogue))
                                    }
                                }
                            }
                        }

                        // Subtitles: only with embedded streams or attached .srt/.vtt/.ass files
                        if (caps.showSubtitleSection) {
                            SectionAnchor(requesters.getValue(StudioSection.SUBTITLES)) {
                                SubtitleTrackCard(
                                    state = state,
                                    onSelectSubtitleAction = onSelectSubtitleAction,
                                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                                    onSelectSidecarSubtitle = onSelectSidecarSubtitle,
                                    onPickExternalSubtitle = onPickExternalSubtitle,
                                    onClearExternalSubtitle = onClearExternalSubtitle,
                                    onAutoGenerateSubtitles = onAutoGenerateSubtitles
                                )
                            }
                        }

                        // Photo / RAW: only for image inputs
                        if (caps.showPhotoSection) {
                            SectionAnchor(requesters.getValue(StudioSection.PHOTO)) {
                                PhotoSectionCard(
                                    state = state,
                                    onSelectImageFormat = onSelectImageFormat,
                                    onSelectMaxDimension = onSelectImageMaxDimension,
                                    onSelectQuality = onSelectImageQuality,
                                    onSelectRotation = onSelectRotation,
                                    onSelectFlip = onSelectFlip,
                                    onSetStripExif = onSetImageStripExif,
                                    onSetDropGainmap = onSetImageDropGainmap,
                                    onOpenLayerEditor = onOpenLayerEditor,
                                    onOpenMaskingCanvas = onOpenMaskingCanvas,
                                    onOpenRawLutStudio = onOpenRawLutStudio,
                                    onImportLutClick = onImportLutClick,
                                    onSelectLut = onSelectLut,
                                    onLutIntensityChange = onLutIntensityChange,
                                    onDeleteLut = onDeleteLut
                                )
                            }
                        }

                        // Album art & tags (any file with an audio stream)
                        if (caps.showAudioSection) {
                            SectionAnchor(requesters.getValue(StudioSection.TAGS)) {
                                TagsAndCoverArtCard(
                                    state = state,
                                    onTitleChange = onTagTitleChange,
                                    onArtistChange = onTagArtistChange,
                                    onAlbumChange = onTagAlbumChange,
                                    onYearChange = onTagYearChange,
                                    onGenreChange = onTagGenreChange,
                                    onCommentChange = onTagCommentChange,
                                    onPickCoverArt = onPickCoverArt,
                                    onClearCoverArt = onClearCoverArt
                                )
                            }
                        }

                        // Extras (separate one-off exports): GIF / WebP & frame grab for video
                        if (caps.hasVideo && !caps.isImage) {
                            SectionAnchor(requesters.getValue(StudioSection.EXTRAS)) {
                                GifAndFrameGrabCard(
                                    state = state,
                                    playheadMs = playheadMs,
                                    onSelectAnimatedFormat = onSelectAnimatedFormat,
                                    onSelectAnimatedFps = onSelectAnimatedFps,
                                    onSelectAnimatedWidth = onSelectAnimatedWidth,
                                    onExportAnimated = onExportAnimated,
                                    onSelectFrameFormat = onSelectFrameFormat,
                                    onGrabFrame = onGrabFrame
                                )
                            }
                        }

                        // Live container / codec compatibility guard
                        if (!caps.isImage) {
                            CompatibilityBannerCard(
                                report = state.compatibilityReport,
                                onApplyQuickFix = onApplyQuickFix
                            )
                        }

                        // Live real-time size & percent-saved estimate (updates as ANY option changes)
                        EstimatedSizeSummaryCard(
                            estimate = state.sizeEstimate,
                            useTargetSizeMode = state.useTargetSizeMode,
                            targetSizeMbInput = state.targetSizeMbInput,
                            strictSizeCap = state.strictSizeCap,
                            lockResolution = state.lockResolution,
                            showVideoTargetOptions = state.showVideoControls,
                            onToggleTargetSizeMode = onToggleTargetSizeMode,
                            onTargetSizeMbChange = onTargetSizeMbChange,
                            onSelectQuickTargetMb = { mb ->
                                onToggleTargetSizeMode(true)
                                onTargetSizeMbChange(mb.toInt().toString())
                            },
                            onToggleStrictCap = onToggleStrictCap,
                            onToggleLockResolution = onToggleLockResolution
                        )
                    }
                }
            }

            // Export progress, result and errors (always visible when relevant)
            if (state.isExporting) {
                LinearProgressIndicator(
                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            state.statusMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (state.outputUri != null) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = msg.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        state.outputUri?.let { outUri ->
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { onOpenExport(outUri) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_open_export_btn))
                                }
                                OutlinedButton(
                                    onClick = { onShareExport(outUri) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_share_export_btn))
                                }
                                if (onInspectExport != null) {
                                    OutlinedButton(
                                        onClick = { onInspectExport(outUri) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Info, contentDescription = null)
                                        Text(" " + stringResource(R.string.studio_inspect_export_btn))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Single Export & Queue bar: every applicable option is applied together in ONE pass.
            if (fileLoaded && !isSlideshow && !isMergePanel && formReady) {
                val blocked = !caps.isImage && state.compatibilityReport.isExportBlocked
                val nothingToDo = caps.isImage && !state.imageHasChanges
                val count = if (state.isBatch) state.batchUris.size else 1
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onExportPrimary,
                        enabled = !state.isExporting && !blocked && !nothingToDo,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        val buttonText = when {
                            blocked -> stringResource(R.string.studio_btn_fix_conflict)
                            nothingToDo -> stringResource(R.string.studio_btn_change_option)
                            count > 1 -> pluralStringResource(R.plurals.studio_btn_export_count, count, count)
                            else -> stringResource(R.string.studio_btn_export_now)
                        }
                        Text(" $buttonText")
                    }
                    OutlinedButton(
                        onClick = onQueuePrimary,
                        enabled = !blocked && !nothingToDo,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_btn_queue_bg))
                    }
                }
            }

            Spacer(modifier = Modifier.heightIn(min = 16.dp))
        }
    }
}

/** File summary header with Change File / Close actions and the homogeneous-batch notice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceHeaderCard(
    state: MediaStudioUiState,
    onPickFile: () -> Unit,
    onClearInput: () -> Unit,
    onPickCoverImageToVideo: () -> Unit,
    onClearCoverImageToVideo: () -> Unit,
    onPickExternalSubtitle: () -> Unit = {},
    onAutoGenerateSubtitles: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = studioSourceIcon(state),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.displayName.ifBlank { stringResource(R.string.studio_loading_file) },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    state.metadata?.let { meta ->
                        Text(
                            text = buildSourceSummary(meta),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (state.isBatch) {
                Text(
                    text = pluralStringResource(
                        R.plurals.studio_batch_notice,
                        state.batchUris.size,
                        state.batchUris.size
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onPickFile,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text(" " + stringResource(R.string.studio_change_file))
                }
                OutlinedButton(
                    onClick = onClearInput,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = null)
                    Text(" " + stringResource(R.string.studio_close_file))
                }

                // Audio-only / tracker / MIDI source -> optional cover image to render a video
                if (state.isAudioOnlySource) {
                    if (state.coverImageToVideoUri == null) {
                        OutlinedButton(
                            onClick = onPickCoverImageToVideo,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.studio_add_cover_video))
                        }
                    } else {
                        androidx.compose.material3.AssistChip(
                            onClick = onClearCoverImageToVideo,
                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.studio_video_cover_chip,
                                        state.coverImageDisplayName ?: stringResource(R.string.studio_image_fallback_name)
                                    )
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                // Video without embedded/sidecar subtitles can still attach or auto-generate captions
                if (state.capabilities.showVideoSection && !state.capabilities.showSubtitleSection) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (onAutoGenerateSubtitles != null && state.capabilities.hasAudio) {
                            OutlinedButton(
                                onClick = onAutoGenerateSubtitles,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.ai_speech_action_auto_subtitles))
                            }
                        }
                        OutlinedButton(
                            onClick = onPickExternalSubtitle,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.studio_attach_subtitles))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun buildSourceSummary(meta: MediaMetadataInfo): String {
    val defaultExt = stringResource(R.string.studio_summary_default_ext)
    val ultraHdr = stringResource(R.string.studio_summary_ultra_hdr)
    val hdr10 = stringResource(R.string.studio_summary_hdr10)
    val trackerMidi = stringResource(R.string.studio_summary_tracker_midi)
    val subText = if (meta.subtitleTracks.isNotEmpty()) {
        pluralStringResource(R.plurals.studio_summary_sub_count, meta.subtitleTracks.size, meta.subtitleTracks.size)
    } else null
    return buildString {
        append(meta.containerExtension.uppercase().ifBlank { defaultExt })
        meta.fileSizeBytes?.let { append(" \u2022 ${MediaMetadataInfo.formatBytes(it)}") }
        meta.imageStream?.let { img ->
            append(" \u2022 ${img.resolutionLabel} (${img.megapixelsLabel})")
            if (img.hasUltraHdrGainmap) append(" \u2022 $ultraHdr")
        }
        if (!meta.isImage && meta.durationMs > 0L) append(" \u2022 ${meta.formattedDuration}")
        meta.videoStream?.takeIf { !it.isAttachedPic }?.let { v ->
            append(" \u2022 ${v.codecLabel} ${v.resolutionLabel}")
            if (v.isTenBitOrHdr) append(" $hdr10")
        }
        if (meta.isTrackerOrMidi) {
            append(" \u2022 $trackerMidi")
        } else {
            meta.audioStream?.let { a -> append(" \u2022 ${a.codecLabel}") }
        }
        if (subText != null) append(" \u2022 $subText")
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MediaStudioScreenLargeFontPreview() {
    _1337VideoEditorTheme {
        MediaStudioScreenContent(
            state = MediaStudioUiState(
                inputUri = Uri.parse("file:///storage/emulated/0/Movies/Demo_HDR10.mkv"),
                displayName = "Demo_HDR10.mkv",
                metadata = MediaMetadataInfo(
                    uri = Uri.parse("file:///storage/emulated/0/Movies/Demo_HDR10.mkv"),
                    fileName = "Demo_HDR10.mkv",
                    fileSizeBytes = 128L * 1024L * 1024L,
                    containerMimeType = "video/x-matroska",
                    containerExtension = "mkv",
                    durationMs = 185_000L,
                    overallBitrateBps = 5_800_000L,
                    videoStream = VideoStreamInfo(
                        codecMime = "video/hevc",
                        codecLabel = "HEVC",
                        width = 3840,
                        height = 2160,
                        rotationDegrees = 0,
                        frameRate = 60f,
                        bitrateBps = 5_000_000L,
                        profile = null,
                        isHdr = true,
                        bitDepth = 10
                    ),
                    audioStream = AudioStreamInfo(
                        codecMime = "audio/vnd.dts",
                        codecLabel = "DTS",
                        sampleRateHz = 48_000,
                        channelCount = 6,
                        bitrateBps = 768_000L
                    )
                ),
                levelingMode = AudioLevelingMode.NIGHT_MODE
            ),
            showFfmpegConsoleButton = true
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MediaStudioPickerFirstPreview() {
    _1337VideoEditorTheme {
        MediaStudioScreenContent(state = MediaStudioUiState())
    }
}

private fun decodeStudioHistogramSample(
    context: android.content.Context,
    uri: Uri,
    maxSidePx: Int
): Bitmap? {
    val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, optsBounds)
        }
    }
    if (optsBounds.outWidth > 0 && optsBounds.outHeight > 0) {
        var sampleSize = 1
        val maxDim = maxOf(optsBounds.outWidth, optsBounds.outHeight)
        while (maxDim / sampleSize > maxSidePx) {
            sampleSize *= 2
        }
        val decoded = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(
                    stream,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            }
        }.getOrNull()
        if (decoded != null) return decoded
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val maxDim = maxOf(w, h)
                if (maxDim > maxSidePx) {
                    val scale = maxSidePx.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
    }
    return null
}
