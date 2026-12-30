package com.danielsapps.suite1337.ui.studio

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.StudioOptionCompatibility
import com.danielsapps.suite1337.core.media.StudioOriginalLabels
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.settings.labelRes
import java.util.Locale
import kotlin.math.roundToInt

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
            StudioDropdown(
                label = stringResource(R.string.studio_label_container),
                options = buildList {
                    if (origAudioContainer != null) add(StudioOption(null, origAudioContainer))
                    addAll(containerItems)
                },
                selected = if (originalAvailable && state.containerOriginal) null else state.container,
                onSelect = { choice -> if (choice == null) onSelectContainerOriginal() else onSelectAudioContainer(choice) }
            )
        }

        val audioTracks = meta?.audioStreams.orEmpty()
        if (audioTracks.size > 1) {
            StudioDropdown(
                label = stringResource(R.string.studio_input_audio_track),
                options = audioTracks.mapIndexed { idx, t ->
                    StudioOption(idx, t.title ?: stringResource(R.string.studio_audio_track_fallback, idx + 1, t.codecLabel))
                },
                selected = state.selectedAudioTrackIndex,
                onSelect = onSelectAudioTrack
            )
        }

        val origAudioCodec = if (!trackerSource) StudioOriginalLabels.audioCodec(meta, track).asString() else null
        val audioCodecItems = AudioCodecOption.entries.filter { it != AudioCodecOption.MATCH_SOURCE }.map { codec ->
            val flag = StudioOptionCompatibility.audioCodec(compat, meta, codec)
            val label = if (codec == AudioCodecOption.MUTE) stringResource(R.string.studio_audio_mute_option) else stringResource(codec.labelRes)
            StudioOption(codec, label, flag.compatible, flag.reason?.asString())
        }
        StudioDropdown(
            label = stringResource(R.string.studio_label_audio_codec),
            options = buildList {
                if (origAudioCodec != null) add(StudioOption(AudioCodecOption.MATCH_SOURCE, origAudioCodec))
                addAll(audioCodecItems)
            },
            selected = state.audioCodec,
            onSelect = onSelectAudioCodec,
            supportingText = if (state.audioCodec == AudioCodecOption.MATCH_SOURCE) stringResource(R.string.studio_audio_copy_supporting) else null
        )

        if (state.audioCodec != AudioCodecOption.MUTE) {
            val lossyOrOriginal = state.audioCodec == AudioCodecOption.MATCH_SOURCE || !state.audioCodec.isLossless
            if (lossyOrOriginal) {
                val origBitrate = StudioOriginalLabels.audioBitrate(meta, track).asString()
                val bitrateItems = listOf(96, 128, 160, 192, 256, 320).map {
                    StudioOption<Int?>(it, stringResource(R.string.studio_kbps_value, it))
                }
                StudioDropdown(
                    label = stringResource(R.string.studio_label_audio_bitrate),
                    options = buildList { add(StudioOption(null, origBitrate)); addAll(bitrateItems) },
                    selected = if (state.audioBitrateOriginal) null else state.audioBitrateKbps,
                    onSelect = { kbps -> if (kbps == null) onSelectAudioBitrateOriginal() else onSelectAudioBitrate(kbps) }
                )
            }
            val origRate = StudioOriginalLabels.sampleRate(meta, track).asString()
            val rateItems = listOf(48000, 44100, 32000, 22050, 16000)
                .filter { hz -> sourceAudio == null || hz != sourceAudio.sampleRateHz }
                .map { hz ->
                    val valStr = if (hz % 1000 == 0) (hz / 1000).toString() else String.format(Locale.US, "%.2f", hz / 1000.0)
                    StudioOption<Int?>(hz, stringResource(R.string.studio_khz_value, valStr))
                }
            StudioDropdown(
                label = stringResource(R.string.studio_label_sample_rate),
                options = buildList { add(StudioOption(null, origRate)); addAll(rateItems) },
                selected = state.targetSampleRateHz,
                onSelect = onSelectSampleRate
            )
            val origChannels = StudioOriginalLabels.channels(meta, track).asString()
            val monoLbl = stringResource(R.string.media_channels_mono)
            val stereoLbl = stringResource(R.string.media_channels_stereo)
            StudioDropdown(
                label = stringResource(R.string.studio_label_channels),
                options = buildList {
                    add(StudioOption(null, origChannels))
                    if (sourceAudio?.channelCount != 1) add(StudioOption(1, monoLbl))
                    if (sourceAudio?.channelCount != 2) add(StudioOption(2, stereoLbl))
                },
                selected = state.targetChannels,
                onSelect = onSelectChannels
            )
        }

        HorizontalDivider()
        StudioDropdown(
            label = stringResource(R.string.studio_leveling_label),
            options = AudioLevelingMode.entries.map { mode ->
                StudioOption(mode, if (mode == AudioLevelingMode.OFF) stringResource(R.string.player_original_off_option) else stringResource(mode.labelRes))
            },
            selected = state.levelingMode,
            onSelect = onSelectLevelingMode,
            supportingText = if (state.showVideoControls) stringResource(R.string.studio_leveling_supporting) else null
        )
        StudioDropdown(
            label = stringResource(R.string.studio_voice_focus_label),
            options = VoiceFocusMode.entries.map { mode ->
                StudioOption(mode, if (mode == VoiceFocusMode.OFF) stringResource(R.string.player_original_off_option) else stringResource(mode.labelRes))
            },
            selected = state.voiceFocusMode,
            onSelect = onSelectVoiceFocus
        )
        StudioDropdown(
            label = stringResource(R.string.studio_noise_cleanup_label),
            options = listOf(StudioOption(false, stringResource(R.string.studio_opt_off)), StudioOption(true, stringResource(R.string.studio_noise_cleanup_on))),
            selected = state.denoiseAudio,
            onSelect = onToggleDenoise
        )
        StudioDropdown(
            label = stringResource(R.string.studio_loudness_label),
            options = listOf(StudioOption(false, stringResource(R.string.studio_opt_off)), StudioOption(true, stringResource(R.string.studio_loudness_on))),
            selected = state.normalizeLufs,
            onSelect = onToggleNormalizeLufs
        )
        StudioDropdown(
            label = stringResource(R.string.studio_silence_label),
            options = listOf(StudioOption(false, stringResource(R.string.studio_silence_orig)), StudioOption(true, stringResource(R.string.studio_silence_on))),
            selected = state.removeSilence,
            onSelect = onToggleRemoveSilence
        )

        HorizontalDivider()
        val origTempo = stringResource(R.string.studio_tempo_orig)
        StudioDropdown(
            label = stringResource(R.string.studio_tempo_label),
            options = buildList {
                add(StudioOption(1.0f, origTempo))
                listOf(0.5f, 0.75f, 1.25f, 1.5f, 2.0f).forEach { add(StudioOption(it, stringResource(R.string.studio_tempo_val, String.format(Locale.US, "%.2f", it)))) }
            },
            selected = state.audioTempo,
            onSelect = onTempoChange
        )
        val origPitch = stringResource(R.string.studio_pitch_orig)
        StudioDropdown(
            label = stringResource(R.string.studio_pitch_label),
            options = buildList {
                add(StudioOption(0f, origPitch))
                listOf(-12f, -7f, -5f, -3f, -2f, -1f, 1f, 2f, 3f, 5f, 7f, 12f).forEach { add(StudioOption(it, stringResource(R.string.studio_pitch_val, String.format(Locale.US, "%+.0f", it)))) }
            },
            selected = state.pitchSemitones,
            onSelect = onPitchChange
        )
        StudioDropdown(
            label = stringResource(R.string.studio_eq_label),
            options = AudioEqPreset.entries.map { eq ->
                StudioOption(eq, if (eq == AudioEqPreset.FLAT) stringResource(R.string.studio_eq_orig) else stringResource(eq.labelRes))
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
        StudioDropdown(label = stringResource(R.string.studio_fade_in_label), options = fadeOptions.map { StudioOption(it.first, it.second) }, selected = state.fadeInMs, onSelect = onFadeInChange)
        StudioDropdown(label = stringResource(R.string.studio_fade_out_label), options = fadeOptions.map { StudioOption(it.first, it.second) }, selected = state.fadeOutMs, onSelect = onFadeOutChange)

        HorizontalDivider()
        Text(stringResource(R.string.studio_mixer_heading), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(
            text = if (state.originalAudioVolumePercent == 100) stringResource(R.string.studio_orig_vol_full)
            else stringResource(R.string.studio_orig_vol_pct, state.originalAudioVolumePercent),
            style = MaterialTheme.typography.labelMedium
        )
        SuiteSlider(value = state.originalAudioVolumePercent.toFloat(), onValueChange = { onOriginalVolumeChange((it / 5f).roundToInt() * 5) }, valueRange = 0f..200f)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onPickSecondaryAudio, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.AudioFile, contentDescription = null)
                Text(" " + stringResource(if (state.secondaryAudioUri != null) R.string.studio_music_change else R.string.studio_music_add))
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
            Text(stringResource(R.string.studio_music_vol_pct, state.secondaryAudioVolumePercent), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(value = state.secondaryAudioVolumePercent.toFloat(), onValueChange = { onSecondaryVolumeChange((it / 5f).roundToInt() * 5) }, valueRange = 0f..200f)
            StudioToggleRow(
                title = stringResource(R.string.studio_music_loop_title),
                subtitle = stringResource(R.string.studio_music_loop_sub),
                checked = state.loopSecondaryAudio,
                onCheckedChange = onToggleLoopSecondary
            )
        }
    }
}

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
        val origSubsLabel = if (embedded.isNotEmpty()) StudioOriginalLabels.subtitles(meta).asString()
        else stringResource(R.string.studio_sub_orig_attached)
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
            val sidecarDefaultLabel = stringResource(if (embedded.isNotEmpty()) R.string.studio_sub_sidecar_orig_embedded else R.string.studio_sub_sidecar_none)
            val selectedSidecar = state.externalSubtitleUri?.takeIf { it in state.sidecarSubtitleUris }
            StudioDropdown(
                label = stringResource(R.string.studio_sub_sidecar_label),
                options = buildList {
                    add(StudioOption<Uri?>(null, sidecarDefaultLabel))
                    state.sidecarSubtitleUris.forEachIndexed { idx, uri ->
                        add(StudioOption(uri, state.sidecarSubtitleNames.getOrNull(idx) ?: uri.lastPathSegment.orEmpty()))
                    }
                },
                selected = selectedSidecar,
                onSelect = { uri -> if (uri == null) onClearExternalSubtitle() else onSelectSidecarSubtitle(uri) }
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (onAutoGenerateSubtitles != null && state.capabilities.hasAudio) {
                OutlinedButton(onClick = onAutoGenerateSubtitles, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Subtitles, contentDescription = null)
                    Text(stringResource(R.string.ai_speech_action_auto_subtitles), modifier = Modifier.padding(start = 6.dp))
                }
            }
            OutlinedButton(onClick = onPickExternalSubtitle, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Subtitles, contentDescription = null)
                Text(" " + stringResource(if (state.externalSubtitleUri != null) R.string.studio_sub_change_file else R.string.studio_sub_attach_file))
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
