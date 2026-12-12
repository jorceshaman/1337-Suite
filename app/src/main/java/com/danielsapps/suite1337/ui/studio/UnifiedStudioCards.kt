package com.danielsapps.suite1337.ui.studio

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.RecentMediaItem
import com.danielsapps.suite1337.core.media.RecentMediaKind
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.StudioOriginalLabels
import com.danielsapps.suite1337.core.media.StudioOptionCompatibility
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.settings.labelRes
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

/** `Original (16:9)` style label for the aspect dropdown (snaps to common ratios). */
@Composable
internal fun originalAspectLabel(meta: MediaMetadataInfo?): String {
    val v = meta?.videoStream ?: return stringResource(R.string.studio_orig_aspect_plain)
    val w = v.displayWidth
    val h = v.displayHeight
    if (w <= 0 || h <= 0) return stringResource(R.string.studio_orig_aspect_plain)
    val ratio = w.toDouble() / h.toDouble()
    val common = listOf(16 to 9, 9 to 16, 4 to 3, 3 to 4, 21 to 9, 1 to 1, 3 to 2, 2 to 3, 4 to 5)
    common.firstOrNull { (cw, ch) -> abs(ratio - cw.toDouble() / ch) / ratio < 0.015 }?.let { (cw, ch) ->
        return stringResource(R.string.studio_orig_aspect_ratio, cw, ch)
    }
    val g = gcd(w, h)
    val rw = w / g
    val rh = h / g
    return if (rw <= 64 && rh <= 64) {
        stringResource(R.string.studio_orig_aspect_ratio, rw, rh)
    } else {
        stringResource(R.string.studio_orig_aspect_decimal, String.format(Locale.US, "%.2f", ratio))
    }
}

// ---------------------------------------------------------------------------------------------
// File-first picker (rendered alone until a file is loaded + probed)
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioFilePickerPanel(
    recentItems: List<RecentMediaItem>,
    onPickFile: () -> Unit,
    onPickFromGallery: () -> Unit,
    onOpenRecent: (Uri) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.studio_picker_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.studio_picker_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.material3.Button(
                    onClick = onPickFile,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text(" " + stringResource(R.string.studio_picker_browse))
                }
                OutlinedButton(
                    onClick = onPickFromGallery,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                    Text(" " + stringResource(R.string.studio_picker_gallery))
                }
            }
        }
    }

    if (recentItems.isNotEmpty()) {
        Text(
            text = stringResource(R.string.studio_recent_items_heading),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(recentItems, key = { it.uri.toString() }) { item ->
                Column(
                    modifier = Modifier
                        .width(112.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenRecent(item.uri) },
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 84.dp)
                            .clip(RoundedCornerShape(10.dp))
                    ) {
                        if (item.kind == RecentMediaKind.AUDIO) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 84.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.AudioFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                        } else {
                            AsyncImage(
                                model = WideFormatImageLoader.coilModelFor(item.uri),
                                contentDescription = item.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 84.dp)
                            )
                        }
                    }
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Video section (rendered only when a video stream exists)
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoTrackExportCard(
    state: MediaStudioUiState,
    onSelectContainerOriginal: () -> Unit,
    onSelectContainer: (ContainerFormat) -> Unit,
    onSelectVideoCodec: (VideoCodecOption) -> Unit,
    onSelectHeight: (Int?) -> Unit,
    onSelectFps: (Int?) -> Unit,
    onQualityOriginal: () -> Unit,
    onCrfChange: (Int) -> Unit,
    onExplicitBitrateChange: (String) -> Unit,
    onToggleHdrToSdr: (Boolean) -> Unit,
    onToggleStabilize: (Boolean) -> Unit,
    onStabilizeSmoothingChange: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleSmoothMotion: (Boolean) -> Unit,
    onSelectReverseMode: (ReverseMode) -> Unit,
    onWatermarkTextChange: (String) -> Unit,
    onPickWatermarkImage: () -> Unit,
    onClearWatermarkImage: () -> Unit,
    onSelectWatermarkPosition: (WatermarkPosition) -> Unit,
    onWatermarkOpacityChange: (Float) -> Unit,
    onImportLutClick: (() -> Unit)? = null,
    onSelectLut: (String?) -> Unit = {},
    onLutIntensityChange: (Float) -> Unit = {},
    onDeleteLut: ((LutEntryInfo) -> Unit)? = null
) {
    val meta = state.metadata
    val caps = state.capabilities
    val compat = state.toCompatibilityInput()
    val video = meta?.videoStream
    val sourceHeight = video?.displayHeight ?: 0
    val sourceFps = video?.frameRate

    StudioSectionCard(title = stringResource(R.string.studio_section_video)) {
        val origContainer = StudioOriginalLabels.container(meta).asString()
        val containerItems: List<StudioOption<ContainerFormat?>> = ContainerFormat.VIDEO_CONTAINERS.map { fmt ->
            val flag = StudioOptionCompatibility.container(compat, meta, fmt)
            StudioOption<ContainerFormat?>(fmt, stringResource(fmt.labelRes), flag.compatible, flag.reason?.asString())
        }
        val containerOptions = buildList<StudioOption<ContainerFormat?>> {
            add(StudioOption(null, origContainer))
            addAll(containerItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_container),
            options = containerOptions,
            selected = if (state.containerOriginal) null else state.container,
            onSelect = { choice -> if (choice == null) onSelectContainerOriginal() else onSelectContainer(choice) }
        )

        val origVideoCodec = StudioOriginalLabels.videoCodec(meta).asString()
        val videoCodecItems = VideoCodecOption.entries.filter { it != VideoCodecOption.MATCH_SOURCE }.map { codec ->
            val flag = StudioOptionCompatibility.videoCodec(compat, meta, codec)
            StudioOption(codec, stringResource(codec.labelRes), flag.compatible, flag.reason?.asString())
        }
        val codecOptions = buildList<StudioOption<VideoCodecOption>> {
            add(StudioOption(VideoCodecOption.MATCH_SOURCE, origVideoCodec))
            addAll(videoCodecItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_video_codec),
            options = codecOptions,
            selected = state.videoCodec,
            onSelect = onSelectVideoCodec,
            supportingText = if (state.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                stringResource(R.string.studio_video_copy_supporting)
            } else {
                null
            }
        )

        val origResolution = StudioOriginalLabels.resolution(meta).asString()
        val resItems: List<StudioOption<Int?>> = listOf(2160, 1440, 1080, 720, 480, 360)
            .filter { h -> sourceHeight <= 0 || h < sourceHeight }
            .map { h ->
                val lbl = if (h == 2160) stringResource(R.string.studio_res_4k) else stringResource(R.string.studio_res_p, h)
                StudioOption<Int?>(h, lbl)
            }
        val resolutionOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origResolution))
            addAll(resItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_resolution),
            options = resolutionOptions,
            selected = state.targetHeightPx,
            onSelect = onSelectHeight
        )

        val origFps = StudioOriginalLabels.frameRate(meta).asString()
        val fpsItems: List<StudioOption<Int?>> = listOf(60, 50, 30, 25, 24, 15)
            .filter { fps -> sourceFps == null || fps < sourceFps - 0.5f }
            .map { fps -> StudioOption<Int?>(fps, stringResource(R.string.studio_fps_value, fps)) }
        val fpsOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origFps))
            addAll(fpsItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_frame_rate),
            options = fpsOptions,
            selected = state.targetFps,
            onSelect = onSelectFps
        )

        val qualityPresets = listOf(
            18 to stringResource(R.string.studio_quality_high),
            23 to stringResource(R.string.studio_quality_balanced),
            28 to stringResource(R.string.studio_quality_small),
            32 to stringResource(R.string.studio_quality_smallest)
        )
        val qualityKeepSource = stringResource(R.string.studio_quality_keep_source)
        val customQualityLabel = if (!state.videoQualityOriginal && qualityPresets.none { it.first == state.videoCrf }) {
            stringResource(R.string.studio_quality_custom, state.videoCrf)
        } else null
        val qualityOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, qualityKeepSource))
            qualityPresets.forEach { (crf, lbl) -> add(StudioOption(crf, lbl)) }
            if (customQualityLabel != null) {
                add(StudioOption(state.videoCrf, customQualityLabel))
            }
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_quality_bitrate),
            options = qualityOptions,
            selected = if (state.videoQualityOriginal) null else state.videoCrf,
            onSelect = { crf -> if (crf == null) onQualityOriginal() else onCrfChange(crf) }
        )
        if (!state.videoQualityOriginal && !state.useTargetSizeMode) {
            Text(
                text = stringResource(R.string.studio_crf_slider, state.videoCrf),
                style = MaterialTheme.typography.labelMedium
            )
            SuiteSlider(
                value = state.videoCrf.toFloat(),
                onValueChange = { onCrfChange(it.roundToInt()) },
                valueRange = 16f..34f
            )
            OutlinedTextField(
                value = state.explicitVideoBitrateMbpsInput,
                onValueChange = onExplicitBitrateChange,
                label = { Text(stringResource(R.string.studio_explicit_bitrate_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            )
        }

        if (caps.showHdrToneMap) {
            StudioDropdown(
                label = stringResource(R.string.studio_hdr_sdr_label),
                options = listOf(
                    StudioOption(false, stringResource(R.string.studio_hdr_keep_bit, video?.bitDepth ?: 10)),
                    StudioOption(true, stringResource(R.string.studio_hdr_convert_sdr))
                ),
                selected = state.hdrToSdrToneMap,
                onSelect = onToggleHdrToSdr
            )
        }

        HorizontalDivider()

        StudioDropdown(
            label = stringResource(R.string.studio_stabilize_label),
            options = listOf(
                StudioOption(false, stringResource(R.string.studio_stabilize_off)),
                StudioOption(true, stringResource(R.string.studio_stabilize_on))
            ),
            selected = state.stabilizeVideo,
            onSelect = onToggleStabilize
        )
        if (state.stabilizeVideo) {
            Text(
                stringResource(R.string.studio_stabilize_smoothing, state.stabilizeSmoothing),
                style = MaterialTheme.typography.labelMedium
            )
            SuiteSlider(
                value = state.stabilizeSmoothing.toFloat(),
                onValueChange = { onStabilizeSmoothingChange(it.roundToInt()) },
                valueRange = 5f..30f
            )
        }

        StudioDropdown(
            label = stringResource(R.string.studio_speed_label),
            options = listOf(
                StudioOption(1.0f, stringResource(R.string.studio_speed_original)),
                StudioOption(0.25f, stringResource(R.string.studio_speed_025)),
                StudioOption(0.5f, stringResource(R.string.studio_speed_05)),
                StudioOption(1.5f, stringResource(R.string.studio_speed_15)),
                StudioOption(2.0f, stringResource(R.string.studio_speed_20)),
                StudioOption(4.0f, stringResource(R.string.studio_speed_40))
            ),
            selected = state.speedFactor,
            onSelect = onSelectSpeed
        )
        if (state.speedFactor < 0.99f) {
            StudioToggleRow(
                title = stringResource(R.string.studio_smooth_motion_title),
                subtitle = stringResource(R.string.studio_smooth_motion_sub),
                checked = state.smoothMotionInterpolate,
                onCheckedChange = onToggleSmoothMotion
            )
        }

        StudioDropdown(
            label = stringResource(R.string.studio_reverse_label),
            options = ReverseMode.entries.map { mode ->
                StudioOption(
                    mode,
                    if (mode == ReverseMode.NONE) stringResource(R.string.studio_reverse_orig_forward) else stringResource(mode.labelRes)
                )
            },
            selected = state.reverseMode,
            onSelect = onSelectReverseMode
        )

        HorizontalDivider()

        Text(
            stringResource(R.string.studio_watermark_overlay_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        OutlinedTextField(
            value = state.watermarkText,
            onValueChange = onWatermarkTextChange,
            label = { Text(stringResource(R.string.studio_watermark_text_label)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onPickWatermarkImage,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Image, contentDescription = null)
                Text(
                    " " + stringResource(
                        if (state.watermarkImageName != null) R.string.studio_watermark_change_logo else R.string.studio_watermark_add_logo
                    )
                )
            }
            if (state.watermarkImageUri != null) {
                AssistChip(
                    onClick = onClearWatermarkImage,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    label = { Text(state.watermarkImageName ?: stringResource(R.string.studio_watermark_remove_logo)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        if (state.watermarkText.isNotBlank() || state.watermarkImageUri != null) {
            StudioDropdown(
                label = stringResource(R.string.studio_watermark_pos_label),
                options = WatermarkPosition.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                selected = state.watermarkPosition,
                onSelect = onSelectWatermarkPosition
            )
            Text(
                stringResource(R.string.studio_watermark_opacity, (state.watermarkOpacity * 100).roundToInt()),
                style = MaterialTheme.typography.labelMedium
            )
            SuiteSlider(
                value = state.watermarkOpacity,
                onValueChange = onWatermarkOpacityChange,
                valueRange = 0.2f..1.0f
            )
        }

        if (onImportLutClick != null) {
            HorizontalDivider()
            LutGradingStripCard(
                luts = state.availableLuts,
                swatches = state.lutSwatches,
                selectedLutPath = state.lutFilePath,
                intensity = state.lutIntensity,
                onImportLutClick = onImportLutClick,
                onSelectLut = onSelectLut,
                onIntensityChange = onLutIntensityChange,
                onDeleteLut = onDeleteLut
            )
        }
    }
}

@Composable
fun CropBlurPadCard(
    state: MediaStudioUiState,
    onSelectAspect: (AspectRatioPreset) -> Unit,
    onSelectFitMode: (AspectFitMode) -> Unit,
    onBlurRadiusChange: (Int) -> Unit,
    onCropInsetChange: (Int) -> Unit,
    onSelectRotation: (Int) -> Unit,
    onSelectFlip: (Boolean, Boolean) -> Unit
) {
    val meta = state.metadata
    val origAspect = originalAspectLabel(meta)
    StudioSectionCard(title = stringResource(R.string.studio_section_crop_rotate)) {
        StudioDropdown(
            label = stringResource(R.string.studio_label_aspect_ratio),
            options = AspectRatioPreset.entries.map { preset ->
                StudioOption(preset, if (preset == AspectRatioPreset.ORIGINAL) origAspect else stringResource(preset.labelRes))
            },
            selected = state.aspectRatioPreset,
            onSelect = onSelectAspect
        )

        if (state.aspectRatioPreset != AspectRatioPreset.ORIGINAL) {
            StudioDropdown(
                label = stringResource(R.string.studio_label_crop_fit),
                options = AspectFitMode.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                selected = state.aspectFitMode,
                onSelect = onSelectFitMode
            )
            if (state.aspectFitMode == AspectFitMode.BLUR_PAD) {
                Text(
                    stringResource(R.string.studio_blur_pad_slider, state.blurPadRadius),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = state.blurPadRadius.toFloat(),
                    onValueChange = { onBlurRadiusChange(it.roundToInt()) },
                    valueRange = 8f..48f
                )
            }
        }

        Text(
            text = if (state.cropInsetPercent == 0) {
                stringResource(R.string.studio_crop_inset_orig)
            } else {
                stringResource(R.string.studio_crop_inset_pct, state.cropInsetPercent)
            },
            style = MaterialTheme.typography.labelMedium
        )
        SuiteSlider(
            value = state.cropInsetPercent.toFloat(),
            onValueChange = { onCropInsetChange(it.roundToInt()) },
            valueRange = 0f..35f
        )

        RotationAndFlipDropdowns(
            originalRotationLabel = StudioOriginalLabels.rotation(meta).asString(),
            rotationDegrees = state.rotationDegrees,
            flipHorizontal = state.flipHorizontal,
            flipVertical = state.flipVertical,
            onSelectRotation = onSelectRotation,
            onSelectFlip = onSelectFlip
        )
    }
}

@Composable
internal fun RotationAndFlipDropdowns(
    originalRotationLabel: String,
    rotationDegrees: Int,
    flipHorizontal: Boolean,
    flipVertical: Boolean,
    onSelectRotation: (Int) -> Unit,
    onSelectFlip: (Boolean, Boolean) -> Unit
) {
    StudioDropdown(
        label = stringResource(R.string.studio_label_rotation),
        options = listOf(
            StudioOption(0, originalRotationLabel),
            StudioOption(90, stringResource(R.string.studio_rotate_90)),
            StudioOption(180, stringResource(R.string.studio_rotate_180)),
            StudioOption(270, stringResource(R.string.studio_rotate_270))
        ),
        selected = ((rotationDegrees % 360) + 360) % 360,
        onSelect = onSelectRotation
    )
    val flipCode = (if (flipHorizontal) 1 else 0) or (if (flipVertical) 2 else 0)
    StudioDropdown(
        label = stringResource(R.string.studio_label_flip),
        options = listOf(
            StudioOption(0, stringResource(R.string.studio_flip_orig)),
            StudioOption(1, stringResource(R.string.studio_flip_h)),
            StudioOption(2, stringResource(R.string.studio_flip_v)),
            StudioOption(3, stringResource(R.string.studio_flip_hv))
        ),
        selected = flipCode,
        onSelect = { code -> onSelectFlip(code and 1 != 0, code and 2 != 0) }
    )
}

// ---------------------------------------------------------------------------------------------
// Audio section (rendered only when an audio / tracker / MIDI stream exists)
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioTrackAndLevelerCard(
    state: MediaStudioUiState,
    showAudioOnlyContainerPicker: Boolean,
    onSelectContainerOriginal: () -> Unit,
    onSelectAudioContainer: (ContainerFormat) -> Unit,
    onSelectAudioCodec: (AudioCodecOption) -> Unit,
    onSelectAudioBitrate: (Int) -> Unit,
    onSelectAudioBitrateOriginal: () -> Unit,
    onSelectSampleRate: (Int?) -> Unit,
    onSelectChannels: (Int?) -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSelectLevelingMode: (AudioLevelingMode) -> Unit,
    onSelectVoiceFocus: (VoiceFocusMode) -> Unit,
    onToggleNormalizeLufs: (Boolean) -> Unit,
    onToggleDenoise: (Boolean) -> Unit,
    onToggleRemoveSilence: (Boolean) -> Unit,
    onPitchChange: (Float) -> Unit,
    onTempoChange: (Float) -> Unit,
    onSelectEqPreset: (AudioEqPreset) -> Unit,
    onFadeInChange: (Long) -> Unit,
    onFadeOutChange: (Long) -> Unit,
    onOriginalVolumeChange: (Int) -> Unit,
    onPickSecondaryAudio: () -> Unit,
    onClearSecondaryAudio: () -> Unit,
    onSecondaryVolumeChange: (Int) -> Unit,
    onToggleLoopSecondary: (Boolean) -> Unit
) {
    val meta = state.metadata
    val compat = state.toCompatibilityInput()
    val track = state.selectedAudioTrackIndex
    val sourceAudio = meta?.audioStreams?.getOrNull(track) ?: meta?.audioStream
    val trackerSource = meta?.isTrackerOrMidi == true

    StudioSectionCard(title = stringResource(R.string.studio_section_audio)) {
        if (showAudioOnlyContainerPicker) {
            val originalAvailable = state.isAudioOnlySource &&
                StudioOriginalResolver.containerFromExtension(meta?.containerExtension)?.isAudioOnly == true
            val origAudioContainer = if (originalAvailable) StudioOriginalLabels.container(meta).asString() else null
            val containerItems: List<StudioOption<ContainerFormat?>> = ContainerFormat.AUDIO_ONLY_CONTAINERS.map { fmt ->
                val flag = StudioOptionCompatibility.container(compat, meta, fmt)
                StudioOption<ContainerFormat?>(fmt, stringResource(fmt.labelRes), flag.compatible, flag.reason?.asString())
            }
            val containerOptions = buildList<StudioOption<ContainerFormat?>> {
                if (origAudioContainer != null) add(StudioOption(null, origAudioContainer))
                addAll(containerItems)
            }
            StudioDropdown(
                label = stringResource(R.string.studio_label_container),
                options = containerOptions,
                selected = if (originalAvailable && state.containerOriginal) null else state.container,
                onSelect = { choice -> if (choice == null) onSelectContainerOriginal() else onSelectAudioContainer(choice) }
            )
        }

        val audioTracks = meta?.audioStreams.orEmpty()
        if (audioTracks.size > 1) {
            StudioDropdown(
                label = stringResource(R.string.studio_input_audio_track),
                options = audioTracks.mapIndexed { idx, t ->
                    StudioOption(
                        idx,
                        t.title ?: stringResource(R.string.studio_audio_track_fallback, idx + 1, t.codecLabel)
                    )
                },
                selected = state.selectedAudioTrackIndex,
                onSelect = onSelectAudioTrack
            )
        }

        val origAudioCodec = if (!trackerSource) StudioOriginalLabels.audioCodec(meta, track).asString() else null
        val audioCodecItems = AudioCodecOption.entries.filter { it != AudioCodecOption.MATCH_SOURCE }.map { codec ->
            val flag = StudioOptionCompatibility.audioCodec(compat, meta, codec)
            val label = if (codec == AudioCodecOption.MUTE) {
                stringResource(R.string.studio_audio_mute_option)
            } else {
                stringResource(codec.labelRes)
            }
            StudioOption(codec, label, flag.compatible, flag.reason?.asString())
        }
        val codecOptions = buildList<StudioOption<AudioCodecOption>> {
            if (origAudioCodec != null) add(StudioOption(AudioCodecOption.MATCH_SOURCE, origAudioCodec))
            addAll(audioCodecItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_audio_codec),
            options = codecOptions,
            selected = state.audioCodec,
            onSelect = onSelectAudioCodec,
            supportingText = if (state.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                stringResource(R.string.studio_audio_copy_supporting)
            } else {
                null
            }
        )

        if (state.audioCodec != AudioCodecOption.MUTE) {
            val lossyOrOriginal = state.audioCodec == AudioCodecOption.MATCH_SOURCE || !state.audioCodec.isLossless
            if (lossyOrOriginal) {
                val origBitrate = StudioOriginalLabels.audioBitrate(meta, track).asString()
                val bitrateItems: List<StudioOption<Int?>> = listOf(96, 128, 160, 192, 256, 320).map {
                    StudioOption<Int?>(it, stringResource(R.string.studio_kbps_value, it))
                }
                val bitrateOptions = buildList<StudioOption<Int?>> {
                    add(StudioOption(null, origBitrate))
                    addAll(bitrateItems)
                }
                StudioDropdown(
                    label = stringResource(R.string.studio_label_audio_bitrate),
                    options = bitrateOptions,
                    selected = if (state.audioBitrateOriginal) null else state.audioBitrateKbps,
                    onSelect = { kbps -> if (kbps == null) onSelectAudioBitrateOriginal() else onSelectAudioBitrate(kbps) }
                )
            }

            val origRate = StudioOriginalLabels.sampleRate(meta, track).asString()
            val rateItems: List<StudioOption<Int?>> = listOf(48000, 44100, 32000, 22050, 16000)
                .filter { hz -> sourceAudio == null || hz != sourceAudio.sampleRateHz }
                .map { hz ->
                    val valStr = if (hz % 1000 == 0) (hz / 1000).toString() else String.format(Locale.US, "%.2f", hz / 1000.0)
                    StudioOption<Int?>(hz, stringResource(R.string.studio_khz_value, valStr))
                }
            val rateOptions = buildList<StudioOption<Int?>> {
                add(StudioOption(null, origRate))
                addAll(rateItems)
            }
            StudioDropdown(
                label = stringResource(R.string.studio_label_sample_rate),
                options = rateOptions,
                selected = state.targetSampleRateHz,
                onSelect = onSelectSampleRate
            )

            val origChannels = StudioOriginalLabels.channels(meta, track).asString()
            val monoLbl = stringResource(R.string.media_channels_mono)
            val stereoLbl = stringResource(R.string.media_channels_stereo)
            val channelOptions = buildList<StudioOption<Int?>> {
                add(StudioOption(null, origChannels))
                if (sourceAudio?.channelCount != 1) add(StudioOption(1, monoLbl))
                if (sourceAudio?.channelCount != 2) add(StudioOption(2, stereoLbl))
            }
            StudioDropdown(
                label = stringResource(R.string.studio_label_channels),
                options = channelOptions,
                selected = state.targetChannels,
                onSelect = onSelectChannels
            )
        }

        HorizontalDivider()

        StudioDropdown(
            label = stringResource(R.string.studio_leveling_label),
            options = AudioLevelingMode.entries.map { mode ->
                StudioOption(
                    mode,
                    if (mode == AudioLevelingMode.OFF) {
                        stringResource(R.string.player_original_off_option)
                    } else {
                        stringResource(mode.labelRes)
                    },
                    note = null
                )
            },
            selected = state.levelingMode,
            onSelect = onSelectLevelingMode,
            supportingText = if (state.showVideoControls) {
                stringResource(R.string.studio_leveling_supporting)
            } else {
                null
            }
        )

        StudioDropdown(
            label = stringResource(R.string.studio_voice_focus_label),
            options = VoiceFocusMode.entries.map { mode ->
                StudioOption(
                    mode,
                    if (mode == VoiceFocusMode.OFF) {
                        stringResource(R.string.player_original_off_option)
                    } else {
                        stringResource(mode.labelRes)
                    }
                )
            },
            selected = state.voiceFocusMode,
            onSelect = onSelectVoiceFocus
        )

        StudioDropdown(
            label = stringResource(R.string.studio_noise_cleanup_label),
            options = listOf(
                StudioOption(false, stringResource(R.string.studio_opt_off)),
                StudioOption(true, stringResource(R.string.studio_noise_cleanup_on))
            ),
            selected = state.denoiseAudio,
            onSelect = onToggleDenoise
        )

        StudioDropdown(
            label = stringResource(R.string.studio_loudness_label),
            options = listOf(
                StudioOption(false, stringResource(R.string.studio_opt_off)),
                StudioOption(true, stringResource(R.string.studio_loudness_on))
            ),
            selected = state.normalizeLufs,
            onSelect = onToggleNormalizeLufs
        )

        StudioDropdown(
            label = stringResource(R.string.studio_silence_label),
            options = listOf(
                StudioOption(false, stringResource(R.string.studio_silence_orig)),
                StudioOption(true, stringResource(R.string.studio_silence_on))
            ),
            selected = state.removeSilence,
            onSelect = onToggleRemoveSilence
        )

        HorizontalDivider()

        val origTempo = stringResource(R.string.studio_tempo_orig)
        val tempoItems = listOf(0.5f, 0.75f, 1.25f, 1.5f, 2.0f).map {
            StudioOption(it, stringResource(R.string.studio_tempo_val, String.format(Locale.US, "%.2f", it)))
        }
        StudioDropdown(
            label = stringResource(R.string.studio_tempo_label),
            options = buildList {
                add(StudioOption(1.0f, origTempo))
                addAll(tempoItems)
            },
            selected = state.audioTempo,
            onSelect = onTempoChange
        )

        val origPitch = stringResource(R.string.studio_pitch_orig)
        val pitchItems = listOf(-12f, -7f, -5f, -3f, -2f, -1f, 1f, 2f, 3f, 5f, 7f, 12f).map {
            StudioOption(it, stringResource(R.string.studio_pitch_val, String.format(Locale.US, "%+.0f", it)))
        }
        StudioDropdown(
            label = stringResource(R.string.studio_pitch_label),
            options = buildList {
                add(StudioOption(0f, origPitch))
                addAll(pitchItems)
            },
            selected = state.pitchSemitones,
            onSelect = onPitchChange
        )

        StudioDropdown(
            label = stringResource(R.string.studio_eq_label),
            options = AudioEqPreset.entries.map { eq ->
                StudioOption(
                    eq,
                    if (eq == AudioEqPreset.FLAT) stringResource(R.string.studio_eq_orig) else stringResource(eq.labelRes)
                )
            },
            selected = state.eqPreset,
            onSelect = onSelectEqPreset
        )

        val fadeOptions = listOf(
            0L to stringResource(R.string.studio_fade_none),
            500L to stringResource(R.string.studio_fade_05s),
            1000L to stringResource(R.string.studio_fade_1s),
            2000L to stringResource(R.string.studio_fade_2s),
            3000L to stringResource(R.string.studio_fade_3s)
        )
        StudioDropdown(
            label = stringResource(R.string.studio_fade_in_label),
            options = fadeOptions.map { (ms, lbl) -> StudioOption(ms, lbl) },
            selected = state.fadeInMs,
            onSelect = onFadeInChange
        )
        StudioDropdown(
            label = stringResource(R.string.studio_fade_out_label),
            options = fadeOptions.map { (ms, lbl) -> StudioOption(ms, lbl) },
            selected = state.fadeOutMs,
            onSelect = onFadeOutChange
        )

        HorizontalDivider()

        Text(
            stringResource(R.string.studio_mixer_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = if (state.originalAudioVolumePercent == 100) {
                stringResource(R.string.studio_orig_vol_full)
            } else {
                stringResource(R.string.studio_orig_vol_pct, state.originalAudioVolumePercent)
            },
            style = MaterialTheme.typography.labelMedium
        )
        SuiteSlider(
            value = state.originalAudioVolumePercent.toFloat(),
            onValueChange = { onOriginalVolumeChange((it / 5f).roundToInt() * 5) },
            valueRange = 0f..200f
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onPickSecondaryAudio,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.AudioFile, contentDescription = null)
                Text(
                    " " + stringResource(
                        if (state.secondaryAudioUri != null) R.string.studio_music_change else R.string.studio_music_add
                    )
                )
            }
            if (state.secondaryAudioUri != null) {
                AssistChip(
                    onClick = onClearSecondaryAudio,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    label = { Text(state.secondaryAudioName ?: stringResource(R.string.studio_music_remove)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        if (state.secondaryAudioUri != null) {
            Text(
                stringResource(R.string.studio_music_vol_pct, state.secondaryAudioVolumePercent),
                style = MaterialTheme.typography.labelMedium
            )
            SuiteSlider(
                value = state.secondaryAudioVolumePercent.toFloat(),
                onValueChange = { onSecondaryVolumeChange((it / 5f).roundToInt() * 5) },
                valueRange = 0f..200f
            )
            StudioToggleRow(
                title = stringResource(R.string.studio_music_loop_title),
                subtitle = stringResource(R.string.studio_music_loop_sub),
                checked = state.loopSecondaryAudio,
                onCheckedChange = onToggleLoopSecondary
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Subtitle section (embedded subtitle streams or attached .srt / .vtt / .ass files)
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitleTrackCard(
    state: MediaStudioUiState,
    onSelectSubtitleAction: (StudioSubtitleAction) -> Unit,
    onSelectSubtitleTrack: (Int) -> Unit,
    onSelectSidecarSubtitle: (Uri) -> Unit,
    onPickExternalSubtitle: () -> Unit,
    onClearExternalSubtitle: () -> Unit,
    onAutoGenerateSubtitles: (() -> Unit)? = null
) {
    val meta = state.metadata
    val embedded = meta?.subtitleTracks.orEmpty()
    StudioSectionCard(title = stringResource(R.string.studio_section_subtitles)) {
        val origSubsLabel = if (embedded.isNotEmpty()) {
            StudioOriginalLabels.subtitles(meta).asString()
        } else {
            stringResource(R.string.studio_sub_orig_attached)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_sub_action_label),
            options = StudioSubtitleAction.entries.map { action ->
                val label = when (action) {
                    StudioSubtitleAction.COPY_SOFT -> origSubsLabel
                    StudioSubtitleAction.BURN_IN -> stringResource(R.string.studio_subtitle_action_burn)
                    StudioSubtitleAction.STRIP -> stringResource(R.string.studio_subtitle_action_strip)
                }
                StudioOption(action, label)
            },
            selected = state.subtitleAction,
            onSelect = onSelectSubtitleAction
        )

        if (embedded.size > 1) {
            StudioDropdown(
                label = stringResource(R.string.studio_sub_embedded_track),
                options = embedded.mapIndexed { idx, sub -> StudioOption(idx, sub.displayLabel) },
                selected = state.selectedSubtitleTrackIndex,
                onSelect = onSelectSubtitleTrack
            )
        }

        if (state.sidecarSubtitleUris.isNotEmpty()) {
            val sidecarDefaultLabel = stringResource(
                if (embedded.isNotEmpty()) R.string.studio_sub_sidecar_orig_embedded else R.string.studio_sub_sidecar_none
            )
            val sidecarOptions = buildList<StudioOption<Uri?>> {
                add(StudioOption(null, sidecarDefaultLabel))
                state.sidecarSubtitleUris.forEachIndexed { idx, uri ->
                    add(StudioOption(uri, state.sidecarSubtitleNames.getOrNull(idx) ?: uri.lastPathSegment.orEmpty()))
                }
            }
            val selectedSidecar = state.externalSubtitleUri?.takeIf { it in state.sidecarSubtitleUris }
            StudioDropdown(
                label = stringResource(R.string.studio_sub_sidecar_label),
                options = sidecarOptions,
                selected = selectedSidecar,
                onSelect = { uri -> if (uri == null) onClearExternalSubtitle() else onSelectSidecarSubtitle(uri) }
            )
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onAutoGenerateSubtitles != null && state.capabilities.hasAudio) {
                OutlinedButton(
                    onClick = onAutoGenerateSubtitles,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Subtitles, contentDescription = null)
                    Text(
                        text = stringResource(R.string.ai_speech_action_auto_subtitles),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            OutlinedButton(
                onClick = onPickExternalSubtitle,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Subtitles, contentDescription = null)
                Text(
                    " " + stringResource(
                        if (state.externalSubtitleUri != null) R.string.studio_sub_change_file else R.string.studio_sub_attach_file
                    )
                )
            }
            if (state.externalSubtitleUri != null) {
                AssistChip(
                    onClick = onClearExternalSubtitle,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    label = { Text(state.externalSubtitleName ?: stringResource(R.string.studio_sub_remove_file)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Photo / RAW section (rendered only for image inputs)
// ---------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoSectionCard(
    state: MediaStudioUiState,
    onSelectImageFormat: (ImageOutputFormat?) -> Unit,
    onSelectMaxDimension: (Int?) -> Unit,
    onSelectQuality: (Int?) -> Unit,
    onSelectRotation: (Int) -> Unit,
    onSelectFlip: (Boolean, Boolean) -> Unit,
    onSetStripExif: (Boolean) -> Unit,
    onSetDropGainmap: (Boolean) -> Unit,
    onOpenLayerEditor: (() -> Unit)?,
    onOpenMaskingCanvas: (() -> Unit)?,
    onOpenRawLutStudio: (() -> Unit)? = null,
    onImportLutClick: (() -> Unit)? = null,
    onSelectLut: (String?) -> Unit = {},
    onLutIntensityChange: (Float) -> Unit = {},
    onDeleteLut: ((LutEntryInfo) -> Unit)? = null
) {
    val meta = state.metadata
    val caps = state.capabilities
    val image = meta?.imageStream
    val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta?.containerExtension)
    val effectiveFormat = state.imageFormat ?: sourceFormat ?: ImageOutputFormat.JPEG
    val longestSide = max(image?.width ?: 0, image?.height ?: 0)

    StudioSectionCard(title = stringResource(R.string.studio_section_photo)) {
        val origFmtLabel = if (sourceFormat == null) {
            stringResource(
                R.string.studio_photo_orig_to_jpeg,
                meta?.containerExtension?.uppercase(Locale.US) ?: stringResource(R.string.studio_orig_source_fallback)
            )
        } else {
            StudioOriginalLabels.imageFormat(meta).asString()
        }
        val otherFormats: List<StudioOption<ImageOutputFormat?>> = ImageOutputFormat.entries.filter { it != sourceFormat }.map {
            StudioOption<ImageOutputFormat?>(it, stringResource(it.labelRes))
        }
        val formatOptions = buildList<StudioOption<ImageOutputFormat?>> {
            add(StudioOption(null, origFmtLabel))
            addAll(otherFormats)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_photo_format_label),
            options = formatOptions,
            selected = state.imageFormat,
            onSelect = onSelectImageFormat
        )

        val origDim = StudioOriginalLabels.imageDimensions(meta).asString()
        val dimItems: List<StudioOption<Int?>> = listOf(3840, 2560, 2048, 1920, 1280, 1024, 800, 640)
            .filter { longestSide <= 0 || it < longestSide }
            .map { StudioOption<Int?>(it, stringResource(R.string.studio_photo_longest_side, it)) }
        val dimensionOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origDim))
            addAll(dimItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_photo_dim_label),
            options = dimensionOptions,
            selected = state.imageMaxDimensionPx,
            onSelect = onSelectMaxDimension,
            supportingText = if (longestSide > MAX_PHOTO_SIDE_PX && state.imageMaxDimensionPx == null) {
                stringResource(R.string.studio_photo_memory_note, MAX_PHOTO_SIDE_PX)
            } else {
                null
            }
        )

        val origQuality = StudioOriginalLabels.imageQuality().asString()
        val qualityItems: List<StudioOption<Int?>> = listOf(90, 80, 70, 60, 50, 40).map {
            StudioOption<Int?>(it, stringResource(R.string.studio_photo_quality_val, it))
        }
        val qualityOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origQuality))
            addAll(qualityItems)
        }
        StudioDropdown(
            label = stringResource(R.string.studio_photo_quality_label),
            options = qualityOptions,
            selected = state.imageQuality,
            onSelect = onSelectQuality,
            enabled = effectiveFormat.supportsQuality,
            supportingText = if (!effectiveFormat.supportsQuality) {
                stringResource(R.string.studio_photo_lossless_note, stringResource(effectiveFormat.labelRes))
            } else null
        )

        RotationAndFlipDropdowns(
            originalRotationLabel = stringResource(R.string.studio_photo_no_rotation),
            rotationDegrees = state.rotationDegrees,
            flipHorizontal = state.flipHorizontal,
            flipVertical = state.flipVertical,
            onSelectRotation = onSelectRotation,
            onSelectFlip = onSelectFlip
        )

        if (caps.showGainmapOption) {
            StudioDropdown(
                label = stringResource(R.string.studio_photo_gainmap_label),
                options = listOf(
                    StudioOption(false, StudioOriginalLabels.gainmap().asString()),
                    StudioOption(true, stringResource(R.string.studio_photo_gainmap_drop))
                ),
                selected = state.imageDropGainmap,
                onSelect = onSetDropGainmap
            )
        }

        StudioDropdown(
            label = stringResource(R.string.studio_photo_exif_label),
            options = listOf(
                StudioOption(false, StudioOriginalLabels.exif(meta).asString()),
                StudioOption(true, stringResource(R.string.studio_photo_exif_strip))
            ),
            selected = state.imageStripExif,
            onSelect = onSetStripExif
        )

        if (onImportLutClick != null) {
            HorizontalDivider()
            LutGradingStripCard(
                luts = state.availableLuts,
                swatches = state.lutSwatches,
                selectedLutPath = state.lutFilePath,
                intensity = state.lutIntensity,
                onImportLutClick = onImportLutClick,
                onSelectLut = onSelectLut,
                onIntensityChange = onLutIntensityChange,
                onDeleteLut = onDeleteLut
            )
        }

        if (onOpenLayerEditor != null || onOpenMaskingCanvas != null || onOpenRawLutStudio != null) {
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onOpenRawLutStudio != null) {
                    OutlinedButton(onClick = onOpenRawLutStudio, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.RawOn, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_photo_open_raw_btn))
                    }
                }
                if (onOpenLayerEditor != null) {
                    OutlinedButton(onClick = onOpenLayerEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Layers, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_photo_open_layer))
                    }
                }
                if (onOpenMaskingCanvas != null) {
                    OutlinedButton(onClick = onOpenMaskingCanvas, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Brush, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_photo_open_mask))
                    }
                }
            }
        }
    }
}

internal const val MAX_PHOTO_SIDE_PX = 4096

/** Header icon for the loaded file card (kept here so the unified screen stays small). */
internal fun studioSourceIcon(state: MediaStudioUiState) = when {
    state.isImageSource -> Icons.Default.Image
    state.isAudioOnlySource -> Icons.Default.AudioFile
    else -> Icons.Default.VideoFile
}
