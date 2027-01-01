package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.audiobook.ShakeSensitivity
import com.danielsapps.suite1337.core.audiobook.SleepTimerPreset
import com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.ReplayGainMode
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.ui.music.stats.ListenBrainzMusicSettingsCard
import com.danielsapps.suite1337.ui.player.NowPlayingHeroMode
import com.danielsapps.suite1337.ui.player.PlayerSkinTheme
import com.danielsapps.suite1337.ui.settings.SettingsDropdownCallbacks
import com.danielsapps.suite1337.ui.settings.SettingsSectionCard
import com.danielsapps.suite1337.ui.settings.SettingsSwitchRow
import com.danielsapps.suite1337.ui.settings.VideoControlsAutoHideDelayCard
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.settingsQueryMatches
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackAudioSettingsSection(
    settings: AppSettings,
    onSetVideoControlsAutoHideSeconds: (Int) -> Unit,
    onSetDefaultPlayerEngine: (PlayerEnginePreference) -> Unit,
    onSetAutoPipEnabled: (Boolean) -> Unit,
    onSetBackgroundAudioEnabled: (Boolean) -> Unit,
    onPickMidiSoundFont: () -> Unit,
    onClearMidiSoundFont: () -> Unit,
    onSetScanExactDuplicatesDefault: (Boolean) -> Unit,
    onSetScanSimilarPhotosDefault: (Boolean) -> Unit,
    onSetScanCorruptFilesDefault: (Boolean) -> Unit,
    onSetDeepCorruptDecodeDefault: (Boolean) -> Unit,
    onSetDefaultDuplicateStrategy: (DuplicateSelectionStrategy) -> Unit,
    onSetMusicReplayGainMode: (String) -> Unit,
    onSetMusicCrossfadeSeconds: (Int) -> Unit,
    onSetMusicPlayerSkin: (String) -> Unit,
    onSetMusicVisualizerStyle: (String) -> Unit,
    onSetAudiobookSmartRewindMode: (AudiobookSmartRewindMode) -> Unit,
    onSetSkipSilenceThresholdMode: (SkipSilenceThresholdMode) -> Unit,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    listenBrainzPendingCount: Int,
    onSaveAndValidateListenBrainz: (RemoteServiceConfig) -> Unit,
    onFlushListenBrainzPending: () -> Unit,
    onClearListenBrainzCredentials: () -> Unit,
    activeRemoteServices: Set<RemoteServiceId>,
    onOpenMusicSurface: (() -> Unit)?,
    onSetMusicSourceFilter: (String) -> Unit,
    onResetMusicCatalogScope: () -> Unit,
    onSetRadioHeadsetPauseBehavior: (RadioHeadsetPauseBehavior) -> Unit = {},
    onSetRadioHideStationLogos: (Boolean) -> Unit = {},
    dropdownCallbacks: SettingsDropdownCallbacks = SettingsDropdownCallbacks(),
    q: String
) {
    val showDecoderPref = settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) ||
        settings.isFeatureVisible(AppFeature.MANUAL_DECODER_OVERRIDE)
    val showPipPref = settings.isFeatureVisible(AppFeature.PIP_PLAYBACK)
    val showBackgroundAudioPref = settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO)
    val showMidiPref = settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)
    val showMusicScopePref = settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) ||
        settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS)
    val showListenBrainzPref = showMusicScopePref || settings.isFeatureVisible(AppFeature.LISTENING_STATS)
    val showRadioPref = settings.isFeatureVisible(AppFeature.INTERNET_RADIO)
    val showScannerPref = settings.isFeatureVisible(AppFeature.HEALTH_SCANNER)

    val matches = settingsQueryMatches(
        q, "player", "exoplayer", "vlc", "pip", "picture", "background", "audio", "music", "scope",
        "smart", "playlist", "midi", "kar", "soundfont", "sf2", "sf3", "libopenmpt", "tinysoundfont",
        "libgme", "chiptune", "peq", "parametric", "autoeq", "bs2b", "crossfeed", "dac", "usb",
        "bit-perfect", "listenbrainz", "maloja", "scrobble", "duplicate", "corrupt", "scanner",
        "auto-hide", "autohide", "delay", "controls", "replaygain", "crossfade", "skin", "theme",
        "brightness", "leveler", "dialogue", "movie night", "boost", "200%", "seek", "volume key",
        "visualizer", "rewind", "audiobook", "silence", "radio", "radiobrowser", "timeshift", "headset",
        "logos", "dvr", "alarm", "cast", "android auto", "car", "automotive", "cabin", "unknown sources", "sideload"
    )
    if (!(showDecoderPref || showPipPref || showBackgroundAudioPref || showMidiPref || showMusicScopePref || showListenBrainzPref || showRadioPref || showScannerPref) || !matches) {
        return
    }

    VideoControlsAutoHideDelayCard(
        currentSeconds = settings.videoControlsAutoHideSeconds,
        onSelectSeconds = onSetVideoControlsAutoHideSeconds
    )
    com.danielsapps.suite1337.ui.settings.OpenedMediaBrightnessCard(
        mode = settings.openedMediaBrightnessMode,
        customPercent = settings.openedMediaCustomBrightnessPercent,
        onSelectMode = dropdownCallbacks.onSetOpenedMediaBrightnessMode,
        onSelectCustomPercent = dropdownCallbacks.onSetOpenedMediaCustomBrightnessPercent
    )

    SettingsSectionCard(title = stringResource(R.string.settings_playback_section_title)) {
        val appCtx = LocalContext.current.applicationContext
        val fxController = remember(appCtx) {
            (appCtx as? VideoEditorApplication)?.container?.playbackAudioEffectsController
        }

        if (showDecoderPref) {
            val engineLabels = PlayerEnginePreference.entries.associateWith { stringResource(it.labelRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_decoder),
                options = PlayerEnginePreference.entries,
                selectedOption = settings.defaultPlayerEngine,
                optionLabel = { engineLabels[it] ?: it.name },
                onOptionSelected = onSetDefaultPlayerEngine
            )
        }
        if (showPipPref) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_playback_pip_title),
                subtitle = stringResource(R.string.settings_playback_pip_sub),
                checked = settings.autoPipEnabled,
                onCheckedChange = onSetAutoPipEnabled
            )
        }
        if (showBackgroundAudioPref) {
            SettingsSwitchRow(
                title = stringResource(R.string.settings_playback_bg_audio_title),
                subtitle = stringResource(R.string.settings_playback_bg_audio_sub),
                checked = settings.backgroundAudioEnabled,
                onCheckedChange = onSetBackgroundAudioEnabled
            )
        }
        SettingsSwitchRow(
            title = stringResource(R.string.settings_video_drag_seek_title),
            subtitle = stringResource(R.string.settings_video_drag_seek_sub),
            checked = settings.videoHorizontalDragSeekEnabled,
            onCheckedChange = dropdownCallbacks.onSetVideoHorizontalDragSeekEnabled
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_video_vol_key_boost_title),
            subtitle = stringResource(R.string.settings_video_vol_key_boost_sub),
            checked = settings.allowVolumeKeyBoostOver100,
            onCheckedChange = dropdownCallbacks.onSetAllowVolumeKeyBoostOver100
        )

        if (showMidiPref) {
            if (showDecoderPref || showPipPref || showBackgroundAudioPref) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }
            Text(stringResource(R.string.settings_playback_midi_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(
                text = if (!settings.midiSoundFontDisplayName.isNullOrBlank()) {
                    stringResource(R.string.settings_playback_midi_active, settings.midiSoundFontDisplayName)
                } else {
                    stringResource(R.string.settings_playback_midi_default)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickMidiSoundFont, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text(" " + stringResource(R.string.settings_playback_select_sf2))
                }
                if (!settings.midiSoundFontPath.isNullOrBlank()) {
                    TextButton(onClick = onClearMidiSoundFont, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.settings_playback_reset_midi))
                    }
                }
            }
        }

        if (showMusicScopePref) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            val sourceOptions = buildList {
                add(AppSettings.DEFAULT_MUSIC_SOURCE_FILTER)
                add(MusicTrackEntity.SOURCE_LOCAL)
                activeRemoteServices.filter { it.supportsExplorerMount }.sortedBy { it.displayName }.forEach { add(it.id) }
            }
            val sourceLabels = buildMap {
                put(AppSettings.DEFAULT_MUSIC_SOURCE_FILTER, stringResource(R.string.music_source_all))
                put(MusicTrackEntity.SOURCE_LOCAL, stringResource(R.string.music_source_local))
                activeRemoteServices.forEach { put(it.id, it.displayName) }
            }
            val selectedSource = sourceOptions.firstOrNull { it.equals(settings.musicSourceFilter, true) }
                ?: AppSettings.DEFAULT_MUSIC_SOURCE_FILTER
            val foldersLabel = if (settings.musicAllowedFolderBuckets.isEmpty()) {
                stringResource(R.string.settings_music_scope_all_folders)
            } else {
                pluralStringResource(R.plurals.music_folders_selected_count, settings.musicAllowedFolderBuckets.size, settings.musicAllowedFolderBuckets.size)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_music_scope_title),
                subtitle = stringResource(
                    R.string.settings_music_scope_summary,
                    sourceLabels[selectedSource] ?: selectedSource,
                    foldersLabel,
                    settings.musicHiddenArtists.size,
                    settings.musicHiddenAlbums.size
                ),
                options = sourceOptions,
                selectedOption = selectedSource,
                optionLabel = { sourceLabels[it] ?: it },
                onOptionSelected = onSetMusicSourceFilter
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onOpenMusicSurface != null) {
                    OutlinedButton(onClick = onOpenMusicSurface, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.settings_music_scope_manage_btn))
                    }
                }
                if (settings.musicAllowedFolderBuckets.isNotEmpty() ||
                    settings.musicHiddenArtists.isNotEmpty() ||
                    settings.musicHiddenAlbums.isNotEmpty() ||
                    !settings.musicSourceFilter.equals(AppSettings.DEFAULT_MUSIC_SOURCE_FILTER, true)
                ) {
                    TextButton(onClick = onResetMusicCatalogScope, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.settings_music_scope_reset_btn))
                    }
                }
            }
        }

        if (showMusicScopePref || showBackgroundAudioPref || showMidiPref) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            val rgLabels = ReplayGainMode.entries.associateWith { stringResource(it.labelRes) }
            val currentRg = runCatching { ReplayGainMode.valueOf(settings.musicReplayGainMode) }.getOrDefault(ReplayGainMode.OFF)
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_replaygain_title),
                options = ReplayGainMode.entries,
                selectedOption = currentRg,
                optionLabel = { rgLabels[it] ?: it.name },
                onOptionSelected = {
                    onSetMusicReplayGainMode(it.name)
                    fxController?.setReplayGainMode(it)
                }
            )
            val crossfadeOptions = listOf(0, 1, 2, 3, 5, 8, 12)
            val crossfadeLabels = crossfadeOptions.associateWith { sec ->
                if (sec == 0) stringResource(R.string.settings_playback_crossfade_off)
                else stringResource(R.string.settings_playback_crossfade_seconds, sec)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_crossfade_title),
                options = crossfadeOptions,
                selectedOption = crossfadeOptions.firstOrNull { it == settings.musicCrossfadeSeconds } ?: 0,
                optionLabel = { crossfadeLabels[it] ?: "${it}s" },
                onOptionSelected = {
                    onSetMusicCrossfadeSeconds(it)
                    fxController?.setCrossfadeDurationSec(it)
                }
            )
            val skinLabels = PlayerSkinTheme.entries.associateWith { stringResource(it.labelRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_player_skin_title),
                options = PlayerSkinTheme.entries,
                selectedOption = PlayerSkinTheme.fromName(settings.musicPlayerSkin),
                optionLabel = { skinLabels[it] ?: it.name },
                onOptionSelected = { onSetMusicPlayerSkin(it.name) }
            )
            val visLabels = NowPlayingHeroMode.entries.associateWith { stringResource(it.labelRes) }
            val currentVis = NowPlayingHeroMode.entries.firstOrNull { it.name.equals(settings.musicVisualizerStyle, true) }
                ?: NowPlayingHeroMode.ALBUM_ART
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_visualizer_style_title),
                options = NowPlayingHeroMode.entries,
                selectedOption = currentVis,
                optionLabel = { visLabels[it] ?: it.name },
                onOptionSelected = { onSetMusicVisualizerStyle(it.name) }
            )
            val rewindLabels = mapOf(
                AudiobookSmartRewindMode.OFF to stringResource(R.string.settings_playback_smart_rewind_off),
                AudiobookSmartRewindMode.AUTO to stringResource(R.string.settings_playback_smart_rewind_auto),
                AudiobookSmartRewindMode.FIXED_10S to stringResource(R.string.settings_playback_smart_rewind_10s),
                AudiobookSmartRewindMode.FIXED_30S to stringResource(R.string.settings_playback_smart_rewind_30s)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_smart_rewind_title),
                subtitle = stringResource(R.string.settings_playback_smart_rewind_sub),
                options = AudiobookSmartRewindMode.entries,
                selectedOption = settings.audiobookSmartRewindMode,
                optionLabel = { rewindLabels[it] ?: it.name },
                onOptionSelected = onSetAudiobookSmartRewindMode
            )
            val silenceLabels = mapOf(
                SkipSilenceThresholdMode.GENTLE to stringResource(R.string.settings_playback_skip_silence_gentle),
                SkipSilenceThresholdMode.BALANCED to stringResource(R.string.settings_playback_skip_silence_balanced),
                SkipSilenceThresholdMode.AGGRESSIVE to stringResource(R.string.settings_playback_skip_silence_aggressive)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_playback_skip_silence_threshold_title),
                options = SkipSilenceThresholdMode.entries,
                selectedOption = settings.skipSilenceThresholdMode,
                optionLabel = { silenceLabels[it] ?: it.name },
                onOptionSelected = onSetSkipSilenceThresholdMode
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.audiobook_settings_section_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            val sleepPresetLabels = mapOf(
                SleepTimerPreset.OFF to stringResource(R.string.audiobook_sleep_preset_off),
                SleepTimerPreset.MIN_5 to stringResource(R.string.audiobook_sleep_preset_5m),
                SleepTimerPreset.MIN_15 to stringResource(R.string.audiobook_sleep_preset_15m),
                SleepTimerPreset.MIN_30 to stringResource(R.string.audiobook_sleep_preset_30m),
                SleepTimerPreset.MIN_45 to stringResource(R.string.audiobook_sleep_preset_45m),
                SleepTimerPreset.MIN_60 to stringResource(R.string.audiobook_sleep_preset_60m),
                SleepTimerPreset.MIN_90 to stringResource(R.string.audiobook_sleep_preset_90m),
                SleepTimerPreset.MIN_120 to stringResource(R.string.audiobook_sleep_preset_120m),
                SleepTimerPreset.END_OF_CHAPTER to stringResource(R.string.audiobook_sleep_preset_end_chapter)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.audiobook_settings_default_sleep_label),
                options = SleepTimerPreset.entries.filter { it != SleepTimerPreset.OFF },
                selectedOption = SleepTimerPreset.fromStored(settings.audiobookSleepTimerDefaultPreset).takeIf { it != SleepTimerPreset.OFF } ?: SleepTimerPreset.MIN_30,
                optionLabel = { sleepPresetLabels[it] ?: it.name },
                onOptionSelected = { dropdownCallbacks.onSetAudiobookSleepTimerDefaultPreset(it.name) }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.audiobook_sleep_fade_toggle),
                subtitle = stringResource(R.string.audiobook_sleep_fade_sub),
                checked = settings.audiobookSleepFadeOutEnabled,
                onCheckedChange = dropdownCallbacks.onSetAudiobookSleepFadeOutEnabled
            )
            SettingsSwitchRow(
                title = stringResource(R.string.audiobook_sleep_chime_toggle),
                subtitle = stringResource(R.string.audiobook_sleep_chime_sub),
                checked = settings.audiobookSleepChimeEnabled,
                onCheckedChange = dropdownCallbacks.onSetAudiobookSleepChimeEnabled
            )
            SettingsSwitchRow(
                title = stringResource(R.string.audiobook_sleep_shake_toggle),
                subtitle = stringResource(R.string.audiobook_sleep_shake_sub),
                checked = settings.audiobookShakeToExtendEnabled,
                onCheckedChange = dropdownCallbacks.onSetAudiobookShakeToExtendEnabled
            )
            val sensLabels = mapOf(
                ShakeSensitivity.GENTLE to stringResource(R.string.audiobook_shake_sensitivity_gentle),
                ShakeSensitivity.MEDIUM to stringResource(R.string.audiobook_shake_sensitivity_medium),
                ShakeSensitivity.FIRM to stringResource(R.string.audiobook_shake_sensitivity_firm)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.audiobook_settings_shake_sensitivity_label),
                options = ShakeSensitivity.entries,
                selectedOption = ShakeSensitivity.fromStored(settings.audiobookShakeSensitivity),
                optionLabel = { sensLabels[it] ?: it.name },
                onOptionSelected = { dropdownCallbacks.onSetAudiobookShakeSensitivity(it.name) }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.audiobook_facedown_toggle),
                subtitle = stringResource(R.string.audiobook_facedown_sub),
                checked = settings.audiobookFaceDownPauseEnabled,
                onCheckedChange = dropdownCallbacks.onSetAudiobookFaceDownPauseEnabled
            )
            SettingsSwitchRow(
                title = stringResource(R.string.audiobook_facedown_resume_toggle),
                subtitle = stringResource(R.string.audiobook_facedown_resume_sub),
                checked = settings.audiobookFaceDownAutoResumeEnabled,
                onCheckedChange = dropdownCallbacks.onSetAudiobookFaceDownAutoResumeEnabled
            )
        }

        if (fxController != null && (showMusicScopePref || showBackgroundAudioPref || showMidiPref)) {
            val fxState by fxController.state.collectAsStateWithLifecycle()
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.dsp_settings_audiophile_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            SettingsSwitchRow(
                title = stringResource(R.string.dsp_peq_title),
                subtitle = stringResource(R.string.dsp_peq_subtitle, fxState.peqBands.size),
                checked = fxState.peqEnabled,
                onCheckedChange = fxController::setPeqEnabled
            )
            val bs2bLabels = mapOf(
                Bs2bCrossfeedPreset.OFF to stringResource(R.string.dsp_bs2b_off),
                Bs2bCrossfeedPreset.DEFAULT_700HZ_4_5DB to stringResource(R.string.dsp_bs2b_default),
                Bs2bCrossfeedPreset.CMOY_700HZ_6_0DB to stringResource(R.string.dsp_bs2b_cmoy),
                Bs2bCrossfeedPreset.JMEIER_650HZ_9_5DB to stringResource(R.string.dsp_bs2b_jmeier),
                Bs2bCrossfeedPreset.CUSTOM to stringResource(R.string.dsp_bs2b_custom)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.dsp_bs2b_title),
                options = Bs2bCrossfeedPreset.entries,
                selectedOption = fxState.bs2bPreset,
                optionLabel = { bs2bLabels[it] ?: it.name },
                onOptionSelected = fxController::setBs2bPreset
            )
            val usbSub = when {
                !fxState.usbDacStatus.supportedByOs -> stringResource(R.string.dsp_usb_dac_os_unsupported)
                fxState.usbDacStatus.bitPerfectActive -> stringResource(R.string.dsp_usb_dac_active, fxState.usbDacStatus.usbDacName ?: "USB DAC")
                fxState.usbDacStatus.usbDacConnected && !fxState.usbDacStatus.bitPerfectSupported -> stringResource(R.string.dsp_usb_dac_hw_unsupported)
                fxState.usbDacStatus.usbDacConnected -> stringResource(R.string.dsp_usb_dac_ready, fxState.usbDacStatus.usbDacName ?: "USB DAC")
                else -> stringResource(R.string.dsp_usb_dac_disconnected)
            }
            SettingsSwitchRow(
                title = stringResource(R.string.dsp_usb_dac_title),
                subtitle = usbSub,
                checked = fxState.bitPerfectUsbDacEnabled,
                onCheckedChange = fxController::setBitPerfectUsbDacEnabled
            )
        }

        if (showRadioPref) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.settings_radio_section_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            val pauseLabels = mapOf(
                RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA to stringResource(R.string.settings_radio_pause_stop_stream),
                RadioHeadsetPauseBehavior.TIMESHIFT_BUFFER_PAUSE to stringResource(R.string.settings_radio_pause_timeshift)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_radio_headset_pause_title),
                subtitle = stringResource(R.string.settings_radio_headset_pause_sub),
                options = RadioHeadsetPauseBehavior.entries,
                selectedOption = settings.radioHeadsetPauseBehavior,
                optionLabel = { pauseLabels[it] ?: it.name },
                onOptionSelected = onSetRadioHeadsetPauseBehavior
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_radio_hide_logos_title),
                subtitle = stringResource(R.string.settings_radio_hide_logos_sub),
                checked = settings.radioHideStationLogos,
                onCheckedChange = onSetRadioHideStationLogos
            )
        }

        if (showListenBrainzPref) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            ListenBrainzMusicSettingsCard(
                config = serverConfigs[RemoteServiceId.LISTENBRAINZ] ?: RemoteServiceConfig(RemoteServiceId.LISTENBRAINZ),
                pendingScrobbleCount = listenBrainzPendingCount,
                onSaveAndValidate = onSaveAndValidateListenBrainz,
                onFlushPending = onFlushListenBrainzPending,
                onDisconnect = onClearListenBrainzCredentials
            )
        }

        if (showScannerPref) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(stringResource(R.string.settings_scanner_defaults_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            SettingsSwitchRow(stringResource(R.string.settings_scanner_exact_title), stringResource(R.string.settings_scanner_exact_sub), settings.scanExactDuplicatesDefault, onSetScanExactDuplicatesDefault)
            SettingsSwitchRow(stringResource(R.string.settings_scanner_similar_title), stringResource(R.string.settings_scanner_similar_sub), settings.scanSimilarPhotosDefault, onSetScanSimilarPhotosDefault)
            SettingsSwitchRow(stringResource(R.string.settings_scanner_corrupt_title), stringResource(R.string.settings_scanner_corrupt_sub), settings.scanCorruptFilesDefault, onSetScanCorruptFilesDefault)
            SettingsSwitchRow(stringResource(R.string.settings_scanner_deep_title), stringResource(R.string.settings_scanner_deep_sub), settings.deepCorruptDecodeDefault, onSetDeepCorruptDecodeDefault)
            val stratLabels = DuplicateSelectionStrategy.entries.associateWith { stringResource(it.labelRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_scanner_default_rule),
                options = DuplicateSelectionStrategy.entries,
                selectedOption = settings.defaultDuplicateStrategy,
                optionLabel = { stratLabels[it] ?: it.name },
                onOptionSelected = onSetDefaultDuplicateStrategy
            )
        }
    }

    SettingsSectionCard(title = stringResource(R.string.settings_auto_card_title)) {
        Text(
            text = stringResource(R.string.settings_auto_card_sub),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_show_videos_title),
            subtitle = stringResource(R.string.settings_auto_show_videos_sub),
            checked = settings.showVideosInAndroidAuto,
            onCheckedChange = dropdownCallbacks.onSetShowVideosInAndroidAuto
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_voice_focus_title),
            subtitle = stringResource(R.string.settings_auto_voice_focus_sub),
            checked = settings.autoVoiceFocusInCar,
            onCheckedChange = dropdownCallbacks.onSetAutoVoiceFocusInCar
        )
        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_include_hidden_title),
            subtitle = stringResource(R.string.settings_auto_include_hidden_sub),
            checked = settings.includeUnlockedHiddenInAndroidAuto,
            onCheckedChange = dropdownCallbacks.onSetIncludeUnlockedHiddenInAndroidAuto
        )
        androidx.compose.material3.Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = MaterialTheme.shapes.medium
        ) {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_auto_sideload_tip_title),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.settings_auto_sideload_tip_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
