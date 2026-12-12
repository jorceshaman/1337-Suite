package com.danielsapps.suite1337.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.ui.UiText

/** Export destination, filename template and storage/cache management cards. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun StoragePrivacySettingsSection(
    settings: AppSettings,
    storageReport: StorageAnalysisReport?,
    isScanningStorage: Boolean,
    storageStatusMessage: UiText?,
    onRefreshStorage: () -> Unit,
    onClearStorageBucket: (StorageBucketId) -> Unit,
    onClearAllSafeCaches: () -> Unit,
    onPickCustomExportFolder: () -> Unit,
    onResetExportFolder: () -> Unit,
    onSaveFilenameTemplate: (String) -> Unit,
    onSelectCollisionRule: (ExportCollisionRule) -> Unit,
    onRerunSetupWizard: (() -> Unit)?,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    onSetAutoUploadExportsEnabled: (Boolean) -> Unit,
    onSetAutoUploadTargetServiceId: (String?) -> Unit,
    onSetAutoUploadRemotePath: (String) -> Unit,
    onOpenOnnxModelManager: (() -> Unit)? = null,
    onOpenThumbnailDatabases: (() -> Unit)? = null,
    q: String
) {
    var templateDraft by remember { mutableStateOf(settings.exportFilenameTemplate) }

    LaunchedEffect(settings.exportFilenameTemplate) {
        if (templateDraft != settings.exportFilenameTemplate) {
            templateDraft = settings.exportFilenameTemplate
        }
    }

    // ---- 0. Storage & Export (Custom Folder + Filename Templates + Collision Rules) ----
    if (onOpenThumbnailDatabases != null && settingsQueryMatches(q, "storage", "thumbnail", "thumbnails", "thumbs", "1337db", "database", "smb", "cache", "folder")) {
        SettingsSectionCard(title = stringResource(R.string.thumbs_db_root_folder_label)) {
            Text(
                text = stringResource(R.string.thumbs_db_settings_card_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr
            ) {
                Text(
                    text = settings.thumbnailsRootFolderPath,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onOpenThumbnailDatabases,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Text("  " + stringResource(R.string.thumbs_db_action_manage))
            }
        }
    }
    if (settingsQueryMatches(q, "storage", "export", "folder", "path", "dcim", "music", "filename", "template", "collision", "save", "wizard")) {
        SettingsSectionCard(title = stringResource(R.string.settings_storage_section_title)) {
            val hasCustom = !settings.customExportTreeUri.isNullOrBlank()
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (hasCustom) R.string.settings_storage_custom_active else R.string.setup_default_folders_title
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (hasCustom) {
                            stringResource(
                                R.string.settings_storage_custom_body,
                                settings.customExportDisplayName ?: stringResource(R.string.common_custom_folder_fallback)
                            )
                        } else {
                            stringResource(
                                R.string.settings_storage_default_body,
                                ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH,
                                ExportDestinationManager.DEFAULT_AUDIO_RELATIVE_PATH
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPickCustomExportFolder,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Text(
                        "  " + stringResource(
                            if (hasCustom) R.string.common_change_save_folder else R.string.common_choose_save_folder
                        )
                    )
                }
                if (hasCustom) {
                    OutlinedButton(
                        onClick = onResetExportFolder,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.common_use_default_save_folders))
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = stringResource(R.string.settings_storage_filename_template_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedTextField(
                value = templateDraft,
                onValueChange = { updated ->
                    templateDraft = updated
                    onSaveFilenameTemplate(updated)
                },
                label = { Text(stringResource(R.string.settings_storage_filename_template_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ExportDestinationManager.TEMPLATE_TOKENS.forEach { token ->
                    AssistChip(
                        onClick = {
                            val separator = if (templateDraft.isBlank() || templateDraft.endsWith("_")) "" else "_"
                            val updated = "$templateDraft$separator$token"
                            templateDraft = updated
                            onSaveFilenameTemplate(updated)
                        },
                        label = { Text(token) }
                    )
                }
                AssistChip(
                    onClick = {
                        templateDraft = AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE
                        onSaveFilenameTemplate(AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE)
                    },
                    label = { Text(stringResource(R.string.settings_storage_reset_template)) }
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(
                        R.string.settings_storage_preview,
                        ExportDestinationManager.previewExampleFilename(templateDraft, settings.exportCollisionRule)
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }

            val collisionLabels = ExportCollisionRule.entries.associateWith { stringResource(it.labelRes) }
            val collisionSubs = ExportCollisionRule.entries.associateWith { stringResource(it.subtitleRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.settings_storage_collision_rule),
                subtitle = stringResource(settings.exportCollisionRule.subtitleRes),
                options = ExportCollisionRule.entries,
                selectedOption = settings.exportCollisionRule,
                optionLabel = { collisionLabels[it] ?: it.name },
                optionSubtitle = { collisionSubs[it] },
                onOptionSelected = onSelectCollisionRule
            )

            if (settings.isFeatureVisible(AppFeature.IMMICH)) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                val immichCfg = serverConfigs[RemoteServiceId.IMMICH]
                val isImmichAutoUpload = settings.autoUploadExportsEnabled &&
                    (settings.autoUploadTargetServiceId == null ||
                        settings.autoUploadTargetServiceId == RemoteServiceId.IMMICH.id)
                var immichAlbumDraft by remember { mutableStateOf(settings.autoUploadRemotePath) }
                LaunchedEffect(settings.autoUploadRemotePath) {
                    if (immichAlbumDraft != settings.autoUploadRemotePath) {
                        immichAlbumDraft = settings.autoUploadRemotePath
                    }
                }
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_storage_auto_upload_immich_title),
                    subtitle = stringResource(
                        if (immichCfg?.isEnabled == true && immichCfg.hasSavedCredentials) {
                            R.string.settings_storage_auto_upload_immich_ready
                        } else {
                            R.string.settings_storage_auto_upload_immich_setup
                        }
                    ),
                    checked = isImmichAutoUpload,
                    onCheckedChange = { enabled ->
                        onSetAutoUploadExportsEnabled(enabled)
                        if (enabled) {
                            onSetAutoUploadTargetServiceId(RemoteServiceId.IMMICH.id)
                        }
                    }
                )
                if (isImmichAutoUpload) {
                    OutlinedTextField(
                        value = immichAlbumDraft,
                        onValueChange = { updated ->
                            immichAlbumDraft = updated
                            onSetAutoUploadRemotePath(updated)
                        },
                        label = { Text(stringResource(R.string.settings_storage_immich_album_label)) },
                        placeholder = { Text(stringResource(R.string.settings_storage_immich_album_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (onRerunSetupWizard != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                OutlinedButton(
                    onClick = onRerunSetupWizard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null)
                    Text("  " + stringResource(R.string.settings_storage_rerun_wizard))
                }
            }
        }
    }

    // ---- 0b. Storage Analyzer & Cache Cleaner ----
    StorageAnalyzerSettingsCard(
        storageReport = storageReport,
        isScanningStorage = isScanningStorage,
        storageStatusMessage = storageStatusMessage,
        onRefreshStorage = onRefreshStorage,
        onClearStorageBucket = onClearStorageBucket,
        onClearAllSafeCaches = onClearAllSafeCaches,
        onOpenOnnxModelManager = onOpenOnnxModelManager,
        q = q
    )
}

/** Explorer privileged-access (Shizuku/Root/All-files) and privacy lock cards. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ExplorerPrivacySettingsSection(
    settings: AppSettings,
    onSetRequirePrivacyAuth: (Boolean) -> Unit,
    shizukuStatus: ShizukuStatus,
    shizukuError: String?,
    rootStatus: RootStatus,
    rootError: String?,
    hasAllFilesAccess: Boolean,
    onOpenAllFilesAccessSettings: () -> Unit,
    onSetExplorerEnableShizuku: (Boolean) -> Unit,
    onRequestOrConnectShizuku: () -> Unit,
    onDisconnectShizuku: () -> Unit,
    onSetExplorerEnableRoot: (Boolean) -> Unit,
    onVerifyAndConnectRoot: () -> Unit,
    onDisconnectRoot: () -> Unit,
    onOpenLanFileServer: (() -> Unit)?,
    q: String,
    showExplorerCard: Boolean = true,
    showPrivacyCard: Boolean = true
) {
    // ---- 0d. File Explorer & Root/Shizuku (Opt-In) ----
    val explorerFeatureVisible = settings.isFeatureVisible(AppFeature.FILE_EXPLORER)

    val lanServerFeatureVisible = settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER) &&

        onOpenLanFileServer != null
    if (showExplorerCard &&
        (explorerFeatureVisible || lanServerFeatureVisible) &&
        settingsQueryMatches(q, "explorer", "shizuku", "root", "su", "adb", "android/data", "all files", "lan", "host", "server", "chmod", "posix")
    ) {
        SettingsSectionCard(title = stringResource(R.string.settings_explorer_section_title)) {
            if (explorerFeatureVisible) {
                Text(
                    text = stringResource(R.string.settings_explorer_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = stringResource(R.string.settings_explorer_all_files_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(
                                    if (hasAllFilesAccess) {
                                        R.string.settings_explorer_all_files_granted
                                    } else {
                                        R.string.settings_explorer_all_files_denied
                                    }
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAllFilesAccessSettings,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                stringResource(
                                    if (hasAllFilesAccess) R.string.common_settings else R.string.common_grant
                                )
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                SettingsSwitchRow(
                    title = stringResource(R.string.settings_explorer_shizuku_title),
                    subtitle = stringResource(
                        R.string.settings_explorer_shizuku_sub,
                        stringResource(shizukuStatus.labelRes)
                    ),
                    checked = settings.explorerEnableShizuku,
                    onCheckedChange = onSetExplorerEnableShizuku
                )
                if (settings.explorerEnableShizuku) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (shizukuStatus != ShizukuStatus.CONNECTED) {
                            Button(
                                onClick = onRequestOrConnectShizuku,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        if (shizukuStatus == ShizukuStatus.PERMISSION_REQUIRED) {
                                            R.string.settings_explorer_shizuku_request
                                        } else {
                                            R.string.settings_explorer_shizuku_connect
                                        }
                                    )
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = onDisconnectShizuku,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.settings_explorer_shizuku_disconnect))
                            }
                        }
                    }
                    shizukuError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                SettingsSwitchRow(
                    title = stringResource(R.string.settings_explorer_root_title),
                    subtitle = stringResource(
                        R.string.settings_explorer_root_sub,
                        stringResource(rootStatus.labelRes)
                    ),
                    checked = settings.explorerEnableRoot,
                    onCheckedChange = onSetExplorerEnableRoot
                )
                if (settings.explorerEnableRoot) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (rootStatus != RootStatus.GRANTED) {
                            Button(
                                onClick = onVerifyAndConnectRoot,
                                enabled = rootStatus != RootStatus.CHECKING,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    stringResource(
                                        if (rootStatus == RootStatus.CHECKING) {
                                            R.string.settings_explorer_root_verifying
                                        } else {
                                            R.string.settings_explorer_root_connect
                                        }
                                    )
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = onDisconnectRoot,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.settings_explorer_root_disconnect))
                            }
                        }
                    }
                    rootError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            if (lanServerFeatureVisible && onOpenLanFileServer != null) {
                if (explorerFeatureVisible) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
                OutlinedButton(
                    onClick = onOpenLanFileServer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.settings_explorer_host_files))
                }
            }
        }
    }

    // ---- 1. Privacy & Biometric Lock ----
    if (showPrivacyCard &&
        settingsQueryMatches(q, "privacy", "biometric", "lock", "fingerprint", "pin", "hidden", "nomedia", "recycle")
    ) {
        SettingsSectionCard(title = stringResource(R.string.settings_privacy_section_title)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.settings_privacy_gate_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
            SettingsSwitchRow(
                title = stringResource(R.string.settings_privacy_require_auth_title),
                subtitle = stringResource(R.string.settings_privacy_require_auth_sub),
                checked = settings.requirePrivacyAuth,
                onCheckedChange = onSetRequirePrivacyAuth
            )
        }
    }
}
