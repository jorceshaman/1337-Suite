package com.danielsapps.suite1337.ui.viewer

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.ExifMetadataInfo
import com.danielsapps.suite1337.core.media.ImageStreamInfo
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.data.local.MediaTagEntity
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Full-featured EXIF, Codec, GPS & Room-backed AI Tag Inspector sheet for [MediaViewerScreen].
 *
 * Includes:
 * - 1-tap **Strip Metadata (EXIF / GPS)** action
 * - **EXIF Date/Time Editor** (`ExifInterface.TAG_DATETIME_ORIGINAL`)
 * - Editable/removable **AI Auto-Tag & User Tag Chips** backed by Room `MediaTagDao`
 * - Full technical codec/stream report + shortcut to Full Media Inspector
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaInfoSheet(
    item: GalleryMediaItem,
    metadata: MediaMetadataInfo?,
    isLoadingMetadata: Boolean,
    tags: List<MediaTagEntity>,
    isAutoTaggerInstalled: Boolean = false,
    isAutoTagging: Boolean = false,
    onAutoTagPhoto: (() -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onStripMetadata: (() -> Unit)?,
    onUpdateExifDateTime: (Long) -> Unit,
    onAddTag: (String) -> Unit,
    onRemoveTag: (String) -> Unit,
    onOpenFullInspector: (() -> Unit)?,
    aiCaption: String? = null,
    aiOcrText: String? = null,
    onOpenVisionAiStudio: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        MediaInfoSheetContent(
            item = item,
            metadata = metadata,
            isLoadingMetadata = isLoadingMetadata,
            tags = tags,
            isAutoTaggerInstalled = isAutoTaggerInstalled,
            isAutoTagging = isAutoTagging,
            onAutoTagPhoto = onAutoTagPhoto,
            onOpenAutoTaggerModels = onOpenAutoTaggerModels,
            onStripMetadata = onStripMetadata,
            onUpdateExifDateTime = onUpdateExifDateTime,
            onAddTag = onAddTag,
            onRemoveTag = onRemoveTag,
            onOpenFullInspector = onOpenFullInspector,
            aiCaption = aiCaption,
            aiOcrText = aiOcrText,
            onOpenVisionAiStudio = onOpenVisionAiStudio
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MediaInfoSheetContent(
    item: GalleryMediaItem,
    metadata: MediaMetadataInfo?,
    isLoadingMetadata: Boolean,
    tags: List<MediaTagEntity>,
    isAutoTaggerInstalled: Boolean = false,
    isAutoTagging: Boolean = false,
    onAutoTagPhoto: (() -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onStripMetadata: (() -> Unit)?,
    onUpdateExifDateTime: (Long) -> Unit,
    onAddTag: (String) -> Unit,
    onRemoveTag: (String) -> Unit,
    onOpenFullInspector: (() -> Unit)?,
    aiCaption: String? = null,
    aiOcrText: String? = null,
    onOpenVisionAiStudio: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var newTagInput by remember { mutableStateOf("") }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val initialTimestampMs = remember(item.id, metadata?.imageStream?.exif?.dateTimeOriginal) {
        parseExifDateTime(metadata?.imageStream?.exif?.dateTimeOriginal)
            ?: item.effectiveDateTakenMs.takeIf { it > 0L }
            ?: System.currentTimeMillis()
    }
    var stagedDateTimeMs by remember(item.id, initialTimestampMs) {
        mutableLongStateOf(initialTimestampMs)
    }

    val exif = metadata?.imageStream?.exif
    val formattedDate = remember(initialTimestampMs) {
        SimpleDateFormat("MMM d, yyyy • HH:mm:ss", Locale.getDefault()).format(Date(initialTimestampMs))
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header row
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.info_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            if (onOpenFullInspector != null) {
                TextButton(
                    onClick = onOpenFullInspector,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.info_full_inspector))
                }
            }
        }

        // File Summary Card
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(
                        R.string.info_folder_summary,
                        item.bucketName,
                        item.relativePath.ifBlank { item.uri.scheme ?: "" }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${item.mimeType} • ${MediaMetadataInfo.formatBytes(item.sizeBytes)}" +
                        if (item.width > 0 && item.height > 0) " • ${item.width}×${item.height}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.info_captured_date, exif?.dateTimeOriginal ?: formattedDate),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                exif?.cameraSummary?.let { cam ->
                    Text(
                        text = stringResource(R.string.info_camera_summary, cam),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                exif?.exposureSummary?.let { exp ->
                    Text(
                        text = stringResource(R.string.info_exposure_summary, exp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val gpsLat = exif?.gpsLatitude
                val gpsLon = exif?.gpsLongitude
                if (exif?.hasGps == true && gpsLat != null && gpsLon != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.info_gps_coords, gpsLat, gpsLon),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Quick Metadata Actions (1-tap Strip EXIF/GPS & EXIF Date/Time Editor)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!item.isVideo && onStripMetadata != null) {
                FilledTonalButton(
                    onClick = onStripMetadata,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.info_action_strip_metadata),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            OutlinedButton(
                onClick = { showDatePicker = true },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CalendarMonth,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.info_action_edit_exif_date),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }

        HorizontalDivider()

        // AI Auto-Tag & Custom Tags section (Room MediaTagDao)
        Text(
            text = stringResource(R.string.info_tags_section_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        if (!item.isVideo && !item.isAudio && (onAutoTagPhoto != null || onOpenAutoTaggerModels != null)) {
            if (isAutoTaggerInstalled && onAutoTagPhoto != null) {
                FilledTonalButton(
                    onClick = onAutoTagPhoto,
                    enabled = !isAutoTagging,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isAutoTagging) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stringResource(R.string.info_auto_tagging_progress),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.info_auto_tag_button),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            } else if (onOpenAutoTaggerModels != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.info_auto_tag_model_required),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.info_auto_tag_model_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onOpenAutoTaggerModels,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.search_download_import_model),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }
        }
        if (!aiCaption.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.info_ai_caption_heading),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = aiCaption,
                style = MaterialTheme.typography.bodySmall
            )
        }
        if (!aiOcrText.isNullOrBlank()) {
            Text(
                text = stringResource(R.string.info_ai_ocr_heading),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = aiOcrText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!item.isVideo && !item.isAudio && onOpenVisionAiStudio != null) {
            OutlinedButton(
                onClick = onOpenVisionAiStudio,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(R.string.info_vision_ai_inspect),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        if (tags.isEmpty()) {
            Text(
                text = stringResource(R.string.info_tags_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                tags.forEach { entity ->
                    val isAi = entity.source == MediaTagEntity.SOURCE_AI
                    val chipText = if (isAi && entity.confidence < 0.999f) {
                        stringResource(
                            R.string.info_ai_tag_confidence,
                            entity.tag,
                            (entity.confidence * 100f).roundToInt()
                        )
                    } else {
                        entity.tag
                    }
                    InputChip(
                        selected = isAi,
                        onClick = { onRemoveTag(entity.tag) },
                        label = {
                            Text(
                                text = chipText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isAi) Icons.Default.AutoAwesome else Icons.AutoMirrored.Filled.Label,
                                contentDescription = stringResource(
                                    if (isAi) R.string.info_ai_tag_desc else R.string.info_custom_tag_desc
                                ),
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.info_remove_tag_desc, entity.tag),
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newTagInput,
                onValueChange = { newTagInput = it },
                label = { Text(stringResource(R.string.info_add_tag_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        val trimmed = newTagInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddTag(trimmed)
                            newTagInput = ""
                        }
                    }
                ),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val trimmed = newTagInput.trim()
                    if (trimmed.isNotEmpty()) {
                        onAddTag(trimmed)
                        newTagInput = ""
                    }
                },
                enabled = newTagInput.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.info_add_tag_desc),
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        HorizontalDivider()

        // Codec & Technical Inspection Report
        Text(
            text = stringResource(R.string.info_technical_details_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        if (isLoadingMetadata) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.info_loading_metadata), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            val report = metadata?.toTechnicalReport()
                ?: stringResource(R.string.info_basic_metadata_only)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = report,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (!item.isVideo && !item.isAudio) {
            MediaForensicsCard(
                localFile = item.uri.path?.takeIf { item.uri.scheme == "file" }?.let { java.io.File(it) },
                contentUri = item.uri.takeIf { item.uri.scheme != "file" },
                extensionHint = item.displayName.substringAfterLast('.', "")
            )
        }
    }

    // Step 1: Date Picker Dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = stagedDateTimeMs)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val selectedUtc = datePickerState.selectedDateMillis
                        if (selectedUtc != null) {
                            val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                                timeInMillis = selectedUtc
                            }
                            val localCal = Calendar.getInstance().apply {
                                timeInMillis = stagedDateTimeMs
                                set(Calendar.YEAR, utcCal.get(Calendar.YEAR))
                                set(Calendar.MONTH, utcCal.get(Calendar.MONTH))
                                set(Calendar.DAY_OF_MONTH, utcCal.get(Calendar.DAY_OF_MONTH))
                            }
                            stagedDateTimeMs = localCal.timeInMillis
                        }
                        showDatePicker = false
                        showTimePicker = true
                    }
                ) {
                    Text(stringResource(R.string.info_dialog_next_time))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Step 2: Time Picker Dialog -> writes TAG_DATETIME_ORIGINAL
    if (showTimePicker) {
        val cal = remember(stagedDateTimeMs) {
            Calendar.getInstance().apply { timeInMillis = stagedDateTimeMs }
        }
        val timePickerState = rememberTimePickerState(
            initialHour = cal.get(Calendar.HOUR_OF_DAY),
            initialMinute = cal.get(Calendar.MINUTE),
            is24Hour = true
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            icon = { Icon(Icons.Default.Schedule, contentDescription = null) },
            title = { Text(stringResource(R.string.info_dialog_capture_time_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TimePicker(state = timePickerState)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val updated = Calendar.getInstance().apply {
                            timeInMillis = stagedDateTimeMs
                            set(Calendar.HOUR_OF_DAY, timePickerState.hour)
                            set(Calendar.MINUTE, timePickerState.minute)
                            set(Calendar.SECOND, 0)
                        }.timeInMillis
                        stagedDateTimeMs = updated
                        showTimePicker = false
                        onUpdateExifDateTime(updated)
                    }
                ) {
                    Text(stringResource(R.string.info_dialog_save_capture_date))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

private fun parseExifDateTime(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time
    }.getOrNull()
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MediaInfoSheetContentPreview() {
    _1337VideoEditorTheme {
        Surface {
            val sampleItem = GalleryMediaItem(
                id = "1",
                mediaStoreId = 1L,
                uri = Uri.parse("content://media/external/images/media/1"),
                displayName = "IMG_20261015_183045_HDR.jpg",
                mimeType = "image/jpeg",
                extension = "jpg",
                bucketId = "camera",
                bucketName = "Camera",
                relativePath = "DCIM/Camera",
                sizeBytes = 4_850_000L,
                dateModifiedSec = 1_760_553_045L,
                dateTakenMs = 1_760_553_045_000L,
                width = 4032,
                height = 3024,
                durationMs = 0L,
                isVideo = false
            )
            val sampleMeta = MediaMetadataInfo(
                uri = sampleItem.uri,
                fileName = sampleItem.displayName,
                fileSizeBytes = sampleItem.sizeBytes,
                containerMimeType = "image/jpeg",
                containerExtension = "jpg",
                durationMs = 0L,
                overallBitrateBps = null,
                videoStream = null,
                audioStream = null,
                imageStream = ImageStreamInfo(
                    formatLabel = "JPEG",
                    width = 4032,
                    height = 3024,
                    colorSpaceName = "Display P3",
                    hasUltraHdrGainmap = true,
                    exif = ExifMetadataInfo(
                        cameraMake = "Google",
                        cameraModel = "Pixel 9 Pro",
                        dateTimeOriginal = "2026:10:15 18:30:45",
                        fNumber = "1.7",
                        exposureTime = "1/240",
                        iso = "64",
                        focalLength = "6.9",
                        gpsLatitude = 37.7749,
                        gpsLongitude = -122.4194
                    )
                )
            )
            MediaInfoSheetContent(
                item = sampleItem,
                metadata = sampleMeta,
                isLoadingMetadata = false,
                tags = listOf(
                    MediaTagEntity(
                        uri = sampleItem.uri.toString(),
                        tag = "sunset",
                        confidence = 0.94f,
                        source = MediaTagEntity.SOURCE_AI
                    ),
                    MediaTagEntity(
                        uri = sampleItem.uri.toString(),
                        tag = "golden gate",
                        confidence = 1.0f,
                        source = MediaTagEntity.SOURCE_USER
                    )
                ),
                onStripMetadata = {},
                onUpdateExifDateTime = {},
                onAddTag = {},
                onRemoveTag = {},
                onOpenFullInspector = {}
            )
        }
    }
}
