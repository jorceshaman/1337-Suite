package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.privileged.PosixFileDetails
import com.danielsapps.suite1337.core.explorer.privileged.PosixMode
import com.danielsapps.suite1337.core.ui.UiText

data class ExplorerPosixDialogState(
    val node: ExplorerNode,
    val isLoading: Boolean = true,
    val details: PosixFileDetails? = null,
    val isApplying: Boolean = false,
    val errorMessage: UiText? = null
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExplorerPosixPermissionsDialog(
    state: ExplorerPosixDialogState,
    onApplyPermissions: (mode: PosixMode, recursive: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val details = state.details
    var mode by remember(details) {
        mutableStateOf(details?.mode ?: PosixMode.fromOctalInt(0b110_100_100))
    }
    var octalText by remember(details) {
        mutableStateOf(details?.mode?.toOctalString() ?: "0644")
    }
    var octalErrorRes by remember(details) { mutableStateOf<Int?>(null) }
    var recursive by remember(state.node.path) { mutableStateOf(false) }

    LaunchedEffect(details) {
        if (details != null) {
            mode = details.mode
            octalText = details.mode.toOctalString()
            octalErrorRes = null
        }
    }

    fun updateMode(updated: PosixMode) {
        mode = updated
        octalText = updated.toOctalString()
        octalErrorRes = null
    }

    val isPartitionReadOnly = details?.isReadOnlyPartition == true
    val canApply = details != null && !state.isLoading && !state.isApplying && !isPartitionReadOnly && octalErrorRes == null

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Security, contentDescription = null) },
        title = { Text(stringResource(R.string.posix_dlg_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = state.node.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = state.node.path,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (state.isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(
                            stringResource(R.string.posix_dlg_loading),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                state.errorMessage?.let { err ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Text(
                            text = err.asString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                if (details != null) {
                    if (details.isReadOnlyPartition) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = details.readOnlyReasonUiText?.asString()
                                        ?: details.readOnlyReason
                                        ?: stringResource(R.string.posix_ro_default_warning),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            PosixMetaRow(
                                stringResource(R.string.posix_meta_owner),
                                stringResource(R.string.posix_meta_owner_val, details.ownerName, details.uid)
                            )
                            PosixMetaRow(
                                stringResource(R.string.posix_meta_group),
                                stringResource(R.string.posix_meta_group_val, details.groupName, details.gid)
                            )
                            details.selinuxContext?.let { ctx ->
                                PosixMetaRow(stringResource(R.string.posix_meta_selinux), ctx)
                            }
                            details.symlinkTarget?.let { target ->
                                PosixMetaRow(stringResource(R.string.posix_meta_symlink), target)
                            }
                            if (!details.mountPoint.isNullOrBlank()) {
                                val mountDisplay = if (!details.fsType.isNullOrBlank()) {
                                    stringResource(R.string.posix_meta_mount_fs, details.mountPoint, details.fsType)
                                } else {
                                    details.mountPoint
                                }
                                PosixMetaRow(stringResource(R.string.posix_meta_mount), mountDisplay)
                            }
                        }
                    }

                    HorizontalDivider()

                    // Symbolic & Octal Live Editor
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = octalText,
                            onValueChange = { raw ->
                                val filtered = raw.filter { it in '0'..'7' }.take(4)
                                octalText = filtered
                                val parsed = PosixMode.fromOctalString(filtered)
                                if (parsed.isSuccess) {
                                    mode = parsed.getOrThrow()
                                    octalErrorRes = null
                                } else {
                                    octalErrorRes = R.string.posix_octal_error
                                }
                            },
                            label = { Text(stringResource(R.string.posix_octal_label)) },
                            singleLine = true,
                            enabled = !isPartitionReadOnly && !state.isApplying,
                            isError = octalErrorRes != null,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = mode.toSymbolicString(details.kind),
                                style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                            )
                        }
                    }

                    octalErrorRes?.let { resId ->
                        Text(
                            text = stringResource(resId),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    // 3x3 Owner / Group / Others Permission Grid
                    PosixScopeRow(
                        scopeLabel = stringResource(R.string.posix_scope_owner),
                        r = mode.ownerRead,
                        w = mode.ownerWrite,
                        x = mode.ownerExecute,
                        enabled = !isPartitionReadOnly && !state.isApplying,
                        onToggleR = { updateMode(mode.copy(ownerRead = !mode.ownerRead)) },
                        onToggleW = { updateMode(mode.copy(ownerWrite = !mode.ownerWrite)) },
                        onToggleX = { updateMode(mode.copy(ownerExecute = !mode.ownerExecute)) }
                    )
                    PosixScopeRow(
                        scopeLabel = stringResource(R.string.posix_scope_group),
                        r = mode.groupRead,
                        w = mode.groupWrite,
                        x = mode.groupExecute,
                        enabled = !isPartitionReadOnly && !state.isApplying,
                        onToggleR = { updateMode(mode.copy(groupRead = !mode.groupRead)) },
                        onToggleW = { updateMode(mode.copy(groupWrite = !mode.groupWrite)) },
                        onToggleX = { updateMode(mode.copy(groupExecute = !mode.groupExecute)) }
                    )
                    PosixScopeRow(
                        scopeLabel = stringResource(R.string.posix_scope_others),
                        r = mode.otherRead,
                        w = mode.otherWrite,
                        x = mode.otherExecute,
                        enabled = !isPartitionReadOnly && !state.isApplying,
                        onToggleR = { updateMode(mode.copy(otherRead = !mode.otherRead)) },
                        onToggleW = { updateMode(mode.copy(otherWrite = !mode.otherWrite)) },
                        onToggleX = { updateMode(mode.copy(otherExecute = !mode.otherExecute)) }
                    )

                    Text(
                        stringResource(R.string.posix_special_bits),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = mode.setUid,
                            onClick = { if (!isPartitionReadOnly) updateMode(mode.copy(setUid = !mode.setUid)) },
                            enabled = !isPartitionReadOnly && !state.isApplying,
                            label = { Text(stringResource(R.string.posix_bit_setuid)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = mode.setGid,
                            onClick = { if (!isPartitionReadOnly) updateMode(mode.copy(setGid = !mode.setGid)) },
                            enabled = !isPartitionReadOnly && !state.isApplying,
                            label = { Text(stringResource(R.string.posix_bit_setgid)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = mode.sticky,
                            onClick = { if (!isPartitionReadOnly) updateMode(mode.copy(sticky = !mode.sticky)) },
                            enabled = !isPartitionReadOnly && !state.isApplying,
                            label = { Text(stringResource(R.string.posix_bit_sticky)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }

                    if (details.kind == ExplorerNodeKind.DIRECTORY && !isPartitionReadOnly) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Checkbox(
                                checked = recursive,
                                onCheckedChange = { recursive = it },
                                enabled = !state.isApplying
                            )
                            Text(
                                text = stringResource(R.string.posix_recursive_label),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (recursive) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.posix_recursive_warning),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.size(4.dp))
            }
        },
        confirmButton = {
            Button(
                onClick = { onApplyPermissions(mode, recursive) },
                enabled = canApply
            ) {
                Text(stringResource(if (state.isApplying) R.string.posix_btn_applying else R.string.posix_btn_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.posix_btn_close))
            }
        }
    )
}

@Composable
private fun PosixMetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            fontWeight = FontWeight.Medium
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PosixScopeRow(
    scopeLabel: String,
    r: Boolean,
    w: Boolean,
    x: Boolean,
    enabled: Boolean,
    onToggleR: () -> Unit,
    onToggleW: () -> Unit,
    onToggleX: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = scopeLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = r,
                onClick = onToggleR,
                enabled = enabled,
                label = { Text(stringResource(R.string.posix_bit_read)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = w,
                onClick = onToggleW,
                enabled = enabled,
                label = { Text(stringResource(R.string.posix_bit_write)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = x,
                onClick = onToggleX,
                enabled = enabled,
                label = { Text(stringResource(R.string.posix_bit_exec)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}
