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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioStreamInfo
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.VideoStreamInfo
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.VideoHistogramSamplerEffect
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropOverlay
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
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = null,
    remoteStorageCoordinator: com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val customFfmpegPresets by viewModel.customFfmpegPresets.collectAsStateWithLifecycle()
    var showFfmpegConsole by remember { mutableStateOf(false) }
    var showPhotoCropOverlay by remember { mutableStateOf(false) }
    var videoSurfaceContainer by remember { mutableStateOf<View?>(null) }
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }

    val previewPlayer = remember(context) {
        HybridMediaPlayer(
            context = context,
            soundFontPathProvider = { settings.midiSoundFontPath },
            initialEnginePreference = settings.defaultPlayerEngine
        )
    }
    DisposableEffect(previewPlayer) { onDispose { previewPlayer.release() } }
    val playerState by previewPlayer.state.collectAsStateWithLifecycle()

    LaunchedEffect(initialPanel, initialUri, initialBatchUris, initialLevelingMode, initialVoiceFocusMode, initialExtractAudio) {
        viewModel.initializeDeepLink(initialPanel, initialUri, initialBatchUris, initialLevelingMode, initialVoiceFocusMode, initialExtractAudio)
        if (initialPanel == StudioPanel.MERGE && mergeViewModel != null && initialBatchUris.isNotEmpty()) {
            if (mergeViewModel.uiState.value.clips.isEmpty()) mergeViewModel.addClips(initialBatchUris)
        }
    }

    LaunchedEffect(state.inputUri, state.metadata?.containerExtension) {
        val uri = state.inputUri ?: return@LaunchedEffect
        val meta = state.metadata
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

    LaunchedEffect(playerState.isPlaying) {
        while (playerState.isPlaying) {
            previewPlayer.pollPlaybackPosition()
            delay(120L)
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::selectInputUri) }
    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(viewModel::selectInputUri) }
    val coverImageToVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setCoverImageToVideo) }
    val watermarkImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setWatermarkImage) }
    val secondaryAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setSecondaryAudio) }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setExternalSubtitle) }
    val coverArtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setCoverArt) }
    val slideshowPhotosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) viewModel.setSlideshowPhotos(it) }
    val slideshowAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::setSlideshowAudio) }
    val lutDocPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(viewModel::importLut) }

    LaunchedEffect(state.inputUri, state.showHistogram, state.metadata?.isImage) {
        val uri = state.inputUri
        if (!state.showHistogram || state.metadata?.isImage != true || uri == null) return@LaunchedEffect
        val ok = withContext(Dispatchers.IO) {
            val sample = decodeStudioHistogramSample(context, uri, maxSidePx = 512) ?: return@withContext false
            try { LiveHistogramAnalyzer.analyzeBitmap(sample, histogramWorkspace) } finally { if (!sample.isRecycled) sample.recycle() }
        }
        if (ok) histogramGen = histogramWorkspace.generation
    }

    VideoHistogramSamplerEffect(
        enabled = state.showHistogram && state.showVideoControls && state.inputUri != null && state.metadata?.isImage != true,
        isPlaying = playerState.isPlaying,
        positionKey = playerState.positionMs / 150L,
        surfaceContainer = videoSurfaceContainer,
        workspace = histogramWorkspace,
        onFrameAnalyzed = { histogramGen = it }
    )

    Box(modifier = Modifier.fillMaxSize()) {
        MediaStudioScreenContent(
            state = state,
            playheadMs = playerState.positionMs,
            isPlaying = playerState.isPlaying,
            settings = settings,
            showFfmpegConsoleButton = settings.enableCustomFfmpegConsole && settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE),
            histogramWorkspace = histogramWorkspace,
            histogramGen = histogramGen,
            previewSlot = {
                if (state.inputUri != null && state.showVideoControls) {
                    Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) {
                        HybridPlayerSurface(previewPlayer, Modifier.fillMaxSize(), showEngineBadge = true, onSurfaceContainerAvailable = { videoSurfaceContainer = it })
                        if (state.showHistogram && state.showClippingZebra) ClippingZebraCanvasOverlay(histogramWorkspace, histogramGen, Modifier.fillMaxSize())
                        if (state.showHistogram) {
                            LiveHistogramOverlayCard(
                                histogramWorkspace, histogramGen, state.showClippingZebra, viewModel::toggleClippingZebra,
                                Modifier.align(Alignment.BottomEnd).padding(8.dp).fillMaxWidth(0.76f)
                            )
                        }
                    }
                }
            },
            mergePanelSlot = if (mergeViewModel != null) {
                { MultiClipMergerPanel(mergeViewModel, hasBatchQueueSupport = true, onInspectOutput = onInspectOutput, onQueuedFeedback = onOpenQueue) }
            } else null,
            queueBadgeSlot = { QueueBadgeIconButton(jobQueueRepository = jobQueueRepository, onClick = onOpenQueue) },
            onOpenFfmpegConsole = { showFfmpegConsole = true },
            onOpenPhotoCropOverlay = { showPhotoCropOverlay = true },
            onResetPhotoCrop = viewModel::resetPhotoCropState,
            onPhotoBrightnessChange = viewModel::setPhotoBrightness,
            onPhotoContrastChange = viewModel::setPhotoContrast,
            onPhotoSaturationChange = viewModel::setPhotoSaturation,
            onPhotoWarmthChange = viewModel::setPhotoWarmth,
            onResetPhotoLightColor = viewModel::resetPhotoLightAndColor,
            onToggleMuteVideoAudio = viewModel::toggleMuteVideoAudio,
            onPickFile = { mediaPicker.launch(MediaFormatRegistry.STUDIO_PICKER_MIME_TYPES) },
            onPickFromGallery = { galleryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            onOpenRecent = viewModel::selectInputUri,
            onClearInput = viewModel::clearInput,
            onScrollTargetConsumed = viewModel::consumeScrollTarget,
            onSelectPanel = viewModel::setActivePanel,
            onTogglePlayPause = previewPlayer::togglePlayPause,
            onSeekToMs = { previewPlayer.seekTo(it) },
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
                { state.inputUri?.let { uri -> onAutoGenerateSubtitles(uri, state.metadata?.fileName ?: uri.lastPathSegment.orEmpty()) } }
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
            onSelectSaveToRemoteFolder = viewModel::setSaveExportToRemoteSourceFolder,
            onOpenExport = { uri ->
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, resources.getString(R.string.studio_open_export_chooser)))
                }
            },
            onShareExport = { uri ->
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = context.contentResolver.getType(uri) ?: "*/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, resources.getString(R.string.studio_share_export_chooser)))
                }
            },
            onInspectExport = onInspectOutput,
            onBack = onBack
        )

        if (showPhotoCropOverlay && state.isImageSource && state.inputUri != null) {
            QuickPhotoCropOverlay(
                item = null,
                previewUri = state.inputUri,
                displayName = state.displayName,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator,
                initialState = state.photoCropState,
                onDismiss = { showPhotoCropOverlay = false },
                onApplyToStudio = { updatedCrop ->
                    viewModel.setPhotoCropState(updatedCrop)
                    showPhotoCropOverlay = false
                }
            )
        }
    }

    if (showFfmpegConsole && settings.enableCustomFfmpegConsole && settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE)) {
        FfmpegConsoleSheet(
            presets = customFfmpegPresets,
            hasInputFile = state.inputUri != null,
            isRunning = state.isExporting,
            logPreview = state.lastFfmpegLog,
            onRunNow = { args, container -> showFfmpegConsole = false; viewModel.runCustomFfmpegNow(args, container) },
            onQueueJob = { args, container -> showFfmpegConsole = false; viewModel.queueCustomFfmpeg(args, container) },
            onSavePreset = viewModel::saveCustomFfmpegPreset,
            onDeletePreset = viewModel::deleteCustomFfmpegPreset,
            onDismiss = { showFfmpegConsole = false }
        )
    }
}

private fun decodeStudioHistogramSample(context: android.content.Context, uri: Uri, maxSidePx: Int): Bitmap? {
    val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, optsBounds) } }
    if (optsBounds.outWidth > 0 && optsBounds.outHeight > 0) {
        var sampleSize = 1
        val maxDim = maxOf(optsBounds.outWidth, optsBounds.outHeight)
        while (maxDim / sampleSize > maxSidePx) sampleSize *= 2
        val decoded = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sampleSize; inPreferredConfig = Bitmap.Config.ARGB_8888 })
            }
        }.getOrNull()
        if (decoded != null) return decoded
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width; val h = info.size.height; val maxDim = maxOf(w, h)
                if (maxDim > maxSidePx) {
                    val scale = maxSidePx.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
            }
        }.getOrNull()
    }
    return null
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
                    videoStream = VideoStreamInfo("video/hevc", "HEVC", 3840, 2160, 0, 60f, 5_000_000L, null, true, 10),
                    audioStream = AudioStreamInfo("audio/vnd.dts", "DTS", 48_000, 6, 768_000L)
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
    _1337VideoEditorTheme { MediaStudioScreenContent(state = MediaStudioUiState()) }
}
