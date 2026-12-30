package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.lan.formatLanServerBadge
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch

data class IncludeNetworkFolderDraft(
    val existingFolderId: String?,
    val mountId: String,
    val remotePath: String,
    val serverId: String,
    val protocolLabel: String,
    val serverDisplayName: String,
    val initialDisplayName: String,
    val includeSubfolders: Boolean = true,
    val tieToHiddenToggle: Boolean = true
)

data class IncludeNetworkFolderSubmission(
    val displayName: String,
    val includeSubfolders: Boolean,
    val tieToHiddenToggle: Boolean,
    val preGenerateThumbnails: Boolean
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun IncludeNetworkFolderInGallerySheet(
    draft: IncludeNetworkFolderDraft,
    onSave: (IncludeNetworkFolderSubmission) -> Unit,
    onRemove: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val isEditing = !draft.existingFolderId.isNullOrBlank()
    var displayName by remember(draft) { mutableStateOf(draft.initialDisplayName) }
    var includeSubfolders by remember(draft) { mutableStateOf(draft.includeSubfolders) }
    var tieToHiddenToggle by remember(draft) { mutableStateOf(draft.tieToHiddenToggle) }
    var preGenerateThumbnails by remember(draft) { mutableStateOf(!isEditing) }
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val serverBadge = remember(draft.protocolLabel, draft.serverDisplayName) {
        formatLanServerBadge(draft.protocolLabel, draft.serverDisplayName)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(
                        if (isEditing) R.string.lan_gallery_sheet_edit_title
                        else R.string.lan_gallery_sheet_add_title
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadgeChip(
                    text = serverBadge,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Lan,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 2.dp)
                        )
                    }
                )
            }

            Text(
                text = draft.remotePath,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text(stringResource(R.string.lan_gallery_sheet_display_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { includeSubfolders = !includeSubfolders }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_include_subfolders_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_include_subfolders_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = includeSubfolders,
                    onCheckedChange = { includeSubfolders = it }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { tieToHiddenToggle = !tieToHiddenToggle }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_tie_hidden_title),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_tie_hidden_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = tieToHiddenToggle,
                    onCheckedChange = { tieToHiddenToggle = it }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { preGenerateThumbnails = !preGenerateThumbnails }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(
                    checked = preGenerateThumbnails,
                    onCheckedChange = { preGenerateThumbnails = it }
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_pregen_thumbs_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_pregen_thumbs_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = {
                    onSave(
                        IncludeNetworkFolderSubmission(
                            displayName = displayName.trim().ifBlank { draft.initialDisplayName },
                            includeSubfolders = includeSubfolders,
                            tieToHiddenToggle = tieToHiddenToggle,
                            preGenerateThumbnails = preGenerateThumbnails
                        )
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (isEditing) R.string.lan_gallery_sheet_save_update_btn
                        else R.string.lan_gallery_sheet_save_add_btn
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isEditing && onRemove != null) {
                OutlinedButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_remove_btn),
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

internal fun buildIncludeNetworkFolderDraft(
    mount: com.danielsapps.suite1337.core.explorer.fs.ExplorerMount,
    remotePath: String,
    fallbackName: String,
    existing: com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity?,
    serverEntryLabel: String?
): IncludeNetworkFolderDraft {
    val normPath = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(remotePath)
    val protoLabel = com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner.protocolLabelFor(mount.providerType)
    val rawServerName = serverEntryLabel?.takeIf { it.isNotBlank() } ?: mount.displayName.ifBlank { protoLabel }
    val serverName = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(rawServerName)
        .ifBlank { protoLabel }
    return IncludeNetworkFolderDraft(
        existingFolderId = existing?.folderId,
        mountId = mount.mountId,
        remotePath = normPath,
        serverId = existing?.serverId?.let {
            com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(it)
        }?.ifBlank { mount.mountId } ?: mount.mountId,
        protocolLabel = existing?.protocolLabel ?: protoLabel,
        serverDisplayName = existing?.serverDisplayName?.let {
            com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(it)
        }?.ifBlank { serverName } ?: serverName,
        initialDisplayName = existing?.customDisplayName?.ifBlank { fallbackName }
            ?: com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner.defaultDisplayNameFor(normPath, serverName),
        includeSubfolders = existing?.includeSubfolders ?: true,
        tieToHiddenToggle = existing?.tieToHiddenToggle ?: true
    )
}

@Composable
internal fun IncludeNetworkFolderSheetHost(
    draft: IncludeNetworkFolderDraft?,
    repo: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository?,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    onDismiss: () -> Unit,
    onStatusMessage: (com.danielsapps.suite1337.core.ui.UiText) -> Unit
) {
    if (draft == null || repo == null) return
    IncludeNetworkFolderInGallerySheet(
        draft = draft,
        onSave = { sub ->
            onDismiss()
            val isEdit = !draft.existingFolderId.isNullOrBlank()
            coroutineScope.launch {
                val saved = repo.includeOrUpdateFolder(
                    draft.mountId, draft.remotePath, draft.serverId, draft.protocolLabel, draft.serverDisplayName,
                    sub.displayName, sub.includeSubfolders, sub.tieToHiddenToggle, sub.preGenerateThumbnails, draft.existingFolderId
                )
                val res = if (isEdit) R.string.lan_gallery_snackbar_updated else R.string.lan_gallery_snackbar_added
                onStatusMessage(com.danielsapps.suite1337.core.ui.UiText.StringResource(res, saved.customDisplayName))
            }
        },
        onRemove = draft.existingFolderId?.takeIf { it.isNotBlank() }?.let { idToRemove ->
            {
                val label = draft.initialDisplayName
                onDismiss()
                coroutineScope.launch {
                    repo.removeFolder(idToRemove)
                    onStatusMessage(com.danielsapps.suite1337.core.ui.UiText.StringResource(R.string.lan_gallery_snackbar_removed, label))
                }
            }
        },
        onDismiss = onDismiss
    )
}
