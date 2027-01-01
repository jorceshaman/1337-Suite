package com.danielsapps.suite1337.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Healing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MovieFilter
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoFilter
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerConflictPrompt
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.studio.StudioPanel
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExplorerNodeActionSheet(
    node: ExplorerNode,
    settings: AppSettings,
    isDualPane: Boolean,
    isBookmarked: Boolean,
    onDismiss: () -> Unit,
    onOpenFolder: () -> Unit,
    onOpenInNewTab: () -> Unit,
    onOpenInOppositePane: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenInGalleryFolder: () -> Unit,
    onOpenInGalleryViewer: () -> Unit,
    onOpenInMediaStudio: (StudioPanel) -> Unit,
    onOpenInMerger: (() -> Unit)? = null,
    onOpenInRawLutStudio: (() -> Unit)? = null,
    onOpenInLayerPhotoStudio: () -> Unit,
    onOpenInBatchImageStudio: () -> Unit,
    onOpenInMediaPlayer: () -> Unit,
    onOpenInInspector: () -> Unit,
    onOpenInRepair: () -> Unit,
    onOpenInLocalAi: (LocalAiStudioTool) -> Unit,
    onOpenInAiEnhancer: () -> Unit = {},
    onSmartShare: () -> Unit,
    onLocalSend: (() -> Unit)? = null,
    onShareExternal: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onMoveTo: (() -> Unit)? = null,
    onCopyTo: (() -> Unit)? = null,
    onCopyToOppositePane: () -> Unit,
    onMoveToOppositePane: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onProperties: () -> Unit,
    onPermissions: () -> Unit = {},
    onBrowseArchive: () -> Unit = {},
    onExtractArchive: () -> Unit = {},
    onExtractArchiveQuick: () -> Unit = {},
    onCompressSelection: () -> Unit = {},
    onOpenTextEditor: () -> Unit = {},
    onOpenHexViewer: () -> Unit = {},
    onOpenSqliteViewer: () -> Unit = {},
    onOpenPdfViewer: (() -> Unit)? = null,
    onOpenComicReader: (() -> Unit)? = null,
    onOpenEpubReader: (() -> Unit)? = null,
    onImagesToPdf: (() -> Unit)? = null,
    onArchiveToPaperless: (() -> Unit)? = null,
    onInspectApk: () -> Unit = {},
    onInstallApk: (() -> Unit)? = null,
    onBrowseApkAsZip: () -> Unit = {},
    onNextcloudToggleFavorite: (() -> Unit)? = null,
    onNextcloudShareLinks: (() -> Unit)? = null,
    onNextcloudFileVersions: (() -> Unit)? = null,
    onGenerateRecursiveThumbnails: (() -> Unit)? = null,
    onSelectNode: (() -> Unit)? = null,
    onIncludeInGallery: (() -> Unit)? = null,
    isIncludedInGallery: Boolean = false,
    onOpenSpectrogram: (() -> Unit)? = null,
    onSetRingtone: (() -> Unit)? = null,
    onOpenChapterEditor: (() -> Unit)? = null,
    onOpenKeePassVault: (() -> Unit)? = null,
    onEncryptFile: (() -> Unit)? = null,
    onDecryptFile: (() -> Unit)? = null,
    onVerifySignature: (() -> Unit)? = null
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = node.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = node.path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            onSelectNode?.let { select ->
                SheetActionRow(
                    Icons.Rounded.CheckCircle,
                    stringResource(R.string.explorer_action_select_item),
                    onClick = { onDismiss(); select() }
                )
            }

            // Cross-Suite Handoffs
            val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
            val nodeConversionRef = remember(node) {
                com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.fromExplorerNode(node)
            }
            if (conversionLauncher != null &&
                com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(
                    listOf(nodeConversionRef),
                    settings
                )
            ) {
                SheetActionRow(
                    Icons.Rounded.Transform,
                    stringResource(R.string.conversion_action_convert_format),
                    onClick = {
                        onDismiss()
                        conversionLauncher(listOf(nodeConversionRef))
                    }
                )
            }
            val photoStackLauncher = com.danielsapps.suite1337.ui.studio.photo.stack.LocalPhotoStackLauncher.current
            val batchLookLauncher = com.danielsapps.suite1337.ui.studio.photo.stack.LocalBatchApplyLookLauncher.current
            val isImageNode = !node.isDirectory &&
                com.danielsapps.suite1337.core.media.MediaFormatRegistry.resolve(extension = node.extension, mimeType = node.mimeType)?.isImage == true
            if (isImageNode && settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) {
                if (photoStackLauncher != null) {
                    SheetActionRow(
                        Icons.Rounded.AutoAwesome,
                        stringResource(R.string.viewer_action_photo_edit_stack),
                        onClick = {
                            onDismiss()
                            photoStackLauncher(android.net.Uri.parse(node.uriString), null)
                        }
                    )
                }
                if (batchLookLauncher != null) {
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(R.string.pstack_apply_look_action),
                        onClick = {
                            onDismiss()
                            batchLookLauncher(
                                listOf(
                                    com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget(
                                        uriString = node.uriString,
                                        displayName = node.name,
                                        extension = node.extension,
                                        mimeType = node.mimeType,
                                        sizeBytes = node.sizeBytes
                                    )
                                )
                            )
                        }
                    )
                }
            }
            if (node.isDirectory) {
                SheetActionRow(Icons.Rounded.Tab, stringResource(R.string.explorer_dlg_open_folder), onClick = { onDismiss(); onOpenFolder() })
                SheetActionRow(Icons.Rounded.Tab, stringResource(R.string.explorer_dlg_open_new_tab), onClick = { onDismiss(); onOpenInNewTab() })
                if (isDualPane) {
                    SheetActionRow(Icons.Rounded.Tab, stringResource(R.string.explorer_dlg_open_opposite_pane), onClick = { onDismiss(); onOpenInOppositePane() })
                }
                SheetActionRow(
                    Icons.Rounded.Bookmark,
                    stringResource(if (isBookmarked) R.string.explorer_dlg_bookmark_remove else R.string.explorer_dlg_bookmark_add),
                    onClick = { onDismiss(); onToggleBookmark() }
                )
                if (node.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(R.string.explorer_dlg_open_gallery_folder),
                        onClick = { onDismiss(); onOpenInGalleryFolder() }
                    )
                }
                if (onIncludeInGallery != null) {
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(
                            if (isIncludedInGallery) R.string.explorer_action_gallery_settings_remove
                            else R.string.explorer_action_include_in_gallery
                        ),
                        onClick = { onDismiss(); onIncludeInGallery() }
                    )
                }
                if (onGenerateRecursiveThumbnails != null && node.supportsRecursiveThumbnails()) {
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(R.string.recursive_thumbs_action_subfolders),
                        onClick = { onDismiss(); onGenerateRecursiveThumbnails() }
                    )
                }
                if (settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS) &&
                    node.providerType != ExplorerProviderType.ARCHIVE
                ) {
                    SheetActionRow(
                        Icons.Rounded.FolderZip,
                        stringResource(R.string.explorer_dlg_compress_folder),
                        onClick = { onDismiss(); onCompressSelection() }
                    )
                }
            } else {
                // Archive & Power Viewer handoffs
                if (node.isPdf && onOpenPdfViewer != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                    SheetActionRow(
                        Icons.Rounded.PictureAsPdf,
                        stringResource(R.string.explorer_dlg_open_pdf),
                        onClick = { onDismiss(); onOpenPdfViewer() }
                    )
                }
                if (node.isComicArchive && onOpenComicReader != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                    SheetActionRow(
                        Icons.AutoMirrored.Rounded.MenuBook,
                        stringResource(R.string.explorer_dlg_open_comic),
                        onClick = { onDismiss(); onOpenComicReader() }
                    )
                }
                if (node.isEpub && onOpenEpubReader != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                    SheetActionRow(
                        Icons.AutoMirrored.Rounded.MenuBook,
                        stringResource(R.string.explorer_dlg_open_epub),
                        onClick = { onDismiss(); onOpenEpubReader() }
                    )
                }
                if (node.isImage && onImagesToPdf != null && settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                    SheetActionRow(
                        Icons.Rounded.PictureAsPdf,
                        stringResource(R.string.explorer_dlg_images_to_pdf),
                        onClick = { onDismiss(); onImagesToPdf() }
                    )
                }
                if ((node.isPdf || node.isImage) && onArchiveToPaperless != null) {
                    SheetActionRow(
                        Icons.Rounded.CloudUpload,
                        stringResource(R.string.explorer_dlg_archive_paperless),
                        onClick = { onDismiss(); onArchiveToPaperless() }
                    )
                }
                if (node.isArchive && settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                    SheetActionRow(
                        Icons.Rounded.FolderZip,
                        stringResource(
                            if (node.isComicArchive) R.string.explorer_dlg_browse_as_archive
                            else R.string.explorer_dlg_browse_archive
                        ),
                        onClick = { onDismiss(); onBrowseArchive() }
                    )
                    if (node.providerType != ExplorerProviderType.ARCHIVE) {
                        SheetActionRow(
                            Icons.Rounded.Download,
                            stringResource(R.string.explorer_dlg_extract_here),
                            onClick = { onDismiss(); onExtractArchiveQuick() }
                        )
                        SheetActionRow(
                            Icons.Rounded.Download,
                            stringResource(R.string.explorer_dlg_extract_archive),
                            onClick = { onDismiss(); onExtractArchive() }
                        )
                    }
                }
                if (node.isAndroidInstallablePackage) {
                    if (onInstallApk != null) {
                        SheetActionRow(
                            Icons.Rounded.Android,
                            stringResource(R.string.explorer_menu_install_apk),
                            onClick = { onDismiss(); onInstallApk() }
                        )
                    } else if (settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)) {
                        SheetActionRow(
                            Icons.Rounded.Android,
                            stringResource(R.string.explorer_dlg_inspect_apk),
                            onClick = { onDismiss(); onInspectApk() }
                        )
                    }
                    if (settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                        SheetActionRow(
                            Icons.Rounded.FolderZip,
                            stringResource(R.string.explorer_dlg_browse_apk_zip),
                            onClick = { onDismiss(); onBrowseApkAsZip() }
                        )
                    }
                }
                if (node.isSqliteDatabase && settings.isFeatureVisible(AppFeature.SQLITE_APK_INSPECTOR)) {
                    SheetActionRow(
                        Icons.Rounded.TableChart,
                        stringResource(R.string.explorer_dlg_inspect_sqlite),
                        onClick = { onDismiss(); onOpenSqliteViewer() }
                    )
                }
                if (settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR) &&
                    (node.isTextOrCode || node.mimeType.startsWith("text/"))
                ) {
                    SheetActionRow(
                        Icons.Rounded.Code,
                        stringResource(R.string.explorer_dlg_open_text_editor),
                        onClick = { onDismiss(); onOpenTextEditor() }
                    )
                } else if (settings.isFeatureVisible(AppFeature.TEXT_CODE_EDITOR) &&
                    !node.isImage && !node.isVideo && !node.isAudioLike &&
                    !node.isArchive && !node.isAndroidInstallablePackage && !node.isSqliteDatabase &&
                    !node.isPdf && !node.isComicArchive && !node.isEpub &&
                    node.sizeBytes <= 64L * 1024L * 1024L
                ) {
                    SheetActionRow(
                        Icons.Rounded.Code,
                        stringResource(R.string.explorer_dlg_open_plain_text),
                        onClick = { onDismiss(); onOpenTextEditor() }
                    )
                }
                if (settings.isFeatureVisible(AppFeature.HEX_VIEWER)) {
                    SheetActionRow(
                        Icons.Rounded.Memory,
                        stringResource(R.string.explorer_dlg_open_hex),
                        onClick = { onDismiss(); onOpenHexViewer() }
                    )
                }

                // Gallery / Viewer / Player handoffs
                if ((node.isImage || node.isVideo) && node.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(R.string.explorer_dlg_open_gallery_viewer),
                        onClick = { onDismiss(); onOpenInGalleryViewer() }
                    )
                    SheetActionRow(
                        Icons.Rounded.PhotoLibrary,
                        stringResource(R.string.explorer_dlg_open_parent_gallery),
                        onClick = { onDismiss(); onOpenInGalleryFolder() }
                    )
                }

                if ((node.isAudioLike || node.isVideo) && settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                    SheetActionRow(
                        Icons.Rounded.PlayCircle,
                        stringResource(R.string.explorer_dlg_play_media),
                        onClick = { onDismiss(); onOpenInMediaPlayer() }
                    )
                }

                // Media Studio handoffs
                if ((node.isVideo || node.isAudioLike) && settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)) {
                    SheetActionRow(
                        Icons.Rounded.MovieFilter,
                        stringResource(R.string.explorer_dlg_open_studio),
                        onClick = { onDismiss(); onOpenInMediaStudio(StudioPanel.OVERVIEW) }
                    )
                }
                if ((node.isVideo || node.isAudioLike) && onOpenInMerger != null && settings.isFeatureVisible(AppFeature.MERGE)) {
                    SheetActionRow(
                        Icons.AutoMirrored.Rounded.MergeType,
                        stringResource(R.string.merge_explorer_action),
                        onClick = { onDismiss(); onOpenInMerger() }
                    )
                }
                if (node.isAudioLike && settings.isFeatureVisible(AppFeature.AUDIO_LAB)) {
                    SheetActionRow(
                        Icons.Rounded.GraphicEq,
                        stringResource(R.string.explorer_dlg_open_audio_lab),
                        onClick = { onDismiss(); onOpenInMediaStudio(StudioPanel.AUDIO_FX) }
                    )
                }
                if (node.isAudioLike && onOpenSpectrogram != null) {
                    SheetActionRow(
                        Icons.Rounded.GraphicEq,
                        stringResource(R.string.music_spectrogram_btn),
                        onClick = { onDismiss(); onOpenSpectrogram() }
                    )
                }
                if (node.isAudioLike && onSetRingtone != null) {
                    SheetActionRow(
                        Icons.Rounded.PlayCircle,
                        stringResource(R.string.ringtone_dialog_title),
                        onClick = { onDismiss(); onSetRingtone() }
                    )
                }
                if (onOpenChapterEditor != null && node.extension.lowercase(java.util.Locale.US) in setOf("m4b", "m4a", "mp4", "mkv")) {
                    SheetActionRow(
                        Icons.Rounded.EditNote,
                        stringResource(R.string.chapter_editor_title),
                        onClick = { onDismiss(); onOpenChapterEditor() }
                    )
                }
                if (node.providerType == ExplorerProviderType.NEXTCLOUD) {
                    onNextcloudShareLinks?.let { openShares ->
                        SheetActionRow(
                            Icons.Rounded.Link,
                            stringResource(R.string.nextcloud_action_share_links),
                            onClick = { onDismiss(); openShares() }
                        )
                    }
                    onNextcloudToggleFavorite?.let { toggleFav ->
                        SheetActionRow(
                            if (node.isFavorite) {
                                Icons.Rounded.Star
                            } else {
                                Icons.Rounded.StarOutline
                            },
                            stringResource(
                                if (node.isFavorite) {
                                    R.string.nextcloud_action_favorite_remove
                                } else {
                                    R.string.nextcloud_action_favorite_add
                                }
                            ),
                            onClick = { onDismiss(); toggleFav() }
                        )
                    }
                    if (!node.isDirectory && !node.remoteFileId.isNullOrBlank()) {
                        onNextcloudFileVersions?.let { openVersions ->
                            SheetActionRow(
                                Icons.Rounded.History,
                                stringResource(R.string.nextcloud_action_versions),
                                onClick = { onDismiss(); openVersions() }
                            )
                        }
                    }
                }
                if (node.isAudioLike && settings.isFeatureVisible(AppFeature.METADATA_TAGS)) {
                    SheetActionRow(
                        Icons.Rounded.EditNote,
                        stringResource(R.string.explorer_dlg_edit_tags),
                        onClick = { onDismiss(); onOpenInMediaStudio(StudioPanel.TAGS_ART) }
                    )
                }
                if (node.isImage && settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                    SheetActionRow(
                        Icons.Rounded.Layers,
                        stringResource(R.string.explorer_dlg_edit_layer_studio),
                        onClick = { onDismiss(); onOpenInLayerPhotoStudio() }
                    )
                }
                if (node.isImage && onOpenInRawLutStudio != null && settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                    SheetActionRow(
                        Icons.Rounded.PhotoFilter,
                        stringResource(R.string.explorer_action_develop_raw),
                        onClick = { onDismiss(); onOpenInRawLutStudio() }
                    )
                }
                if (node.isImage && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                    SheetActionRow(
                        Icons.Rounded.PhotoFilter,
                        stringResource(R.string.explorer_dlg_open_batch_image),
                        onClick = { onDismiss(); onOpenInBatchImageStudio() }
                    )
                }
                if ((node.isImage || node.isVideo || node.isAudioLike) && settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                    SheetActionRow(
                        Icons.Rounded.Info,
                        stringResource(R.string.explorer_dlg_inspect_media),
                        onClick = { onDismiss(); onOpenInInspector() }
                    )
                }
                if ((node.isImage || node.isVideo || node.isAudioLike) && settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) {
                    SheetActionRow(
                        Icons.Rounded.Healing,
                        stringResource(R.string.explorer_dlg_repair_media),
                        onClick = { onDismiss(); onOpenInRepair() }
                    )
                }

                // Local AI Tools handoffs for images
                if (node.isImage) {
                    val aiTools = buildList {
                        if (settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER)) {
                            add(LocalAiStudioTool.BACKGROUND_REMOVER to Icons.Rounded.PersonRemove)
                        }
                        if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)) {
                            add(LocalAiStudioTool.MAGIC_ERASER to Icons.Rounded.AutoFixHigh)
                        }
                        if (settings.isFeatureVisible(AppFeature.LOCAL_AI_UPSCALER_FACE)) {
                            add(LocalAiStudioTool.UPSCALER_AND_FACE to Icons.Rounded.FaceRetouchingNatural)
                        }
                        if (settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR)) {
                            add(LocalAiStudioTool.OFFLINE_OCR to Icons.Rounded.DocumentScanner)
                        }
                        if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)) {
                            add(LocalAiStudioTool.AUTO_TAGGER to Icons.Rounded.Sell)
                        }
                    }
                    if (aiTools.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.explorer_dlg_local_ai_heading),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                                AssistChip(
                                    onClick = { onDismiss(); onOpenInAiEnhancer() },
                                    label = { Text(stringResource(R.string.explorer_dlg_ai_enhancer)) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                )
                            }
                            aiTools.forEach { (tool, icon) ->
                                AssistChip(
                                    onClick = { onDismiss(); onOpenInLocalAi(tool) },
                                    label = { Text(stringResource(tool.titleRes)) },
                                    leadingIcon = {
                                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                )
                            }
                        }
                    }
                }

                if ((node.isImage || node.isVideo || node.isAudioLike) && settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                    SheetActionRow(
                        Icons.Rounded.AutoAwesome,
                        stringResource(R.string.explorer_dlg_smart_share),
                        onClick = { onDismiss(); onSmartShare() }
                    )
                }
                if (onLocalSend != null && !node.isDirectory && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                    SheetActionRow(
                        Icons.Rounded.Wifi,
                        stringResource(R.string.localsend_send_action),
                        onClick = { onDismiss(); onLocalSend() }
                    )
                }
                SheetActionRow(
                    Icons.AutoMirrored.Rounded.OpenInNew,
                    stringResource(R.string.explorer_dlg_open_external),
                    onClick = { onDismiss(); onShareExternal() }
                )
            }

            HorizontalDivider()

            // File Operations
            SheetActionRow(Icons.Rounded.ContentCopy, stringResource(R.string.explorer_dlg_copy), onClick = { onDismiss(); onCopy() })
            if (onCopyTo != null) {
                SheetActionRow(Icons.Rounded.ContentCopy, stringResource(R.string.explorer_action_copy_to), onClick = { onDismiss(); onCopyTo() })
            }
            if (isDualPane) {
                SheetActionRow(Icons.Rounded.ContentCopy, stringResource(R.string.explorer_dlg_copy_opposite), onClick = { onDismiss(); onCopyToOppositePane() })
            }
            if (node.providerType != ExplorerProviderType.ARCHIVE) {
                SheetActionRow(Icons.Rounded.ContentCut, stringResource(R.string.explorer_dlg_cut), onClick = { onDismiss(); onCut() })
                if (onMoveTo != null) {
                    SheetActionRow(Icons.AutoMirrored.Rounded.DriveFileMove, stringResource(R.string.explorer_action_move_to), onClick = { onDismiss(); onMoveTo() })
                }
                if (isDualPane) {
                    SheetActionRow(Icons.AutoMirrored.Rounded.DriveFileMove, stringResource(R.string.explorer_dlg_move_opposite), onClick = { onDismiss(); onMoveToOppositePane() })
                }
                if (!node.isDirectory && settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
                    SheetActionRow(
                        Icons.Rounded.FolderZip,
                        stringResource(R.string.explorer_dlg_compress_file),
                        onClick = { onDismiss(); onCompressSelection() }
                    )
                }
                if (!node.isDirectory && onOpenKeePassVault != null &&
                    com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isKeepassFileName(node.name) &&
                    settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)
                ) {
                    SheetActionRow(
                        Icons.Rounded.Security,
                        stringResource(R.string.keepass_open_in_vault_action),
                        onClick = { onDismiss(); onOpenKeePassVault() }
                    )
                }
                if (!node.isDirectory && onEncryptFile != null) {
                    SheetActionRow(
                        Icons.Rounded.Security,
                        stringResource(R.string.filecrypto_action_encrypt),
                        onClick = { onDismiss(); onEncryptFile() }
                    )
                }
                if (!node.isDirectory && onDecryptFile != null &&
                    com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isEncryptedFileName(node.name)
                ) {
                    SheetActionRow(
                        Icons.Rounded.Security,
                        stringResource(R.string.filecrypto_action_decrypt),
                        onClick = { onDismiss(); onDecryptFile() }
                    )
                }
                if (!node.isDirectory && onVerifySignature != null) {
                    SheetActionRow(
                        Icons.Rounded.CheckCircle,
                        stringResource(
                            if (com.danielsapps.suite1337.core.security.filecrypto.DetachedSignatureVerifier.isSignatureFileName(node.name)) {
                                R.string.filecrypto_action_verify_sig
                            } else R.string.filecrypto_action_sign_detached
                        ),
                        onClick = { onDismiss(); onVerifySignature() }
                    )
                }
                SheetActionRow(Icons.Rounded.DriveFileRenameOutline, stringResource(R.string.explorer_dlg_rename), onClick = { onDismiss(); onRename() })
            }
            SheetActionRow(Icons.Rounded.Info, stringResource(R.string.explorer_dlg_properties_checksums_full), onClick = { onDismiss(); onProperties() })
            if (node.providerType == ExplorerProviderType.LOCAL_DIRECT ||
                node.providerType == ExplorerProviderType.SHIZUKU ||
                node.providerType == ExplorerProviderType.ROOT
            ) {
                SheetActionRow(Icons.Rounded.Security, stringResource(R.string.explorer_dlg_permissions), onClick = { onDismiss(); onPermissions() })
            }
            if (node.providerType != ExplorerProviderType.ARCHIVE) {
                SheetActionRow(
                    Icons.Rounded.Delete,
                    stringResource(R.string.explorer_dlg_delete),
                    isDestructive = true,
                    onClick = { onDismiss(); onDelete() }
                )
            }
            Spacer(modifier = Modifier.size(12.dp))
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val tint = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = tint,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
