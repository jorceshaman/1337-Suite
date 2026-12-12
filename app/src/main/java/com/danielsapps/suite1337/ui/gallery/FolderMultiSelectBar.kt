package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.RollupKind
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme

/**
 * Bottom action bar shown when one or more folders are multi-selected in Folders View:
 * labeled primary actions (Pin/Unpin, Hide/Exclude, Protect, Delete) plus a labeled
 * **More Actions** sheet for Set Media Tags, Convert/Compress, Auto-Tag, and Group/Ungroup.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderMultiSelectBar(
    selectedFolders: List<GalleryFolder>,
    settings: AppSettings = AppSettings(),
    onSetMediaTags: () -> Unit,
    onBatchConvertCompress: () -> Unit,
    onTogglePin: () -> Unit,
    onHideExclude: () -> Unit,
    onToggleProtect: () -> Unit,
    onDeleteFolders: () -> Unit,
    onAutoTagFolders: (() -> Unit)? = null,
    onEditCategoryAndVisibility: (() -> Unit)? = null,
    onGroupUnderParent: (() -> Unit)? = null,
    onUngroup: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val allPinned = selectedFolders.isNotEmpty() && selectedFolders.all { it.isPinned }
    val allProtected = selectedFolders.isNotEmpty() && selectedFolders.all { it.isProtected }
    var showMoreActionsSheet by remember { mutableStateOf(false) }

    Surface(
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FolderSelectActionItem(
                icon = Icons.Default.PushPin,
                label = stringResource(if (allPinned) R.string.folder_action_unpin else R.string.folder_action_pin),
                onClick = onTogglePin
            )
            FolderSelectActionItem(
                icon = Icons.Default.VisibilityOff,
                label = stringResource(R.string.folder_action_hide_exclude),
                onClick = onHideExclude
            )
            FolderSelectActionItem(
                icon = Icons.Default.Shield,
                label = stringResource(
                    if (allProtected) R.string.folder_action_unprotect else R.string.folder_action_protect
                ),
                onClick = onToggleProtect
            )
            FolderSelectActionItem(
                icon = Icons.Default.Delete,
                label = stringResource(
                    if (settings.isRecycleBinActive) {
                        R.string.gallery_action_move_to_bin_short
                    } else {
                        R.string.gallery_action_delete_short
                    }
                ),
                tint = MaterialTheme.colorScheme.error,
                onClick = onDeleteFolders
            )
            FolderSelectActionItem(
                icon = Icons.Default.MoreHoriz,
                label = stringResource(R.string.gallery_action_more_actions),
                onClick = { showMoreActionsSheet = true }
            )
        }
    }

    if (showMoreActionsSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showMoreActionsSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_action_more_actions),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                MoreActionSheetRow(
                    icon = Icons.Default.Label,
                    label = stringResource(R.string.folder_action_set_tags),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = {
                        showMoreActionsSheet = false
                        onSetMediaTags()
                    }
                )
                if (onEditCategoryAndVisibility != null) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Folder,
                        label = stringResource(R.string.folder_rules_action_label),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onEditCategoryAndVisibility()
                        }
                    )
                }
                if (onAutoTagFolders != null &&
                    (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) ||
                        settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO))
                ) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoAwesome,
                        label = stringResource(R.string.ai_autotag_action_short),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onAutoTagFolders()
                        }
                    )
                }
                val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                val folderConversionRefs = remember(selectedFolders) {
                    val refs = selectedFolders.mapNotNull { folder ->
                        if (folder.coverUri.scheme == "file" && !folder.coverUri.path.isNullOrBlank()) {
                            val dir = java.io.File(folder.coverUri.path!!).parentFile
                            if (dir != null && dir.isDirectory) {
                                com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
                                    .fromGalleryFolder(folder, resolvedFolderPath = dir.absolutePath)
                            } else null
                        } else null
                    }
                    if (refs.size == selectedFolders.size) refs else emptyList()
                }
                if (conversionLauncher != null &&
                    folderConversionRefs.isNotEmpty() &&
                    com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(
                        folderConversionRefs,
                        settings
                    )
                ) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Transform,
                        label = stringResource(R.string.conversion_action_convert_format),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            conversionLauncher(folderConversionRefs)
                        }
                    )
                }
                if (settings.isFeatureVisible(AppFeature.BATCH_IMAGE) ||
                    settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)
                ) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Compress,
                        label = stringResource(R.string.gallery_action_convert_compress),
                        onClick = {
                            showMoreActionsSheet = false
                            onBatchConvertCompress()
                        }
                    )
                }
                if (onGroupUnderParent != null) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Folder,
                        label = stringResource(R.string.gallery_group_dialog_title),
                        onClick = {
                            showMoreActionsSheet = false
                            onGroupUnderParent()
                        }
                    )
                }
                if (onUngroup != null && selectedFolders.any { it.rollupKind == RollupKind.USER_GROUP }) {
                    MoreActionSheetRow(
                        icon = Icons.Default.FolderOff,
                        label = stringResource(R.string.folder_action_ungroup),
                        onClick = {
                            showMoreActionsSheet = false
                            onUngroup()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderSelectActionItem(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun FolderMultiSelectBarPreview() {
    _1337VideoEditorTheme {
        FolderMultiSelectBar(
            selectedFolders = emptyList(),
            onSetMediaTags = {},
            onBatchConvertCompress = {},
            onTogglePin = {},
            onHideExclude = {},
            onToggleProtect = {},
            onDeleteFolders = {}
        )
    }
}
