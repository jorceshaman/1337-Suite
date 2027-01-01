package com.danielsapps.suite1337.ui.settings

import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode

/** Callback bundle for the new compact dropdown preferences wired from [SettingsViewModel]. */
data class SettingsDropdownCallbacks(
    val onSetAppThemeMode: (AppThemeMode) -> Unit = {},
    val onSetExplorerBackScrollBehavior: (ExplorerBackScrollBehavior) -> Unit = {},
    val onSetExplorerViewMode: (String) -> Unit = {},
    val onSetExplorerSort: (String, Boolean, Boolean) -> Unit = { _, _, _ -> },
    val onSetExplorerRemoteThumbMode: (String) -> Unit = {},
    val onSetExplorerShowThumbnails: (Boolean) -> Unit = {},
    val onSetGenerateHashesWithThumbnails: (Boolean) -> Unit = {},
    val onSetThumbHashScopeMode: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) -> Unit = {},
    val onSetThumbHashFullReadThreshold: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) -> Unit = {},
    val onSetDefaultSyncUseHashVerification: (Boolean) -> Unit = {},
    val onSetDefaultSyncIgnoreDuplicateHashFiles: (Boolean) -> Unit = {},
    val onSetDefaultSameNameDifferentHashPolicy: (String) -> Unit = {},
    val onSetMusicReplayGainMode: (String) -> Unit = {},
    val onSetMusicCrossfadeSeconds: (Int) -> Unit = {},
    val onSetMusicPlayerSkin: (String) -> Unit = {},
    val onSetMusicVisualizerStyle: (String) -> Unit = {},
    val onSetAudiobookSmartRewindMode: (AudiobookSmartRewindMode) -> Unit = {},
    val onSetAudiobookSleepTimerDefaultPreset: (String) -> Unit = {},
    val onSetAudiobookSleepFadeOutEnabled: (Boolean) -> Unit = {},
    val onSetAudiobookSleepChimeEnabled: (Boolean) -> Unit = {},
    val onSetAudiobookShakeToExtendEnabled: (Boolean) -> Unit = {},
    val onSetAudiobookShakeSensitivity: (String) -> Unit = {},
    val onSetAudiobookFaceDownPauseEnabled: (Boolean) -> Unit = {},
    val onSetAudiobookFaceDownAutoResumeEnabled: (Boolean) -> Unit = {},
    val onSetSkipSilenceThresholdMode: (SkipSilenceThresholdMode) -> Unit = {},
    val onSetDefaultSyncConflictPolicy: (String) -> Unit = {},
    val onSetTransferHistoryRetentionDays: (Int) -> Unit = {},
    val onSetSaveTransferConversionHistory: (Boolean) -> Unit = {},
    val onSetExcludePrivateHiddenFromHistory: (Boolean) -> Unit = {},
    val onSetSubfolderGroupingMaxDepth: (Int) -> Unit = {},
    val onSetFolderDetailSubfolderLayout: (com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout) -> Unit = {},
    val onSetRemoteAiReadTimeoutSec: (Int) -> Unit = {},
    val onSetRemoteAiTierPreference: (RemoteAiTierPreference) -> Unit = {},
    val onSetRadioHeadsetPauseBehavior: (RadioHeadsetPauseBehavior) -> Unit = {},
    val onSetRadioHideStationLogos: (Boolean) -> Unit = {},
    val onSetShowVideosInAndroidAuto: (Boolean) -> Unit = {},
    val onSetAutoVoiceFocusInCar: (Boolean) -> Unit = {},
    val onSetIncludeUnlockedHiddenInAndroidAuto: (Boolean) -> Unit = {},
    val onSetOpenedMediaBrightnessMode: (com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) -> Unit = {},
    val onSetOpenedMediaCustomBrightnessPercent: (Int) -> Unit = {},
    val onSetVideoHorizontalDragSeekEnabled: (Boolean) -> Unit = {},
    val onSetAllowVolumeKeyBoostOver100: (Boolean) -> Unit = {}
)
