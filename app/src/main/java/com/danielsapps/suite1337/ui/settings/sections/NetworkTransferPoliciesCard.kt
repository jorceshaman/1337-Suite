package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.displayNameRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NetworkTransferPoliciesHeader(
    settings: AppSettings,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    orphanedServices: Set<RemoteServiceId>,
    remotePathDraft: String,
    onRemotePathDraftChange: (String) -> Unit,
    onDismissOrphanedNotice: () -> Unit,
    onSetAllowMobileDataTransfers: (Boolean) -> Unit,
    onSetAutoUploadExportsEnabled: (Boolean) -> Unit,
    onSetAutoUploadTargetServiceId: (String?) -> Unit,
    onSetAutoUploadRemotePath: (String) -> Unit,
    onSetStreamReadAheadBufferSec: (Int) -> Unit,
    onSetExplorerShowThumbnails: (Boolean) -> Unit,
    onSetDefaultSyncConflictPolicy: (String) -> Unit,
    onSetTransferHistoryRetentionDays: (Int) -> Unit,
    onSetSaveTransferConversionHistory: (Boolean) -> Unit = {},
    onSetExcludePrivateHiddenFromHistory: (Boolean) -> Unit = {},
    onSetGenerateHashesWithThumbnails: (Boolean) -> Unit = {},
    onSetThumbHashScopeMode: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) -> Unit = {},
    onSetThumbHashFullReadThreshold: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) -> Unit = {},
    onSetDefaultSyncUseHashVerification: (Boolean) -> Unit = {},
    onSetDefaultSyncIgnoreDuplicateHashFiles: (Boolean) -> Unit = {},
    onSetDefaultSameNameDifferentHashPolicy: (String) -> Unit = {},
    onSetAllowByokCloudAi: (Boolean) -> Unit,
    onSetHardBlockCloudAi: (Boolean) -> Unit,
    onOpenCloudAccounts: (() -> Unit)?,
    onOpenFolderSync: (() -> Unit)?,
    onOpenGuidedAddServer: (() -> Unit)?,
    showTransferPolicies: Boolean,
    showAiPrivacyPolicy: Boolean
) {
    if (onOpenGuidedAddServer != null) {
        Button(
            onClick = onOpenGuidedAddServer,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("  " + stringResource(R.string.onboarding_add_server_title))
        }
    }

    if (orphanedServices.isNotEmpty()) {
        val orphanedNames = orphanedServices.map { stringResource(it.displayNameRes) }.joinToString(", ")
        Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.servers_orphaned_notice, orphanedNames),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                }
                TextButton(onClick = onDismissOrphanedNotice, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_dismiss))
                }
            }
        }
    }

    if (showTransferPolicies) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.settings_local_ai_mobile_data_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    text = stringResource(if (settings.allowMobileDataTransfers) R.string.servers_mobile_data_on else R.string.servers_mobile_data_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SuiteSwitch(checked = settings.allowMobileDataTransfers, onCheckedChange = onSetAllowMobileDataTransfers)
        }

        val bufferOptions = rememberBufferOptions(settings.streamReadAheadBufferSec)
        val bufferLabels = bufferOptions.associateWith { stringResource(R.string.servers_navidrome_buffer_chip, it) }
        SettingsDropdownRow(
            title = stringResource(R.string.settings_network_read_ahead_title),
            subtitle = stringResource(R.string.settings_network_read_ahead_sub),
            options = bufferOptions,
            selectedOption = bufferOptions.firstOrNull { it == settings.streamReadAheadBufferSec } ?: 30,
            optionLabel = { bufferLabels[it] ?: "${it}s" },
            onOptionSelected = onSetStreamReadAheadBufferSec
        )

        val thumbMirroredLabel = stringResource(R.string.settings_network_explorer_thumb_mirrored)
        val thumbOffLabel = stringResource(R.string.settings_network_explorer_thumb_off)
        SettingsDropdownRow(
            title = stringResource(R.string.settings_network_explorer_thumb_mode_title),
            subtitle = stringResource(R.string.settings_network_explorer_thumb_mode_sub),
            options = listOf(true, false),
            selectedOption = settings.explorerShowThumbnails,
            optionLabel = { if (it) thumbMirroredLabel else thumbOffLabel },
            onOptionSelected = onSetExplorerShowThumbnails
        )

        com.danielsapps.suite1337.ui.settings.components.ThumbHashSettingsControls(
            enabled = settings.generateHashesWithThumbnails,
            scopeMode = settings.thumbHashScopeMode,
            fullReadThreshold = settings.thumbHashFullReadThreshold,
            onSetEnabled = onSetGenerateHashesWithThumbnails,
            onSetScopeMode = onSetThumbHashScopeMode,
            onSetFullReadThreshold = onSetThumbHashFullReadThreshold,
        )

        val conflictLabels = mapOf(
            SyncConflictPolicy.KEEP_BOTH to stringResource(R.string.settings_sync_conflict_keep_both),
            SyncConflictPolicy.PREFER_NEWER to stringResource(R.string.settings_sync_conflict_prefer_newer),
            SyncConflictPolicy.PREFER_LARGER to stringResource(R.string.settings_sync_conflict_prefer_larger),
            SyncConflictPolicy.PREFER_LOCAL to stringResource(R.string.settings_sync_conflict_prefer_local),
            SyncConflictPolicy.PREFER_REMOTE to stringResource(R.string.settings_sync_conflict_prefer_remote),
            SyncConflictPolicy.SKIP_AND_FLAG to stringResource(R.string.settings_sync_conflict_skip)
        )
        val selectedConflict = SyncConflictPolicy.entries.firstOrNull { it.name.equals(settings.defaultSyncConflictPolicy, true) }
            ?: SyncConflictPolicy.KEEP_BOTH
        SettingsDropdownRow(
            title = stringResource(R.string.settings_network_sync_conflict_title),
            subtitle = stringResource(R.string.settings_network_sync_conflict_sub),
            options = SyncConflictPolicy.entries,
            selectedOption = selectedConflict,
            optionLabel = { conflictLabels[it] ?: it.label },
            onOptionSelected = { onSetDefaultSyncConflictPolicy(it.name) }
        )

        com.danielsapps.suite1337.ui.sync.SyncHashVerificationSettingsSection(
            useHashVerification = settings.defaultSyncUseHashVerification,
            ignoreDuplicateHashFiles = settings.defaultSyncIgnoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy
                .fromStored(settings.defaultSameNameDifferentHashPolicy),
            onSetUseHashVerification = onSetDefaultSyncUseHashVerification,
            onSetIgnoreDuplicateHashFiles = onSetDefaultSyncIgnoreDuplicateHashFiles,
            onSetSameNameDifferentHashPolicy = { onSetDefaultSameNameDifferentHashPolicy(it.name) },
        )

        val retentionOptions = listOf(1, 7, 30, 0)
        val retentionLabels = mapOf(
            1 to stringResource(R.string.settings_history_retention_1d),
            7 to stringResource(R.string.settings_history_retention_7d),
            30 to stringResource(R.string.settings_history_retention_30d),
            0 to stringResource(R.string.settings_history_retention_forever)
        )
        SettingsDropdownRow(
            title = stringResource(R.string.settings_network_history_retention_title),
            subtitle = stringResource(R.string.settings_network_history_retention_sub),
            options = retentionOptions,
            selectedOption = retentionOptions.firstOrNull { it == settings.transferHistoryRetentionDays } ?: 30,
            optionLabel = { retentionLabels[it] ?: "${it}d" },
            onOptionSelected = onSetTransferHistoryRetentionDays
        )

        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.settings_history_save_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.settings_history_save_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SuiteSwitch(checked = settings.saveTransferConversionHistory, onCheckedChange = onSetSaveTransferConversionHistory)
        }

        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.settings_history_exclude_private_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.settings_history_exclude_private_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SuiteSwitch(checked = settings.excludePrivateHiddenFromHistory, onCheckedChange = onSetExcludePrivateHiddenFromHistory)
        }

        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.servers_auto_upload_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(stringResource(R.string.servers_auto_upload_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SuiteSwitch(checked = settings.autoUploadExportsEnabled, onCheckedChange = onSetAutoUploadExportsEnabled)
        }

        if (settings.autoUploadExportsEnabled) {
            val uploadTargets = RemoteServiceId.entries.filter { target ->
                target.supportsTransferUploads && serverConfigs[target]?.isActivelyConfigured(settings) == true
            }
            if (uploadTargets.isEmpty()) {
                Text(stringResource(R.string.servers_no_upload_targets), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val targetLabels = uploadTargets.associateWith { stringResource(it.displayNameRes) }
                val selectedTarget = uploadTargets.firstOrNull { it.id == settings.autoUploadTargetServiceId } ?: uploadTargets.first()
                SettingsDropdownRow(
                    title = stringResource(R.string.settings_auto_upload_target_title),
                    options = uploadTargets,
                    selectedOption = selectedTarget,
                    optionLabel = { targetLabels[it] ?: it.displayName },
                    onOptionSelected = { onSetAutoUploadTargetServiceId(it.id) }
                )
            }
            OutlinedTextField(
                value = remotePathDraft,
                onValueChange = { updated ->
                    onRemotePathDraftChange(updated)
                    onSetAutoUploadRemotePath(updated)
                },
                label = { Text(stringResource(R.string.servers_remote_dest_folder)) },
                placeholder = { Text(stringResource(R.string.servers_remote_dest_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val showCloudAccountsBtn = onOpenCloudAccounts != null && settings.isFeatureVisible(AppFeature.CLOUD_ACCOUNTS_HUB)
        val showFolderSyncBtn = onOpenFolderSync != null && settings.isFeatureVisible(AppFeature.FOLDER_SYNC)
        if (showCloudAccountsBtn || showFolderSyncBtn) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showCloudAccountsBtn) {
                    OutlinedButton(onClick = onOpenCloudAccounts!!, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  " + stringResource(R.string.servers_open_cloud_hub))
                    }
                }
                if (showFolderSyncBtn) {
                    OutlinedButton(onClick = onOpenFolderSync!!, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.SyncAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  " + stringResource(R.string.servers_open_folder_sync))
                    }
                }
            }
        }
    }

    if (showAiPrivacyPolicy) {
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.servers_ai_privacy_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.servers_ai_hard_block_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.servers_ai_hard_block_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SuiteSwitch(checked = settings.hardBlockCloudAi, onCheckedChange = onSetHardBlockCloudAi)
                }
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.servers_ai_allow_byok_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            text = stringResource(if (settings.isExternalCloudByokPermitted) R.string.servers_ai_allow_byok_on else R.string.servers_ai_allow_byok_off),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = settings.allowByokCloudAi && !settings.hardBlockCloudAi,
                        enabled = !settings.hardBlockCloudAi,
                        onCheckedChange = onSetAllowByokCloudAi
                    )
                }
            }
        }
    }
}

private fun rememberBufferOptions(currentSec: Int): List<Int> =
    if (currentSec == 120) listOf(5, 15, 30, 60, 120) else listOf(5, 15, 30, 60)
