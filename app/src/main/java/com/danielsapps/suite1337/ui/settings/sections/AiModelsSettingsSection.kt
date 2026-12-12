package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.ui.settings.AiPrivacySettingsSection
import com.danielsapps.suite1337.ui.settings.SettingsSectionCard
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.settingsQueryMatches

@Composable
internal fun AiModelsSettingsSection(
    settings: AppSettings,
    installedAiModels: List<LocalAiModelState>,
    availableAiCapabilities: Set<LocalAiCapability>,
    onSetAiModelSelectionAuto: (Boolean) -> Unit,
    onSetPreferredAiModel: (LocalAiCapability, String?) -> Unit,
    onSetAllowMobileDataTransfers: (Boolean) -> Unit,
    onSetAutoTagNewPhotosWhenCharging: (Boolean) -> Unit,
    onOpenOnnxModelManager: ((LocalAiCapability?) -> Unit)?,
    autoTagProgress: LibraryAutoTagLiveProgress,
    onOpenAutoTagLibrary: (() -> Unit)?,
    onPauseAutoTagLibrary: (() -> Unit)?,
    onResumeAutoTagLibrary: (() -> Unit)?,
    onCancelAutoTagLibrary: (() -> Unit)?,
    onSetRemoteAiReadTimeoutSec: (Int) -> Unit,
    onSetRemoteAiTierPreference: (RemoteAiTierPreference) -> Unit,
    q: String
) {
    AiPrivacySettingsSection(
        settings = settings,
        installedAiModels = installedAiModels,
        availableAiCapabilities = availableAiCapabilities,
        onSetAiModelSelectionAuto = onSetAiModelSelectionAuto,
        onSetPreferredAiModel = onSetPreferredAiModel,
        onSetAllowMobileDataTransfers = onSetAllowMobileDataTransfers,
        onSetAutoTagNewPhotosWhenCharging = onSetAutoTagNewPhotosWhenCharging,
        onOpenOnnxModelManager = onOpenOnnxModelManager,
        autoTagProgress = autoTagProgress,
        onOpenAutoTagLibrary = onOpenAutoTagLibrary,
        onPauseAutoTagLibrary = onPauseAutoTagLibrary,
        onResumeAutoTagLibrary = onResumeAutoTagLibrary,
        onCancelAutoTagLibrary = onCancelAutoTagLibrary,
        q = q
    )

    if (settingsQueryMatches(q, "ai", "remote", "timeout", "tier", "lan", "hosted", "minutes", "unlimited", "iopaint", "comfyui", "forge", "whisper", "llm")) {
        val timeoutOptions = listOf(120, 300, 600, 0)
        val timeoutLabels = mapOf(
            120 to stringResource(R.string.settings_remote_ai_timeout_2m),
            300 to stringResource(R.string.settings_remote_ai_timeout_5m),
            600 to stringResource(R.string.settings_remote_ai_timeout_10m),
            0 to stringResource(R.string.settings_remote_ai_timeout_unlimited)
        )
        val tierLabels = mapOf(
            RemoteAiTierPreference.PREFER_TIER1_LAN to stringResource(R.string.settings_remote_ai_tier_auto),
            RemoteAiTierPreference.TIER1_LAN_ONLY to stringResource(R.string.settings_remote_ai_tier_lan_only),
            RemoteAiTierPreference.PREFER_TIER2_REMOTE to stringResource(R.string.settings_remote_ai_tier_remote)
        )
        SettingsSectionCard(title = stringResource(R.string.settings_remote_ai_timeout_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_remote_ai_timeout_title),
                subtitle = stringResource(R.string.settings_remote_ai_timeout_sub),
                options = timeoutOptions,
                selectedOption = timeoutOptions.firstOrNull { it == settings.remoteAiReadTimeoutSec } ?: 300,
                optionLabel = { timeoutLabels[it] ?: "${it}s" },
                onOptionSelected = onSetRemoteAiReadTimeoutSec
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_remote_ai_tier_pref_title),
                subtitle = stringResource(R.string.settings_remote_ai_tier_pref_sub),
                options = RemoteAiTierPreference.entries,
                selectedOption = settings.remoteAiTierPreference,
                optionLabel = { tierLabels[it] ?: it.name },
                onOptionSelected = onSetRemoteAiTierPreference
            )
        }
    }
}
