package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.StudioOptionCompatibility
import com.danielsapps.suite1337.core.media.StudioOriginalLabels
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropMath
import com.danielsapps.suite1337.ui.settings.labelRes
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal const val MAX_PHOTO_SIDE_PX = 4096

internal fun studioSourceIcon(state: MediaStudioUiState) = when {
    state.isImageSource -> Icons.Default.Image
    state.isAudioOnlySource -> Icons.Default.AudioFile
    else -> Icons.Default.VideoFile
}

/** Basic Photo Editing: Interactive Crop & Rotate card, Resize, Output Format, Quick Light & Color. */
@Composable
fun StudioBasicPhotoCard(
    state: MediaStudioUiState,
    onOpenCropOverlay: () -> Unit,
    onResetCrop: () -> Unit,
    onSelectImageFormat: (ImageOutputFormat?) -> Unit,
    onSelectMaxDimension: (Int?) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onContrastChange: (Float) -> Unit,
    onSaturationChange: (Float) -> Unit,
    onWarmthChange: (Float) -> Unit,
    onResetLightColor: () -> Unit
) {
    val meta = state.metadata
    val image = meta?.imageStream
    val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta?.containerExtension)
    val longestSide = max(image?.width ?: 0, image?.height ?: 0)
    val cropState = state.photoCropState

    StudioSectionCard(title = stringResource(R.string.studio_basic_editing_heading)) {
        // 1-Tap Interactive Crop, Straighten & Rotate launcher card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Crop, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.studio_photo_crop_card_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val summaryText = if (cropState.isIdentity) {
                        stringResource(R.string.studio_photo_crop_card_untouched)
                    } else {
                        val b = QuickPhotoCropMath.computeTargetPixelBounds(
                            cropState,
                            (image?.width ?: 1000).coerceAtLeast(1),
                            (image?.height ?: 1000).coerceAtLeast(1)
                        )
                        stringResource(R.string.studio_photo_crop_card_summary, b.outputWidth, b.outputHeight)
                    }
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!cropState.isIdentity) {
                    TextButton(onClick = onResetCrop, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.common_reset))
                    }
                }
                Button(onClick = onOpenCropOverlay, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.studio_photo_crop_open_btn))
                }
            }
        }

        // Resize / Dimensions dropdown (Original default)
        val origDim = StudioOriginalLabels.imageDimensions(meta).asString()
        val dimOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origDim))
            listOf(3840, 2560, 2048, 1920, 1280, 1024, 800, 640)
                .filter { longestSide <= 0 || it < longestSide }
                .forEach { add(StudioOption(it, stringResource(R.string.studio_photo_longest_side, it))) }
        }
        StudioDropdown(
            label = stringResource(R.string.studio_basic_resize_label),
            options = dimOptions,
            selected = state.imageMaxDimensionPx,
            onSelect = onSelectMaxDimension,
            supportingText = if (longestSide > MAX_PHOTO_SIDE_PX && state.imageMaxDimensionPx == null) {
                stringResource(R.string.studio_photo_memory_note, MAX_PHOTO_SIDE_PX)
            } else null
        )

        // Output Format dropdown (Original default)
        val origFmtLabel = if (sourceFormat == null) {
            stringResource(
                R.string.studio_photo_orig_to_jpeg,
                meta?.containerExtension?.uppercase(Locale.US) ?: stringResource(R.string.studio_orig_source_fallback)
            )
        } else {
            StudioOriginalLabels.imageFormat(meta).asString()
        }
        val fmtOptions = buildList<StudioOption<ImageOutputFormat?>> {
            add(StudioOption(null, origFmtLabel))
            ImageOutputFormat.entries.filter { it != sourceFormat }.forEach {
                add(StudioOption(it, stringResource(it.labelRes)))
            }
        }
        StudioDropdown(
            label = stringResource(R.string.studio_basic_output_format_label),
            options = fmtOptions,
            selected = state.imageFormat,
            onSelect = onSelectImageFormat
        )

        HorizontalDivider()

        // Quick Light & Color sliders
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.studio_photo_light_color_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (state.hasPhotoLightColorChanges) {
                TextButton(onClick = onResetLightColor, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text(stringResource(R.string.studio_photo_reset_light_color))
                }
            }
        }
        PhotoAdjustSlider(stringResource(R.string.studio_photo_brightness), state.photoBrightness, onBrightnessChange)
        PhotoAdjustSlider(stringResource(R.string.studio_photo_contrast), state.photoContrast, onContrastChange)
        PhotoAdjustSlider(stringResource(R.string.studio_photo_saturation), state.photoSaturation, onSaturationChange)
        PhotoAdjustSlider(stringResource(R.string.studio_photo_warmth), state.photoWarmth, onWarmthChange)
    }
}

@Composable
private fun PhotoAdjustSlider(label: String, value: Float, onValueChange: (Float) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = String.format(Locale.US, "%+.0f", value),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (kotlin.math.abs(value) >= 0.5f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SuiteSlider(value = value, onValueChange = onValueChange, valueRange = -100f..100f)
    }
}

/** Basic Video controls: Resize/Resolution, Speed, Volume/Mute. (Crop/Aspect/Rotate sits in CropBlurPadCard.) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioBasicVideoQuickCard(
    state: MediaStudioUiState,
    onSelectHeight: (Int?) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onOriginalVolumeChange: (Int) -> Unit,
    onToggleMute: () -> Unit
) {
    val meta = state.metadata
    val sourceH = meta?.videoStream?.displayHeight ?: 0
    StudioSectionCard(title = stringResource(R.string.studio_basic_editing_heading)) {
        val origRes = StudioOriginalLabels.resolution(meta).asString()
        val resOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, origRes))
            listOf(2160, 1440, 1080, 720, 480, 360)
                .filter { sourceH <= 0 || it < sourceH }
                .forEach {
                    add(StudioOption(it, if (it == 2160) stringResource(R.string.studio_res_4k) else stringResource(R.string.studio_res_p, it)))
                }
        }
        StudioDropdown(
            label = stringResource(R.string.studio_basic_resolution_label),
            options = resOptions,
            selected = state.targetHeightPx,
            onSelect = onSelectHeight
        )
        StudioDropdown(
            label = stringResource(R.string.studio_basic_speed_label),
            options = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).map { spd ->
                val lbl = if (spd == 1.0f) stringResource(R.string.studio_tempo_orig)
                else stringResource(R.string.player_speed_chip, spd)
                StudioOption(spd, lbl)
            },
            selected = state.speedFactor,
            onSelect = onSelectSpeed
        )
        if (state.capabilities.hasAudio) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.studio_video_volume_label, state.originalAudioVolumePercent),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onToggleMute, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(
                        imageVector = if (state.originalAudioVolumePercent == 0) Icons.AutoMirrored.Filled.VolumeOff
                        else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.studio_video_mute_audio), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            SuiteSlider(
                value = state.originalAudioVolumePercent.toFloat(),
                onValueChange = { onOriginalVolumeChange((it / 5f).roundToInt() * 5) },
                valueRange = 0f..200f
            )
        }
    }
}

/** Basic Audio controls: Output Format, Volume/Normalization, Speed/Tempo. */
@Composable
fun StudioBasicAudioQuickCard(
    state: MediaStudioUiState,
    onSelectContainerOriginal: () -> Unit,
    onSelectAudioContainer: (ContainerFormat) -> Unit,
    onOriginalVolumeChange: (Int) -> Unit,
    onToggleNormalizeLufs: (Boolean) -> Unit,
    onTempoChange: (Float) -> Unit
) {
    val meta = state.metadata
    val compat = state.toCompatibilityInput()
    val originalAvailable = state.isAudioOnlySource &&
        StudioOriginalResolver.containerFromExtension(meta?.containerExtension)?.isAudioOnly == true
    val origAudioContainer = if (originalAvailable) StudioOriginalLabels.container(meta).asString() else null

    StudioSectionCard(title = stringResource(R.string.studio_basic_editing_heading)) {
        val containerOptions = buildList<StudioOption<ContainerFormat?>> {
            if (origAudioContainer != null) add(StudioOption(null, origAudioContainer))
            ContainerFormat.AUDIO_ONLY_CONTAINERS.forEach { fmt ->
                val flag = StudioOptionCompatibility.container(compat, meta, fmt)
                add(StudioOption(fmt, stringResource(fmt.labelRes), flag.compatible, flag.reason?.asString()))
            }
        }
        StudioDropdown(
            label = stringResource(R.string.studio_basic_output_format_label),
            options = containerOptions,
            selected = if (originalAvailable && state.containerOriginal) null else state.container,
            onSelect = { choice -> if (choice == null) onSelectContainerOriginal() else onSelectAudioContainer(choice) }
        )
        Text(
            text = stringResource(R.string.studio_video_volume_label, state.originalAudioVolumePercent),
            style = MaterialTheme.typography.labelMedium
        )
        SuiteSlider(
            value = state.originalAudioVolumePercent.toFloat(),
            onValueChange = { onOriginalVolumeChange((it / 5f).roundToInt() * 5) },
            valueRange = 0f..200f
        )
        StudioToggleRow(
            title = stringResource(R.string.studio_basic_volume_norm_label),
            subtitle = stringResource(R.string.studio_loudness_on),
            checked = state.normalizeLufs,
            onCheckedChange = onToggleNormalizeLufs
        )
        StudioDropdown(
            label = stringResource(R.string.studio_basic_speed_label),
            options = buildList {
                add(StudioOption(1.0f, stringResource(R.string.studio_tempo_orig)))
                listOf(0.5f, 0.75f, 1.25f, 1.5f, 2.0f).forEach {
                    add(StudioOption(it, stringResource(R.string.studio_tempo_val, String.format(Locale.US, "%.2f", it))))
                }
            },
            selected = state.audioTempo,
            onSelect = onTempoChange
        )
    }
}

/** Advanced Photo controls placed inside the collapsed `Advanced` accordion. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoAdvancedOptionsCard(
    state: MediaStudioUiState,
    onSelectQuality: (Int?) -> Unit,
    onSetStripExif: (Boolean) -> Unit,
    onSetDropGainmap: (Boolean) -> Unit,
    onOpenLayerEditor: (() -> Unit)?,
    onOpenMaskingCanvas: (() -> Unit)?,
    onOpenRawLutStudio: (() -> Unit)? = null,
    onOpenPhotoEditStack: (() -> Unit)? = null,
    onImportLutClick: (() -> Unit)? = null,
    onSelectLut: (String?) -> Unit = {},
    onLutIntensityChange: (Float) -> Unit = {},
    onDeleteLut: ((LutEntryInfo) -> Unit)? = null
) {
    val meta = state.metadata
    val caps = state.capabilities
    val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta?.containerExtension)
    val effectiveFormat = state.imageFormat ?: sourceFormat ?: ImageOutputFormat.JPEG

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val qualityOptions = buildList<StudioOption<Int?>> {
            add(StudioOption(null, StudioOriginalLabels.imageQuality().asString()))
            listOf(90, 80, 70, 60, 50, 40).forEach { add(StudioOption(it, stringResource(R.string.studio_photo_quality_val, it))) }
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
        if (onOpenLayerEditor != null || onOpenMaskingCanvas != null || onOpenRawLutStudio != null || onOpenPhotoEditStack != null) {
            val portraitStudioLauncher = com.danielsapps.suite1337.ui.studio.portrait.LocalPortraitStudioLauncher.current
            val bestTakeLauncher = com.danielsapps.suite1337.ui.studio.portrait.LocalBestTakeLauncher.current
            val currentUri = state.inputUri
            HorizontalDivider()
            Text(stringResource(R.string.studio_advanced_studios_heading), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (portraitStudioLauncher != null && currentUri != null) {
                    OutlinedButton(onClick = { portraitStudioLauncher(currentUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Brush, contentDescription = null)
                        Text(" " + stringResource(R.string.viewer_action_portrait_studio))
                    }
                }
                if (bestTakeLauncher != null) {
                    OutlinedButton(onClick = { bestTakeLauncher(if (currentUri != null) listOf(currentUri) else emptyList()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Layers, contentDescription = null)
                        Text(" " + stringResource(R.string.viewer_action_best_take))
                    }
                }
                if (onOpenPhotoEditStack != null) {
                    OutlinedButton(onClick = onOpenPhotoEditStack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Layers, contentDescription = null)
                        Text(" " + stringResource(R.string.pstack_screen_title))
                    }
                }
                if (onOpenRawLutStudio != null) {
                    OutlinedButton(onClick = onOpenRawLutStudio, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.RawOn, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_open_raw_develop))
                    }
                }
                if (onOpenLayerEditor != null) {
                    OutlinedButton(onClick = onOpenLayerEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Layers, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_open_layer_studio))
                    }
                }
                if (onOpenMaskingCanvas != null) {
                    OutlinedButton(onClick = onOpenMaskingCanvas, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Brush, contentDescription = null)
                        Text(" " + stringResource(R.string.studio_open_ai_studio))
                    }
                }
            }
        }
    }
}
