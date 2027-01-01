package com.danielsapps.suite1337.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@Composable
fun videoAutoHideDelayLabel(seconds: Int): String =
    if (seconds <= 0) {
        stringResource(R.string.settings_video_autohide_never)
    } else if (seconds == AppSettings.DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS) {
        stringResource(R.string.settings_video_autohide_seconds_default, seconds)
    } else {
        stringResource(R.string.settings_video_autohide_seconds, seconds)
    }

@Composable
fun hiddenFoldersPolicyTitle(policy: HiddenFoldersAutoHidePolicy): String =
    when (policy) {
        HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED ->
            stringResource(R.string.settings_nomedia_policy_closed_title)
        HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
            stringResource(R.string.settings_nomedia_policy_background_title)
        HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
            stringResource(R.string.settings_nomedia_policy_manual_title)
    }

@Composable
fun hiddenFoldersPolicyDescription(policy: HiddenFoldersAutoHidePolicy): String =
    when (policy) {
        HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED ->
            stringResource(R.string.settings_nomedia_policy_closed_sub)
        HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
            stringResource(R.string.settings_nomedia_policy_background_sub)
        HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
            stringResource(R.string.settings_nomedia_policy_manual_sub)
    }

@Composable
internal fun VideoControlsAutoHideDelayCard(
    currentSeconds: Int,
    onSelectSeconds: (Int) -> Unit
) {
    val options = AppSettings.VIDEO_CONTROLS_AUTO_HIDE_OPTIONS
    val labels = options.associateWith { videoAutoHideDelayLabel(it) }
    SettingsSectionCard(title = stringResource(R.string.settings_video_autohide_title)) {
        SettingsDropdownRow(
            title = stringResource(R.string.settings_video_autohide_title),
            subtitle = stringResource(R.string.settings_video_autohide_sub),
            options = options,
            selectedOption = options.firstOrNull { it == currentSeconds }
                ?: AppSettings.DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS,
            optionLabel = { labels[it] ?: it.toString() },
            onOptionSelected = onSelectSeconds
        )
    }
}

@Composable
internal fun HiddenFoldersAutoHidePolicyCard(
    selectedPolicy: HiddenFoldersAutoHidePolicy,
    onSelectPolicy: (HiddenFoldersAutoHidePolicy) -> Unit
) {
    val titles = HiddenFoldersAutoHidePolicy.entries.associateWith { hiddenFoldersPolicyTitle(it) }
    val descs = HiddenFoldersAutoHidePolicy.entries.associateWith { hiddenFoldersPolicyDescription(it) }
    SettingsSectionCard(title = stringResource(R.string.settings_nomedia_policy_title)) {
        SettingsDropdownRow(
            title = stringResource(R.string.settings_nomedia_policy_title),
            subtitle = stringResource(R.string.settings_nomedia_policy_sub),
            options = HiddenFoldersAutoHidePolicy.entries,
            selectedOption = selectedPolicy,
            optionLabel = { titles[it] ?: it.name },
            optionSubtitle = { descs[it] },
            onOptionSelected = onSelectPolicy
        )
    }
}

@Composable
internal fun OpenedMediaBrightnessCard(
    mode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode,
    customPercent: Int,
    onSelectMode: (com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) -> Unit,
    onSelectCustomPercent: (Int) -> Unit
) {
    val titles = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries
        .associateWith { stringResource(it.labelRes) }
    val descs = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries
        .associateWith { stringResource(it.subtitleRes) }
    SettingsSectionCard(title = stringResource(R.string.settings_opened_brightness_title)) {
        SettingsDropdownRow(
            title = stringResource(R.string.settings_opened_brightness_title),
            subtitle = stringResource(R.string.settings_opened_brightness_sub),
            options = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries,
            selectedOption = mode,
            optionLabel = { titles[it] ?: it.name },
            optionSubtitle = { descs[it] },
            onOptionSelected = onSelectMode
        )
        if (mode == com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.CUSTOM_FIXED_LEVEL) {
            androidx.compose.material3.Text(
                text = stringResource(R.string.settings_opened_brightness_custom_slider, customPercent.coerceIn(5, 100)),
                style = androidx.compose.material3.MaterialTheme.typography.labelMedium
            )
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
            ) {
                com.danielsapps.suite1337.ui.components.SuiteSlider(
                    value = customPercent.coerceIn(5, 100).toFloat(),
                    onValueChange = { onSelectCustomPercent(kotlin.math.round(it).toInt().coerceIn(5, 100)) },
                    valueRange = 5f..100f
                )
            }
        }
    }
}
