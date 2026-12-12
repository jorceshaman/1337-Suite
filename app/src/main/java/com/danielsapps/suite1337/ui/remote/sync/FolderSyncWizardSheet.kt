package com.danielsapps.suite1337.ui.remote.sync

import androidx.compose.ui.platform.LocalResources
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.sync.FolderSyncMode
import com.danielsapps.suite1337.core.remote.sync.HiddenDotfileSyncRule
import com.danielsapps.suite1337.core.remote.sync.MultiFolderLayoutMode
import com.danielsapps.suite1337.core.remote.sync.NomediaSyncRule
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionState
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.explorer.labelRes
import com.danielsapps.suite1337.ui.explorer.shortBadgeRes
import com.danielsapps.suite1337.ui.explorer.subtitleRes
import java.io.File

private val SCHEDULE_PRESET_MINUTES = listOf(0, 15, 30, 60, 180, 360, 720, 1440)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderSyncWizardSheet(
    draft: SyncProfileWizardDraft,
    localMounts: List<ExplorerMount>,
    remoteTargets: List<RemoteSyncTargetOption>,
    localBrowser: FolderPickerBrowserState,
    remoteBrowser: FolderPickerBrowserState,
    requirePrivacyAuth: Boolean,
    isPrivacyUnlocked: Boolean,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit,
    onUpdateDraft: ((SyncProfileWizardDraft) -> SyncProfileWizardDraft) -> Unit,
    onBrowseLocalFolder: (mountId: String, path: String) -> Unit,
    onMountSafTree: (Uri) -> Unit,
    onBrowseRemoteFolder: (providerId: String, path: String) -> Unit,
    onCreateRemoteSubfolder: (providerId: String, parentPath: String, name: String) -> Unit,
    configuredThumbnailsRoot: String = AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
    loadChildFoldersForTree: suspend (mountId: String, folderPath: String, includeHidden: Boolean) -> List<FolderBrowserEntry> = { _, _, _ -> emptyList() },
    onOpenSettings: () -> Unit,
    onOpenCloudAccounts: (() -> Unit)? = null,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var showLocalBrowser by remember { mutableStateOf(false) }
    var showFolderTreePicker by remember { mutableStateOf(false) }
    var showRemoteBrowser by remember { mutableStateOf(false) }
    var newRemoteFolderName by remember { mutableStateOf("") }
    val currentSelection = remember(draft.sourceFolderUris, draft.excludedSubfolders, draft.localPath) {
        SyncFolderSelectionState(
            sourceRoots = SyncFolderSelectionAlgebra.resolveRoots(draft.sourceFolderUris, draft.localPath),
            excludedSubfolders = draft.excludedSubfolders
        )
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            onMountSafTree(treeUri)
        }
    }

    val selectedRemoteTarget = remember(remoteTargets, draft.remoteProviderId) {
        remoteTargets.firstOrNull { it.providerId == draft.remoteProviderId }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(if (draft.isEditing) R.string.sync_wizard_title_edit else R.string.sync_wizard_title_new),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.sync_wizard_close_cd))
                }
            }

            draft.validationError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { txt -> onUpdateDraft { it.copy(name = txt) } },
                    label = { Text(stringResource(R.string.sync_wizard_name_label)) },
                    placeholder = { Text(stringResource(R.string.sync_wizard_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // 1. Local Folder Endpoint
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_local)) {
                    Text(
                        text = stringResource(R.string.sync_wizard_storage_volume_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        localMounts.forEach { mount ->
                            FilterChip(
                                selected = draft.localMountId == mount.mountId,
                                onClick = {
                                    onUpdateDraft {
                                        it.copy(localMountId = mount.mountId, localPath = mount.rootPath)
                                    }
                                    onBrowseLocalFolder(mount.mountId, mount.rootPath)
                                },
                                label = { Text(mount.displayName) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        OutlinedButton(
                            onClick = { safFolderLauncher.launch(null) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text("  " + stringResource(R.string.sync_wizard_pick_folder_btn))
                        }
                    }

                    OutlinedTextField(
                        value = draft.localPath,
                        onValueChange = { txt ->
                            onUpdateDraft {
                                val nextRoots = if (it.sourceFolderUris.size <= 1) {
                                    if (txt.isBlank()) emptyList() else listOf(txt)
                                } else {
                                    it.sourceFolderUris
                                }
                                it.copy(localPath = txt, sourceFolderUris = nextRoots)
                            }
                        },
                        label = { Text(stringResource(R.string.sync_wizard_local_path_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        onClick = { showFolderTreePicker = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = "  " + stringResource(R.string.sync_tree_picker_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    SyncIncludedAndExcludedSummaryChips(
                        selection = currentSelection,
                        allowRemoveRoot = currentSelection.normalizedRoots.size > 1,
                        onRemoveRoot = { root ->
                            val next = SyncFolderSelectionAlgebra.removeRoot(currentSelection, root)
                            onUpdateDraft {
                                it.copy(
                                    localPath = next.normalizedRoots.firstOrNull().orEmpty(),
                                    sourceFolderUris = next.normalizedRoots,
                                    excludedSubfolders = next.normalizedExclusions
                                )
                            }
                        },
                        onRemoveExclusion = { ex ->
                            val next = SyncFolderSelectionAlgebra.removeExclusion(currentSelection, ex)
                            onUpdateDraft { it.copy(excludedSubfolders = next.normalizedExclusions) }
                        }
                    )

                    if (currentSelection.normalizedRoots.size >= 2) {
                        val subLabel = stringResource(R.string.sync_layout_subfolder_per_source)
                        val subDesc = stringResource(R.string.sync_layout_subfolder_per_source_sub)
                        val mergeLabel = stringResource(R.string.sync_layout_merge_into_root)
                        val mergeDesc = stringResource(R.string.sync_layout_merge_into_root_sub)
                        SettingsDropdownRow(
                            title = stringResource(R.string.sync_wizard_layout_mode_title),
                            subtitle = stringResource(R.string.sync_wizard_layout_mode_sub),
                            options = MultiFolderLayoutMode.entries,
                            selectedOption = draft.multiFolderLayoutMode,
                            optionLabel = { mode ->
                                if (mode == MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE) subLabel else mergeLabel
                            },
                            optionSubtitle = { mode ->
                                if (mode == MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE) subDesc else mergeDesc
                            },
                            onOptionSelected = { mode ->
                                onUpdateDraft { it.copy(multiFolderLayoutMode = mode) }
                            }
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                showLocalBrowser = !showLocalBrowser
                                if (showLocalBrowser) {
                                    onBrowseLocalFolder(draft.localMountId, draft.localPath)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(
                                "  " + stringResource(
                                    if (showLocalBrowser) R.string.sync_wizard_hide_picker else R.string.sync_wizard_browse_local
                                )
                            )
                        }
                        val primaryBase = Environment.getExternalStorageDirectory().absolutePath
                        val effectiveThumbRoot = configuredThumbnailsRoot.trim()
                            .ifBlank { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH }
                        listOf(
                            R.string.sync_wizard_quick_camera to "$primaryBase/DCIM/Camera",
                            R.string.sync_wizard_quick_exports to "$primaryBase/DCIM/1337 Suite",
                            R.string.sync_wizard_quick_music to "$primaryBase/Music",
                            R.string.sync_wizard_quick_download to "$primaryBase/Download",
                            R.string.sync_tree_quick_thumbnails to effectiveThumbRoot
                        ).forEach { (labelResId, quickPath) ->
                            FilterChip(
                                selected = quickPath in currentSelection.normalizedRoots,
                                onClick = {
                                    onUpdateDraft {
                                        it.copy(
                                            localMountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                                            localPath = quickPath,
                                            sourceFolderUris = listOf(quickPath),
                                            excludedSubfolders = SyncFolderSelectionAlgebra.coalesceExclusions(
                                                listOf(quickPath),
                                                it.excludedSubfolders
                                            )
                                        )
                                    }
                                },
                                label = { Text(stringResource(labelResId)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    if (showLocalBrowser) {
                        InlineFolderBrowserBox(
                            browser = localBrowser,
                            onUp = {
                                val currentMount = localMounts.firstOrNull { it.mountId == draft.localMountId }
                                val rootBound = currentMount?.rootPath ?: "/"
                                val parent = ExplorerPathUtils.parentPath(localBrowser.currentPath, rootBound)
                                if (parent != null) {
                                    onBrowseLocalFolder(draft.localMountId, parent)
                                }
                            },
                            onOpenChild = { childPath ->
                                onBrowseLocalFolder(draft.localMountId, childPath)
                            }
                        )
                    }
                }

                // 2. Remote Storage Provider & Path
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_remote)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        remoteTargets.forEach { target ->
                            val badge = if (target.isConfigured) {
                                target.displayName
                            } else {
                                stringResource(R.string.sync_wizard_target_setup, target.displayName)
                            }
                            FilterChip(
                                selected = draft.remoteProviderId == target.providerId,
                                onClick = {
                                    val defaultRemote = if (target.serviceId == RemoteServiceId.IMMICH) {
                                        "${ImmichSyncStorageProvider.ALBUMS_ROOT_PATH}/Camera"
                                    } else {
                                        "/"
                                    }
                                    onUpdateDraft {
                                        it.copy(
                                            remoteProviderId = target.providerId,
                                            remotePath = defaultRemote,
                                            tier1LanOnly = if (!target.supportsTier1) false else it.tier1LanOnly
                                        )
                                    }
                                    if (showRemoteBrowser) {
                                        onBrowseRemoteFolder(target.providerId, defaultRemote)
                                    }
                                },
                                label = { Text(badge) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    if (remoteTargets.isEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sync_wizard_no_remote_targets),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    onOpenCloudAccounts?.let { openCloud ->
                                        OutlinedButton(onClick = openCloud, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(R.string.sync_wizard_open_cloud_hub))
                                        }
                                    }
                                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.sync_wizard_open_net_settings))
                                    }
                                }
                            }
                        }
                    } else if (selectedRemoteTarget == null || !selectedRemoteTarget.isConfigured) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val fallbackSvc = stringResource(R.string.sync_wizard_selected_fallback)
                                Text(
                                    text = stringResource(
                                        R.string.sync_wizard_provider_not_ready,
                                        selectedRemoteTarget?.displayName ?: draft.remoteProviderId.ifBlank { fallbackSvc }
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (onOpenCloudAccounts != null && (
                                            selectedRemoteTarget == null ||
                                                selectedRemoteTarget.serviceId?.isOAuthConsumerCloud == true ||
                                                selectedRemoteTarget.serviceId == RemoteServiceId.S3
                                            )
                                    ) {
                                        OutlinedButton(onClick = onOpenCloudAccounts, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(R.string.sync_wizard_open_cloud_hub))
                                        }
                                    }
                                    OutlinedButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.sync_wizard_open_net_settings))
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = draft.remotePath,
                        onValueChange = { txt -> onUpdateDraft { it.copy(remotePath = txt) } },
                        label = { Text(stringResource(R.string.sync_wizard_remote_path_label)) },
                        placeholder = { Text(stringResource(R.string.sync_wizard_remote_path_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (selectedRemoteTarget?.isConfigured == true && draft.remoteProviderId.isNotBlank()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    showRemoteBrowser = !showRemoteBrowser
                                    if (showRemoteBrowser) {
                                        onBrowseRemoteFolder(draft.remoteProviderId, draft.remotePath)
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    "  " + stringResource(
                                        if (showRemoteBrowser) R.string.sync_wizard_hide_remote_browser else R.string.sync_wizard_browse_remote
                                    )
                                )
                            }
                            if (selectedRemoteTarget.serviceId == RemoteServiceId.IMMICH) {
                                FilterChip(
                                    selected = draft.remotePath == ImmichSyncStorageProvider.ALBUMS_ROOT_PATH,
                                    onClick = {
                                        onUpdateDraft { it.copy(remotePath = ImmichSyncStorageProvider.ALBUMS_ROOT_PATH) }
                                        if (showRemoteBrowser) {
                                            onBrowseRemoteFolder(draft.remoteProviderId, ImmichSyncStorageProvider.ALBUMS_ROOT_PATH)
                                        }
                                    },
                                    label = { Text(stringResource(R.string.sync_wizard_immich_albums_chip)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }

                    if (showRemoteBrowser) {
                        InlineFolderBrowserBox(
                            browser = remoteBrowser,
                            onUp = {
                                val parent = ExplorerPathUtils.parentPath(remoteBrowser.currentPath, "/")
                                if (parent != null) {
                                    onBrowseRemoteFolder(draft.remoteProviderId, parent)
                                }
                            },
                            onOpenChild = { childPath ->
                                onBrowseRemoteFolder(draft.remoteProviderId, childPath)
                            }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = newRemoteFolderName,
                                onValueChange = { newRemoteFolderName = it },
                                label = { Text(stringResource(R.string.sync_wizard_new_subfolder_label)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    val name = newRemoteFolderName.trim()
                                    if (name.isNotEmpty()) {
                                        onCreateRemoteSubfolder(draft.remoteProviderId, remoteBrowser.currentPath, name)
                                        newRemoteFolderName = ""
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.sync_wizard_btn_create))
                            }
                        }
                    }
                }

                // 3. 7-Mode Sync Direction Selector
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_mode)) {
                    FolderSyncMode.entries.forEach { mode ->
                        val selected = draft.syncMode == mode
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onUpdateDraft { it.copy(syncMode = mode) } }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { onUpdateDraft { it.copy(syncMode = mode) } }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(
                                            R.string.sync_wizard_mode_row_title,
                                            stringResource(mode.shortBadgeRes),
                                            stringResource(mode.labelRes)
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = stringResource(mode.subtitleRes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Conflict Resolution Policy
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_conflict)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SyncConflictPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = draft.conflictPolicy == policy,
                                onClick = { onUpdateDraft { it.copy(conflictPolicy = policy) } },
                                label = { Text(stringResource(policy.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(draft.conflictPolicy.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    com.danielsapps.suite1337.ui.sync.SyncHashVerificationSettingsSection(
                        useHashVerification = draft.useHashVerification,
                        ignoreDuplicateHashFiles = draft.ignoreDuplicateHashFiles,
                        sameNameDifferentHashPolicy = draft.sameNameDifferentHashPolicy,
                        onSetUseHashVerification = { enabled -> onUpdateDraft { it.copy(useHashVerification = enabled) } },
                        onSetIgnoreDuplicateHashFiles = { enabled -> onUpdateDraft { it.copy(ignoreDuplicateHashFiles = enabled) } },
                        onSetSameNameDifferentHashPolicy = { policy ->
                            onUpdateDraft { it.copy(sameNameDifferentHashPolicy = policy) }
                        },
                    )
                }

                // 5. Filters, .nomedia & Privacy Vault Guards
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_filters)) {
                    OutlinedTextField(
                        value = draft.includeGlobsText,
                        onValueChange = { txt -> onUpdateDraft { it.copy(includeGlobsText = txt) } },
                        label = { Text(stringResource(R.string.sync_wizard_include_globs_label)) },
                        placeholder = { Text(stringResource(R.string.sync_wizard_include_globs_hint)) },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = draft.excludeGlobsText,
                        onValueChange = { txt -> onUpdateDraft { it.copy(excludeGlobsText = txt) } },
                        label = { Text(stringResource(R.string.sync_wizard_exclude_globs_label)) },
                        placeholder = { Text(stringResource(R.string.sync_wizard_exclude_globs_hint)) },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = draft.includeRegex,
                        onValueChange = { txt -> onUpdateDraft { it.copy(includeRegex = txt) } },
                        label = { Text(stringResource(R.string.sync_wizard_include_regex_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = draft.excludeRegex,
                        onValueChange = { txt -> onUpdateDraft { it.copy(excludeRegex = txt) } },
                        label = { Text(stringResource(R.string.sync_wizard_exclude_regex_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = draft.minSizeKbText,
                            onValueChange = { txt -> onUpdateDraft { it.copy(minSizeKbText = txt.filter(Char::isDigit)) } },
                            label = { Text(stringResource(R.string.sync_wizard_min_size_kb)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = draft.maxSizeKbText,
                            onValueChange = { txt -> onUpdateDraft { it.copy(maxSizeKbText = txt.filter(Char::isDigit)) } },
                            label = { Text(stringResource(R.string.sync_wizard_max_size_kb)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        text = stringResource(R.string.sync_wizard_nomedia_heading),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        NomediaSyncRule.entries.forEach { rule ->
                            FilterChip(
                                selected = draft.nomediaRule == rule,
                                onClick = { onUpdateDraft { it.copy(nomediaRule = rule) } },
                                label = { Text(stringResource(rule.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.sync_wizard_nomedia_footer, stringResource(draft.nomediaRule.subtitleRes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = stringResource(R.string.sync_wizard_dotfiles_heading),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HiddenDotfileSyncRule.entries.forEach { rule ->
                            FilterChip(
                                selected = draft.hiddenDotfileRule == rule,
                                onClick = { onUpdateDraft { it.copy(hiddenDotfileRule = rule) } },
                                label = { Text(stringResource(rule.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_vault_auth_title),
                        subtitle = stringResource(
                            if (requirePrivacyAuth && !isPrivacyUnlocked) {
                                R.string.sync_wizard_vault_auth_locked
                            } else {
                                R.string.sync_wizard_vault_auth_unlocked
                            }
                        ),
                        checked = draft.authorizeProtectedVaultFolders,
                        onCheckedChange = { enabled ->
                            if (enabled && requirePrivacyAuth && !isPrivacyUnlocked) {
                                onRequestPrivacyUnlock(resources.getString(R.string.sync_wizard_vault_unlock_prompt)) {
                                    onUpdateDraft { it.copy(authorizeProtectedVaultFolders = true) }
                                }
                            } else {
                                onUpdateDraft { it.copy(authorizeProtectedVaultFolders = enabled) }
                            }
                        }
                    )
                }

                // 6. Safety: Recycle Bin & Mass-Deletion Protection
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_safety)) {
                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_recycle_title),
                        subtitle = stringResource(R.string.sync_wizard_recycle_sub),
                        checked = draft.useRecycleBinForLocalDeletes,
                        onCheckedChange = { checked ->
                            onUpdateDraft { it.copy(useRecycleBinForLocalDeletes = checked) }
                        }
                    )
                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_breaker_title),
                        subtitle = stringResource(R.string.sync_wizard_breaker_sub),
                        checked = draft.circuitBreakerEnabled,
                        onCheckedChange = { checked ->
                            onUpdateDraft { it.copy(circuitBreakerEnabled = checked) }
                        }
                    )
                    if (draft.circuitBreakerEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = draft.circuitBreakerMaxDeletePercent.toString(),
                                onValueChange = { txt ->
                                    val pct = txt.filter(Char::isDigit).toIntOrNull()?.coerceIn(1, 100) ?: 25
                                    onUpdateDraft { it.copy(circuitBreakerMaxDeletePercent = pct) }
                                },
                                label = { Text(stringResource(R.string.sync_wizard_max_del_pct)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = draft.circuitBreakerMaxDeleteCount.toString(),
                                onValueChange = { txt ->
                                    val cnt = txt.filter(Char::isDigit).toIntOrNull()?.coerceAtLeast(1) ?: 50
                                    onUpdateDraft { it.copy(circuitBreakerMaxDeleteCount = cnt) }
                                },
                                label = { Text(stringResource(R.string.sync_wizard_max_del_cnt)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 7. Schedule & Network / Battery Constraints
                WizardSectionCard(title = stringResource(R.string.sync_wizard_sec_schedule)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SCHEDULE_PRESET_MINUTES.forEach { minutes ->
                            val label = when {
                                minutes == 0 -> stringResource(R.string.sync_wizard_sched_manual)
                                minutes < 60 -> stringResource(R.string.sync_interval_minutes, minutes)
                                minutes % 60 == 0 -> stringResource(R.string.sync_interval_hours, minutes / 60)
                                else -> stringResource(R.string.sync_interval_minutes, minutes)
                            }
                            FilterChip(
                                selected = draft.scheduleIntervalMinutes == minutes,
                                onClick = { onUpdateDraft { it.copy(scheduleIntervalMinutes = minutes) } },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_mobile_data_title),
                        subtitle = stringResource(R.string.sync_wizard_mobile_data_sub),
                        checked = draft.allowMobileData,
                        onCheckedChange = { checked -> onUpdateDraft { it.copy(allowMobileData = checked) } }
                    )

                    if (selectedRemoteTarget?.supportsTier1 != false) {
                        WizardSwitchRow(
                            title = stringResource(R.string.sync_wizard_local_wifi_only_title),
                            subtitle = stringResource(R.string.sync_wizard_local_wifi_only_sub),
                            checked = draft.tier1LanOnly,
                            onCheckedChange = { checked -> onUpdateDraft { it.copy(tier1LanOnly = checked) } }
                        )
                    }

                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_charging_title),
                        subtitle = stringResource(R.string.sync_wizard_charging_sub),
                        checked = draft.requiresCharging,
                        onCheckedChange = { checked -> onUpdateDraft { it.copy(requiresCharging = checked) } }
                    )

                    WizardSwitchRow(
                        title = stringResource(R.string.sync_wizard_battery_title),
                        subtitle = stringResource(R.string.sync_wizard_battery_sub),
                        checked = draft.requiresBatteryNotLow,
                        onCheckedChange = { checked -> onUpdateDraft { it.copy(requiresBatteryNotLow = checked) } }
                    )
                }
            }

            HorizontalDivider()
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = onSave,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        "  " + stringResource(
                            if (draft.isEditing) R.string.sync_wizard_btn_save else R.string.sync_wizard_btn_create_profile
                        )
                    )
                }
            }
        }
    }

    if (showFolderTreePicker) {
        SyncFolderTreePickerSheet(
            selection = currentSelection,
            localMounts = localMounts,
            configuredThumbnailsRoot = configuredThumbnailsRoot,
            onSelectionChange = { next ->
                onUpdateDraft {
                    it.copy(
                        localPath = next.normalizedRoots.firstOrNull().orEmpty(),
                        sourceFolderUris = next.normalizedRoots,
                        excludedSubfolders = next.normalizedExclusions
                    )
                }
            },
            loadChildFolders = loadChildFoldersForTree,
            onDismiss = { showFolderTreePicker = false }
        )
    }
}

@Composable
private fun WizardSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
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
private fun WizardSwitchRow(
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
                .padding(end = 10.dp)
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

@Composable
private fun InlineFolderBrowserBox(
    browser: FolderPickerBrowserState,
    onUp: () -> Unit,
    onOpenChild: (String) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onUp, enabled = browser.currentPath != "/") {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.sync_browser_parent_cd))
                }
                Text(
                    text = browser.currentPath,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (browser.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
            browser.errorMessage?.let { err ->
                Text(
                    text = err.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (!browser.isLoading && browser.entries.isEmpty() && browser.errorMessage == null) {
                Text(
                    text = stringResource(R.string.sync_browser_empty, browser.currentPath),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            browser.entries.take(40).forEach { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onOpenChild(entry.fullPath) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
