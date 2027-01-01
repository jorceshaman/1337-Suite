package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import kotlinx.coroutines.launch

/**
 * Root Explorer-style two-line server listing rendered inside virtual protocol roots
 * (`smb://`, `sftp://`, `webdav://`, `cloud://`).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExplorerVirtualServerListPane(
    virtualMountId: String,
    entries: List<VirtualServerAccountEntry>,
    onOpenServer: (VirtualServerAccountEntry) -> Unit,
    onEditServer: (VirtualServerAccountEntry) -> Unit,
    onTestServer: (VirtualServerAccountEntry) -> Unit,
    onRemoveServer: (VirtualServerAccountEntry) -> Unit,
    onAddServer: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (entries.isEmpty()) {
        val emptyRes = when (virtualMountId) {
            VirtualProtocolRoots.VIRTUAL_SMB -> R.string.explorer_virtual_root_smb_empty
            VirtualProtocolRoots.VIRTUAL_SFTP -> R.string.explorer_virtual_root_sftp_empty
            VirtualProtocolRoots.VIRTUAL_WEBDAV -> R.string.explorer_virtual_root_webdav_empty
            else -> R.string.explorer_virtual_root_cloud_empty
        }
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Dns,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = stringResource(emptyRes),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onAddServer,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.explorer_virtual_root_add_server))
                }
            }
        }
        return
    }

    val guestText = stringResource(R.string.explorer_virtual_server_guest)
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val lanGate = com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate()
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 88.dp)
    ) {
        items(items = entries, key = { it.key }) { entry ->
            var menuExpanded by remember(entry.key) { mutableStateOf(false) }
            val userPart = entry.userLabel.ifBlank {
                if (entry.config.allowKeylessLocalAuth && !entry.serviceId.isOAuthConsumerCloud) guestText else ""
            }
            val subtitle = listOfNotNull(
                entry.hostLabel.takeIf { it.isNotBlank() },
                userPart.takeIf { it.isNotBlank() }
            ).joinToString("  ")

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .combinedClickable(
                        onClick = { onOpenServer(entry) },
                        onLongClick = { menuExpanded = true }
                    )
                    .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = iconForService(entry.serviceId),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank()) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.explorer_pane_actions_for_cd, entry.displayName)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.explorer_virtual_server_edit)) },
                            onClick = {
                                menuExpanded = false
                                onEditServer(entry)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.explorer_virtual_server_test)) },
                            onClick = {
                                menuExpanded = false
                                onTestServer(entry)
                            }
                        )
                        if (entry.config.hasWolMacAddress) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.wol_action_wake_server)) },
                                onClick = {
                                    menuExpanded = false
                                    lanGate.runOrRequest {
                                        scope.launch(kotlinx.coroutines.Dispatchers.Main) {
                                            val res = com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine.sendMagicPacket(
                                                macAddress = entry.config.wolMacAddress,
                                                broadcastAddress = entry.config.wolBroadcastAddress,
                                                tier1LocalUrl = entry.config.tier1LocalUrl
                                            )
                                            val msg = res.fold(
                                                onSuccess = { out -> resources.getString(R.string.wol_status_packet_sent, out.macNormalized, out.broadcastAddress) },
                                                onFailure = { err -> resources.getString(R.string.wol_error_send_failed, err.message.orEmpty()) }
                                            )
                                            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.explorer_virtual_server_remove)) },
                            onClick = {
                                menuExpanded = false
                                onRemoveServer(entry)
                            }
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

/**
 * Fallback card shown when an SMB host's ACLs restrict `IPC$` share enumeration,
 * letting the user type the exact share name in one tap.
 */
@Composable
fun SmbRestrictedShareCard(
    onEnterShareName: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showPrompt by remember { mutableStateOf(false) }
    var shareDraft by remember { mutableStateOf("") }

    if (showPrompt) {
        AlertDialog(
            onDismissRequest = { showPrompt = false },
            title = { Text(stringResource(R.string.explorer_smb_enter_share_title)) },
            text = {
                OutlinedTextField(
                    value = shareDraft,
                    onValueChange = { shareDraft = it },
                    placeholder = { Text(stringResource(R.string.explorer_smb_enter_share_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = shareDraft.trim().trim('/', '\\')
                        if (cleaned.isNotEmpty()) {
                            showPrompt = false
                            onEnterShareName(cleaned)
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showPrompt = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.onboarding_btn_cancel))
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(32.dp)
                )
                Text(
                    text = stringResource(R.string.explorer_smb_ipc_restricted_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Button(
                    onClick = { showPrompt = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.explorer_smb_enter_share_btn))
                }
            }
        }
    }
}

private fun iconForService(serviceId: RemoteServiceId): ImageVector = when (serviceId) {
    RemoteServiceId.SMB -> Icons.Rounded.FolderShared
    RemoteServiceId.SFTP -> Icons.Rounded.VpnKey
    RemoteServiceId.FTPS -> Icons.Rounded.Storage
    RemoteServiceId.WEBDAV -> Icons.Rounded.Language
    RemoteServiceId.NEXTCLOUD -> Icons.Rounded.Cloud
    RemoteServiceId.GOOGLE_DRIVE,
    RemoteServiceId.DROPBOX,
    RemoteServiceId.ONEDRIVE,
    RemoteServiceId.BOX,
    RemoteServiceId.S3 -> Icons.Rounded.Cloud
    else -> Icons.Rounded.Lan
}
