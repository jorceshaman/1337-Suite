package com.danielsapps.suite1337.ui.system.appmanager

import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.appbackup.BackedUpApkVersion
import com.danielsapps.suite1337.core.system.appbackup.BackedUpAppGroup
import com.danielsapps.suite1337.core.system.appbackup.BackupCatalogStatus
import com.danielsapps.suite1337.core.system.appbackup.VersionComparisonStatus
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupsRestoreTabContent(
    state: AppManagerUiState,
    onScan: () -> Unit,
    onBackUpIncremental: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleSelectKey: (String) -> Unit,
    onClearSelection: () -> Unit,
    onBatchRestoreSelected: () -> Unit,
    onSkipBatchCurrent: () -> Unit,
    onCancelBatch: () -> Unit,
    onInspectVersion: (BackedUpApkVersion) -> Unit,
    onInstallOrRollback: (BackedUpApkVersion) -> Unit,
    onShareVersion: (BackedUpApkVersion) -> Unit,
    onDeleteVersion: (BackedUpApkVersion) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = state.settings.apkBackupFolderLabel.ifBlank { state.settings.apkBackupFolderPath },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.StartEllipsis
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = onBackUpIncremental,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.app_backup_btn_incremental, state.incrementalCandidateCount),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.app_backup_btn_change_folder))
                    }
                    OutlinedButton(
                        onClick = onScan,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.app_backup_btn_rescan))
                    }
                }
            }
        }
        HorizontalDivider()

        val q = state.batchRestoreState
        if (q.isRunning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth().padding(12.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.app_backup_restore_queue_title, q.currentIndex, q.totalCount),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    q.currentPhaseText?.let {
                        Text(it.asString(), style = MaterialTheme.typography.bodySmall)
                    }
                    LinearProgressIndicator(
                        progress = {
                            if (q.totalCount > 0) (q.currentIndex.toFloat() / q.totalCount.toFloat()).coerceIn(0f, 1f)
                            else 0f
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onSkipBatchCurrent, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.app_backup_btn_skip))
                        }
                        TextButton(onClick = onCancelBatch, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }
        }

        if (state.selectedBackupKeys.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                FlowRow(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Button(
                        onClick = onBatchRestoreSelected,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.app_backup_btn_restore_selected, state.selectedBackupKeys.size))
                    }
                    OutlinedButton(onClick = onClearSelection, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        }

        if (state.backupGroups.isEmpty() && !state.isScanningBackups) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.app_backup_catalog_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(items = state.backupGroups, key = { it.packageName }) { group ->
                    BackedUpAppGroupCard(
                        group = group,
                        selectedKeys = state.selectedBackupKeys,
                        onToggleSelectKey = onToggleSelectKey,
                        onInspect = onInspectVersion,
                        onInstallOrRollback = onInstallOrRollback,
                        onShare = onShareVersion,
                        onDelete = onDeleteVersion,
                        formatSize = { Formatter.formatShortFileSize(context, it) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackedUpAppGroupCard(
    group: BackedUpAppGroup,
    selectedKeys: Set<String>,
    onToggleSelectKey: (String) -> Unit,
    onInspect: (BackedUpApkVersion) -> Unit,
    onInstallOrRollback: (BackedUpApkVersion) -> Unit,
    onShare: (BackedUpApkVersion) -> Unit,
    onDelete: (BackedUpApkVersion) -> Unit,
    formatSize: (Long) -> String
) {
    var expanded by remember(group.packageName) { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = group.appLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = group.packageName,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val statusRes = when (group.status) {
                            BackupCatalogStatus.NOT_INSTALLED -> R.string.app_backup_status_not_installed
                            BackupCatalogStatus.INSTALLED_CURRENT -> R.string.app_backup_status_current
                            BackupCatalogStatus.BACKUP_OUTDATED -> R.string.app_backup_status_outdated
                            BackupCatalogStatus.OLDER_BACKUP_AVAILABLE -> R.string.app_backup_status_rollback_avail
                            BackupCatalogStatus.BACKUP_NEWER_AVAILABLE -> R.string.app_backup_status_newer_avail
                        }
                        StatusBadgeChip(text = stringResource(statusRes))
                        StatusBadgeChip(
                            text = pluralStringResource(
                                R.plurals.app_backup_version_count,
                                group.versions.size,
                                group.versions.size
                            )
                        )
                        if (group.hasCertMismatch) {
                            StatusBadgeChip(text = stringResource(R.string.app_backup_badge_cert_mismatch))
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    group.versions.forEach { ver ->
                        val isDowngrade = ver.comparisonStatus == VersionComparisonStatus.DOWNGRADE_CANDIDATE
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = ver.archivePath in selectedKeys,
                                        onCheckedChange = { onToggleSelectKey(ver.archivePath) }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "v${ver.versionName} (${ver.versionCode}) • ${ver.extension.uppercase()}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = formatSize(ver.sizeBytes),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (ver.isCertMismatch) {
                                        Icon(
                                            Icons.Rounded.Warning,
                                            contentDescription = stringResource(R.string.app_backup_badge_cert_mismatch),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Button(
                                        onClick = { onInstallOrRollback(ver) },
                                        modifier = Modifier.heightIn(min = 44.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isDowngrade) Icons.Rounded.History else Icons.Rounded.InstallMobile,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            stringResource(
                                                if (isDowngrade) R.string.app_backup_btn_rollback
                                                else R.string.apk_install_btn_install
                                            )
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onInspect(ver) },
                                        modifier = Modifier.heightIn(min = 44.dp)
                                    ) {
                                        Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(R.string.app_backup_btn_inspect))
                                    }
                                    IconButton(onClick = { onShare(ver) }, modifier = Modifier.size(44.dp)) {
                                        Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.apk_install_btn_share))
                                    }
                                    IconButton(onClick = { onDelete(ver) }, modifier = Modifier.size(44.dp)) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = stringResource(R.string.common_delete),
                                            tint = MaterialTheme.colorScheme.error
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
}
