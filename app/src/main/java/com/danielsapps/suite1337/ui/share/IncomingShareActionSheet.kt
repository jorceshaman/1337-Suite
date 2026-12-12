package com.danielsapps.suite1337.ui.share

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.PhotoFilter
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.share.IncomingPayloadKind
import com.danielsapps.suite1337.core.share.IncomingShareBatch
import com.danielsapps.suite1337.core.share.StagedIncomingItem
import com.danielsapps.suite1337.ui.gallery.formatCompactFileSize
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncomingShareActionSheet(
    batch: IncomingShareBatch,
    settings: AppSettings = AppSettings(),
    isSavingCopy: Boolean = false,
    saveStatusMessage: String? = null,
    onPlayOrView: (IncomingShareBatch) -> Unit,
    onOpenInStudio: (IncomingShareBatch) -> Unit,
    onOpenInMerger: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInRawLutStudio: ((IncomingShareBatch) -> Unit)? = null,
    onAiEnhanceImages: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInExplorerOrArchive: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInTextEditor: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInSqliteViewer: ((IncomingShareBatch) -> Unit)? = null,
    onInspectAndInstallApk: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInHexViewer: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInPdfViewer: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInComicReader: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInEpubReader: ((IncomingShareBatch) -> Unit)? = null,
    onConvertImagesToPdf: ((IncomingShareBatch) -> Unit)? = null,
    onConvertFormat: ((IncomingShareBatch) -> Unit)? = null,
    onArchiveToPaperless: ((IncomingShareBatch) -> Unit)? = null,
    onImportOnnxModel: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInLocalAi: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInWorkflow: ((IncomingShareBatch) -> Unit)? = null,
    onUploadToRemote: ((IncomingShareBatch) -> Unit)? = null,
    onSmartShareOptimize: (IncomingShareBatch) -> Unit,
    onInspectMetadata: (IncomingShareBatch) -> Unit,
    onRepairMedia: (IncomingShareBatch) -> Unit,
    onSaveCopyToGallery: (IncomingShareBatch) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        IncomingShareActionContent(
            batch = batch,
            settings = settings,
            isSavingCopy = isSavingCopy,
            saveStatusMessage = saveStatusMessage,
            onPlayOrView = onPlayOrView,
            onOpenInStudio = onOpenInStudio,
            onOpenInMerger = onOpenInMerger,
            onOpenInRawLutStudio = onOpenInRawLutStudio,
            onAiEnhanceImages = onAiEnhanceImages,
            onOpenInExplorerOrArchive = onOpenInExplorerOrArchive,
            onOpenInTextEditor = onOpenInTextEditor,
            onOpenInSqliteViewer = onOpenInSqliteViewer,
            onInspectAndInstallApk = onInspectAndInstallApk,
            onOpenInHexViewer = onOpenInHexViewer,
            onOpenInPdfViewer = onOpenInPdfViewer,
            onOpenInComicReader = onOpenInComicReader,
            onOpenInEpubReader = onOpenInEpubReader,
            onConvertImagesToPdf = onConvertImagesToPdf,
            onConvertFormat = onConvertFormat,
            onArchiveToPaperless = onArchiveToPaperless,
            onImportOnnxModel = onImportOnnxModel,
            onOpenInLocalAi = onOpenInLocalAi,
            onOpenInWorkflow = onOpenInWorkflow,
            onUploadToRemote = onUploadToRemote,
            onSmartShareOptimize = onSmartShareOptimize,
            onInspectMetadata = onInspectMetadata,
            onRepairMedia = onRepairMedia,
            onSaveCopyToGallery = onSaveCopyToGallery,
            onDismiss = onDismiss
        )
    }
}

@Composable
internal fun IncomingShareActionContent(
    batch: IncomingShareBatch,
    settings: AppSettings = AppSettings(),
    isSavingCopy: Boolean = false,
    saveStatusMessage: String? = null,
    onPlayOrView: (IncomingShareBatch) -> Unit,
    onOpenInStudio: (IncomingShareBatch) -> Unit,
    onOpenInMerger: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInRawLutStudio: ((IncomingShareBatch) -> Unit)? = null,
    onAiEnhanceImages: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInExplorerOrArchive: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInTextEditor: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInSqliteViewer: ((IncomingShareBatch) -> Unit)? = null,
    onInspectAndInstallApk: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInHexViewer: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInPdfViewer: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInComicReader: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInEpubReader: ((IncomingShareBatch) -> Unit)? = null,
    onConvertImagesToPdf: ((IncomingShareBatch) -> Unit)? = null,
    onConvertFormat: ((IncomingShareBatch) -> Unit)? = null,
    onArchiveToPaperless: ((IncomingShareBatch) -> Unit)? = null,
    onImportOnnxModel: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInLocalAi: ((IncomingShareBatch) -> Unit)? = null,
    onOpenInWorkflow: ((IncomingShareBatch) -> Unit)? = null,
    onUploadToRemote: ((IncomingShareBatch) -> Unit)? = null,
    onSmartShareOptimize: (IncomingShareBatch) -> Unit,
    onInspectMetadata: (IncomingShareBatch) -> Unit,
    onRepairMedia: (IncomingShareBatch) -> Unit,
    onSaveCopyToGallery: (IncomingShareBatch) -> Unit,
    onDismiss: () -> Unit
) {
    val primary = batch.primaryItem
    val totalBytes = batch.items.sumOf { it.sizeBytes }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.incoming_sheet_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

        if (batch.isStaging) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Text(
                    text = stringResource(R.string.incoming_staging_progress),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else if (batch.errorText != null || primary == null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = batch.errorText?.asString() ?: stringResource(R.string.incoming_error_open_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            // File summary card
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (batch.items.size == 1) {
                            primary.displayName
                        } else {
                            pluralStringResource(
                                R.plurals.incoming_shared_files_summary,
                                batch.items.size,
                                batch.items.size,
                                primary.displayName,
                                batch.items.size - 1
                            )
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.incoming_file_meta_line,
                            stringResource(primary.payloadKind.labelRes),
                            primary.extension.uppercase(Locale.US),
                            formatCompactFileSize(totalBytes)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (saveStatusMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = saveStatusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (onConvertFormat != null &&
                FormatConversionRegistry.canConvert(FormatConversionRegistry.fromIncomingShare(batch), settings)
            ) {
                IncomingActionRow(
                    icon = Icons.Default.Transform,
                    title = stringResource(R.string.conversion_action_convert_format),
                    subtitle = stringResource(R.string.conversion_action_convert_format_cd),
                    onClick = { onConvertFormat(batch) }
                )
            }

            when (primary.payloadKind) {
                IncomingPayloadKind.PDF_DOCUMENT -> {
                    if (onOpenInPdfViewer != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                        IncomingActionRow(
                            icon = Icons.Default.Info,
                            title = stringResource(R.string.incoming_action_open_pdf_title),
                            subtitle = stringResource(R.string.incoming_action_open_pdf_sub),
                            onClick = { onOpenInPdfViewer(batch) }
                        )
                    }
                    if (onArchiveToPaperless != null && settings.isFeatureVisible(AppFeature.PAPERLESS_NGX)) {
                        IncomingActionRow(
                            icon = Icons.Default.CloudUpload,
                            title = stringResource(R.string.incoming_action_archive_paperless_title),
                            subtitle = stringResource(R.string.incoming_action_archive_paperless_sub),
                            onClick = { onArchiveToPaperless(batch) }
                        )
                    }
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_raw_title),
                            subtitle = stringResource(R.string.incoming_action_hex_raw_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                }

                IncomingPayloadKind.COMIC_BOOK -> {
                    if (onOpenInComicReader != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                        IncomingActionRow(
                            icon = Icons.Default.FolderZip,
                            title = stringResource(R.string.incoming_action_open_comic_title),
                            subtitle = stringResource(R.string.incoming_action_open_comic_sub),
                            onClick = { onOpenInComicReader(batch) }
                        )
                    }
                    if (onOpenInExplorerOrArchive != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                        IncomingActionRow(
                            icon = Icons.Default.FolderZip,
                            title = stringResource(R.string.incoming_action_archive_browse_title),
                            subtitle = stringResource(R.string.incoming_action_archive_browse_sub),
                            onClick = { onOpenInExplorerOrArchive(batch) }
                        )
                    }
                }

                IncomingPayloadKind.EPUB_BOOK -> {
                    if (onOpenInEpubReader != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                        IncomingActionRow(
                            icon = Icons.Default.Code,
                            title = stringResource(R.string.incoming_action_open_epub_title),
                            subtitle = stringResource(R.string.incoming_action_open_epub_sub),
                            onClick = { onOpenInEpubReader(batch) }
                        )
                    }
                    if (onOpenInExplorerOrArchive != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                        IncomingActionRow(
                            icon = Icons.Default.FolderZip,
                            title = stringResource(R.string.incoming_action_archive_browse_title),
                            subtitle = stringResource(R.string.incoming_action_archive_browse_sub),
                            onClick = { onOpenInExplorerOrArchive(batch) }
                        )
                    }
                }

                IncomingPayloadKind.ARCHIVE,
                IncomingPayloadKind.ANDROID_APK -> {
                    if (primary.payloadKind == IncomingPayloadKind.ANDROID_APK && onInspectAndInstallApk != null) {
                        IncomingActionRow(
                            icon = Icons.Default.Info,
                            title = stringResource(R.string.explorer_menu_install_apk),
                            subtitle = stringResource(R.string.incoming_action_apk_install_sub),
                            onClick = { onInspectAndInstallApk(batch) }
                        )
                    }
                    if (primary.payloadKind == IncomingPayloadKind.ANDROID_APK &&
                        onOpenInSqliteViewer != null &&
                        settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)
                    ) {
                        IncomingActionRow(
                            icon = Icons.Default.TableChart,
                            title = stringResource(R.string.incoming_action_apk_inspect_title),
                            subtitle = stringResource(R.string.incoming_action_apk_inspect_sub),
                            onClick = { onOpenInSqliteViewer(batch) }
                        )
                    }
                    if (onOpenInExplorerOrArchive != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                        IncomingActionRow(
                            icon = Icons.Default.FolderZip,
                            title = stringResource(
                                if (primary.payloadKind == IncomingPayloadKind.ANDROID_APK) {
                                    R.string.incoming_action_apk_browse_title
                                } else {
                                    R.string.incoming_action_archive_browse_title
                                }
                            ),
                            subtitle = stringResource(R.string.incoming_action_archive_browse_sub),
                            onClick = { onOpenInExplorerOrArchive(batch) }
                        )
                    }
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_raw_title),
                            subtitle = stringResource(R.string.incoming_action_hex_raw_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                }

                IncomingPayloadKind.SQLITE_DB -> {
                    if (onOpenInSqliteViewer != null && settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)) {
                        IncomingActionRow(
                            icon = Icons.Default.TableChart,
                            title = stringResource(R.string.incoming_action_sqlite_title),
                            subtitle = stringResource(R.string.incoming_action_sqlite_sub),
                            onClick = { onOpenInSqliteViewer(batch) }
                        )
                    }
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_title),
                            subtitle = stringResource(R.string.incoming_action_hex_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                }

                IncomingPayloadKind.TEXT_OR_CODE -> {
                    if (onOpenInTextEditor != null && settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                        IncomingActionRow(
                            icon = Icons.Default.Code,
                            title = stringResource(R.string.incoming_action_text_title),
                            subtitle = stringResource(R.string.incoming_action_text_sub),
                            onClick = { onOpenInTextEditor(batch) }
                        )
                    }
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_title),
                            subtitle = stringResource(R.string.incoming_action_hex_utf8_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                }

                IncomingPayloadKind.ONNX_MODEL,
                IncomingPayloadKind.CUSTOM_AI_WEIGHTS -> {
                    if (onImportOnnxModel != null && settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                        IncomingActionRow(
                            icon = Icons.Default.Memory,
                            title = stringResource(R.string.incoming_action_onnx_import_title),
                            subtitle = stringResource(R.string.incoming_action_onnx_import_sub),
                            onClick = { onImportOnnxModel(batch) }
                        )
                    }
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_model_title),
                            subtitle = stringResource(R.string.incoming_action_hex_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                }

                IncomingPayloadKind.BINARY_HEX -> {
                    if (onOpenInHexViewer != null && settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                        IncomingActionRow(
                            icon = Icons.Default.DataObject,
                            title = stringResource(R.string.incoming_action_hex_title),
                            subtitle = stringResource(R.string.incoming_action_hex_signature_sub),
                            onClick = { onOpenInHexViewer(batch) }
                        )
                    }
                    if (onOpenInTextEditor != null && settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR)) {
                        IncomingActionRow(
                            icon = Icons.Default.Code,
                            title = stringResource(R.string.incoming_action_try_text_title),
                            subtitle = stringResource(R.string.incoming_action_try_text_sub),
                            onClick = { onOpenInTextEditor(batch) }
                        )
                    }
                    if (settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                        IncomingActionRow(
                            icon = Icons.Default.PlayArrow,
                            title = stringResource(R.string.incoming_action_try_player_title),
                            subtitle = stringResource(R.string.incoming_action_try_player_sub),
                            onClick = { onPlayOrView(batch) }
                        )
                    }
                }

                IncomingPayloadKind.IMAGE,
                IncomingPayloadKind.SVG_OR_ANIMATED_IMAGE,
                IncomingPayloadKind.VIDEO,
                IncomingPayloadKind.AUDIO_OR_TRACKER_MIDI -> {
                    val canViewOrPlay = when {
                        primary.isImage -> true
                        primary.isAudioLike -> settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) ||
                            settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)
                        else -> settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)
                    }
                    if (canViewOrPlay) {
                        IncomingActionRow(
                            icon = Icons.Default.PlayArrow,
                            title = stringResource(
                                if (primary.isImage) {
                                    R.string.incoming_action_view_photo_title
                                } else {
                                    R.string.incoming_action_play_media_title
                                }
                            ),
                            subtitle = stringResource(
                                if (primary.isImage) {
                                    R.string.incoming_action_view_photo_sub
                                } else {
                                    R.string.incoming_action_play_media_sub
                                }
                            ),
                            onClick = { onPlayOrView(batch) }
                        )
                    }

                    val canOpenStudio = when {
                        primary.isVideo -> settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)
                        primary.isAudioLike -> settings.isFeatureVisible(AppFeature.AUDIO_LAB) ||
                            settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)
                        else -> settings.isFeatureVisible(AppFeature.BATCH_IMAGE)
                    }
                    if (canOpenStudio) {
                        IncomingActionRow(
                            icon = Icons.Default.Edit,
                            title = stringResource(R.string.incoming_action_studio_title),
                            subtitle = stringResource(
                                when {
                                    primary.isVideo -> R.string.incoming_action_studio_video_sub
                                    primary.isAudioLike -> R.string.incoming_action_studio_audio_sub
                                    else -> R.string.incoming_action_studio_image_sub
                                }
                            ),
                            onClick = { onOpenInStudio(batch) }
                        )
                    }

                    if (batch.items.any { it.isVideo || it.isAudioLike } &&
                        onOpenInMerger != null &&
                        settings.isFeatureVisible(AppFeature.MERGE)
                    ) {
                        IncomingActionRow(
                            icon = Icons.AutoMirrored.Filled.MergeType,
                            title = stringResource(R.string.merge_incoming_title),
                            subtitle = stringResource(R.string.merge_incoming_sub),
                            onClick = { onOpenInMerger(batch) }
                        )
                    }

                    if (primary.isImage &&
                        onOpenInRawLutStudio != null &&
                        settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)
                    ) {
                        IncomingActionRow(
                            icon = Icons.Default.PhotoFilter,
                            title = stringResource(R.string.incoming_action_raw_title),
                            subtitle = stringResource(R.string.incoming_action_raw_sub),
                            onClick = { onOpenInRawLutStudio(batch) }
                        )
                    }

                    if (batch.items.any { it.isImage } &&
                        onAiEnhanceImages != null &&
                        settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)
                    ) {
                        IncomingActionRow(
                            icon = Icons.Default.AutoFixHigh,
                            title = stringResource(R.string.incoming_action_ai_enhancer_title),
                            subtitle = stringResource(R.string.incoming_action_ai_enhancer_sub),
                            onClick = { onAiEnhanceImages(batch) }
                        )
                    }

                    val anyLocalAiVisible = listOf(
                        AppFeature.LOCAL_AI_BG_REMOVER,
                        AppFeature.LOCAL_AI_MAGIC_ERASER,
                        AppFeature.LOCAL_AI_UPSCALER_FACE,
                        AppFeature.LOCAL_AI_OCR,
                        AppFeature.LOCAL_AI_AUTO_TAGGING
                    ).any { settings.isFeatureVisible(it) }
                    if (primary.isImage && onOpenInLocalAi != null && anyLocalAiVisible) {
                        IncomingActionRow(
                            icon = Icons.Default.AutoAwesome,
                            title = stringResource(R.string.incoming_action_local_ai_title),
                            subtitle = stringResource(R.string.incoming_action_local_ai_sub),
                            onClick = { onOpenInLocalAi(batch) }
                        )
                    }

                    if (primary.isImage && onOpenInWorkflow != null && settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)) {
                        IncomingActionRow(
                            icon = Icons.Default.AccountTree,
                            title = stringResource(R.string.incoming_action_workflow_title),
                            subtitle = stringResource(R.string.incoming_action_workflow_sub),
                            onClick = { onOpenInWorkflow(batch) }
                        )
                    }

                    if (batch.items.any { it.isImage } &&
                        onConvertImagesToPdf != null &&
                        settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)
                    ) {
                        IncomingActionRow(
                            icon = Icons.Default.SaveAlt,
                            title = stringResource(R.string.incoming_action_images_to_pdf_title),
                            subtitle = stringResource(R.string.incoming_action_images_to_pdf_sub),
                            onClick = { onConvertImagesToPdf(batch) }
                        )
                    }

                    if (primary.isImage &&
                        onArchiveToPaperless != null &&
                        settings.isFeatureVisible(AppFeature.PAPERLESS_NGX)
                    ) {
                        IncomingActionRow(
                            icon = Icons.Default.CloudUpload,
                            title = stringResource(R.string.incoming_action_archive_paperless_title),
                            subtitle = stringResource(R.string.incoming_action_archive_paperless_sub),
                            onClick = { onArchiveToPaperless(batch) }
                        )
                    }

                    if (settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                        IncomingActionRow(
                            icon = Icons.Default.Compress,
                            title = stringResource(R.string.incoming_action_smart_share_title),
                            subtitle = stringResource(R.string.incoming_action_smart_share_sub),
                            onClick = { onSmartShareOptimize(batch) }
                        )
                    }

                    if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                        IncomingActionRow(
                            icon = Icons.Default.Info,
                            title = stringResource(R.string.incoming_action_inspect_meta_title),
                            subtitle = stringResource(R.string.incoming_action_inspect_meta_sub),
                            onClick = { onInspectMetadata(batch) }
                        )
                    }

                    if (settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) {
                        IncomingActionRow(
                            icon = Icons.Default.Healing,
                            title = stringResource(R.string.incoming_action_repair_title),
                            subtitle = stringResource(R.string.incoming_action_repair_sub),
                            onClick = { onRepairMedia(batch) }
                        )
                    }
                }
            }

            if (onUploadToRemote != null) {
                IncomingActionRow(
                    icon = Icons.Default.CloudUpload,
                    title = stringResource(R.string.incoming_action_upload_remote_title),
                    subtitle = stringResource(R.string.incoming_action_upload_remote_sub),
                    onClick = { onUploadToRemote(batch) }
                )
            }

            if (primary.isMedia || primary.payloadKind == IncomingPayloadKind.ARCHIVE) {
                IncomingActionRow(
                    icon = Icons.Default.SaveAlt,
                    title = stringResource(
                        if (isSavingCopy) {
                            R.string.incoming_action_saving_copy
                        } else {
                            R.string.incoming_action_save_copy_title
                        }
                    ),
                    subtitle = stringResource(
                        R.string.incoming_action_save_copy_sub,
                        stringResource(R.string.app_name_short)
                    ),
                    enabled = !isSavingCopy,
                    onClick = { onSaveCopyToGallery(batch) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun IncomingActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

