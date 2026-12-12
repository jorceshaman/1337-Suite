package com.danielsapps.suite1337.ui.studio

import com.danielsapps.suite1337.ui.components.StatusChip
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GifBox
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagsAndCoverArtCard(
    state: MediaStudioUiState,
    onTitleChange: (String) -> Unit,
    onArtistChange: (String) -> Unit,
    onAlbumChange: (String) -> Unit,
    onYearChange: (String) -> Unit,
    onGenreChange: (String) -> Unit,
    onCommentChange: (String) -> Unit,
    onPickCoverArt: () -> Unit,
    onClearCoverArt: () -> Unit
) {
    StudioSectionCard(title = stringResource(R.string.studio_section_tags)) {
        OutlinedTextField(
            value = state.tagTitle,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.studio_tag_title)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = state.tagArtist,
            onValueChange = onArtistChange,
            label = { Text(stringResource(R.string.studio_tag_artist)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = state.tagAlbum,
            onValueChange = onAlbumChange,
            label = { Text(stringResource(R.string.studio_tag_album)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = state.tagYear,
                onValueChange = onYearChange,
                label = { Text(stringResource(R.string.studio_tag_year)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = state.tagGenre,
                onValueChange = onGenreChange,
                label = { Text(stringResource(R.string.studio_tag_genre)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedTextField(
            value = state.tagComment,
            onValueChange = onCommentChange,
            label = { Text(stringResource(R.string.studio_tag_comment)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onPickCoverArt,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Image, contentDescription = null)
                Text(
                    " " + stringResource(
                        if (state.coverArtUri != null) R.string.studio_tag_change_art else R.string.studio_tag_embed_art
                    )
                )
            }
            if (state.coverArtUri != null) {
                AssistChip(
                    onClick = onClearCoverArt,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    label = { Text(state.coverArtName ?: stringResource(R.string.studio_tag_clear_art)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GifAndFrameGrabCard(
    state: MediaStudioUiState,
    playheadMs: Long,
    onSelectAnimatedFormat: (AnimatedFormat) -> Unit,
    onSelectAnimatedFps: (Int) -> Unit,
    onSelectAnimatedWidth: (Int) -> Unit,
    onExportAnimated: () -> Unit,
    onSelectFrameFormat: (FrameImageFormat) -> Unit,
    onGrabFrame: () -> Unit
) {
    StudioSectionCard(title = stringResource(R.string.studio_section_gif_frame)) {
        Text(
            stringResource(R.string.studio_anim_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        StudioDropdown(
            label = stringResource(R.string.studio_anim_format_label),
            options = AnimatedFormat.entries.map { fmt ->
                StudioOption(value = fmt, label = stringResource(fmt.labelRes))
            },
            selected = state.animatedFormat,
            onSelect = onSelectAnimatedFormat
        )
        StudioDropdown(
            label = stringResource(R.string.studio_anim_fps_label),
            options = listOf(10, 15, 24).map { fps ->
                StudioOption(value = fps, label = stringResource(R.string.studio_fps_value, fps))
            },
            selected = state.animatedFps,
            onSelect = onSelectAnimatedFps
        )
        StudioDropdown(
            label = stringResource(R.string.studio_anim_width_label),
            options = listOf(360, 480, 720).map { width ->
                StudioOption(value = width, label = stringResource(R.string.studio_anim_width_px, width))
            },
            selected = state.animatedWidthPx,
            onSelect = onSelectAnimatedWidth
        )
        Button(
            onClick = onExportAnimated,
            enabled = state.inputUri != null && !state.isExporting,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.GifBox, contentDescription = null)
            Text(" " + stringResource(R.string.studio_anim_export_btn, stringResource(state.animatedFormat.labelRes)))
        }

        HorizontalDivider()

        Text(
            stringResource(R.string.studio_frame_grab_heading),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        StudioDropdown(
            label = stringResource(R.string.studio_frame_format_label),
            options = FrameImageFormat.entries.map { fmt ->
                StudioOption(value = fmt, label = fmt.extension.uppercase(Locale.US))
            },
            selected = state.frameGrabFormat,
            onSelect = onSelectFrameFormat
        )
        OutlinedButton(
            onClick = onGrabFrame,
            enabled = state.inputUri != null && !state.isExporting,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.CameraAlt, contentDescription = null)
            Text(
                " " + stringResource(
                    R.string.studio_frame_grab_btn,
                    String.format(Locale.US, "%.2f", playheadMs / 1000.0)
                )
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SlideshowMakerCard(
    state: MediaStudioUiState,
    onPickPhotos: () -> Unit,
    onRemovePhoto: (Uri) -> Unit,
    onSlideDurationChange: (Long) -> Unit,
    onSelectTransition: (SlideshowTransition) -> Unit,
    onSelectAspect: (AspectRatioPreset) -> Unit,
    onSelectHeight: (Int) -> Unit,
    onPickAudio: () -> Unit,
    onClearAudio: () -> Unit,
    onExportSlideshow: () -> Unit,
    onQueueSlideshow: () -> Unit
) {
    StudioSectionCard(title = stringResource(R.string.studio_section_slideshow)) {
        Text(
            text = pluralStringResource(
                R.plurals.studio_slideshow_selected,
                state.slideshowPhotoUris.size,
                state.slideshowPhotoUris.size
            ),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onPickPhotos,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                Text(" " + stringResource(R.string.studio_slideshow_pick_photos))
            }
            OutlinedButton(
                onClick = onPickAudio,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.AudioFile, contentDescription = null)
                Text(
                    " " + stringResource(
                        if (state.slideshowAudioUri != null) R.string.studio_music_change else R.string.studio_music_add
                    )
                )
            }
            if (state.slideshowAudioUri != null) {
                AssistChip(
                    onClick = onClearAudio,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    label = { Text(state.slideshowAudioName ?: stringResource(R.string.studio_music_remove)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (state.slideshowPhotoUris.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                state.slideshowPhotoUris.take(12).forEachIndexed { idx, uri ->
                    AssistChip(
                        onClick = { onRemovePhoto(uri) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.studio_slideshow_remove_photo_cd)
                            )
                        },
                        label = { Text(stringResource(R.string.studio_slideshow_chip_photo, idx + 1)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                if (state.slideshowPhotoUris.size > 12) {
                    val moreCount = state.slideshowPhotoUris.size - 12
                    StatusChip(
                        label = {
                            Text(
                                pluralStringResource(
                                    R.plurals.studio_slideshow_more_count,
                                    moreCount,
                                    moreCount
                                )
                            )
                        }
                    )
                }
            }
        }

        Text(
            text = stringResource(
                R.string.studio_slideshow_slide_dur,
                String.format(Locale.US, "%.1f", state.slideshowSlideDurationMs / 1000.0)
            ),
            style = MaterialTheme.typography.labelMedium
        )
        SuiteSlider(
            value = state.slideshowSlideDurationMs.toFloat(),
            onValueChange = { onSlideDurationChange((it / 500f).roundToInt() * 500L) },
            valueRange = 1500f..8000f
        )

        StudioDropdown(
            label = stringResource(R.string.studio_slideshow_transition),
            options = SlideshowTransition.entries.map { t ->
                StudioOption(value = t, label = stringResource(t.labelRes))
            },
            selected = state.slideshowTransition,
            onSelect = onSelectTransition
        )

        StudioDropdown(
            label = stringResource(R.string.studio_slideshow_aspect_label),
            options = listOf(
                AspectRatioPreset.RATIO_16_9,
                AspectRatioPreset.RATIO_9_16,
                AspectRatioPreset.RATIO_1_1,
                AspectRatioPreset.RATIO_4_5
            ).map { aspect ->
                StudioOption(value = aspect, label = stringResource(aspect.labelRes))
            },
            selected = state.slideshowAspectPreset,
            onSelect = onSelectAspect
        )
        StudioDropdown(
            label = stringResource(R.string.studio_slideshow_res_label),
            options = listOf(720, 1080).map { h ->
                StudioOption(value = h, label = stringResource(R.string.studio_res_p, h))
            },
            selected = state.slideshowTargetHeightPx,
            onSelect = onSelectHeight
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onExportSlideshow,
                enabled = state.slideshowPhotoUris.size >= 2 && !state.isExporting,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Slideshow, contentDescription = null)
                Text(" " + stringResource(R.string.studio_slideshow_export))
            }
            OutlinedButton(
                onClick = onQueueSlideshow,
                enabled = state.slideshowPhotoUris.size >= 2,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                Text(" " + stringResource(R.string.studio_slideshow_queue))
            }
        }
    }
}

@Composable
fun StudioSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
fun StudioToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
