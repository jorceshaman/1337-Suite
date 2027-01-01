package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.FileProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.ApkInstallClassification
import com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
import com.danielsapps.suite1337.core.explorer.apk.ApkSheetSessionState
import com.danielsapps.suite1337.core.explorer.apk.NativePageAlignmentStatus
import com.danielsapps.suite1337.core.explorer.apk.SilentInstallBackend
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ApkInspectAndInstallSheet(
    state: ApkSheetSessionState,
    coordinator: ApkPackageInstallerCoordinator,
    onViewArchiveContents: ((ExplorerNode) -> Unit)? = null,
    onOpenProperties: ((ExplorerNode) -> Unit)? = null,
    onShareApk: ((List<Uri>) -> Unit)? = null,
    onNotice: (UiText) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var showSilentConfirmFor by remember { mutableStateOf<SilentInstallBackend?>(null) }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        coordinator.onUnknownSourcesSettingsReturned()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                coordinator.onUnknownSourcesSettingsReturned()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun copyText(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        onNotice(UiText.StringResource(R.string.apk_insp_copied_notice, label))
    }

    showSilentConfirmFor?.let { backend ->
        val backendLabel = stringResource(
            if (backend == SilentInstallBackend.ROOT) R.string.apk_install_backend_root
            else R.string.apk_install_backend_shizuku
        )
        AlertDialog(
            onDismissRequest = { showSilentConfirmFor = null },
            title = { Text(stringResource(R.string.apk_install_silent_confirm_title, backendLabel)) },
            text = { Text(stringResource(R.string.apk_install_silent_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSilentConfirmFor = null
                        coordinator.performSilentInstall(backend)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.apk_install_btn_install))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSilentConfirmFor = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (state) {
                is ApkSheetSessionState.Staging -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = state.fileName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    LinearProgressIndicator(
                        progress = {
                            if (state.totalBytes > 0L) (state.percent / 100f).coerceIn(0f, 1f) else 0f
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    val speedText = if (state.speedBytesPerSec > 0L) {
                        String.format(Locale.US, "%.2f MB/s", state.speedBytesPerSec / (1024.0 * 1024.0))
                    } else ""
                    val meta = buildList {
                        add("${state.percent}%")
                        if (state.totalBytes > 0L) {
                            add(
                                stringResource(
                                    R.string.xfer_notif_bytes_pair,
                                    ServiceQuotaMonitor.formatBytes(state.bytesCopied),
                                    ServiceQuotaMonitor.formatBytes(state.totalBytes)
                                )
                            )
                        } else if (state.bytesCopied > 0L) {
                            add(ServiceQuotaMonitor.formatBytes(state.bytesCopied))
                        }
                        if (speedText.isNotEmpty()) add(speedText)
                    }.joinToString("  •  ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = coordinator::requestAutoInstallDuringStaging,
                            enabled = !state.autoInstallWhenReady,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (state.autoInstallWhenReady) R.string.apk_install_auto_queued
                                    else R.string.apk_install_download_and_install
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                coordinator.cancelActiveStaging()
                                onDismiss()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }

                is ApkSheetSessionState.Error -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = state.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.error.asString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.posix_btn_close))
                    }
                }

                is ApkSheetSessionState.Ready -> {
                    val summary = state.summary
                    var permissionsExpanded by remember(summary.packageName, summary.versionCode) { mutableStateOf(false) }
                    val silentBackend = remember { coordinator.availableSilentInstallBackend() }

                    // Package Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (summary.iconBitmap != null) {
                            Image(
                                bitmap = summary.iconBitmap.asImageBitmap(),
                                contentDescription = summary.appLabel,
                                modifier = Modifier.size(56.dp)
                            )
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.size(56.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Android,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(34.dp)
                                    )
                                }
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = summary.appLabel,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = summary.packageName,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val sizeLabel = Formatter.formatShortFileSize(context, summary.fileSizeBytes)
                            val metaSuffix = if (state.wasReusedFromCache) {
                                stringResource(R.string.apk_install_cached_reuse_suffix)
                            } else ""
                            Text(
                                text = "${summary.containerKind.extension.uppercase(Locale.US)} • $sizeLabel$metaSuffix",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        val copyLabel = stringResource(R.string.apk_insp_copy_label_package_id)
                        IconButton(onClick = { copyText(copyLabel, summary.packageName) }) {
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.apk_insp_cd_copy_package_id)
                            )
                        }
                    }

                    // Version comparison card
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.apk_install_version_package,
                                    summary.versionName,
                                    summary.versionCode
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (summary.installedVersionCode != null) {
                                    stringResource(
                                        R.string.apk_install_version_installed,
                                        summary.installedVersionName.orEmpty().ifBlank { "N/A" },
                                        summary.installedVersionCode
                                    )
                                } else {
                                    stringResource(R.string.apk_install_not_installed)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // Self-update: badge, installed vs selected build, default-ON restart switch
                    if (summary.packageName == context.packageName) {
                        val installedUpdateTimeMs = remember(summary.packageName, summary.versionCode) {
                            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
                        }
                        SelfUpdateCard(
                            summary = summary,
                            apkFile = state.localFile,
                            installedLastUpdateTimeMs = installedUpdateTimeMs,
                            restartAfterUpdate = state.restartAfterUpdate,
                            enabled = !state.isInstallingSession,
                            onRestartAfterUpdateChange = coordinator::setRestartAfterUpdate
                        )
                    }

                    // Warning banners (signature mismatch / downgrade / ABI incompatible)
                    if (summary.classification == ApkInstallClassification.SIGNATURE_MISMATCH_WARNING) {
                        WarningBanner(stringResource(R.string.apk_install_warn_sig_mismatch))
                    } else if (summary.classification == ApkInstallClassification.DOWNGRADE_WARNING) {
                        WarningBanner(stringResource(R.string.apk_install_warn_downgrade))
                    }
                    if (!summary.isAbiCompatible) {
                        WarningBanner(
                            stringResource(
                                R.string.apk_install_warn_abi_incompatible,
                                (summary.splitPlan?.bundleAbis?.takeIf { it.isNotEmpty() } ?: summary.nativeAudit.detectedAbis)
                                    .joinToString(", ")
                            )
                        )
                    }
                    state.installError?.let { err ->
                        WarningBanner(err.asString())
                    }

                    // SDK, 16 KB alignment, ABI & split badges
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        summary.minSdkVersion?.let {
                            StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_min_sdk, it))
                        }
                        summary.targetSdkVersion?.let {
                            StatusBadgeChip(text = stringResource(R.string.apk_insp_chip_target_sdk, it))
                        }
                        val alignLabel = when (summary.nativeAudit.pageAlignmentStatus) {
                            NativePageAlignmentStatus.ALIGNED_16KB -> stringResource(R.string.apk_install_badge_16kb_ok)
                            NativePageAlignmentStatus.LEGACY_4KB -> stringResource(R.string.apk_install_badge_16kb_legacy)
                            NativePageAlignmentStatus.PURE_KOTLIN_JAVA -> stringResource(R.string.apk_install_badge_pure_jvm)
                        }
                        StatusBadgeChip(text = alignLabel)
                        if (summary.nativeAudit.detectedAbis.isNotEmpty()) {
                            StatusBadgeChip(
                                text = stringResource(
                                    R.string.apk_insp_chip_abis,
                                    summary.nativeAudit.detectedAbis.joinToString(", ")
                                )
                            )
                        }
                        summary.splitPlan?.let { plan ->
                            StatusBadgeChip(
                                text = pluralStringResource(
                                    R.plurals.apk_install_split_count,
                                    plan.selectedApkEntries.size,
                                    plan.selectedApkEntries.size
                                )
                            )
                            if (plan.obbEntryNames.isNotEmpty()) {
                                StatusBadgeChip(
                                    text = pluralStringResource(
                                        R.plurals.apk_install_obb_count,
                                        plan.obbEntryNames.size,
                                        plan.obbEntryNames.size
                                    )
                                )
                            }
                        }
                    }
                    if (!summary.splitPlan?.obbEntryNames.isNullOrEmpty()) {
                        Text(
                            text = stringResource(R.string.apk_install_obb_staging_note, summary.packageName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Primary actions
                    val primaryLabelRes = when (summary.classification) {
                        ApkInstallClassification.UPGRADE -> R.string.apk_install_btn_update
                        ApkInstallClassification.SAME_VERSION -> R.string.apk_install_btn_reinstall
                        else -> R.string.apk_install_btn_install
                    }
                    ApkInstallPhaseStatus(state)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                coordinator.initiateInstall { settingsIntent ->
                                    markTransientSystemLaunch()
                                    unknownSourcesLauncher.launch(settingsIntent)
                                }
                            },
                            enabled = !state.isInstallingSession,
                            colors = if (summary.classification == ApkInstallClassification.SIGNATURE_MISMATCH_WARNING) {
                                ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            } else {
                                ButtonDefaults.buttonColors()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(primaryLabelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (silentBackend != null) {
                            OutlinedButton(
                                onClick = { showSilentConfirmFor = silentBackend },
                                enabled = !state.isInstallingSession,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(
                                        if (silentBackend == SilentInstallBackend.ROOT) R.string.apk_install_btn_silent_root
                                        else R.string.apk_install_btn_silent_shizuku
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (!summary.containerKind.isSplitBundle) {
                            OutlinedButton(
                                onClick = coordinator::launchSystemFileInstaller,
                                enabled = !state.isInstallingSession,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.apk_install_btn_system_installer),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val nodeForActions = state.node
                        if (nodeForActions != null && onViewArchiveContents != null) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onViewArchiveContents(nodeForActions)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.apk_install_btn_view_archive),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (onShareApk != null && state.localFile.exists()) {
                            OutlinedButton(
                                onClick = {
                                    val shareUri = runCatching {
                                        FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            state.localFile
                                        )
                                    }.getOrNull()
                                    if (shareUri != null) {
                                        onDismiss()
                                        onShareApk(listOf(shareUri))
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.apk_install_btn_share),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (nodeForActions != null && onOpenProperties != null) {
                            OutlinedButton(
                                onClick = {
                                    onDismiss()
                                    onOpenProperties(nodeForActions)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    stringResource(R.string.apk_install_btn_properties),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Signing cert SHA-256 summary
                    summary.certificates.firstOrNull()?.let { cert ->
                        HorizontalDivider()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.apk_insp_cert_sha256),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            val certCopyLabel = resources.getString(R.string.apk_insp_cert_sha256)
                            IconButton(onClick = { copyText(certCopyLabel, cert.sha256) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = certCopyLabel, modifier = Modifier.size(16.dp))
                            }
                        }
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = cert.sha256,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Expandable Requested Permissions
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { permissionsExpanded = !permissionsExpanded },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.apk_insp_section_permissions, summary.permissions.size),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (permissionsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null
                        )
                    }
                    AnimatedVisibility(visible = permissionsExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (summary.permissions.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.apk_insp_no_permissions),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                summary.permissions.forEach { perm ->
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = perm.name,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = if (perm.isDangerous) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
        }
    }
}

@Composable
private fun WarningBanner(message: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}
