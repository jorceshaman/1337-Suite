package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import com.danielsapps.suite1337.ui.components.StatusChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateInfo
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataReport
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApkInspectorSheet(
    report: ApkMetadataReport?,
    isLoading: Boolean,
    errorMessage: String?,
    onBrowseAsZip: (() -> Unit)? = null,
    onInspectHex: (() -> Unit)? = null,
    onNotice: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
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
            ApkInspectorBody(
                report = report,
                isLoading = isLoading,
                errorMessage = errorMessage,
                onBrowseAsZip = onBrowseAsZip?.let { act -> { onDismiss(); act() } },
                onInspectHex = onInspectHex?.let { act -> { onDismiss(); act() } },
                onNotice = onNotice
            )
            Spacer(modifier = Modifier.size(12.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApkInspectorBody(
    report: ApkMetadataReport?,
    isLoading: Boolean,
    errorMessage: String?,
    onBrowseAsZip: (() -> Unit)? = null,
    onInspectHex: (() -> Unit)? = null,
    onNotice: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val dateFmt = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    var permissionFilter by remember { mutableStateOf("") }

    fun copyToClipboard(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        onNotice(resources.getString(R.string.apk_insp_copied_notice, label))
    }

    when {
        isLoading -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.apk_insp_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        !errorMessage.isNullOrBlank() -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        report != null -> {
            // Header Card with App Icon, Label, Package ID & Version
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (report.iconBitmap != null) {
                        Image(
                            bitmap = report.iconBitmap.asImageBitmap(),
                            contentDescription = report.appLabel,
                            modifier = Modifier.size(52.dp)
                        )
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Android,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = report.appLabel,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = report.packageName,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(
                                R.string.apk_insp_version_size,
                                report.versionName,
                                report.longVersionCode,
                                Formatter.formatShortFileSize(context, report.fileSizeBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }

                    val packageIdLabel = stringResource(R.string.apk_insp_copy_label_package_id)
                    IconButton(onClick = { copyToClipboard(packageIdLabel, report.packageName) }) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.apk_insp_cd_copy_package_id),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            // SDK & Structure Chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                report.minSdkVersion?.let {
                    StatusChip(label = { Text(stringResource(R.string.apk_insp_chip_min_sdk, it)) })
                }
                report.targetSdkVersion?.let {
                    StatusChip(label = { Text(stringResource(R.string.apk_insp_chip_target_sdk, it)) })
                }
                report.compileSdkVersion?.let {
                    StatusChip(label = { Text(stringResource(R.string.apk_insp_chip_compile_sdk, it)) })
                }
                StatusChip(
                    label = {
                        Text(
                            pluralStringResource(
                                R.plurals.apk_insp_chip_dex_count,
                                report.dexCount,
                                report.dexCount
                            )
                        )
                    }
                )
                StatusChip(
                    label = {
                        Text(
                            pluralStringResource(
                                R.plurals.apk_insp_chip_zip_entries,
                                report.entryCount,
                                report.entryCount
                            )
                        )
                    }
                )
                if (report.nativeAbis.isEmpty()) {
                    StatusChip(label = { Text(stringResource(R.string.apk_insp_chip_no_native_libs)) })
                } else {
                    StatusChip(
                        label = {
                            Text(
                                stringResource(
                                    R.string.apk_insp_chip_abis,
                                    report.nativeAbis.joinToString(", ")
                                )
                            )
                        }
                    )
                }
            }

            if (onBrowseAsZip != null || onInspectHex != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    onBrowseAsZip?.let { act ->
                        Button(
                            onClick = act,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.apk_insp_action_browse_zip))
                        }
                    }
                    onInspectHex?.let { act ->
                        OutlinedButton(
                            onClick = act,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.apk_insp_action_hex_viewer))
                        }
                    }
                }
            }

            HorizontalDivider()

            // Signing Certificates & Fingerprints
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(
                        R.string.apk_insp_section_certificates,
                        report.certificates.size
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            if (report.certificates.isEmpty()) {
                Text(
                    text = stringResource(R.string.apk_insp_no_certificates),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                report.certificates.forEachIndexed { idx, cert ->
                    CertificateCard(
                        index = idx + 1,
                        cert = cert,
                        dateFmt = dateFmt,
                        onCopy = { label, value -> copyToClipboard(label, value) }
                    )
                }
            }

            HorizontalDivider()

            // Permissions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(
                        R.string.apk_insp_section_permissions,
                        report.permissions.size
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            if (report.permissions.isEmpty()) {
                Text(
                    text = stringResource(R.string.apk_insp_no_permissions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                if (report.permissions.size > 6) {
                    OutlinedTextField(
                        value = permissionFilter,
                        onValueChange = { permissionFilter = it },
                        label = { Text(stringResource(R.string.apk_insp_filter_permissions_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                val filteredPerms = report.permissions.filter {
                    permissionFilter.isBlank() || it.name.contains(permissionFilter.trim(), ignoreCase = true)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filteredPerms.forEach { perm ->
                        Surface(
                            color = if (perm.isDangerous) {
                                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (perm.isDangerous) {
                                    Icon(
                                        imageVector = Icons.Rounded.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = perm.name,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = stringResource(perm.protectionLabelRes),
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

@Composable
private fun CertificateCard(
    index: Int,
    cert: ApkCertificateInfo,
    dateFmt: DateFormat,
    onCopy: (String, String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.apk_insp_signer_header, index, cert.subject),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (cert.validFromMs > 0L && cert.validUntilMs > 0L) {
                Text(
                    text = stringResource(
                        R.string.apk_insp_cert_valid_range,
                        dateFmt.format(Date(cert.validFromMs)),
                        dateFmt.format(Date(cert.validUntilMs))
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val sha256Label = stringResource(R.string.apk_insp_alg_sha256)
            val sha1Label = stringResource(R.string.apk_insp_alg_sha1)
            val md5Label = stringResource(R.string.apk_insp_alg_md5)
            FingerprintRow(sha256Label, cert.sha256) { onCopy(sha256Label, cert.sha256) }
            FingerprintRow(sha1Label, cert.sha1) { onCopy(sha1Label, cert.sha1) }
            FingerprintRow(md5Label, cert.md5) { onCopy(md5Label, cert.md5) }
        }
    }
}

@Composable
private fun FingerprintRow(
    algorithm: String,
    fingerprint: String,
    onCopy: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = algorithm,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = fingerprint,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
            )
        }
        IconButton(onClick = onCopy, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.apk_insp_cd_copy_fingerprint, algorithm),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
