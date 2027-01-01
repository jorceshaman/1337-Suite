package com.danielsapps.suite1337.ui.system.permissions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.permissions.AppOpsModeChoice
import com.danielsapps.suite1337.core.system.permissions.AppPermissionRecord
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditFormat
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditScope
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogAppRef
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogEntry
import com.danielsapps.suite1337.core.system.permissions.PermissionClassifier
import com.danielsapps.suite1337.core.system.permissions.SpecialAccessGrantState
import com.danielsapps.suite1337.core.system.permissions.SpecialAccessKind
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

internal sealed interface PendingSystemToggle {
    val app: AppPermissionRecord

    data class RuntimePermission(
        override val app: AppPermissionRecord,
        val permissionName: String,
        val grant: Boolean
    ) : PendingSystemToggle

    data class SpecialAccess(
        override val app: AppPermissionRecord,
        val kind: SpecialAccessKind,
        val mode: AppOpsModeChoice
    ) : PendingSystemToggle
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AppPermissionDetailSheet(
    app: AppPermissionRecord,
    iconBitmap: Bitmap?,
    backend: PrivilegedControlBackend,
    liveAppOpsModes: Map<SpecialAccessKind, AppOpsModeChoice>,
    manifestXmlContent: String?,
    manifestXmlLoading: Boolean,
    manifestXmlError: String?,
    isMutating: Boolean,
    onDismiss: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenSpecialAccessSettings: (SpecialAccessKind) -> Unit,
    onOpenInAppManager: (() -> Unit)?,
    onInspectManifest: () -> Unit,
    onOpenManifestInEditor: () -> Unit,
    onToggleRuntimePermission: (String, Boolean) -> Unit,
    onSetSpecialAccessMode: (SpecialAccessKind, AppOpsModeChoice) -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val isPrivileged = backend != PrivilegedControlBackend.STOCK_UNPRIVILEGED

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (iconBitmap != null) {
                    Image(iconBitmap.asImageBitmap(), contentDescription = app.appLabel, modifier = Modifier.size(48.dp))
                } else {
                    Icon(Icons.Rounded.Android, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(app.appLabel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(app.packageName, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (isMutating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusBadgeChip(text = "v${app.versionName} (${app.versionCode})")
                StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_min_sdk, app.minSdkVersion))
                StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_target_sdk, app.targetSdkVersion))
                StatusBadgeChip(text = stringResource(app.profileKind.labelRes))
                StatusBadgeChip(text = stringResource(app.installSource.labelRes))
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenAppSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.perm_pilot_btn_app_settings))
                }
                if (onOpenInAppManager != null) {
                    OutlinedButton(onClick = onOpenInAppManager, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.perm_pilot_btn_open_app_mgr))
                    }
                }
                Button(onClick = onInspectManifest, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.perm_pilot_btn_inspect_manifest))
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.perm_pilot_section_identity), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (app.hasInternetPermission) StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_internet))
                if (app.hasLocalNetworkPermission) StatusBadgeChip(text = stringResource(R.string.perm_pilot_badge_local_net))
                StatusBadgeChip(
                    text = stringResource(if (app.usesCleartextTraffic) R.string.perm_pilot_cleartext_yes else R.string.perm_pilot_cleartext_no)
                )
            }
            app.sharedUserId?.takeIf { it.isNotBlank() }?.let { shared ->
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(stringResource(R.string.perm_pilot_shared_uid_label, shared), style = MaterialTheme.typography.bodySmall)
                }
            }
            app.primaryCertSha256?.let { sha ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.apk_insp_cert_sha256), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(sha, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), maxLines = 2, overflow = TextOverflow.Ellipsis)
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

            if (!isPrivileged) {
                Text(
                    stringResource(R.string.perm_pilot_readonly_toggle_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()
            Text(stringResource(R.string.perm_pilot_section_special), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            app.specialAccesses.forEach { entry ->
                val liveMode = liveAppOpsModes[entry.kind]
                val effectiveStateLabel = when {
                    liveMode == AppOpsModeChoice.ALLOW -> stringResource(R.string.perm_pilot_op_allow)
                    liveMode == AppOpsModeChoice.IGNORE -> stringResource(R.string.perm_pilot_op_ignore)
                    liveMode == AppOpsModeChoice.DEFAULT -> stringResource(R.string.perm_pilot_op_default)
                    entry.state == SpecialAccessGrantState.GRANTED -> stringResource(R.string.perm_pilot_badge_granted)
                    entry.state == SpecialAccessGrantState.DENIED -> stringResource(R.string.perm_pilot_badge_denied)
                    else -> stringResource(R.string.perm_pilot_badge_default)
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(entry.kind.labelRes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                StatusBadgeChip(text = effectiveStateLabel)
                            }
                            TextButton(
                                onClick = { onOpenSpecialAccessSettings(entry.kind) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.perm_pilot_btn_system_settings))
                            }
                        }
                        if (isPrivileged && entry.kind.isAppOpsToggleable) {
                            val selectedMode = liveMode ?: when (entry.state) {
                                SpecialAccessGrantState.GRANTED -> AppOpsModeChoice.ALLOW
                                SpecialAccessGrantState.DENIED -> AppOpsModeChoice.IGNORE
                                SpecialAccessGrantState.DEFAULT_OR_UNKNOWN -> AppOpsModeChoice.DEFAULT
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AppOpsModeChoice.entries.forEach { mode ->
                                    FilterChip(
                                        selected = selectedMode == mode,
                                        onClick = { onSetSpecialAccessMode(entry.kind, mode) },
                                        enabled = !isMutating,
                                        label = { Text(stringResource(mode.labelRes), maxLines = 1) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.perm_pilot_section_runtime), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            val groupedPerms = remember(app.requestedPermissions) {
                app.requestedPermissions.groupBy { it.category }
            }
            groupedPerms.forEach { (category, perms) ->
                Text(
                    stringResource(category.labelRes),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
                perms.forEach { perm ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                PermissionClassifier.shortPermissionName(perm.name),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    perm.name,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (isPrivileged && perm.isDangerous) {
                            SuiteSwitch(
                                checked = perm.isGranted,
                                enabled = !isMutating,
                                onCheckedChange = { grant -> onToggleRuntimePermission(perm.name, grant) }
                            )
                        } else {
                            StatusBadgeChip(
                                text = stringResource(if (perm.isGranted) R.string.perm_pilot_badge_granted else R.string.perm_pilot_badge_denied)
                            )
                        }
                    }
                }
            }

            if (manifestXmlLoading || manifestXmlContent != null || manifestXmlError != null) {
                HorizontalDivider()
                Text(stringResource(R.string.perm_pilot_section_manifest), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                when {
                    manifestXmlLoading -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.perm_pilot_manifest_loading), style = MaterialTheme.typography.bodySmall)
                    }
                    manifestXmlError != null -> {
                        Text(
                            stringResource(R.string.perm_pilot_manifest_error, manifestXmlError),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    manifestXmlContent != null -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("AndroidManifest.xml", manifestXmlContent))
                                    Toast.makeText(context, resources.getString(R.string.perm_pilot_xml_copied), Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.perm_pilot_btn_copy_xml))
                            }
                            Button(onClick = onOpenManifestInEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.perm_pilot_btn_open_editor))
                            }
                        }
                        Card(modifier = Modifier.fillMaxWidth()) {
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                val preview = remember(manifestXmlContent) {
                                    if (manifestXmlContent.length > 24_000) {
                                        manifestXmlContent.take(24_000) + "\n<!-- Preview truncated; open in Code Editor for full XML -->"
                                    } else manifestXmlContent
                                }
                                Text(
                                    text = preview,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.heightIn(min = 12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PermissionCatalogDetailSheet(
    entry: PermissionCatalogEntry,
    onDismiss: () -> Unit,
    onOpenApp: (String) -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                PermissionClassifier.shortPermissionName(entry.permissionName),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    entry.permissionName,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider()
            Text(
                stringResource(R.string.perm_pilot_perms_section_granted, entry.grantedApps.size),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            CatalogUserSystemSection(entry.grantedApps, onOpenApp)

            HorizontalDivider()
            Text(
                stringResource(R.string.perm_pilot_perms_section_denied, entry.deniedApps.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            CatalogUserSystemSection(entry.deniedApps, onOpenApp)
            Spacer(Modifier.heightIn(min = 12.dp))
        }
    }
}

@Composable
private fun CatalogUserSystemSection(
    apps: List<PermissionCatalogAppRef>,
    onOpenApp: (String) -> Unit
) {
    val userApps = remember(apps) { apps.filter { !it.isSystemApp } }
    val systemApps = remember(apps) { apps.filter { it.isSystemApp } }
    if (userApps.isNotEmpty()) {
        Text(
            stringResource(R.string.perm_pilot_perms_user_section, userApps.size),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        userApps.forEach { ref ->
            CatalogAppRow(ref, onOpenApp)
        }
    }
    if (systemApps.isNotEmpty()) {
        Text(
            stringResource(R.string.perm_pilot_perms_system_section, systemApps.size),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        systemApps.forEach { ref ->
            CatalogAppRow(ref, onOpenApp)
        }
    }
}

@Composable
private fun CatalogAppRow(
    ref: PermissionCatalogAppRef,
    onOpenApp: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onOpenApp(ref.profileKey) }
            .padding(vertical = 6.dp)
    ) {
        Text(ref.appLabel, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                ref.packageName,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PermissionAuditExportSheet(
    defaultScope: PermissionAuditScope,
    onDismiss: () -> Unit,
    onSaveExport: (PermissionAuditScope, PermissionAuditFormat) -> Unit,
    onShareExport: (PermissionAuditScope, PermissionAuditFormat) -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var scope by remember(defaultScope) { mutableStateOf(defaultScope) }
    var format by remember { mutableStateOf(PermissionAuditFormat.MARKDOWN) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.perm_pilot_export_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.perm_pilot_export_scope_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PermissionAuditScope.entries.forEach { s ->
                    FilterChip(
                        selected = scope == s,
                        onClick = { scope = s },
                        label = { Text(stringResource(s.labelRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Text(stringResource(R.string.perm_pilot_export_format_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PermissionAuditFormat.entries.forEach { f ->
                    FilterChip(
                        selected = format == f,
                        onClick = { format = f },
                        label = { Text(stringResource(f.labelRes), maxLines = 1) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onSaveExport(scope, format) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.perm_pilot_export_save_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { onShareExport(scope, format) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.perm_pilot_export_share_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun SystemPackageToggleConfirmDialog(
    pending: PendingSystemToggle,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val (targetName, targetValue) = when (pending) {
        is PendingSystemToggle.RuntimePermission ->
            PermissionClassifier.shortPermissionName(pending.permissionName) to
                stringResource(if (pending.grant) R.string.perm_pilot_badge_granted else R.string.perm_pilot_badge_denied)
        is PendingSystemToggle.SpecialAccess ->
            stringResource(pending.kind.labelRes) to stringResource(pending.mode.labelRes)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.perm_pilot_sys_confirm_title)) },
        text = {
            Text(
                stringResource(
                    R.string.perm_pilot_sys_confirm_body,
                    pending.app.appLabel,
                    pending.app.packageName,
                    targetName,
                    targetValue
                )
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.perm_pilot_sys_confirm_btn))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
