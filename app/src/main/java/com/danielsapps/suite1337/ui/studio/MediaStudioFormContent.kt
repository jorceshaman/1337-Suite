package com.danielsapps.suite1337.ui.studio

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AssistChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.CompatibilityQuickFix
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioSection
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SectionAnchor(
    requester: BringIntoViewRequester,
    content: @Composable () -> Unit
) {
    Box(modifier = Modifier.bringIntoViewRequester(requester)) { content() }
}

private fun isAdvancedStudioPanel(panel: StudioPanel): Boolean =
    panel == StudioPanel.SUBTITLES ||
        panel == StudioPanel.GIF_FRAME ||
        panel == StudioPanel.TAGS_ART

private fun isAdvancedStudioSection(section: StudioSection?): Boolean =
    section == StudioSection.SUBTITLES ||
        section == StudioSection.TAGS ||
        section == StudioSection.EXTRAS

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
    onOpenPhotoCropOverlay: () -> Unit = {},
    onResetPhotoCrop: () -> Unit = {},
    onPhotoBrightnessChange: (Float) -> Unit = {},
    onPhotoContrastChange: (Float) -> Unit = {},
    onPhotoSaturationChange: (Float) -> Unit = {},
    onPhotoWarmthChange: (Float) -> Unit = {},
    onResetPhotoLightColor: () -> Unit = {},
    onToggleMuteVideoAudio: () -> Unit = {},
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
    onOpenAudioMagicEraser: (() -> Unit)? = null,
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
    onOpenPhotoEditStack: (() -> Unit)? = null,
    onOpenMultiClipMerger: (() -> Unit)? = null,
    advancedVideoToolsSlot: (@Composable () -> Unit)? = null,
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
    onSelectSaveToRemoteFolder: (Boolean) -> Unit = {},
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

    var advancedExpanded by rememberSaveable(state.inputUri?.toString()) {
        mutableStateOf(isAdvancedStudioPanel(state.activePanel) || isAdvancedStudioSection(state.scrollTarget))
    }

    val requesters = remember { StudioSection.entries.associateWith { BringIntoViewRequester() } }
    LaunchedEffect(state.scrollTarget, formReady, state.metadata) {
        val target = state.scrollTarget ?: return@LaunchedEffect
        if (!formReady) return@LaunchedEffect
        if (isAdvancedStudioSection(target)) {
            advancedExpanded = true
        }
        val resolved = caps.resolveSection(target)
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
                            Icon(Icons.Default.Terminal, contentDescription = stringResource(R.string.studio_open_ffmpeg_console_cd))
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
                isMergePanel -> {
                    mergePanelSlot.invoke()
                    OutlinedButton(onClick = { onSelectPanel(StudioPanel.OVERVIEW) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.studio_edit_single_instead))
                    }
                }
                isSlideshow -> {
                    SlideshowMakerCard(
                        state = state, onPickPhotos = onPickSlideshowPhotos, onRemovePhoto = onRemoveSlideshowPhoto,
                        onSlideDurationChange = onSlideshowDurationChange, onSelectTransition = onSelectSlideshowTransition,
                        onSelectAspect = onSelectSlideshowAspect, onSelectHeight = onSelectSlideshowHeight,
                        onPickAudio = onPickSlideshowAudio, onClearAudio = onClearSlideshowAudio,
                        onExportSlideshow = onExportSlideshow, onQueueSlideshow = onQueueSlideshow
                    )
                    OutlinedButton(onClick = { onSelectPanel(StudioPanel.OVERVIEW) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.studio_edit_single_instead))
                    }
                    if (state.slideshowPhotoUris.isNotEmpty()) {
                        EstimatedSizeSummaryCard(
                            estimate = state.sizeEstimate, useTargetSizeMode = state.useTargetSizeMode,
                            targetSizeMbInput = state.targetSizeMbInput, strictSizeCap = state.strictSizeCap,
                            lockResolution = state.lockResolution, showVideoTargetOptions = true,
                            onToggleTargetSizeMode = onToggleTargetSizeMode, onTargetSizeMbChange = onTargetSizeMbChange,
                            onSelectQuickTargetMb = { mb -> onToggleTargetSizeMode(true); onTargetSizeMbChange(mb.toInt().toString()) },
                            onToggleStrictCap = onToggleStrictCap, onToggleLockResolution = onToggleLockResolution
                        )
                    }
                }
                !fileLoaded -> {
                    StudioFilePickerPanel(state.recentItems, onPickFile, onPickFromGallery, onOpenRecent)
                    if (settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW) ||
                        (settings.isFeatureVisible(AppFeature.MERGE) && (mergePanelSlot != null || onOpenMultiClipMerger != null))
                    ) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW)) {
                                OutlinedButton(onClick = { onSelectPanel(StudioPanel.SLIDESHOW) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Default.Slideshow, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_create_slideshow))
                                }
                            }
                            if (settings.isFeatureVisible(AppFeature.MERGE) && (mergePanelSlot != null || onOpenMultiClipMerger != null)) {
                                OutlinedButton(
                                    onClick = { if (mergePanelSlot != null) onSelectPanel(StudioPanel.MERGE) else onOpenMultiClipMerger?.invoke() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.CallMerge, contentDescription = null)
                                    Text(" " + stringResource(R.string.studio_open_merger_btn))
                                }
                            }
                        }
                    }
                }
                else -> {
                    SourceHeaderCard(state, onPickFile, onClearInput, onPickCoverImageToVideo, onClearCoverImageToVideo, onPickExternalSubtitle, onAutoGenerateSubtitles)
                    if (state.isStagingRemoteSource) {
                        if (state.remoteStageTotalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { (state.remoteStageProgressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = stringResource(
                                    R.string.studio_staging_remote_progress,
                                    state.remoteStageProgressPercent,
                                    com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor.formatBytes(state.remoteStageBytesCopied),
                                    com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor.formatBytes(state.remoteStageTotalBytes)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = stringResource(
                                    R.string.studio_staging_remote_indeterminate,
                                    com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor.formatBytes(state.remoteStageBytesCopied)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (state.isInspecting || state.metadata == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.studio_probing_streams), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        // Preview
                        if (caps.isImage) {
                            Box(modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp).clip(RoundedCornerShape(12.dp))) {
                                AsyncImage(
                                    model = WideFormatImageLoader.coilModelFor(state.inputUri),
                                    contentDescription = state.displayName,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (state.showHistogram && state.showClippingZebra) {
                                    ClippingZebraCanvasOverlay(histogramWorkspace, histogramGen, Modifier.fillMaxSize())
                                }
                                if (state.showHistogram) {
                                    LiveHistogramOverlayCard(
                                        histogramWorkspace, histogramGen, state.showClippingZebra, onToggleClippingZebra,
                                        Modifier.align(Alignment.BottomEnd).padding(8.dp).fillMaxWidth(0.76f)
                                    )
                                }
                            }
                        } else {
                            previewSlot()
                        }

                        // ---- TIER 1: VISIBLE BY DEFAULT — BASIC EDITING ----
                        if (caps.showPhotoSection) {
                            SectionAnchor(requesters.getValue(StudioSection.PHOTO)) {
                                StudioBasicPhotoCard(
                                    state = state,
                                    onOpenCropOverlay = onOpenPhotoCropOverlay,
                                    onResetCrop = onResetPhotoCrop,
                                    onSelectImageFormat = onSelectImageFormat,
                                    onSelectMaxDimension = onSelectImageMaxDimension,
                                    onBrightnessChange = onPhotoBrightnessChange,
                                    onContrastChange = onPhotoContrastChange,
                                    onSaturationChange = onPhotoSaturationChange,
                                    onWarmthChange = onPhotoWarmthChange,
                                    onResetLightColor = onResetPhotoLightColor
                                )
                            }
                        } else {
                            if (caps.showTrimTimeline) {
                                SectionAnchor(requesters.getValue(StudioSection.TIMELINE)) {
                                    WaveformMultiCutTimelineCard(
                                        state.waveformPeaks, state.durationMs, playheadMs, isPlaying,
                                        state.selectionStartMs, state.selectionEndMs, state.keptSegments,
                                        state.cutUndoStack.isNotEmpty(), state.fadeInMs, state.fadeOutMs,
                                        onTogglePlayPause, onSeekToMs, onSetMarkerA, onSetMarkerB,
                                        onNudgeMarkerA, onNudgeMarkerB, onKeepOnlySelection, onRippleDeleteSelection,
                                        onUndoCut, onResetCuts, onFadeInChange, onFadeOutChange
                                    )
                                }
                            }
                            val showVideo = (caps.showVideoSection && !state.extractAudioOnly) ||
                                (state.isAudioOnlySource && state.coverImageToVideoUri != null)
                            if (showVideo) {
                                StudioBasicVideoQuickCard(
                                    state = state,
                                    onSelectHeight = onSelectHeight,
                                    onSelectSpeed = onSelectSpeed,
                                    onOriginalVolumeChange = onOriginalVolumeChange,
                                    onToggleMute = onToggleMuteVideoAudio
                                )
                                SectionAnchor(requesters.getValue(StudioSection.CROP_PAD)) {
                                    CropBlurPadCard(state, onSelectAspect, onSelectFitMode, onBlurRadiusChange, onCropInsetChange, onSelectRotation, onSelectFlip)
                                }
                            } else if (caps.showAudioSection) {
                                StudioBasicAudioQuickCard(
                                    state = state,
                                    onSelectContainerOriginal = onSelectContainerOriginal,
                                    onSelectAudioContainer = onSelectContainer,
                                    onOriginalVolumeChange = onOriginalVolumeChange,
                                    onToggleNormalizeLufs = onToggleNormalizeLufs,
                                    onTempoChange = onTempoChange
                                )
                            }
                        }

                        // ---- TIER 2: COLLAPSED BY DEFAULT — ADVANCED ENCODING, FILTERS & METADATA ----
                        SuiteExpandableSection(
                            title = stringResource(R.string.studio_advanced_section_title),
                            expanded = advancedExpanded,
                            onExpandedChange = { advancedExpanded = it },
                            modifiedCount = state.advancedModifiedCount
                        ) {
                            if (caps.showPhotoSection) {
                                PhotoAdvancedOptionsCard(
                                    state = state,
                                    onSelectQuality = onSelectImageQuality,
                                    onSetStripExif = onSetImageStripExif,
                                    onSetDropGainmap = onSetImageDropGainmap,
                                    onOpenLayerEditor = onOpenLayerEditor,
                                    onOpenMaskingCanvas = onOpenMaskingCanvas,
                                    onOpenRawLutStudio = onOpenRawLutStudio,
                                    onOpenPhotoEditStack = onOpenPhotoEditStack,
                                    onImportLutClick = onImportLutClick,
                                    onSelectLut = onSelectLut,
                                    onLutIntensityChange = onLutIntensityChange,
                                    onDeleteLut = onDeleteLut
                                )
                            } else {
                                if (caps.showOutputMode) {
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
                                val showVideo = (caps.showVideoSection && !state.extractAudioOnly) ||
                                    (state.isAudioOnlySource && state.coverImageToVideoUri != null)
                                if (showVideo) {
                                    SectionAnchor(requesters.getValue(StudioSection.VIDEO)) {
                                        VideoTrackExportCard(
                                            state, onSelectContainerOriginal, onSelectContainer, onSelectVideoCodec,
                                            onSelectHeight, onSelectFps, onQualityOriginal, onCrfChange, onExplicitBitrateChange,
                                            onToggleHdrToSdr, onToggleStabilize, onStabilizeSmoothingChange, onSelectSpeed,
                                            onToggleSmoothMotion, onSelectReverseMode, onWatermarkTextChange,
                                            onPickWatermarkImage, onClearWatermarkImage, onSelectWatermarkPosition,
                                            onWatermarkOpacityChange, onImportLutClick, onSelectLut, onLutIntensityChange, onDeleteLut
                                        )
                                    }
                                }
                                if (caps.showAudioSection) {
                                    SectionAnchor(requesters.getValue(StudioSection.AUDIO)) {
                                        AudioTrackAndLevelerCard(
                                            state, state.extractAudioOnly || (state.isAudioOnlySource && state.coverImageToVideoUri == null),
                                            onSelectContainerOriginal, onSelectContainer, onSelectAudioCodec,
                                            onSelectAudioBitrate, onSelectAudioBitrateOriginal, onSelectSampleRate, onSelectChannels,
                                            onSelectAudioTrack, onSelectLevelingMode, onSelectVoiceFocus, onToggleNormalizeLufs,
                                            onToggleDenoise, onToggleRemoveSilence, onPitchChange, onTempoChange, onSelectEqPreset,
                                            onFadeInChange, onFadeOutChange, onOriginalVolumeChange, onPickSecondaryAudio,
                                            onClearSecondaryAudio, onSecondaryVolumeChange, onToggleLoopSecondary
                                        )
                                        if (onOpenStemsDialogueRemix != null) {
                                            OutlinedButton(onClick = onOpenStemsDialogueRemix, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
                                                Text(stringResource(R.string.studio_action_split_stems_dialogue))
                                            }
                                        }
                                        if (onOpenAudioMagicEraser != null) {
                                            OutlinedButton(onClick = onOpenAudioMagicEraser, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
                                                Text(stringResource(R.string.audio_magic_eraser_open_btn))
                                            }
                                        }
                                    }
                                }
                                if (caps.showSubtitleSection) {
                                    SectionAnchor(requesters.getValue(StudioSection.SUBTITLES)) {
                                        SubtitleTrackCard(
                                            state, onSelectSubtitleAction, onSelectSubtitleTrack, onSelectSidecarSubtitle,
                                            onPickExternalSubtitle, onClearExternalSubtitle, onAutoGenerateSubtitles
                                        )
                                    }
                                }
                                if (caps.showAudioSection) {
                                    SectionAnchor(requesters.getValue(StudioSection.TAGS)) {
                                        TagsAndCoverArtCard(
                                            state, onTagTitleChange, onTagArtistChange, onTagAlbumChange, onTagYearChange,
                                            onTagGenreChange, onTagCommentChange, onPickCoverArt, onClearCoverArt
                                        )
                                    }
                                }
                                if (caps.hasVideo && !caps.isImage) {
                                    SectionAnchor(requesters.getValue(StudioSection.EXTRAS)) {
                                        GifAndFrameGrabCard(
                                            state, playheadMs, onSelectAnimatedFormat, onSelectAnimatedFps, onSelectAnimatedWidth,
                                            onExportAnimated, onSelectFrameFormat, onGrabFrame
                                        )
                                    }
                                }
                                advancedVideoToolsSlot?.invoke()
                                if (showFfmpegConsoleButton) {
                                    OutlinedButton(onClick = onOpenFfmpegConsole, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Terminal, contentDescription = null)
                                        Text(" " + stringResource(R.string.studio_open_ffmpeg_console_cd))
                                    }
                                }
                                if (onOpenLayerEditor != null || onOpenMaskingCanvas != null || onOpenRawLutStudio != null) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (onOpenRawLutStudio != null) {
                                            AssistChip(onClick = onOpenRawLutStudio, leadingIcon = { Icon(Icons.Default.RawOn, null) }, label = { Text(stringResource(R.string.studio_open_raw_develop)) }, modifier = Modifier.heightIn(min = 48.dp))
                                        }
                                        if (onOpenLayerEditor != null) {
                                            AssistChip(onClick = onOpenLayerEditor, leadingIcon = { Icon(Icons.Default.Layers, null) }, label = { Text(stringResource(R.string.studio_open_layer_studio)) }, modifier = Modifier.heightIn(min = 48.dp))
                                        }
                                        if (onOpenMaskingCanvas != null) {
                                            AssistChip(onClick = onOpenMaskingCanvas, leadingIcon = { Icon(Icons.Default.Brush, null) }, label = { Text(stringResource(R.string.studio_open_ai_studio)) }, modifier = Modifier.heightIn(min = 48.dp))
                                        }
                                    }
                                }
                            }
                        }

                        if (!caps.isImage) {
                            CompatibilityBannerCard(report = state.compatibilityReport, onApplyQuickFix = onApplyQuickFix)
                        }

                        EstimatedSizeSummaryCard(
                            estimate = state.sizeEstimate, useTargetSizeMode = state.useTargetSizeMode,
                            targetSizeMbInput = state.targetSizeMbInput, strictSizeCap = state.strictSizeCap,
                            lockResolution = state.lockResolution, showVideoTargetOptions = state.showVideoControls,
                            onToggleTargetSizeMode = onToggleTargetSizeMode, onTargetSizeMbChange = onTargetSizeMbChange,
                            onSelectQuickTargetMb = { mb -> onToggleTargetSizeMode(true); onTargetSizeMbChange(mb.toInt().toString()) },
                            onToggleStrictCap = onToggleStrictCap, onToggleLockResolution = onToggleLockResolution
                        )
                    }
                }
            }

            if (state.isExporting) {
                LinearProgressIndicator(progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
            state.statusMessage?.let { msg ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (state.outputUri != null) Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            Text(msg.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        state.outputUri?.let { outUri ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onOpenExport(outUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Text(" " + stringResource(R.string.studio_open_export_btn))
                                }
                                OutlinedButton(onClick = { onShareExport(outUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Default.Share, null); Text(" " + stringResource(R.string.studio_share_export_btn))
                                }
                                if (onInspectExport != null) {
                                    OutlinedButton(onClick = { onInspectExport(outUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Info, null); Text(" " + stringResource(R.string.studio_inspect_export_btn))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            state.errorMessage?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(err.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(12.dp))
                }
            }

            if (fileLoaded && !isSlideshow && !isMergePanel && formReady) {
                state.remoteOrigin?.let { origin ->
                    StudioDropdown(
                        label = stringResource(R.string.studio_export_destination_label),
                        options = listOf(
                            StudioOption(false, stringResource(R.string.studio_export_dest_default)),
                            StudioOption(true, stringResource(R.string.studio_export_dest_remote_source, origin.serverLabel))
                        ),
                        selected = state.saveExportToRemoteSourceFolder,
                        onSelect = onSelectSaveToRemoteFolder
                    )
                }
                val blocked = !caps.isImage && state.compatibilityReport.isExportBlocked
                val nothingToDo = caps.isImage && !state.imageHasChanges
                val count = if (state.isBatch) state.batchUris.size else 1
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = onExportPrimary, enabled = !state.isExporting && !blocked && !nothingToDo, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        val buttonText = when {
                            blocked -> stringResource(R.string.studio_btn_fix_conflict)
                            nothingToDo -> stringResource(R.string.studio_btn_change_option)
                            count > 1 -> pluralStringResource(R.plurals.studio_btn_export_count, count, count)
                            else -> stringResource(R.string.studio_btn_export_now)
                        }
                        Text(" $buttonText")
                    }
                    OutlinedButton(onClick = onQueuePrimary, enabled = !blocked && !nothingToDo, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_btn_queue_bg))
                    }
                }
            }
            Spacer(modifier = Modifier.heightIn(min = 16.dp))
        }
    }
}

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
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(studioSourceIcon(state), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(state.displayName.ifBlank { stringResource(R.string.studio_loading_file) }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    state.metadata?.let { Text(buildSourceSummary(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (state.isBatch) {
                Text(pluralStringResource(R.plurals.studio_batch_notice, state.batchUris.size, state.batchUris.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onPickFile, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null); Text(" " + stringResource(R.string.studio_change_file))
                }
                OutlinedButton(onClick = onClearInput, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Close, contentDescription = null); Text(" " + stringResource(R.string.studio_close_file))
                }
                if (state.isAudioOnlySource) {
                    if (state.coverImageToVideoUri == null) {
                        OutlinedButton(onClick = onPickCoverImageToVideo, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.studio_add_cover_video)) }
                    } else {
                        AssistChip(
                            onClick = onClearCoverImageToVideo,
                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                            label = { Text(stringResource(R.string.studio_video_cover_chip, state.coverImageDisplayName ?: stringResource(R.string.studio_image_fallback_name))) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                if (state.capabilities.showVideoSection && !state.capabilities.showSubtitleSection) {
                    if (onAutoGenerateSubtitles != null && state.capabilities.hasAudio) {
                        OutlinedButton(onClick = onAutoGenerateSubtitles, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.ai_speech_action_auto_subtitles)) }
                    }
                    OutlinedButton(onClick = onPickExternalSubtitle, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.studio_attach_subtitles)) }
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
    val subText = if (meta.subtitleTracks.isNotEmpty()) pluralStringResource(R.plurals.studio_summary_sub_count, meta.subtitleTracks.size, meta.subtitleTracks.size) else null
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
        if (meta.isTrackerOrMidi) append(" \u2022 $trackerMidi")
        else meta.audioStream?.let { append(" \u2022 ${it.codecLabel}") }
        if (subText != null) append(" \u2022 $subText")
    }
}
