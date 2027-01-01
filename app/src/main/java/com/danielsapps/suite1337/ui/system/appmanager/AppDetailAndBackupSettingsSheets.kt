package com.danielsapps.suite1337.ui.system.appmanager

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun InstalledAppDetailSheet(
    app: InstalledAppRecord,
    iconBitmap: Bitmap?,
    backend: PrivilegedControlBackend,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onBackUp: (includeObb: Boolean, includeExternal: Boolean, includeRoot: Boolean) -> Unit,
    onShare: () -> Unit,
    onLocalSend: (() -> Unit)?,
    onOpenLogcat: () -> Unit,
    onOpenPermissionPilot: (() -> Unit)? = null,
    onToggleWatchlist: () -> Unit,
    onRequestUninstall: () -> Unit,
    onRequestFreezeToggle: (freeze: Boolean) -> Unit,
    onForceStop: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var incObb by remember(app.packageName) { mutableStateOf(settings.apkBackupIncludeObb && app.hasObb) }
    var incExt by remember(app.packageName) { mutableStateOf(settings.apkBackupIncludeExternalData) }
    var incRoot by remember(app.packageName) { mutableStateOf(settings.apkBackupIncludeRootData && settings.explorerEnableRoot) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (iconBitmap != null) {
                    Image(iconBitmap.asImageBitmap(), contentDescription = app.appLabel, modifier = Modifier.size(52.dp))
                } else {
                    Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(52.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(app.appLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(app.packageName, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = onToggleWatchlist, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (app.isWatchlisted) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = stringResource(R.string.app_mgr_cd_watchlist),
                        tint = if (app.isWatchlisted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusBadgeChip(text = "v${app.versionName} (${app.versionCode})")
                StatusBadgeChip(text = Formatter.formatShortFileSize(context, app.totalSizeBytes))
                StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_min_sdk, app.minSdkVersion))
                StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_target_sdk, app.targetSdkVersion))
                StatusBadgeChip(text = stringResource(app.installSourceKind.labelRes))
                if (app.detectedAbis.isNotEmpty()) {
                    StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_abis, app.detectedAbis.joinToString(", ")))
                }
                when (app.pageAlignmentStatus) {
                    NativePageAlignmentStatus.ALIGNED_16KB -> StatusBadgeChip(text = stringResource(R.string.apk_install_badge_16kb_ok))
                    NativePageAlignmentStatus.LEGACY_4KB -> StatusBadgeChip(text = stringResource(R.string.apk_install_badge_16kb_legacy))
                    NativePageAlignmentStatus.PURE_KOTLIN_JAVA -> StatusBadgeChip(text = stringResource(R.string.apk_install_badge_pure_jvm))
                    null -> Unit
                }
            }

            app.primaryCertSha256?.let { sha ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.apk_insp_cert_sha256), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(sha, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("SHA-256", sha))
                    }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.apk_insp_cert_sha256))
                    }
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.app_backup_section_tiers), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (app.hasObb) {
                CheckRow(stringResource(R.string.app_backup_tier_obb), incObb) { incObb = it }
            }
            if (backend != PrivilegedControlBackend.STOCK_UNPRIVILEGED) {
                CheckRow(stringResource(R.string.app_backup_tier_external), incExt) { incExt = it }
            }
            if (backend == PrivilegedControlBackend.ROOT && settings.explorerEnableRoot) {
                CheckRow(stringResource(R.string.app_backup_tier_root_data), incRoot) { incRoot = it }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onBackUp(incObb, incExt, incRoot) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.app_backup_btn_now))
                }
                OutlinedButton(onClick = onShare, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.app_mgr_action_share_pkg))
                }
                if (onLocalSend != null) {
                    OutlinedButton(onClick = onLocalSend, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.app_mgr_action_localsend))
                    }
                }
                OutlinedButton(onClick = onOpenLogcat, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.logcat_viewer_title))
                }
                if (onOpenPermissionPilot != null) {
                    OutlinedButton(onClick = onOpenPermissionPilot, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.perm_pilot_btn_open_perm_pilot))
                    }
                }
            }

            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onRequestFreezeToggle(!app.isFrozen) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.AcUnit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (app.isFrozen) R.string.app_mgr_action_unfreeze else R.string.app_mgr_action_freeze))
                }
                OutlinedButton(onClick = onForceStop, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.app_mgr_action_force_stop))
                }
                Button(
                    onClick = onRequestUninstall,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.app_mgr_action_uninstall))
                }
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppBackupSettingsSheet(
    settings: AppSettings,
    availableMounts: List<ExplorerMount>,
    onDismiss: () -> Unit,
    onSave: (
        mountId: String,
        folderPath: String,
        folderLabel: String,
        layout: ApkBackupFolderLayout,
        autoMode: ApkAutoBackupMode,
        keep: ApkBackupVersionsToKeep,
        includeObb: Boolean,
        includeExternal: Boolean,
        includeRoot: Boolean,
        requireWifiForRemote: Boolean
    ) -> Unit
) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedMountId by remember { mutableStateOf(settings.apkBackupMountId) }
    var folderPath by remember { mutableStateOf(settings.apkBackupFolderPath) }
    var layout by remember { mutableStateOf(settings.apkBackupFolderLayout) }
    var autoMode by remember { mutableStateOf(settings.apkAutoBackupMode) }
    var keep by remember { mutableStateOf(settings.apkBackupVersionsToKeep) }
    var incObb by remember { mutableStateOf(settings.apkBackupIncludeObb) }
    var incExt by remember { mutableStateOf(settings.apkBackupIncludeExternalData) }
    var incRoot by remember { mutableStateOf(settings.apkBackupIncludeRootData) }
    var wifiOnly by remember { mutableStateOf(settings.apkBackupRequireWifiForRemote) }

    val mountOptions = remember(availableMounts, selectedMountId) {
        if (availableMounts.any { it.mountId == selectedMountId }) availableMounts
        else listOf(
            ExplorerMount(
                mountId = selectedMountId,
                displayName = selectedMountId,
                subtitle = "",
                providerType = com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.LOCAL_DIRECT,
                rootPath = folderPath,
                rootUriString = ""
            )
        ) + availableMounts
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.app_backup_settings_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            SettingsDropdownRow(
                title = stringResource(R.string.app_backup_mount_label),
                options = mountOptions,
                selectedOption = mountOptions.firstOrNull { it.mountId == selectedMountId } ?: mountOptions.first(),
                optionLabel = { it.displayName },
                onOptionSelected = { m ->
                    selectedMountId = m.mountId
                    if (folderPath.isBlank() || m.rootPath.isNotBlank()) {
                        folderPath = if (m.mountId == "local_primary") {
                            com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH
                        } else {
                            m.rootPath.trimEnd('/') + "/APK Backups"
                        }
                    }
                }
            )

            OutlinedTextField(
                value = folderPath,
                onValueChange = { folderPath = it },
                label = { Text(stringResource(R.string.app_backup_folder_path_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            SettingsDropdownRow(
                title = stringResource(R.string.app_backup_layout_title),
                options = ApkBackupFolderLayout.entries,
                selectedOption = layout,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { layout = it }
            )

            SettingsDropdownRow(
                title = stringResource(R.string.app_backup_auto_mode_title),
                options = ApkAutoBackupMode.entries,
                selectedOption = autoMode,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { autoMode = it }
            )

            SettingsDropdownRow(
                title = stringResource(R.string.app_backup_keep_title),
                options = ApkBackupVersionsToKeep.entries,
                selectedOption = keep,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { keep = it }
            )

            SwitchRow(stringResource(R.string.app_backup_wifi_only_label), wifiOnly) { wifiOnly = it }
            SwitchRow(stringResource(R.string.app_backup_tier_obb), incObb) { incObb = it }
            SwitchRow(stringResource(R.string.app_backup_tier_external), incExt) { incExt = it }
            if (settings.explorerEnableRoot) {
                SwitchRow(stringResource(R.string.app_backup_tier_root_data), incRoot) { incRoot = it }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = {
                        val label = mountOptions.firstOrNull { it.mountId == selectedMountId }?.displayName.orEmpty()
                        val displayLabel = if (label.isNotBlank()) "$label • $folderPath" else folderPath
                        onSave(selectedMountId, folderPath.trim(), displayLabel, layout, autoMode, keep, incObb, incExt, incRoot, wifiOnly)
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.app_backup_btn_save))
                }
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
