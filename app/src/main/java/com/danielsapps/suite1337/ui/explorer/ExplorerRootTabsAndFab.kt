package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerClipboard
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * Root Explorer-style `ScrollableTabRow` coupled to `HorizontalPager`.
 * Tapping an inactive tab selects it; tapping the active tab or long-pressing any tab
 * opens the tab actions menu (Rename, Set as Default, Duplicate, Move Left/Right, Close, Close Others).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExplorerScrollableTabBar(
    tabs: List<ExplorerTabState>,
    activeTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    onRenameTab: (tabId: String, newTitle: String) -> Unit,
    onSetAsDefaultTab: () -> Unit,
    onDuplicateTab: (tabId: String) -> Unit,
    onMoveTabLeft: (tabId: String) -> Unit,
    onMoveTabRight: (tabId: String) -> Unit,
    onCloseTab: (Int) -> Unit,
    onCloseOtherTabs: (tabId: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tabs.isEmpty()) return
    val safeActive = ExplorerHeaderFormatters.clampSelectedTabIndex(activeTabIndex, tabs.size)
    var menuForTabId by remember { mutableStateOf<String?>(null) }
    var renameDialogTab by remember { mutableStateOf<ExplorerTabState?>(null) }

    renameDialogTab?.let { target ->
        var text by remember(target.tabId) { mutableStateOf(target.effectiveTitle) }
        AlertDialog(
            onDismissRequest = { renameDialogTab = null },
            title = { Text(stringResource(R.string.explorer_rename_tab_title)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(32) },
                    placeholder = { Text(stringResource(R.string.explorer_rename_tab_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameTab(target.tabId, text)
                        renameDialogTab = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renameDialogTab = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_cancel))
                }
            }
        )
    }

    Column(modifier = modifier.fillMaxWidth()) {
        ScrollableTabRow(
            selectedTabIndex = safeActive,
            edgePadding = 8.dp,
            indicator = { tabPositions ->
                if (ExplorerHeaderFormatters.canReadTabIndicatorPosition(safeActive, tabPositions.size)) {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[safeActive]),
                        height = 2.dp
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
        tabs.forEachIndexed { idx, tab ->
            val isSelected = idx == safeActive
            Box {
                Tab(
                    selected = isSelected,
                    onClick = {
                        if (isSelected) {
                            menuForTabId = tab.tabId
                        } else {
                            onSelectTab(idx)
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .combinedClickable(
                            onClick = {
                                if (isSelected) {
                                    menuForTabId = tab.tabId
                                } else {
                                    onSelectTab(idx)
                                }
                            },
                            onLongClick = { menuForTabId = tab.tabId }
                        ),
                    text = {
                        Text(
                            text = tab.effectiveTitle,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
                DropdownMenu(
                    expanded = menuForTabId == tab.tabId,
                    onDismissRequest = { menuForTabId = null }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_rename)) },
                        onClick = {
                            menuForTabId = null
                            renameDialogTab = tab
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_set_default)) },
                        onClick = {
                            menuForTabId = null
                            onSetAsDefaultTab()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_duplicate)) },
                        onClick = {
                            menuForTabId = null
                            onDuplicateTab(tab.tabId)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_move_left)) },
                        enabled = idx > 0,
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null) },
                        onClick = {
                            menuForTabId = null
                            onMoveTabLeft(tab.tabId)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_move_right)) },
                        enabled = idx < tabs.lastIndex,
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null) },
                        onClick = {
                            menuForTabId = null
                            onMoveTabRight(tab.tabId)
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_close)) },
                        enabled = tabs.size > 1,
                        onClick = {
                            menuForTabId = null
                            onCloseTab(idx)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.explorer_tab_action_close_others)) },
                        enabled = tabs.size > 1,
                        onClick = {
                            menuForTabId = null
                            onCloseOtherTabs(tab.tabId)
                        }
                    )
                }
            }
        }
    }
    }
}

/**
 * Compact persistent cross-tab clipboard paste bar docked across all tabs.
 */
@Composable
fun ExplorerCrossTabPasteBar(
    clipboard: ExplorerClipboard,
    onPasteHere: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (clipboard.isCut) Icons.Rounded.ContentCut else Icons.Rounded.ContentCopy,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = pluralStringResource(
                    if (clipboard.isCut) R.plurals.explorer_scr_clip_cut else R.plurals.explorer_scr_clip_copied,
                    clipboard.items.size,
                    clipboard.items.size
                ),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onPasteHere,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.explorer_paste_here_count, clipboard.items.size),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onCancel,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.explorer_paste_cancel))
            }
        }
    }
}

/**
 * Labeled multi-select action bar ensuring every action is readable without icon-only guesswork.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExplorerLabeledSelectionBar(
    isReadOnly: Boolean,
    showArchiveAction: Boolean,
    showRenameAction: Boolean,
    showConvertFormatAction: Boolean = false,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onRename: () -> Unit,
    onArchive: () -> Unit,
    onConvertFormat: (() -> Unit)? = null,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LabeledActionChip(Icons.Rounded.SelectAll, stringResource(R.string.explorer_scr_select_all_cd), onSelectAll)
            LabeledActionChip(Icons.Rounded.ContentCopy, stringResource(R.string.explorer_scr_copy_selected_cd), onCopy)
            if (showConvertFormatAction && onConvertFormat != null) {
                LabeledActionChip(Icons.Rounded.Transform, stringResource(R.string.conversion_action_convert_format), onConvertFormat)
            }
            if (!isReadOnly) {
                LabeledActionChip(Icons.Rounded.ContentCut, stringResource(R.string.explorer_scr_cut_selected_cd), onCut)
                if (showRenameAction) {
                    LabeledActionChip(Icons.Rounded.DriveFileRenameOutline, stringResource(R.string.explorer_dlg_rename), onRename)
                }
                if (showArchiveAction) {
                    LabeledActionChip(Icons.Rounded.FolderZip, stringResource(R.string.explorer_new_archive), onArchive)
                }
                LabeledActionChip(Icons.Rounded.Delete, stringResource(R.string.explorer_scr_delete_selected_cd), onDelete)
            }
        }
    }
}

@Composable
private fun LabeledActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Bottom-right `+` Floating Action Button + `"New…"` bottom sheet exposing contextual
 * actions (`Server / Account` on virtual roots; `New Folder` / `New File` / `New Archive`
 * inside writable directories) and `hiddenFeatureIds`-filtered New Tab openers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerNewFabAndSheet(
    activeMountId: String?,
    isActiveReadOnly: Boolean,
    settings: AppSettings,
    hasNextcloudMount: Boolean,
    onNewServerAccount: () -> Unit,
    onNewFolder: () -> Unit,
    onNewFile: () -> Unit,
    onNewArchive: () -> Unit,
    onOpenLocalTab: () -> Unit,
    onOpenExternalSafTab: () -> Unit,
    onOpenShizukuTab: () -> Unit,
    onOpenRootTab: () -> Unit,
    onOpenSmbTab: () -> Unit,
    onOpenSftpWebDavTab: () -> Unit,
    onOpenNextcloudTab: () -> Unit,
    onOpenCloudS3Tab: () -> Unit,
    onOpenCryptomatorTab: () -> Unit,
    modifier: Modifier = Modifier,
    externalShowSheet: Boolean? = null,
    onExternalShowSheetChange: ((Boolean) -> Unit)? = null
) {
    var internalShowSheet by remember { mutableStateOf(false) }
    val showSheet = externalShowSheet ?: internalShowSheet
    val setShowSheet: (Boolean) -> Unit = onExternalShowSheetChange ?: { internalShowSheet = it }

    FloatingActionButton(
        onClick = { setShowSheet(true) },
        shape = androidx.compose.foundation.shape.CircleShape,
        containerColor = RootExplorerFabBlue,
        contentColor = androidx.compose.ui.graphics.Color.White,
        modifier = modifier
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = stringResource(R.string.explorer_fab_new_cd)
        )
    }

    if (showSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        val isVirtualRoot = VirtualProtocolRoots.isVirtualMountId(activeMountId)

        ModalBottomSheet(
            onDismissRequest = { setShowSheet(false) },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.explorer_new_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Text(
                    text = stringResource(R.string.explorer_new_section_actions),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                if (isVirtualRoot) {
                    NewSheetRow(Icons.Rounded.Dns, stringResource(R.string.explorer_new_server_account)) {
                        setShowSheet(false)
                        onNewServerAccount()
                    }
                } else if (!isActiveReadOnly) {
                    NewSheetRow(Icons.Rounded.CreateNewFolder, stringResource(R.string.explorer_new_folder)) {
                        setShowSheet(false)
                        onNewFolder()
                    }
                    NewSheetRow(Icons.AutoMirrored.Rounded.NoteAdd, stringResource(R.string.explorer_new_file)) {
                        setShowSheet(false)
                        onNewFile()
                    }
                    if (settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                        NewSheetRow(Icons.Rounded.FolderZip, stringResource(R.string.explorer_new_archive)) {
                            setShowSheet(false)
                            onNewArchive()
                        }
                    }
                } else {
                    NewSheetRow(Icons.Rounded.Dns, stringResource(R.string.explorer_new_server_account)) {
                        setShowSheet(false)
                        onNewServerAccount()
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                Text(
                    text = stringResource(R.string.explorer_new_section_tabs),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                NewSheetRow(Icons.Rounded.Storage, stringResource(R.string.explorer_tab_type_local)) {
                    setShowSheet(false)
                    onOpenLocalTab()
                }
                NewSheetRow(Icons.Rounded.SdStorage, stringResource(R.string.explorer_tab_type_external)) {
                    setShowSheet(false)
                    onOpenExternalSafTab()
                }
                if (settings.explorerEnableShizuku && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    NewSheetRow(Icons.Rounded.Terminal, stringResource(R.string.explorer_tab_type_shizuku)) {
                        setShowSheet(false)
                        onOpenShizukuTab()
                    }
                }
                if (settings.explorerEnableRoot && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    NewSheetRow(Icons.Rounded.Security, stringResource(R.string.explorer_tab_type_root)) {
                        setShowSheet(false)
                        onOpenRootTab()
                    }
                }
                if (settings.isFeatureVisible(AppFeature.IMMICH_SMB_MEDIA)) {
                    NewSheetRow(Icons.Rounded.Lan, stringResource(R.string.explorer_tab_type_smb)) {
                        setShowSheet(false)
                        onOpenSmbTab()
                    }
                }
                if (settings.isFeatureVisible(AppFeature.SFTP_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.FTPS_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.WEBDAV_STORAGE)
                ) {
                    NewSheetRow(Icons.Rounded.Language, stringResource(R.string.explorer_tab_type_sftp_webdav)) {
                        setShowSheet(false)
                        onOpenSftpWebDavTab()
                    }
                }
                if (settings.isFeatureVisible(AppFeature.NEXTCLOUD_STORAGE)) {
                    NewSheetRow(Icons.Rounded.Cloud, stringResource(R.string.explorer_tab_type_nextcloud)) {
                        setShowSheet(false)
                        onOpenNextcloudTab()
                    }
                }
                if (settings.isFeatureVisible(AppFeature.GOOGLE_DRIVE_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.DROPBOX_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.ONEDRIVE_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.BOX_STORAGE) ||
                    settings.isFeatureVisible(AppFeature.S3_STORAGE)
                ) {
                    NewSheetRow(Icons.Rounded.Cloud, stringResource(R.string.explorer_tab_type_cloud)) {
                        setShowSheet(false)
                        onOpenCloudS3Tab()
                    }
                }
                if (settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)) {
                    NewSheetRow(Icons.Rounded.EnhancedEncryption, stringResource(R.string.explorer_tab_type_cryptomator)) {
                        setShowSheet(false)
                        onOpenCryptomatorTab()
                    }
                }
            }
        }
    }
}

@Composable
private fun NewSheetRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
