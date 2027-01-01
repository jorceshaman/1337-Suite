package com.danielsapps.suite1337.ui.explorer

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
import com.danielsapps.suite1337.core.explorer.apk.ApkSheetSessionState
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressState
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.explorer.viewers.ApkInspectorSheet
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerDialog
import com.danielsapps.suite1337.ui.remote.onboarding.GuidedSaveOutcome
import com.danielsapps.suite1337.ui.studio.StudioPanel
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Callbacks pinned into the top of `AppNavigationDrawer` while `ExplorerScreen` is active.
 */
data class ExplorerDrawerQuickActions(
    val onHome: () -> Unit,
    val onBookmarksAndStorage: () -> Unit,
    val onSearch: () -> Unit,
    val onNew: () -> Unit,
    val onPreferences: () -> Unit
)

class ExplorerQuickActionsHolder {
    private val _actions = MutableStateFlow<ExplorerDrawerQuickActions?>(null)
    val actions: StateFlow<ExplorerDrawerQuickActions?> = _actions.asStateFlow()

    fun set(actions: ExplorerDrawerQuickActions?) {
        _actions.value = actions
    }
}

val LocalExplorerQuickActionsHolder = compositionLocalOf<ExplorerQuickActionsHolder?> { null }

/**
 * On-demand Bookmarks & Storage sheet replacing the permanently docked volume card strip
 * and horizontal bookmark chip row so directory rows start immediately beneath the storage readout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerBookmarksAndStorageSheet(
    mounts: List<ExplorerMount>,
    quotas: Map<String, ExplorerStorageQuota>,
    bookmarks: List<ExplorerBookmark>,
    activeMountId: String?,
    activePath: String?,
    isCurrentBookmarked: Boolean,
    onToggleCurrentBookmark: () -> Unit,
    onSelectMount: (ExplorerMount) -> Unit,
    onUnmountSaf: (String) -> Unit,
    onCloseArchive: (String) -> Unit,
    onLockCryptomator: (String) -> Unit,
    onAddSdUsb: () -> Unit,
    onSelectBookmark: (ExplorerBookmark) -> Unit,
    onOpenVirtualRoot: (String) -> Unit,
    onAddServerAccount: () -> Unit,
    onDismiss: () -> Unit,
    onOpenBookmarkInNewTab: ((ExplorerBookmark) -> Unit)? = null,
    onOpenMountInNewTab: ((ExplorerMount) -> Unit)? = null
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.explorer_quick_bookmarks_storage),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

        if (activeMountId != null && !VirtualProtocolRoots.isVirtualMountId(activeMountId)) {
                OutlinedButton(onClick = { onToggleCurrentBookmark() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(if (isCurrentBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (isCurrentBookmarked) R.string.explorer_dlg_bookmark_remove else R.string.explorer_dlg_bookmark_add))
                }
            }

            if (bookmarks.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.explorer_sheet_sec_bookmarks),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                bookmarks.forEach { bm ->
                    val isCurrent = bm.mountId == activeMountId && bm.path == activePath
                    Surface(
                        color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { onDismiss(); onSelectBookmark(bm) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (isCurrent) Icons.Rounded.Bookmark else Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = if (isCurrent) MaterialTheme.colorScheme.primary else RootExplorerSkyBlue,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bm.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(bm.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (onOpenBookmarkInNewTab != null) {
                                IconButton(
                                    onClick = { onDismiss(); onOpenBookmarkInNewTab(bm) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = stringResource(R.string.explorer_dlg_open_new_tab),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(
                text = stringResource(R.string.explorer_sheet_sec_storage_volumes),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            mounts.forEach { mount ->
                val quota = quotas[mount.mountId]
                val isCurrent = mount.mountId == activeMountId
                Surface(
                    color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { onDismiss(); onSelectMount(mount) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = when (mount.providerType) {
                                ExplorerProviderType.SAF_TREE -> Icons.Rounded.SdStorage
                                ExplorerProviderType.ARCHIVE -> Icons.Rounded.FolderZip
                                ExplorerProviderType.SHIZUKU -> Icons.Rounded.Terminal
                                ExplorerProviderType.ROOT -> Icons.Rounded.Security
                                ExplorerProviderType.SMB -> Icons.Rounded.Lan
                                ExplorerProviderType.SFTP -> Icons.Rounded.VpnKey
                                ExplorerProviderType.CRYPTOMATOR -> Icons.Rounded.EnhancedEncryption
                                ExplorerProviderType.S3 -> Icons.Rounded.Cloud
                                ExplorerProviderType.LOCAL_DIRECT -> Icons.Rounded.Storage
                                else -> Icons.Rounded.CloudQueue
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(mount.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (quota != null) {
                                LinearProgressIndicator(progress = { quota.usedFraction }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = ExplorerHeaderFormatters.formatStorageStatusReadout(
                                        usedBytes = quota.usedBytes,
                                        freeBytes = quota.availableBytes,
                                        isReadOnly = mount.isReadOnly,
                                        includeRwFlag = mount.providerType.isLocal
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(mount.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (onOpenMountInNewTab != null && mount.isGrantValid) {
                            IconButton(
                                onClick = { onDismiss(); onOpenMountInNewTab(mount) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = stringResource(R.string.explorer_dlg_open_new_tab),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        if (mount.providerType == ExplorerProviderType.SAF_TREE ||
                            mount.providerType == ExplorerProviderType.ARCHIVE ||
                            mount.providerType == ExplorerProviderType.CRYPTOMATOR
                        ) {
                            IconButton(
                                onClick = {
                                    when (mount.providerType) {
                                        ExplorerProviderType.ARCHIVE -> onCloseArchive(mount.mountId)
                                        ExplorerProviderType.CRYPTOMATOR -> onLockCryptomator(mount.mountId)
                                        else -> onUnmountSaf(mount.mountId)
                                    }
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    if (mount.providerType == ExplorerProviderType.CRYPTOMATOR) Icons.Rounded.Lock else Icons.Rounded.Close,
                                    contentDescription = mount.displayName,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = { onDismiss(); onAddSdUsb() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.explorer_scr_add_storage))
            }

            HorizontalDivider()
            Text(
                text = stringResource(R.string.explorer_sheet_sec_network_roots),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            listOf(
                VirtualProtocolRoots.VIRTUAL_SMB to "smb://",
                VirtualProtocolRoots.VIRTUAL_SFTP to "sftp://",
                VirtualProtocolRoots.VIRTUAL_WEBDAV to "webdav://",
                VirtualProtocolRoots.VIRTUAL_CLOUD to "cloud://"
            ).forEach { (mountId, label) ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onDismiss(); onOpenVirtualRoot(mountId) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Lan, contentDescription = null, tint = RootExplorerSkyBlue, modifier = Modifier.size(20.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Button(
                onClick = { onDismiss(); onAddServerAccount() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.explorer_new_server_account))
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
internal fun ExplorerModalOverlaysHost(
    state: ExplorerUiState,
    viewModel: ExplorerViewModel,
    context: Context,
    resources: Resources,
    coroutineScope: CoroutineScope,
    isDualPane: Boolean,
    showRootRwConfirmDialog: Boolean,
    onDismissRootRwConfirm: () -> Unit,
    showGuidedAddServerDialog: Boolean,
    editingVirtualEntry: VirtualServerAccountEntry?,
    guidedServerDialogInitial: RemoteServiceId?,
    guidedAddServerController: GuidedAddServerController?,
    onDismissGuidedServer: () -> Unit,
    onOpenCloudAccounts: (() -> Unit)?,
    renameTargetNode: ExplorerNode?,
    onDismissRename: () -> Unit,
    deleteConfirmNodes: List<ExplorerNode>?,
    onDismissDelete: () -> Unit,
    showCreateFolderDialog: Boolean,
    onDismissCreateFolder: () -> Unit,
    showCreateFileDialog: Boolean,
    onDismissCreateFile: () -> Unit,
    actionSheetNode: ExplorerNode?,
    onDismissActionSheet: () -> Unit,
    onSetRenameTarget: (ExplorerNode) -> Unit,
    onSetDeleteConfirm: (List<ExplorerNode>) -> Unit,
    onOpenInGalleryFolder: (String, Boolean) -> Unit,
    onOpenInGalleryViewer: (String, Boolean, String, String) -> Unit,
    onOpenInMediaStudio: (Uri, StudioPanel) -> Unit,
    onOpenInMerger: (List<Uri>) -> Unit,
    onOpenInRawLutStudio: (Uri) -> Unit,
    onOpenInLayerPhotoStudio: (Uri) -> Unit,
    onOpenInBatchImageStudio: (List<Uri>) -> Unit,
    onOpenInMediaPlayer: (Uri) -> Unit,
    onOpenInInspector: (Uri) -> Unit,
    onOpenInRepair: (Uri) -> Unit,
    onOpenInLocalAi: (LocalAiStudioTool, Uri) -> Unit,
    onOpenInAiEnhancer: (List<Uri>) -> Unit,
    onOpenBatchRenameDateFixer: (List<Uri>) -> Unit,
    onSmartShare: (List<Uri>) -> Unit,
    onLocalSend: ((List<Uri>) -> Unit)?,
    onOpenExternalIntent: (ExplorerNode) -> Unit,
    onOpenInTextEditor: (ExplorerNode) -> Unit,
    onOpenInHexViewer: (ExplorerNode) -> Unit,
    onOpenInSqliteViewer: (ExplorerNode) -> Unit,
    onOpenInPdfViewer: (ExplorerNode) -> Unit,
    onOpenInComicReader: (ExplorerNode) -> Unit,
    onOpenInEpubReader: (ExplorerNode) -> Unit,
    onImagesToPdf: (List<Uri>) -> Unit,
    onArchiveToPaperless: ((File, String, String) -> Unit)?,
    apkInstallerCoordinator: ApkPackageInstallerCoordinator?,
    apkSheetState: ApkSheetSessionState?,
    nextcloudShareState: NextcloudShareSheetState?,
    nextcloudTrashState: NextcloudTrashSheetState?,
    nextcloudVersionsState: NextcloudVersionsSheetState?,
    mirroredThumbDbStore: MirroredThumbDbStore? = null,
    thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner? = null,
    onOpenEditsConversionsQueue: (() -> Unit)? = null,
    inspectThumbsDbFile: File? = null,
    onDismissInspectThumbsDb: () -> Unit = {},
    showThumbsDbManager: Boolean = false,
    onDismissThumbsDbManager: () -> Unit = {},
    activeTabLiveThumbProgress: ExplorerThumbnailProgressState? = null,
    recursiveThumbRoots: List<ExplorerNode>? = null,
    onGenerateRecursiveThumbnails: ((ExplorerNode) -> Unit)? = null,
    onStartRecursiveThumbnails: (List<ExplorerNode>, RecursiveThumbOptions) -> Unit = { _, _ -> },
    onDismissRecursiveThumbnails: () -> Unit = {},
    onOpenMoveCopyPicker: ((List<ExplorerNode>, com.danielsapps.suite1337.ui.gallery.AlbumTransferAction) -> Unit)? = null,
    includedLanMountPaths: Set<String> = emptySet(),
    onIncludeFolderInGallery: ((ExplorerNode) -> Unit)? = null,
    onOpenSpectrogramForNode: ((ExplorerNode) -> Unit)? = null,
    onSetRingtoneForNode: ((ExplorerNode) -> Unit)? = null,
    onOpenChapterEditorForNode: ((ExplorerNode) -> Unit)? = null,
    onOpenKeePassVault: ((ExplorerNode) -> Unit)? = null,
    onEncryptNode: ((ExplorerNode) -> Unit)? = null,
    onDecryptNode: ((ExplorerNode) -> Unit)? = null,
    onVerifySignatureNode: ((ExplorerNode) -> Unit)? = null,
    onOpenVerifySignatureFromProps: ((ExplorerNode) -> Unit)? = null
) {
    state.pendingConflict?.let { ExplorerConflictDialog(it, viewModel::resolveConflict) }

    deleteConfirmNodes?.let { targets ->
        val supportsTrash = targets.isNotEmpty() && targets.all {
            it.providerType == ExplorerProviderType.SMB || it.providerType == ExplorerProviderType.SFTP
        }
        ExplorerDeleteConfirmDialog(
            nodes = targets,
            recycleBinActive = state.settings.isRecycleBinActive,
            supportsServerTrash = supportsTrash,
            onConfirm = { permanent -> onDismissDelete(); viewModel.deleteNodes(targets, permanentDelete = permanent) },
            onConfirmWithTrash = { permanent, useServerTrash ->
                onDismissDelete()
                viewModel.deleteNodes(targets, permanentDelete = permanent, useServerTrash = useServerTrash)
            },
            onDismiss = onDismissDelete
        )
    }

    if (showCreateFolderDialog) {
        ExplorerTextPromptDialog(
            title = stringResource(R.string.explorer_scr_create_folder_title),
            label = stringResource(R.string.explorer_scr_folder_name_label),
            initialValue = "",
            confirmLabel = stringResource(R.string.explorer_scr_btn_create),
            onConfirm = { name -> onDismissCreateFolder(); state.activeTab?.let { viewModel.createFolder(it.tabId, name) } },
            onDismiss = onDismissCreateFolder
        )
    }

    if (showCreateFileDialog) {
        ExplorerTextPromptDialog(
            title = stringResource(R.string.explorer_new_file_title),
            label = stringResource(R.string.explorer_new_file_hint),
            initialValue = "",
            confirmLabel = stringResource(R.string.explorer_scr_btn_create),
            onConfirm = { name -> onDismissCreateFile(); state.activeTab?.let { viewModel.createNewFile(it.tabId, name) } },
            onDismiss = onDismissCreateFile
        )
    }

    if (showRootRwConfirmDialog) {
        val activePathForRw = state.activeTab?.currentPath ?: "/"
        AlertDialog(
            onDismissRequest = onDismissRootRwConfirm,
            title = { Text(stringResource(R.string.explorer_root_rw_confirm_title)) },
            text = { Text(stringResource(R.string.explorer_root_rw_confirm_body, activePathForRw)) },
            confirmButton = {
                TextButton(
                    onClick = { onDismissRootRwConfirm(); viewModel.remountActiveRootTab(writable = true) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.explorer_menu_mount_rw)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissRootRwConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.onboarding_btn_cancel))
                }
            }
        )
    }

    if (showGuidedAddServerDialog && guidedAddServerController != null) {
        GuidedAddServerDialog(
            controller = guidedAddServerController,
            settings = state.settings,
            initialServiceId = editingVirtualEntry?.serviceId ?: guidedServerDialogInitial,
            existingConfig = editingVirtualEntry?.config,
            existingProfileId = editingVirtualEntry?.profileId,
            forcePrimarySlot = editingVirtualEntry != null && editingVirtualEntry.profileId == null,
            onDismiss = onDismissGuidedServer,
            onSaved = { outcome ->
                onDismissGuidedServer()
                val label = when (outcome) {
                    is GuidedSaveOutcome.ConnectedAndSaved -> resources.getString(R.string.onboarding_saved_connected, outcome.config.displayLabel)
                    is GuidedSaveOutcome.SavedOffline -> resources.getString(R.string.onboarding_saved_offline, outcome.config.displayLabel)
                    else -> null
                }
                if (label != null) viewModel.showStatusMessage(label)
                viewModel.refreshAllOpenTabs()
            },
            onOpenOAuthCloudSettings = { onOpenCloudAccounts?.invoke() }
        )
    }

    renameTargetNode?.let { target ->
        ExplorerTextPromptDialog(
            title = stringResource(R.string.explorer_dlg_rename),
            label = stringResource(R.string.explorer_scr_new_name_label),
            initialValue = target.name,
            confirmLabel = stringResource(R.string.explorer_dlg_rename),
            onConfirm = { newName -> onDismissRename(); viewModel.renameNode(target, newName) },
            onDismiss = onDismissRename
        )
    }

    actionSheetNode?.let { node ->
        val activeTab = state.activeTab
        val oppositePane = if (state.focusedPane == ExplorerPane.LEFT) ExplorerPane.RIGHT else ExplorerPane.LEFT
        val oppositeIdx = if (oppositePane == ExplorerPane.LEFT) state.leftTabIndex else state.rightTabIndex
        val oppositeTab = state.tabs.getOrNull(oppositeIdx)
        val activeContent = activeTab?.let { state.tabContents[it.tabId] }

        ExplorerNodeActionSheet(
            node = node,
            settings = state.settings,
            isDualPane = isDualPane,
            isBookmarked = viewModel.isBookmarked(node.mountId, node.path),
            onDismiss = onDismissActionSheet,
            onOpenFolder = { activeTab?.let { viewModel.navigateTo(it.tabId, node.mountId, node.path, true) } },
            onOpenInNewTab = { viewModel.openFolderInNewTab(node, state.focusedPane) },
            onOpenInOppositePane = {
                if (oppositeTab != null) viewModel.navigateTo(oppositeTab.tabId, node.mountId, node.path, true)
                else viewModel.openNewTab(node.mountId, node.path, oppositePane)
            },
            onToggleBookmark = { viewModel.toggleBookmark(node.mountId, node.path, node.name) },
            onOpenInGalleryFolder = {
                val dirPath = if (node.isDirectory) node.path else (activeTab?.currentPath ?: node.path)
                val hasNomedia = node.hasNomediaSentinel || activeContent?.hasNomediaSentinel == true || node.isHidden
                // Remote / non-MediaStore folders: open the in-memory bridge session (no bucketId query).
                val sessionStarter = if (node.providerType != ExplorerProviderType.LOCAL_DIRECT && activeTab != null &&
                    (!node.isDirectory || node.path == activeTab.currentPath)
                ) {
                    activeContent?.nodes.orEmpty().firstOrNull(ExplorerMediaGalleryBridge::isVisualMedia)
                } else null
                val session = sessionStarter?.let { first ->
                    ExplorerMediaGalleryBridge.createSession(
                        sourceTabId = activeTab!!.tabId, mountId = activeTab.mountId, folderPath = activeTab.currentPath,
                        folderNodes = activeContent?.nodes.orEmpty(), tappedNode = first, hasNomediaSentinel = hasNomedia
                    )
                }
                if (session != null) onOpenInGalleryViewer(dirPath, hasNomedia, session.sessionId, session.initialItemId)
                else onOpenInGalleryFolder(dirPath, hasNomedia)
            },
            onOpenInGalleryViewer = {
                activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }
                val dirPath = activeTab?.currentPath ?: node.path.substringBeforeLast('/')
                val hasNomedia = activeContent?.hasNomediaSentinel == true || node.isHidden
                val session = activeTab?.let { tab ->
                    ExplorerMediaGalleryBridge.createSession(
                        sourceTabId = tab.tabId, mountId = tab.mountId, folderPath = tab.currentPath,
                        folderNodes = activeContent?.nodes.orEmpty().ifEmpty { listOf(node) }, tappedNode = node,
                        hasNomediaSentinel = hasNomedia
                    )
                }
                if (session != null) onOpenInGalleryViewer(dirPath, hasNomedia, session.sessionId, session.initialItemId)
                else onOpenInGalleryViewer(dirPath, hasNomedia, node.uriString, node.name)
            },
            onOpenInMediaStudio = { panel -> viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let { onOpenInMediaStudio(it, panel) } } },
            onOpenInMerger = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) onOpenInMerger(uris) } },
            onOpenInRawLutStudio = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let(onOpenInRawLutStudio) } },
            onOpenInLayerPhotoStudio = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let(onOpenInLayerPhotoStudio) } },
            onOpenInBatchImageStudio = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) onOpenInBatchImageStudio(uris) } },
            onOpenInMediaPlayer = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let(onOpenInMediaPlayer) } },
            onOpenInInspector = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let(onOpenInInspector) } },
            onOpenInRepair = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let(onOpenInRepair) } },
            onOpenInLocalAi = { tool -> viewModel.stageNodesForHandoff(listOf(node)) { uris -> uris.firstOrNull()?.let { onOpenInLocalAi(tool, it) } } },
            onOpenInAiEnhancer = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) onOpenInAiEnhancer(uris) } },
            onSmartShare = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) onSmartShare(uris) } },
            onLocalSend = onLocalSend?.let { send -> { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) send(uris) } } },
            onShareExternal = { onOpenExternalIntent(node) },
            onCopy = { viewModel.copySingleToClipboard(node, isCut = false) },
            onCut = { viewModel.copySingleToClipboard(node, isCut = true) },
            onMoveTo = onOpenMoveCopyPicker?.let { open ->
                { open(listOf(node), com.danielsapps.suite1337.ui.gallery.AlbumTransferAction.MOVE) }
            },
            onCopyTo = onOpenMoveCopyPicker?.let { open ->
                { open(listOf(node), com.danielsapps.suite1337.ui.gallery.AlbumTransferAction.COPY) }
            },
            onCopyToOppositePane = { viewModel.transferToOppositePane(state.focusedPane, false, listOf(node)) },
            onMoveToOppositePane = { viewModel.transferToOppositePane(state.focusedPane, true, listOf(node)) },
            onRename = { onSetRenameTarget(node) },
            onDelete = { onSetDeleteConfirm(listOf(node)) },
            onProperties = { viewModel.openPropertiesSheet(node) },
            onPermissions = { viewModel.openPosixPermissionsDialog(node) },
            onBrowseArchive = { activeTab?.let { viewModel.openArchiveInline(it.tabId, node) } },
            onExtractArchive = { viewModel.openExtractArchiveDialogForNode(node, isDualPane) },
            onExtractArchiveQuick = { viewModel.quickExtractArchiveHere(node) },
            onCompressSelection = { viewModel.openCreateArchiveDialog(listOf(node), activeTab?.tabId) },
            onOpenTextEditor = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInTextEditor(node) },
            onOpenHexViewer = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInHexViewer(node) },
            onOpenSqliteViewer = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInSqliteViewer(node) },
            onOpenPdfViewer = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInPdfViewer(node) },
            onOpenComicReader = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInComicReader(node) },
            onOpenEpubReader = { activeTab?.let { viewModel.recordViewerOpenFromTab(it.tabId, node.name) }; onOpenInEpubReader(node) },
            onImagesToPdf = { viewModel.stageNodesForHandoff(listOf(node)) { uris -> if (uris.isNotEmpty()) onImagesToPdf(uris) } },
            onArchiveToPaperless = onArchiveToPaperless?.let { archiveCb ->
                {
                    val mime = node.mimeType.ifBlank { if (node.isPdf) "application/pdf" else "image/*" }
                    if (node.providerType == ExplorerProviderType.LOCAL_DIRECT && File(node.path).isFile) {
                        archiveCb(File(node.path), node.name, mime)
                    } else {
                        viewModel.stageNodesForHandoff(listOf(node)) { uris ->
                            val stagedUri = uris.firstOrNull() ?: return@stageNodesForHandoff
                            coroutineScope.launch {
                                val f = withContext(Dispatchers.IO) {
                                    if (stagedUri.scheme == "file" && !stagedUri.path.isNullOrBlank()) File(stagedUri.path!!).takeIf { it.isFile }
                    runCatching {
                        val dst = File(File(context.cacheDir, "paperless_upload_staging").apply { mkdirs() }, "exp_${System.currentTimeMillis()}_${node.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
                        context.contentResolver.openInputStream(stagedUri)?.use { inp -> FileOutputStream(dst).use { out -> inp.copyTo(out) } }
                        dst.takeIf { it.isFile && it.length() > 0L }
                    }.getOrNull()
                                }
                                if (f != null) archiveCb(f, node.name, mime)
                            }
                        }
                    }
                }
            },
            onInspectApk = { apkInstallerCoordinator?.openForExplorerNode(node) ?: viewModel.inspectApk(node) },
            onInstallApk = apkInstallerCoordinator?.let { coord -> { coord.openForExplorerNode(node) } },
            onBrowseApkAsZip = { activeTab?.let { viewModel.openArchiveInline(it.tabId, node) } },
            onNextcloudToggleFavorite = if (node.providerType == ExplorerProviderType.NEXTCLOUD) { { viewModel.toggleNextcloudFavorite(node) } } else null,
            onNextcloudShareLinks = if (node.providerType == ExplorerProviderType.NEXTCLOUD) { { viewModel.openNextcloudShareSheet(node) } } else null,
            onNextcloudFileVersions = if (node.providerType == ExplorerProviderType.NEXTCLOUD && !node.isDirectory && !node.remoteFileId.isNullOrBlank()) {
                { viewModel.openNextcloudVersions(node) }
            } else null,
            onGenerateRecursiveThumbnails = onGenerateRecursiveThumbnails?.let { cb ->
                if (node.supportsRecursiveThumbnails() && !VirtualProtocolRoots.isVirtualMountId(node.mountId)) {
                    { cb(node) }
                } else null
            },
            onSelectNode = { viewModel.toggleSelect(node) },
            onIncludeInGallery = if (onIncludeFolderInGallery != null && node.isDirectory && !VirtualProtocolRoots.isVirtualMountId(node.mountId) &&
                com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner.isEligibleNetworkProvider(node.providerType)
            ) { { onIncludeFolderInGallery(node) } } else null,
            isIncludedInGallery = "${node.mountId}|${com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(node.path)}" in includedLanMountPaths,
            onOpenSpectrogram = onOpenSpectrogramForNode?.let { cb -> { cb(node) } },
            onSetRingtone = onSetRingtoneForNode?.let { cb -> { cb(node) } },
            onOpenChapterEditor = onOpenChapterEditorForNode?.let { cb -> { cb(node) } },
            onOpenKeePassVault = onOpenKeePassVault?.let { cb -> { cb(node) } },
            onEncryptFile = onEncryptNode?.let { cb -> { cb(node) } },
            onDecryptFile = onDecryptNode?.let { cb -> { cb(node) } },
            onVerifySignature = onVerifySignatureNode?.let { cb -> { cb(node) } }
        )
    }

    state.propertiesState?.let { props ->
        FilePropertiesSheet(
            state = props, onComparisonInputChange = viewModel::updateHashComparisonInput,
            onCopyNotice = viewModel::showStatusMessage, onOpenPermissions = { viewModel.openPosixPermissionsDialog(props.node) },
            onDismiss = viewModel::dismissPropertiesSheet, onComputeChecksumsNow = viewModel::computeFullChecksumsNow,
            onUpgradeFullSha256 = viewModel::upgradeCachedFullSha256,
            onOpenVerifySignature = onOpenVerifySignatureFromProps?.let { cb -> { viewModel.dismissPropertiesSheet(); cb(props.node) } }
        )
    }
    state.posixDialogState?.let { ExplorerPosixPermissionsDialog(it, viewModel::applyPosixPermissions, viewModel::dismissPosixPermissionsDialog) }
    state.batchRenameState?.let { rs ->
        ExplorerBatchRenameSheet(rs, viewModel::updateBatchRenameSpec, viewModel::applyBatchRename, { onOpenBatchRenameDateFixer(rs.nodes.map { Uri.parse(it.uriString) }) }, viewModel::dismissBatchRenameSheet)
    }
    state.archiveCreateState?.let { cs -> ArchiveCreateDialog(cs.sources, cs.destinationSummary, viewModel::startCreateArchive, viewModel::dismissCreateArchiveDialog) }
    state.archiveExtractState?.let { es ->
        ArchiveExtractDialog(
            archiveName = es.archiveName,
            destinationSummary = es.destinationSummary,
            selectedEntryCount = es.selectedEntryPaths?.size,
            onConfirm = viewModel::startExtractArchive,
            onDismiss = viewModel::dismissExtractArchiveDialog
        )
    }
    state.archivePasswordPrompt?.let { p -> ArchivePasswordDialog(p.hostArchiveName, p.wrongPassword, viewModel::submitArchivePassword, viewModel::dismissArchivePasswordPrompt) }

    state.apkInspectorState?.let { apkState ->
        val targetTab = state.activeTab ?: state.tabs.firstOrNull()
        ApkInspectorSheet(
            report = apkState.report,
            isLoading = apkState.isLoading,
            errorMessage = apkState.errorMessage?.asString(),
            onBrowseAsZip = if (targetTab != null && state.settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) { { viewModel.openArchiveInline(targetTab.tabId, apkState.node) } } else null,
            onInspectHex = if (state.settings.isFeatureVisible(AppFeature.HEX_VIEWER)) { { onOpenInHexViewer(apkState.node) } } else null,
            onNotice = viewModel::showStatusMessage,
            onDismiss = viewModel::dismissApkInspector
        )
    }

    if (apkSheetState != null && apkInstallerCoordinator != null) {
        val targetTab = state.activeTab ?: state.tabs.firstOrNull()
        ApkInspectAndInstallSheet(
            state = apkSheetState,
            coordinator = apkInstallerCoordinator,
            onViewArchiveContents = if (targetTab != null && state.settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                { node -> viewModel.openArchiveInline(targetTab.tabId, node) }
            } else null,
            onOpenProperties = { node -> viewModel.openPropertiesSheet(node) },
            onShareApk = onSmartShare,
            onNotice = viewModel::showStatusMessage,
            onDismiss = apkInstallerCoordinator::dismissSheet
        )
    }

    nextcloudShareState?.let { s ->
        NextcloudShareAndActivitySheet(s, viewModel::dismissNextcloudShareSheet, viewModel::createNextcloudPublicLink, viewModel::searchNextcloudSharees, viewModel::createNextcloudRecipientShare, viewModel::deleteNextcloudShare) {
            viewModel.showStatusMessage(UiText.StringResource(R.string.nextcloud_share_link_copied))
        }
    }
    nextcloudTrashState?.let { t -> NextcloudTrashbinSheet(t, viewModel::dismissNextcloudTrashbin, viewModel::restoreNextcloudTrashItem, viewModel::deleteNextcloudTrashItem, viewModel::emptyNextcloudTrashbin) }
    nextcloudVersionsState?.let { v ->
        NextcloudVersionsSheet(
            state = v,
            onDismiss = viewModel::dismissNextcloudVersions,
            onPreviewVersion = { ver ->
                viewModel.stageNextcloudVersionForPreview(ver, v.node.name) { stagedUri ->
                    viewModel.dismissNextcloudVersions()
                    when {
                        v.node.isVideo || v.node.isAudioLike -> onOpenInMediaPlayer(stagedUri)
                        v.node.isTextOrCode -> onOpenInTextEditor(v.node.copy(mountId = "", path = "", uriString = stagedUri.toString()))
                        else -> onOpenInInspector(stagedUri)
                    }
                }
            },
            onRollbackVersion = viewModel::rollbackNextcloudVersion
        )
    }

    inspectThumbsDbFile?.let { dbFile ->
        if (mirroredThumbDbStore != null) {
            ThumbsDbInspectorSheet(
                dbFile = dbFile, mirroredThumbDbStore = mirroredThumbDbStore, liveProgress = activeTabLiveThumbProgress,
                onStopProgress = { state.activeTab?.let { viewModel.stopThumbnailGeneration(it.tabId) } },
                onOpenSourceFolder = { src -> state.activeTab?.let { viewModel.navigateTo(it.tabId, src.mountId, src.folderPath, true) } },
                onDatabaseChanged = { _ -> state.activeTab?.let { viewModel.refreshTab(it.tabId, forceNetwork = false) } },
                onDismiss = onDismissInspectThumbsDb, thumbsDbOrphanPruner = thumbsDbOrphanPruner, onOpenEditsConversionsQueue = onOpenEditsConversionsQueue
            )
        }
    }
    if (showThumbsDbManager && mirroredThumbDbStore != null) {
        val activeMount = state.activeTab?.let { t -> state.mounts.firstOrNull { it.mountId == t.mountId } }
        val pregenRoot = currentFolderRecursiveRoot(state.activeTab, activeMount)
        ThumbnailDatabasesOverviewSheet(
            mirroredThumbDbStore = mirroredThumbDbStore, thumbnailsRootPath = state.settings.thumbnailsRootFolderPath,
            showThumbnails = state.settings.explorerShowThumbnails, onSetShowThumbnails = viewModel::setExplorerShowThumbnails,
            onBrowseRootInExplorer = { rootPath -> state.activeTab?.let { viewModel.navigateTo(it.tabId, MountRegistry.PRIMARY_LOCAL_MOUNT_ID, rootPath, true) } },
            onRootMigrated = { newPath -> viewModel.setThumbnailsRootFolderPath(newPath) }, onDismiss = onDismissThumbsDbManager,
            onPreGenerateCurrentFolder = if (onGenerateRecursiveThumbnails != null && pregenRoot != null) { { onGenerateRecursiveThumbnails(pregenRoot) } } else null,
            thumbsDbOrphanPruner = thumbsDbOrphanPruner, onOpenEditsConversionsQueue = onOpenEditsConversionsQueue,
            generateHashesWithThumbnails = state.settings.generateHashesWithThumbnails,
            thumbHashScopeMode = state.settings.thumbHashScopeMode, thumbHashFullReadThreshold = state.settings.thumbHashFullReadThreshold,
            onSetGenerateHashesWithThumbnails = viewModel::setGenerateHashesWithThumbnails,
            onSetThumbHashScopeMode = viewModel::setThumbHashScopeMode, onSetThumbHashFullReadThreshold = viewModel::setThumbHashFullReadThreshold
        )
    }
    recursiveThumbRoots?.let { roots ->
        RecursiveThumbnailsOptionsSheet(
            roots = roots, thumbnailsRootFolderPath = state.settings.thumbnailsRootFolderPath,
            defaultIncludeHidden = state.effectiveShowHidden, isPrivacyLocked = viewModel.isPrivacyLocked(),
            onStart = { options -> onStartRecursiveThumbnails(roots, options) }, onDismiss = onDismissRecursiveThumbnails,
            defaultGenerateHashes = state.settings.generateHashesWithThumbnails,
            defaultHashScopeMode = state.settings.thumbHashScopeMode, defaultHashFullReadThreshold = state.settings.thumbHashFullReadThreshold
        )
    }
}
