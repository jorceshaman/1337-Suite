package com.danielsapps.suite1337.ui.share

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.share.CandidateShareApp
import com.danielsapps.suite1337.core.share.ResolvedShareTarget
import com.danielsapps.suite1337.core.share.ShareDispatcher
import com.danielsapps.suite1337.core.share.SmartShareItemDescriptor
import com.danielsapps.suite1337.core.share.SmartShareOptimizer
import com.danielsapps.suite1337.core.share.SmartShareProgress
import com.danielsapps.suite1337.core.share.SmartShareRequest
import com.danielsapps.suite1337.core.share.SmartShareSizePreset
import com.danielsapps.suite1337.core.share.SmartShareTargetResolver
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Unified Share bottom sheet invoked from Explorer, Gallery, Media Viewer, APK Inspector,
 * and incoming Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share intents.
 *
 * - Smart Auto-Resize is shown **strictly** when every item is eligible media (image, RAW,
 *   video, or audio MIME types). `.apk`, split-APKs, archives, documents, DBs, and mixed selections
 *   never display resize UI and never invoke `MediaInspector` / `MediaJobRouter`.
 * - Eligible media defaults to **Full Size (Original)** inside a compact `ExposedDropdownMenuBox`,
 *   skipping transcoding whenever Full Size is selected or total size already fits the cap.
 * - Lists all qualifying `ACTION_SEND` / `ACTION_SEND_MULTIPLE` apps (unioning MIME types for
 *   `.apk`s so Google Drive *Save to Drive* and cloud/chat/mail apps appear), excluding self and
 *   `*packageinstaller*`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SmartShareBottomSheet(
    uris: List<Uri>,
    inspector: MediaInspector,
    optimizer: SmartShareOptimizer,
    dispatcher: ShareDispatcher,
    settings: AppSettings,
    onDismiss: () -> Unit,
    storage: ScopedMediaStorage? = null,
    onTryRepairUri: ((Uri) -> Unit)? = null,
    onSendViaLocalSend: ((List<Uri>) -> Unit)? = null
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)

    var descriptors by remember(uris) { mutableStateOf<List<SmartShareItemDescriptor>>(emptyList()) }
    var shareTargets by remember(uris) { mutableStateOf<List<ResolvedShareTarget>>(emptyList()) }
    var selectedPreset by remember(uris) { mutableStateOf(SmartShareSizePreset.defaultPreset) }
    var presetMenuExpanded by remember { mutableStateOf(false) }
    var customSizeMbText by remember(uris) { mutableStateOf("10") }
    var stripMetadata by remember(settings.autoStripGpsSerialsOnShare) {
        mutableStateOf(settings.autoStripGpsSerialsOnShare)
    }
    var saveToGallery by remember(settings.saveSmartShareToGalleryDefault) {
        mutableStateOf(settings.saveSmartShareToGalleryDefault)
    }
    var strictSizeCap by remember(settings.strictSizeCapDefault) {
        mutableStateOf(true)
    }
    var launchErrorMessage by remember(uris) { mutableStateOf<String?>(null) }
    var progressState by remember(uris) { mutableStateOf<SmartShareProgress?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var lastTargetApp by remember(uris) { mutableStateOf<CandidateShareApp?>(null) }
    var totalSourceBytes by remember(uris) { mutableLongStateOf(0L) }

    LaunchedEffect(uris) {
        val resolved = withContext(Dispatchers.IO) {
            uris.map { uri -> buildItemDescriptor(context, uri) }
        }
        descriptors = resolved
        totalSourceBytes = resolved.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val targets = withContext(Dispatchers.IO) {
            SmartShareTargetResolver.resolveAndroidShareTargets(
                context = context,
                items = resolved,
                isMultiple = resolved.size > 1
            )
        }
        shareTargets = targets
    }

    val allResizableMedia = remember(descriptors) {
        SmartShareTargetResolver.areAllItemsResizableMedia(descriptors)
    }
    val effectiveMime = remember(descriptors) {
        SmartShareTargetResolver.resolveEffectiveShareMimeType(descriptors)
    }
    val customTargetBytes = remember(customSizeMbText) {
        customSizeMbText.trim().toDoubleOrNull()?.takeIf { it > 0.0 }
            ?.let { (it * SmartShareSizePreset.MB.toDouble()).toLong().coerceAtLeast(64L * 1024L) }
    }
    val needsTranscode = remember(allResizableMedia, selectedPreset, customTargetBytes, totalSourceBytes) {
        SmartShareTargetResolver.shouldTranscodeMedia(
            allResizableMedia = allResizableMedia,
            preset = selectedPreset,
            customTargetBytes = customTargetBytes,
            totalSourceBytes = totalSourceBytes
        )
    }
    val isRunning = progressState is SmartShareProgress.Running

    fun dispatchResolvedUris(
        shareUris: List<Uri>,
        mimeType: String,
        target: CandidateShareApp?
    ) {
        launchErrorMessage = null
        val chooserTitle = resources.getString(R.string.share_sheet_title_generic)
        val ok = runCatching {
            val intent = SmartShareTargetResolver.buildDirectShareIntent(
                uris = shareUris,
                mimeType = mimeType,
                target = target,
                chooserTitle = chooserTitle
            )
            context.startActivity(intent)
        }.isSuccess
        if (!ok) {
            launchErrorMessage = resources.getString(
                R.string.share_open_target_error,
                target?.label ?: chooserTitle
            )
        }
    }

    fun executeShareTo(target: CandidateShareApp?) {
        if (uris.isEmpty() || isRunning) return
        lastTargetApp = target
        launchErrorMessage = null
        activeJob?.cancel()
        if (!needsTranscode) {
            activeJob = scope.launch {
                val safeUris = withContext(Dispatchers.IO) {
                    storage?.cleanupStaleSmartShareFiles()
                    uris.mapIndexed { idx, uri ->
                        val desc = descriptors.getOrNull(idx)
                        val hint = desc?.displayName
                        if (allResizableMedia && stripMetadata) {
                            com.danielsapps.suite1337.core.share.ShareExifScrubber.scrubCopyForShare(
                                context = context,
                                sourceUri = uri,
                                displayName = hint ?: "shared_${idx + 1}.jpg",
                                mimeType = desc?.mimeType ?: effectiveMime
                            )
                        } else {
                            storage?.ensureSmartShareRetentionUri(uri, hint) ?: uri
                        }
                    }
                }
                dispatchResolvedUris(safeUris, effectiveMime, target)
            }
            return
        }

        val platformPreset = selectedPreset.toSharePlatformPreset(customTargetBytes)
        activeJob = scope.launch {
            val req = SmartShareRequest(
                inputUris = uris,
                preset = platformPreset,
                useSafeWhatsAppLimit = false,
                startMs = 0L,
                endMs = null,
                speedFactor = 1.0f,
                stripMetadata = stripMetadata,
                saveToGallery = saveToGallery,
                strictSizeCap = strictSizeCap
            )
            optimizer.optimize(req).collect { prog ->
                progressState = prog
                if (prog is SmartShareProgress.Ready) {
                    dispatchResolvedUris(prog.shareUris, prog.shareMimeType, target)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            activeJob?.cancel()
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (allResizableMedia) R.string.share_sheet_title else R.string.share_sheet_title_generic
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        descriptors.size == 1 -> {
                            val d = descriptors.first()
                            val sizeLabel = if (d.sizeBytes > 0L) {
                                Formatter.formatShortFileSize(context, d.sizeBytes)
                            } else effectiveMime
                            stringResource(R.string.share_non_media_summary, d.displayName, sizeLabel)
                        }
                        descriptors.isNotEmpty() -> {
                            pluralStringResource(R.plurals.gallery_selected_count, descriptors.size, descriptors.size)
                        }
                        else -> pluralStringResource(R.plurals.gallery_selected_count, uris.size, uris.size)
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(
                    onClick = {
                        activeJob?.cancel()
                        onDismiss()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.share_action_close))
                }
            }

            // Smart Auto-Resize controls appear STRICTLY when all shared items are resizable media.
            if (allResizableMedia) {
                ExposedDropdownMenuBox(
                    expanded = presetMenuExpanded && !isRunning,
                    onExpandedChange = { if (!isRunning) presetMenuExpanded = !presetMenuExpanded },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = stringResource(selectedPreset.labelRes),
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        enabled = !isRunning,
                        label = { Text(stringResource(R.string.share_resize_preset_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !isRunning)
                    )
                    ExposedDropdownMenu(
                        expanded = presetMenuExpanded && !isRunning,
                        onDismissRequest = { presetMenuExpanded = false }
                    ) {
                        SmartShareSizePreset.entries.forEach { preset ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(preset.labelRes),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    selectedPreset = preset
                                    presetMenuExpanded = false
                                    progressState = null
                                }
                            )
                        }
                    }
                }

                if (selectedPreset == SmartShareSizePreset.CUSTOM) {
                    OutlinedTextField(
                        value = customSizeMbText,
                        onValueChange = { next ->
                            if (next.length <= 8 && next.all { it.isDigit() || it == '.' }) {
                                customSizeMbText = next
                            }
                        },
                        enabled = !isRunning,
                        singleLine = true,
                        label = { Text(stringResource(R.string.share_custom_size_mb_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val capBytes = selectedPreset.effectiveCapBytes(customTargetBytes)
                val statusNote = when {
                    selectedPreset == SmartShareSizePreset.FULL_SIZE_ORIGINAL && !stripMetadata ->
                        stringResource(R.string.share_original_passthrough_note)
                    capBytes != null && totalSourceBytes in 1L..capBytes && !stripMetadata ->
                        stringResource(R.string.share_already_fits_note, Formatter.formatShortFileSize(context, capBytes))
                    else -> null
                }
                if (statusNote != null) {
                    Text(
                        text = statusNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = stripMetadata,
                        enabled = !isRunning,
                        onCheckedChange = { stripMetadata = it }
                    )
                    Text(
                        text = stringResource(R.string.share_auto_strip_gps_serials),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (needsTranscode) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = saveToGallery,
                            enabled = !isRunning,
                            onCheckedChange = { saveToGallery = it }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.share_save_gallery_check),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = stringResource(R.string.share_save_gallery_sub),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = strictSizeCap,
                            enabled = !isRunning,
                            onCheckedChange = { strictSizeCap = it }
                        )
                        Text(
                            text = stringResource(R.string.share_strict_cap_check),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Progress / Ready / Error feedback
            when (val prog = progressState) {
                is SmartShareProgress.Running -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { prog.percent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(
                                R.string.share_progress_line,
                                prog.statusText.asString(),
                                prog.currentIndex,
                                prog.totalCount,
                                prog.percent
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                is SmartShareProgress.Ready -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.share_ready_title,
                                    Formatter.formatShortFileSize(context, prog.totalOutputBytes)
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            prog.warningText?.let { warn ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(text = warn.asString(), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = { dispatchResolvedUris(prog.shareUris, prog.shareMimeType, lastTargetApp) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null)
                                    Text(
                                        text = stringResource(R.string.share_again),
                                        modifier = Modifier.padding(start = 6.dp)
                                    )
                                }
                                OutlinedButton(
                                    onClick = { dispatchResolvedUris(prog.shareUris, prog.shareMimeType, null) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.share_other_app))
                                }
                            }
                        }
                    }
                }
                is SmartShareProgress.Error -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = prog.messageText.asString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            val firstUri = uris.firstOrNull()
                            if (firstUri != null && allResizableMedia && onTryRepairUri != null) {
                                OutlinedButton(
                                    onClick = {
                                        onDismiss()
                                        onTryRepairUri(firstUri)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(
                                        text = stringResource(R.string.share_try_repair_damaged),
                                        modifier = Modifier.padding(start = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                null -> Unit
            }

            launchErrorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Primary action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { executeShareTo(target = null) },
                    enabled = !isRunning && uris.isNotEmpty(),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Text(
                        text = stringResource(
                            when {
                                isRunning -> R.string.share_optimizing_btn
                                needsTranscode -> R.string.share_optimize_and_share_btn
                                else -> R.string.share_system_sheet_btn
                            }
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (isRunning) {
                    OutlinedButton(
                        onClick = {
                            activeJob?.cancel()
                            progressState = null
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }

            if (onSendViaLocalSend != null && uris.isNotEmpty() && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                OutlinedButton(
                    onClick = {
                        activeJob?.cancel()
                        onSendViaLocalSend(uris)
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.localsend_send_action),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }

            // All qualifying share target apps (Google Drive, cloud, chat, mail — no self, no package installer)
            HorizontalDivider()
            Text(
                text = stringResource(R.string.share_choose_app_heading),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
            if (shareTargets.isEmpty()) {
                Text(
                    text = stringResource(R.string.share_no_matching_apps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    shareTargets.forEach { target ->
                        ShareTargetAppRow(
                            target = target,
                            enabled = !isRunning,
                            onClick = { executeShareTo(target.app) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ShareTargetAppRow(
    target: ResolvedShareTarget,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val iconBitmap = remember(target.app.packageName, target.app.activityName) {
        val info = target.resolveInfo ?: return@remember null
        runCatching {
            info.loadIcon(context.packageManager)?.toBitmap(96, 96)?.asImageBitmap()
        }.getOrNull()
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = target.app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = target.app.packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun buildItemDescriptor(context: Context, uri: Uri): SmartShareItemDescriptor {
    var displayName = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    var sizeBytes = 0L
    var mimeType: String? = null

    if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
        val f = File(uri.path!!)
        displayName = f.name
        sizeBytes = if (f.exists()) f.length() else 0L
    } else if (uri.scheme.equals("content", ignoreCase = true)) {
        mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx).orEmpty()
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                    }
                }
            }
        }
    }

    if (displayName.isBlank()) displayName = "shared_file"
    val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
    if (mimeType.isNullOrBlank() && ext.isNotBlank()) {
        mimeType = when (ext) {
            "apk", "apks", "xapk", "apkm" -> SmartShareTargetResolver.APK_MIME_TYPE
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }
    }
    return SmartShareItemDescriptor(
        uriString = uri.toString(),
        displayName = displayName,
        mimeType = mimeType,
        sizeBytes = sizeBytes
    )
}
