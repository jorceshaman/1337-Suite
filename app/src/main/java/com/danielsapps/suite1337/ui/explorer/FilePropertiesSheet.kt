package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.text.format.Formatter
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerChecksumEngine
import com.danielsapps.suite1337.core.explorer.FileChecksums
import com.danielsapps.suite1337.core.explorer.HashComparisonResult
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.privileged.PosixMode
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin helper formatting SMB DOS attribute flags (`FILE_ATTRIBUTE_*`) for Properties UI.
 */
object SmbDosAttributeFormatter {
    private const val READ_ONLY = 0x0001L
    private const val HIDDEN = 0x0002L
    private const val SYSTEM = 0x0004L
    private const val DIRECTORY = 0x0010L
    private const val ARCHIVE = 0x0020L
    private const val COMPRESSED = 0x0800L

    fun formatMask(mask: Long): String {
        if (mask <= 0L) return ""
        val flags = buildList {
            if ((mask and READ_ONLY) != 0L) add("Read-Only")
            if ((mask and HIDDEN) != 0L) add("Hidden")
            if ((mask and SYSTEM) != 0L) add("System")
            if ((mask and DIRECTORY) != 0L) add("Directory")
            if ((mask and ARCHIVE) != 0L) add("Archive")
            if ((mask and COMPRESSED) != 0L) add("Compressed")
        }
        return flags.joinToString(", ")
    }
}

/**
 * Comprehensive Root Explorer-style **Properties** bottom sheet displaying copyable identity,
 * exact bytes / disk blocks / recursive folder size, Modified / Created / Accessed timestamps,
 * POSIX `rwx` + Octal + Owner/Group (or SMB DOS attributes), media/APK specs, and streaming
 * `MD5` / `SHA-1` / `SHA-256` / `CRC32` / `BLAKE3` checksums with hash-paste verification.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilePropertiesSheet(
    state: ExplorerPropertiesState,
    onComparisonInputChange: (String) -> Unit,
    onCopyNotice: (UiText) -> Unit,
    onOpenPermissions: (() -> Unit)?,
    onDismiss: () -> Unit,
    onComputeChecksumsNow: (() -> Unit)? = null,
    onUpgradeFullSha256: (() -> Unit)? = null,
    onOpenVerifySignature: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val node = state.node
    val numFmt = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy HH:mm:ss z", Locale.getDefault()) }
    val specSummary by produceLocalSpecs(context, node)

    fun copyField(label: String, value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, value))
        onCopyNotice(UiText.StringResource(R.string.explorer_dlg_copied_label, label))
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.props_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = node.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 1. Identity & Location
            PropertiesSectionCard(title = stringResource(R.string.props_sec_identity)) {
                CopyablePropRow(stringResource(R.string.props_field_name), node.name, monospace = false, onCopy = ::copyField)
                CopyablePropRow(
                    stringResource(R.string.props_field_path),
                    if (node.providerType == ExplorerProviderType.LOCAL_DIRECT) node.path else node.uriString.ifBlank { node.path },
                    monospace = true,
                    onCopy = ::copyField
                )
                PropRow(stringResource(R.string.props_field_storage), node.providerType.label)
                val typeText = buildString {
                    append(
                        when (node.kind) {
                            ExplorerNodeKind.DIRECTORY -> stringResource(R.string.props_kind_folder)
                            ExplorerNodeKind.SYMLINK -> stringResource(R.string.props_kind_symlink)
                            ExplorerNodeKind.FILE -> stringResource(R.string.props_kind_file)
                        }
                    )
                    if (node.mimeType.isNotBlank()) {
                        append("  •  ")
                        append(node.mimeType)
                    }
                }
                PropRow(stringResource(R.string.props_field_type), typeText)
                node.symlinkTarget?.takeIf { it.isNotBlank() }?.let { target ->
                    CopyablePropRow(stringResource(R.string.props_field_symlink_target), target, monospace = true, onCopy = ::copyField)
                }
            }

            // 2. Size & Disk Usage
            PropertiesSectionCard(title = stringResource(R.string.props_sec_size)) {
                if (node.isDirectory) {
                    if (state.isComputingFolderStats) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val total = state.folderTotalBytes
                    val files = state.folderFileCount
                    val subdirs = state.folderSubdirCount
                    if (total != null) {
                        PropRow(
                            stringResource(R.string.props_field_folder_size),
                            "${Formatter.formatFileSize(context, total)} (${numFmt.format(total)} bytes)"
                        )
                    }
                    if (files != null || subdirs != null) {
                        PropRow(
                            stringResource(R.string.props_field_contents),
                            stringResource(R.string.props_folder_counts_value, files ?: 0, subdirs ?: 0)
                        )
                    }
                } else {
                    PropRow(
                        stringResource(R.string.props_field_file_size),
                        "${Formatter.formatFileSize(context, node.sizeBytes)} (${numFmt.format(node.sizeBytes)} bytes)"
                    )
                    if (node.allocatedBytes >= 0L) {
                        val blocks = (node.allocatedBytes + 511L) / 512L
                        PropRow(
                            stringResource(R.string.props_field_disk_usage),
                            "${Formatter.formatFileSize(context, node.allocatedBytes)} (${numFmt.format(blocks)} blocks)"
                        )
                    }
                }
            }

            // 3. Timestamps
            PropertiesSectionCard(title = stringResource(R.string.props_sec_timestamps)) {
                if (node.lastModifiedMs > 0L) {
                    PropRow(stringResource(R.string.props_field_modified), dateFmt.format(Date(node.lastModifiedMs)), monospace = true)
                }
                if (node.createdAtMs > 0L) {
                    PropRow(stringResource(R.string.props_field_created), dateFmt.format(Date(node.createdAtMs)), monospace = true)
                }
                if (node.lastAccessedMs > 0L) {
                    PropRow(stringResource(R.string.props_field_accessed), dateFmt.format(Date(node.lastAccessedMs)), monospace = true)
                }
            }

            // 4. Permissions & Ownership / SMB Attributes
            PropertiesSectionCard(title = stringResource(R.string.props_sec_permissions)) {
                val posixSymbolic = RootExplorerRowFormatters.formatNineCharPosix(
                    node.modeOctal, node.permissionsLabel, node.providerType
                )
                val octalStr = node.modeOctal?.let { String.format(Locale.US, "%04o", it and 0xFFF) }
                if (posixSymbolic != null) {
                    val permText = if (octalStr != null) "$posixSymbolic ($octalStr)" else posixSymbolic
                    PropRow(stringResource(R.string.props_field_posix_mode), permText, monospace = true)
                }
                val ownerText = node.ownerGroupLabel?.takeIf { it.isNotBlank() }
                    ?: listOfNotNull(node.ownerName, node.groupName).joinToString(":").takeIf { it.isNotBlank() }
                if (ownerText != null) {
                    PropRow(stringResource(R.string.props_field_owner_group), ownerText, monospace = true)
                }
                if (node.providerType == ExplorerProviderType.SMB && node.smbAttributesMask > 0L) {
                    val smbFlags = SmbDosAttributeFormatter.formatMask(node.smbAttributesMask)
                    if (smbFlags.isNotEmpty()) {
                        PropRow(stringResource(R.string.props_field_smb_attributes), smbFlags)
                    }
                }
                val isAccessLine = buildList {
                    if (node.isReadable) add("Readable")
                    if (node.isWritable) add("Writable") else add("Read-only")
                }.joinToString(" • ")
                PropRow(stringResource(R.string.props_field_access), isAccessLine)

                if (onOpenPermissions != null &&
                    (node.providerType == ExplorerProviderType.LOCAL_DIRECT ||
                        node.providerType == ExplorerProviderType.SHIZUKU ||
                        node.providerType == ExplorerProviderType.ROOT ||
                        node.providerType == ExplorerProviderType.SFTP)
                ) {
                    OutlinedButton(
                        onClick = onOpenPermissions,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.props_action_edit_permissions))
                    }
                }
            }

            // 5. Media / APK Specs
            specSummary?.takeIf { it.isNotEmpty() }?.let { specs ->
                PropertiesSectionCard(title = stringResource(R.string.props_sec_specs)) {
                    specs.forEach { (k, v) -> PropRow(k, v, monospace = true) }
                }
            }

            // 6. Checksums & Verification
            if (!node.isDirectory) {
                PropertiesSectionCard(title = stringResource(R.string.props_sec_checksums)) {
                    if (state.checksums == null) {
                        val cachedFull = state.cachedFullSha256
                        val cachedSample = state.cachedSampleSha256
                        if (cachedFull != null) {
                            CopyablePropRow(
                                stringResource(R.string.props_cached_full_sha256_label),
                                cachedFull,
                                monospace = true,
                                onCopy = ::copyField,
                            )
                        } else if (cachedSample != null) {
                            CopyablePropRow(
                                stringResource(R.string.props_cached_sample_sha256_label),
                                cachedSample,
                                monospace = true,
                                onCopy = ::copyField,
                            )
                            if (state.isUpgradingFullSha256) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else if (onUpgradeFullSha256 != null) {
                                OutlinedButton(
                                    onClick = onUpgradeFullSha256,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.props_action_compute_full_sha256))
                                }
                            }
                        }
                    }
                    if (state.isComputingChecksums) {
                        LinearProgressIndicator(
                            progress = { state.checksumProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (state.checksums == null && onComputeChecksumsNow != null) {
                        OutlinedButton(onClick = onComputeChecksumsNow, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.props_action_compute_checksums))
                        }
                    }
                    state.checksumError?.let { err ->
                        Text(err.asString(context), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    state.checksums?.let { cs ->
                        CopyablePropRow(stringResource(R.string.props_hash_md5), cs.md5, monospace = true, onCopy = ::copyField)
                        if (cs.sha1.isNotBlank()) {
                            CopyablePropRow(stringResource(R.string.props_hash_sha1), cs.sha1, monospace = true, onCopy = ::copyField)
                        }
                        CopyablePropRow(stringResource(R.string.props_hash_sha256), cs.sha256, monospace = true, onCopy = ::copyField)
                        if (cs.crc32.isNotBlank()) {
                            CopyablePropRow(stringResource(R.string.props_hash_crc32), cs.crc32, monospace = true, onCopy = ::copyField)
                        }
                        CopyablePropRow(stringResource(R.string.props_hash_blake3), cs.blake3, monospace = true, onCopy = ::copyField)

                        HorizontalDivider()
                        OutlinedTextField(
                            value = state.comparisonInput,
                            onValueChange = onComparisonInputChange,
                            label = { Text(stringResource(R.string.props_verify_hash_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        state.comparisonResult?.let { res ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (res.isMatch) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (res.isMatch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = if (res.isMatch) {
                                        stringResource(R.string.props_verify_hash_match, res.matchedAlgorithm ?: "Hash")
                                    } else {
                                        stringResource(R.string.props_verify_hash_mismatch)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (res.isMatch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
            if (!node.isDirectory && onOpenVerifySignature != null) {
                FilePropertiesSignatureSection(node = node, onOpenVerifySignature = onOpenVerifySignature)
            }
            if (!node.isDirectory && node.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                com.danielsapps.suite1337.ui.viewer.MediaForensicsCard(
                    localFile = File(node.path),
                    extensionHint = node.name.substringAfterLast('.', "")
                )
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

/**
 * Self-contained wrapper so `MediaViewerScreen` and `ApkInspectAndInstallSheet` can open
 * [FilePropertiesSheet] for any [ExplorerNode] without needing an `ExplorerViewModel`.
 */
@Composable
fun StandaloneFilePropertiesSheet(
    node: ExplorerNode,
    mountRegistry: MountRegistry?,
    onOpenPermissions: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var checksums by remember(node.uriString, node.path) { mutableStateOf<FileChecksums?>(null) }
    var computing by remember(node.uriString, node.path) { mutableStateOf(false) }
    var progress by remember(node.uriString, node.path) { mutableFloatStateOf(0f) }
    var error by remember(node.uriString, node.path) { mutableStateOf<UiText?>(null) }
    var compareInput by remember(node.uriString, node.path) { mutableStateOf("") }
    var compareResult by remember(node.uriString, node.path) { mutableStateOf<HashComparisonResult?>(null) }

    val state = ExplorerPropertiesState(
        node = node,
        isComputingChecksums = computing,
        checksumProgress = progress,
        checksums = checksums,
        checksumError = error,
        comparisonInput = compareInput,
        comparisonResult = compareResult
    )

    FilePropertiesSheet(
        state = state,
        onComparisonInputChange = { raw ->
            compareInput = raw
            compareResult = checksums?.let { ExplorerChecksumEngine.compareHash(it, raw) }
        },
        onCopyNotice = {},
        onOpenPermissions = onOpenPermissions,
        onDismiss = onDismiss,
        onComputeChecksumsNow = {
            if (computing) return@FilePropertiesSheet
            computing = true
            error = null
            scope.launch {
                runCatching {
                    val fs: ExplorerFileSystem? = mountRegistry?.getFileSystem(node.mountId)
                    if (fs != null) {
                        ExplorerChecksumEngine.computeChecksums(fs, node.path, node.sizeBytes) { read, total ->
                            progress = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                        }
                    } else {
                        val file = File(node.path)
                        file.inputStream().use { input ->
                            ExplorerChecksumEngine.computeChecksumsFromStream(input, file.length()) { read, total ->
                                progress = if (total > 0L) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                            }
                        }
                    }
                }.onSuccess { cs ->
                    checksums = cs
                    if (compareInput.isNotBlank()) compareResult = ExplorerChecksumEngine.compareHash(cs, compareInput)
                }.onFailure { err ->
                    error = UiText.DynamicString(err.message ?: err.javaClass.simpleName)
                }
                computing = false
            }
        }
    )
}

@Composable
private fun PropertiesSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun PropRow(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CompositionLocalProvider(
            LocalLayoutDirection provides if (monospace) LayoutDirection.Ltr else LocalLayoutDirection.current
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
                ),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CopyablePropRow(
    label: String,
    value: String,
    monospace: Boolean,
    onCopy: (String, String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CompositionLocalProvider(
                LocalLayoutDirection provides if (monospace) LayoutDirection.Ltr else LocalLayoutDirection.current
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
                    ),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        IconButton(onClick = { onCopy(label, value) }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.props_action_copy_field, label), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun produceLocalSpecs(context: Context, node: ExplorerNode): androidx.compose.runtime.State<List<Pair<String, String>>?> {
    val state = remember(node.path, node.providerType, node.sizeBytes) { mutableStateOf<List<Pair<String, String>>?>(null) }
    LaunchedEffect(node.path, node.providerType, node.sizeBytes) {
        if (node.isDirectory || node.providerType != ExplorerProviderType.LOCAL_DIRECT) return@LaunchedEffect
        val file = File(node.path)
        if (!file.isFile) return@LaunchedEffect
        state.value = withContext(Dispatchers.IO) {
            buildList {
                if (node.isImage) {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
                    if (opts.outWidth > 0 && opts.outHeight > 0) {
                        add("Dimensions" to "${opts.outWidth} × ${opts.outHeight} px")
                    }
                } else if (node.isVideo || node.isAudioLike) {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(file.absolutePath)
                        val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        val br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
                        if (w > 0 && h > 0) add("Resolution" to "${w} × ${h} px")
                        if (durMs > 0L) add("Duration" to String.format(Locale.US, "%d:%02d", durMs / 60_000L, (durMs / 1000L) % 60L))
                        if (br > 0L) add("Bitrate" to "${br / 1000L} kbps")
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { mmr.release() }
                    }
                } else if (node.isAndroidPackage) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        val pi = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                        if (pi != null) {
                            add("Package" to pi.packageName)
                            val vc = pi.longVersionCode
                            add("Version" to "${pi.versionName.orEmpty()} ($vc)")
                            pi.applicationInfo?.let { ai ->
                                add("SDK" to "minSdk ${ai.minSdkVersion} • targetSdk ${ai.targetSdkVersion}")
                            }
                        }
                    }
                }
            }
        }
    }
    return state
}
