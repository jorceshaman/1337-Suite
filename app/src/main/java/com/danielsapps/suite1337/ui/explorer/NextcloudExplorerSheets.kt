package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudActivityItem
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudShare
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudSharePermissionBitmask
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudShareType
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudSharee
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudTrashItem
import java.text.DateFormat
import java.util.Date

data class NextcloudShareSheetState(
    val node: ExplorerNode? = null,
    val initialTab: Int = 0,
    val isLoading: Boolean = false,
    val shares: List<NextcloudShare> = emptyList(),
    val sharees: List<NextcloudSharee> = emptyList(),
    val activities: List<NextcloudActivityItem> = emptyList(),
    val isSearchingSharees: Boolean = false
)

data class NextcloudTrashSheetState(
    val isLoading: Boolean = false,
    val items: List<NextcloudTrashItem> = emptyList()
)

data class NextcloudVersionsSheetState(
    val node: ExplorerNode,
    val isLoading: Boolean = false,
    val versions: List<NextcloudFileVersion> = emptyList()
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NextcloudShareAndActivitySheet(
    state: NextcloudShareSheetState,
    onDismiss: () -> Unit,
    onCreatePublicLink: (
        password: String?,
        expireDate: String?,
        hideDownload: Boolean,
        permissions: Int
    ) -> Unit,
    onSearchSharees: (query: String) -> Unit,
    onCreateRecipientShare: (shareType: NextcloudShareType, shareWith: String, permissions: Int) -> Unit,
    onDeleteShare: (shareId: String) -> Unit,
    onLinkCopied: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var selectedTab by remember(state.initialTab) { mutableIntStateOf(state.initialTab.coerceIn(0, 1)) }
    var qrUrlToShow by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = state.node?.name?.let { "${stringResource(R.string.nextcloud_share_title)} — $it" }
                    ?: stringResource(R.string.nextcloud_menu_activity),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (state.node != null) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(stringResource(R.string.nextcloud_share_tab_shares)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.nextcloud_share_tab_activity)) }
                    )
                }
            }

            if (state.isLoading) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }

            if (selectedTab == 0 && state.node != null) {
                val isFolder = state.node.isDirectory
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Active Shares
                    Text(
                        text = if (state.shares.isEmpty()) {
                            stringResource(R.string.nextcloud_share_existing_title)
                        } else {
                            pluralStringResource(R.plurals.nextcloud_share_count, state.shares.size, state.shares.size)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (state.shares.isEmpty() && !state.isLoading) {
                        Text(
                            text = stringResource(R.string.nextcloud_share_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.shares.forEach { share ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = shareTypeLabel(share.shareType) +
                                                if (share.shareWithDisplayName.isNotBlank()) " • ${share.shareWithDisplayName}"
                                                else if (share.shareWith.isNotBlank()) " • ${share.shareWith}"
                                                else "",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        IconButton(onClick = { onDeleteShare(share.id) }) {
                                            Icon(
                                                Icons.Rounded.DeleteOutline,
                                                contentDescription = stringResource(R.string.nextcloud_share_btn_delete),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (share.isFileDrop) {
                                            StatusBadgeChip(text = stringResource(R.string.nextcloud_share_file_drop_label))
                                        }
                                        if (share.passwordProtected) {
                                            StatusBadgeChip(text = stringResource(R.string.nextcloud_share_password_protected))
                                        }
                                        if (share.expiration.isNotBlank()) {
                                            StatusBadgeChip(text = stringResource(R.string.nextcloud_share_expires_on, share.expiration.take(10)))
                                        }
                                        if (share.hideDownload) {
                                            StatusBadgeChip(text = stringResource(R.string.nextcloud_share_download_hidden))
                                        }
                                    }
                                    if (share.url.isNotBlank()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = {
                                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                                    cm?.setPrimaryClip(ClipData.newPlainText(resources.getString(R.string.nc_share_clipboard_label), share.url))
                                                    onLinkCopied()
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(R.string.nextcloud_share_btn_copy_link))
                                            }
                                            OutlinedButton(
                                                onClick = { qrUrlToShow = share.url },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(R.string.nextcloud_share_btn_qr))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    // Create Public Link (shareType = 3)
                    var linkPassword by remember { mutableStateOf("") }
                    var linkExpiry by remember { mutableStateOf("") }
                    var hideDownload by remember { mutableStateOf(false) }
                    var fileDropOnly by remember { mutableStateOf(false) }
                    var linkPerms by remember { mutableIntStateOf(NextcloudSharePermissionBitmask.READ) }

                    Text(
                        text = stringResource(R.string.nextcloud_share_create_link_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (isFolder) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = stringResource(R.string.nextcloud_share_file_drop_label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(R.string.nextcloud_share_file_drop_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(
                                checked = fileDropOnly,
                                onCheckedChange = { checked ->
                                    fileDropOnly = checked
                                    linkPerms = if (checked) {
                                        NextcloudSharePermissionBitmask.FILE_DROP_UPLOAD_ONLY
                                    } else {
                                        NextcloudSharePermissionBitmask.READ
                                    }
                                }
                            )
                        }
                    }
                    if (!fileDropOnly) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val permDefs = buildList {
                                add(NextcloudSharePermissionBitmask.READ to R.string.nextcloud_share_perm_read)
                                add(NextcloudSharePermissionBitmask.UPDATE to R.string.nextcloud_share_perm_update)
                                if (isFolder) {
                                    add(NextcloudSharePermissionBitmask.CREATE to R.string.nextcloud_share_perm_create)
                                    add(NextcloudSharePermissionBitmask.DELETE to R.string.nextcloud_share_perm_delete)
                                }
                            }
                            permDefs.forEach { (flag, labelRes) ->
                                val active = NextcloudSharePermissionBitmask.has(linkPerms, flag)
                                FilterChip(
                                    selected = active,
                                    onClick = {
                                        linkPerms = NextcloudSharePermissionBitmask.toggle(linkPerms, flag, !active)
                                    },
                                    label = { Text(stringResource(labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = linkPassword,
                        onValueChange = { linkPassword = it },
                        label = { Text(stringResource(R.string.nextcloud_share_password_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = linkExpiry,
                        onValueChange = { linkExpiry = it },
                        label = { Text(stringResource(R.string.nextcloud_share_expiry_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.nextcloud_share_hide_download),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        SuiteSwitch(checked = hideDownload, onCheckedChange = { hideDownload = it })
                    }
                    Button(
                        onClick = {
                            val effectivePerms = if (fileDropOnly) {
                                NextcloudSharePermissionBitmask.FILE_DROP_UPLOAD_ONLY
                            } else {
                                linkPerms.takeIf { it > 0 } ?: NextcloudSharePermissionBitmask.READ
                            }
                            onCreatePublicLink(
                                linkPassword.trim().takeIf { it.isNotEmpty() },
                                linkExpiry.trim().takeIf { it.isNotEmpty() },
                                hideDownload,
                                effectivePerms
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.nextcloud_share_btn_create_link))
                    }

                    HorizontalDivider()

                    // Share with User / Group / Circle / Email / Federated / Talk
                    var recipientType by remember { mutableStateOf(NextcloudShareType.USER) }
                    var recipientInput by remember { mutableStateOf("") }
                    var recipientPerms by remember { mutableIntStateOf(NextcloudSharePermissionBitmask.READ) }

                    Text(
                        text = stringResource(R.string.nextcloud_share_create_recipient_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            NextcloudShareType.USER,
                            NextcloudShareType.GROUP,
                            NextcloudShareType.CIRCLE,
                            NextcloudShareType.EMAIL,
                            NextcloudShareType.FEDERATED,
                            NextcloudShareType.TALK
                        ).forEach { t ->
                            FilterChip(
                                selected = recipientType == t,
                                onClick = { recipientType = t },
                                label = { Text(shareTypeLabel(t)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = recipientInput,
                        onValueChange = { recipientInput = it },
                        label = { Text(stringResource(R.string.nextcloud_share_recipient_direct)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSearchSharees(recipientInput) },
                            enabled = recipientInput.isNotBlank() && !state.isSearchingSharees,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.nextcloud_share_btn_search))
                        }
                        Button(
                            onClick = {
                                onCreateRecipientShare(recipientType, recipientInput.trim(), recipientPerms)
                                recipientInput = ""
                            },
                            enabled = recipientInput.isNotBlank(),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.nextcloud_share_btn_share))
                        }
                    }
                    if (state.sharees.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            state.sharees.take(12).forEach { sharee ->
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        recipientType = sharee.shareType
                                        recipientInput = sharee.shareWith
                                    },
                                    label = {
                                        Text(
                                            "${sharee.label} (${shareTypeLabel(sharee.shareType)})",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            NextcloudSharePermissionBitmask.READ to R.string.nextcloud_share_perm_read,
                            NextcloudSharePermissionBitmask.UPDATE to R.string.nextcloud_share_perm_update,
                            NextcloudSharePermissionBitmask.CREATE to R.string.nextcloud_share_perm_create,
                            NextcloudSharePermissionBitmask.DELETE to R.string.nextcloud_share_perm_delete,
                            NextcloudSharePermissionBitmask.SHARE to R.string.nextcloud_share_perm_share
                        ).forEach { (flag, labelRes) ->
                            val active = NextcloudSharePermissionBitmask.has(recipientPerms, flag)
                            FilterChip(
                                selected = active,
                                onClick = {
                                    recipientPerms = NextcloudSharePermissionBitmask.toggle(recipientPerms, flag, !active)
                                },
                                label = { Text(stringResource(labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            } else {
                // Activity History Tab
                if (state.activities.isEmpty() && !state.isLoading) {
                    Text(
                        text = stringResource(R.string.nextcloud_activity_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(state.activities, key = { it.activityId }) { item ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = item.subject.ifBlank { item.message },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (item.datetimeIso.isNotBlank()) {
                                        Text(
                                            text = item.datetimeIso,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    qrUrlToShow?.let { url ->
        NextcloudQrDialog(url = url, onDismiss = { qrUrlToShow = null })
    }
}

@Composable
private fun NextcloudQrDialog(url: String, onDismiss: () -> Unit) {
    val qrBitmap = remember(url) {
        runCatching {
            val (size, pixels) = ColorPaletteAndQrEngine.encodeQrMatrix(url, sizePx = 512)
            Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
    DisposableEffect(qrBitmap) {
        onDispose {
            if (qrBitmap != null && !qrBitmap.isRecycled) {
                qrBitmap.recycle()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nextcloud_qr_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.nextcloud_qr_cd),
                        modifier = Modifier.size(240.dp)
                    )
                }
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.nextcloud_qr_close))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NextcloudTrashbinSheet(
    state: NextcloudTrashSheetState,
    onDismiss: () -> Unit,
    onRestore: (NextcloudTrashItem) -> Unit,
    onDeleteForever: (NextcloudTrashItem) -> Unit,
    onEmptyTrashbin: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var showEmptyConfirm by remember { mutableStateOf(false) }
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.nextcloud_trash_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (state.items.isNotEmpty()) {
                    TextButton(
                        onClick = { showEmptyConfirm = true },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.nextcloud_trash_empty_all), color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            if (state.isLoading) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else if (state.items.isEmpty()) {
                Text(
                    text = stringResource(R.string.nextcloud_trash_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.items, key = { it.trashFileName }) { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = item.originalFileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(R.string.nextcloud_trash_original_path, item.originalLocation),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val dateStr = if (item.deletionEpochSec > 0L) dateFmt.format(Date(item.deletionEpochSec * 1000L)) else ""
                                Text(
                                    text = listOfNotNull(
                                        Formatter.formatShortFileSize(context, item.sizeBytes),
                                        dateStr.takeIf { it.isNotBlank() }
                                    ).joinToString(" • "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { onRestore(item) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.nextcloud_trash_restore))
                                    }
                                    TextButton(
                                        onClick = { onDeleteForever(item) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.nextcloud_trash_delete_perm), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEmptyConfirm) {
        AlertDialog(
            onDismissRequest = { showEmptyConfirm = false },
            title = { Text(stringResource(R.string.nextcloud_trash_empty_confirm_title)) },
            text = { Text(stringResource(R.string.nextcloud_trash_empty_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showEmptyConfirm = false
                        onEmptyTrashbin()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.nextcloud_trash_empty_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyConfirm = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NextcloudVersionsSheet(
    state: NextcloudVersionsSheetState,
    onDismiss: () -> Unit,
    onPreviewVersion: (NextcloudFileVersion) -> Unit,
    onRollbackVersion: (NextcloudFileVersion) -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.nextcloud_versions_title, state.node.name),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (state.isLoading) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            } else if (state.versions.isEmpty()) {
                Text(
                    text = stringResource(R.string.nextcloud_versions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.versions, key = { it.versionId }) { ver ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val dateStr = if (ver.lastModifiedMs > 0L) dateFmt.format(Date(ver.lastModifiedMs)) else ver.versionId
                                Text(
                                    text = stringResource(
                                        R.string.nextcloud_versions_preview_meta,
                                        dateStr,
                                        Formatter.formatShortFileSize(context, ver.sizeBytes)
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { onPreviewVersion(ver) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.nextcloud_versions_preview))
                                    }
                                    Button(
                                        onClick = { onRollbackVersion(ver) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.nextcloud_versions_rollback))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun shareTypeLabel(shareType: NextcloudShareType): String = when (shareType) {
    NextcloudShareType.USER -> stringResource(R.string.nextcloud_share_type_user)
    NextcloudShareType.GROUP -> stringResource(R.string.nextcloud_share_type_group)
    NextcloudShareType.CIRCLE -> stringResource(R.string.nextcloud_share_type_circle)
    NextcloudShareType.EMAIL -> stringResource(R.string.nextcloud_share_type_email)
    NextcloudShareType.FEDERATED -> stringResource(R.string.nextcloud_share_type_federated)
    NextcloudShareType.TALK -> stringResource(R.string.nextcloud_share_type_talk)
    NextcloudShareType.PUBLIC_LINK -> stringResource(R.string.nextcloud_share_type_link)
}
