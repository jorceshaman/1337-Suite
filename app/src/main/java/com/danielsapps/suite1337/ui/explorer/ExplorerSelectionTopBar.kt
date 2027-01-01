package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget
import com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot
import com.danielsapps.suite1337.ui.studio.photo.stack.LocalBatchApplyLookLauncher

@Composable
internal fun ContextualSelectionTopBar(
    selectedNodes: List<ExplorerNode>,
    isReadOnly: Boolean,
    activeMount: ExplorerMount?,
    showArchive: Boolean,
    showBatchRename: Boolean,
    contentColor: Color,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onMoveTo: (() -> Unit)? = null,
    onCopyTo: (() -> Unit)? = null,
    onDelete: () -> Unit,
    onInstallApk: ((ExplorerNode) -> Unit)?,
    onArchive: () -> Unit,
    onConvert: (() -> Unit)?,
    onRenameOrBatchRename: () -> Unit,
    onPermissions: ((ExplorerNode) -> Unit)?,
    onProperties: ((ExplorerNode) -> Unit)?,
    onShare: ((List<ExplorerNode>) -> Unit)?,
    onCompareTwo: ((ExplorerNode, ExplorerNode) -> Unit)?,
    onCompareFoldersOrArchives: ((ExplorerNode, ExplorerNode) -> Unit)? = null,
    onMoreSingle: ((ExplorerNode) -> Unit)?,
    onGenerateRecursiveThumbnails: ((List<ExplorerNode>) -> Unit)? = null,
    onOpenInNewTabSingle: ((ExplorerNode) -> Unit)? = null,
    onEncryptSelection: ((List<ExplorerNode>) -> Unit)? = null,
    onDecryptSelection: ((List<ExplorerNode>) -> Unit)? = null
) {
    var showSelectionMenu by remember { mutableStateOf(false) }
    val single = selectedNodes.singleOrNull()
    val canPosix = single != null && (
        single.providerType == ExplorerProviderType.LOCAL_DIRECT ||
            single.providerType == ExplorerProviderType.SHIZUKU ||
            single.providerType == ExplorerProviderType.ROOT ||
            single.providerType == ExplorerProviderType.SFTP
        )
    val settings = LocalAppSettingsSnapshot.current
    val batchLookLauncher = LocalBatchApplyLookLauncher.current
    val selectedPhotos = remember(selectedNodes) {
        selectedNodes.filter { !it.isDirectory && MediaFormatRegistry.resolve(extension = it.extension, mimeType = it.mimeType)?.isImage == true }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .heightIn(min = 52.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClearSelection, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.explorer_scr_clear_selection_cd), tint = contentColor)
        }
        Text(
            text = pluralStringResource(R.plurals.explorer_scr_selected_count, selectedNodes.size, selectedNodes.size),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onCopy, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.explorer_scr_copy_selected_cd), tint = contentColor)
        }
        if (!isReadOnly) {
            IconButton(onClick = onCut, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.ContentCut, contentDescription = stringResource(R.string.explorer_scr_cut_selected_cd), tint = contentColor)
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.explorer_scr_delete_selected_cd), tint = contentColor)
            }
        }
        IconButton(onClick = onSelectAll, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.explorer_scr_select_all_cd), tint = contentColor)
        }
        Box {
            IconButton(onClick = { showSelectionMenu = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.explorer_scr_more_options_cd), tint = contentColor)
            }
            DropdownMenu(expanded = showSelectionMenu, onDismissRequest = { showSelectionMenu = false }) {
                if (!isReadOnly && onMoveTo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_action_move_to)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onMoveTo() }
                    )
                }
                if (onCopyTo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_action_copy_to)) },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onCopyTo() }
                    )
                }
                if (selectedPhotos.isNotEmpty() && batchLookLauncher != null &&
                    settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.pstack_batch_look_action)) },
                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                        onClick = {
                            showSelectionMenu = false
                            val targets = selectedPhotos.map { n ->
                                BatchLookTarget(n.uriString, n.name, n.extension, n.mimeType, n.sizeBytes)
                            }
                            onClearSelection()
                            batchLookLauncher(targets)
                        }
                    )
                }
                if (single != null && single.isAndroidInstallablePackage && onInstallApk != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_install_apk)) },
                        leadingIcon = { Icon(Icons.Rounded.Android, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onInstallApk(single) }
                    )
                }
                if (showArchive && (!isReadOnly || activeMount?.providerType == ExplorerProviderType.ARCHIVE)) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (activeMount?.providerType == ExplorerProviderType.ARCHIVE) {
                                        R.string.explorer_scr_extract_selected_cd
                                    } else R.string.explorer_new_archive
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.FolderZip, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onArchive() }
                    )
                }
                if (onConvert != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onConvert() }
                    )
                }
                if (!isReadOnly && (selectedNodes.size == 1 || showBatchRename)) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (selectedNodes.size == 1) R.string.explorer_dlg_rename
                                    else R.string.explorer_scr_batch_rename_cd
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onRenameOrBatchRename() }
                    )
                }
                if (selectedNodes.size == 2 && selectedNodes.all { !it.isDirectory } && onCompareTwo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.diff_menu_compare_two_files)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CompareArrows, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onCompareTwo(selectedNodes[1], selectedNodes[0]) }
                    )
                }
                if (selectedNodes.size == 2 && onCompareFoldersOrArchives != null && selectedNodes.all {
                        it.isDirectory || com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector.detectFormat(it.name) != null
                    }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.diff_menu_compare_two_items)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.CompareArrows, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onCompareFoldersOrArchives(selectedNodes[0], selectedNodes[1]) }
                    )
                }
                if (single != null && canPosix && onPermissions != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_dlg_permissions)) },
                        leadingIcon = { Icon(Icons.Rounded.Security, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onPermissions(single) }
                    )
                }
                if (single != null && onProperties != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_install_prop_menu)) },
                        leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onProperties(single) }
                    )
                }
                if (onShare != null && selectedNodes.isNotEmpty() && selectedNodes.all { !it.isDirectory }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_share)) },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onShare(selectedNodes) }
                    )
                }
                if (onGenerateRecursiveThumbnails != null) {
                    val dirs = selectedNodes.filter { it.isDirectory && it.name != ".." }
                    if (dirs.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.recursive_thumbs_action_subfolders)) },
                            leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null) },
                            onClick = { showSelectionMenu = false; onGenerateRecursiveThumbnails(dirs) }
                        )
                    }
                }
                if (single != null && single.isDirectory && single.name != ".." && onOpenInNewTabSingle != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_dlg_open_new_tab)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onOpenInNewTabSingle(single) }
                    )
                }
                if (single != null && onMoreSingle != null) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_menu_more_actions)) },
                        onClick = { showSelectionMenu = false; onMoreSingle(single) }
                    )
                }
                val fileTargets = selectedNodes.filter { !it.isDirectory }
                if (fileTargets.isNotEmpty() && onEncryptSelection != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.filecrypto_action_encrypt)) },
                        leadingIcon = { Icon(Icons.Rounded.Security, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onClearSelection(); onEncryptSelection(fileTargets) }
                    )
                }
                if (fileTargets.isNotEmpty() && fileTargets.all {
                        com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isEncryptedFileName(it.name)
                    } && onDecryptSelection != null
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.filecrypto_action_decrypt)) },
                        leadingIcon = { Icon(Icons.Rounded.Security, contentDescription = null) },
                        onClick = { showSelectionMenu = false; onClearSelection(); onDecryptSelection(fileTargets) }
                    )
                }
            }
        }
    }
}
