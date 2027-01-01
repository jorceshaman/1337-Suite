package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContactPage
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionState
import com.danielsapps.suite1337.ui.camera.photoscan.PhotoScanReviewSheet
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.documents.scanner.DocumentScanFilter
import com.danielsapps.suite1337.core.pdf.scanner.BookReadingOrder
import com.danielsapps.suite1337.core.pdf.scanner.ScannerCapturePreset
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.scanner.BusinessCardVcfSheet
import com.danielsapps.suite1337.ui.scanner.FindGalleryDocumentsSheet
import com.danielsapps.suite1337.ui.scanner.LiveAutoscanCameraPane
import com.danielsapps.suite1337.ui.scanner.MagneticLoupeAndBrushCanvas
import com.danielsapps.suite1337.ui.scanner.ScannerCanvasEditMode
import com.danielsapps.suite1337.ui.scanner.ScannerCleanupAndBrushControls
import com.danielsapps.suite1337.ui.scanner.ScannerStampAndLayoutOptionsCard
import com.danielsapps.suite1337.ui.scanner.presetLabelRes
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentScannerScreen(
    viewModel: DocumentScannerViewModel,
    isPaperlessConfigured: Boolean = false,
    onOpenExportedPdf: (Uri) -> Unit = {},
    onArchiveToPaperless: ((File, String) -> Unit)? = null,
    onOpenAiEnhancer: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val photoScanState = viewModel.photoScanCoordinator?.state?.collectAsStateWithLifecycle()?.value
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    LaunchedEffect(photoScanState?.dotCompletedTick) {
        if ((photoScanState?.dotCompletedTick ?: 0L) > 0L) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    val snackbarHostState = remember { SnackbarHostState() }

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var pendingSystemPhotoFile by remember { mutableStateOf<File?>(null) }
    var showWatermarkSheet by remember { mutableStateOf(false) }
    var showOfficeExportSheet by remember { mutableStateOf(false) }
    var showGalleryFinderSheet by remember { mutableStateOf(false) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted) viewModel.setCameraOpen(true)
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { ok ->
        val file = pendingSystemPhotoFile
        pendingSystemPhotoFile = null
        if (ok && file != null && file.isFile) viewModel.importImageUris(listOf(Uri.fromFile(file)))
    }

    val importImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importImageUris(uris)
    }

    fun launchSystemCamera() {
        runCatching {
            val dir = File(context.cacheDir, "smart_share").apply { mkdirs() }
            val photoFile = File(dir, "scan_${System.currentTimeMillis()}.jpg")
            pendingSystemPhotoFile = photoFile
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photoFile)
            markTransientLaunch()
            takePictureLauncher.launch(uri)
        }.onFailure {
            viewModel.showError(UiText.StringResource(R.string.doc_scan_camera_error))
        }
    }

    LaunchedEffect(state.statusMessage, state.exportedPdfUri) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        val openLabel = if (state.exportedPdfUri != null) resources.getString(R.string.doc_scan_open_pdf_btn) else null
        val res = snackbarHostState.showSnackbar(message = msg.asString(context), actionLabel = openLabel)
        viewModel.clearStatusMessage()
        if (res == SnackbarResult.ActionPerformed) state.exportedPdfUri?.let(onOpenExportedPdf)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.doc_scan_title),
                subtitle = if (state.pages.isNotEmpty()) {
                    pluralStringResource(R.plurals.doc_scan_page_count, state.pages.size, state.pages.size)
                } else {
                    stringResource(R.string.doc_scan_subtitle)
                },
                onBack = onBack,
                actions = {
                    if (state.pages.isNotEmpty()) {
                        IconButton(onClick = { markTransientLaunch(); viewModel.printScannedPages(context) }) {
                            Icon(Icons.Rounded.Print, contentDescription = stringResource(R.string.pdf_print_menu_item))
                        }
                        IconButton(onClick = { if (hasCameraPerm) viewModel.setCameraOpen(true) else launchSystemCamera() }) {
                            Icon(Icons.Rounded.AddAPhoto, contentDescription = stringResource(R.string.doc_scan_add_more_btn))
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).navigationBarsPadding()) {
            when {
                state.isCameraOpen && hasCameraPerm -> {
                    LiveAutoscanCameraPane(
                        activePreset = state.capturePreset,
                        autoTriggerMode = state.autoTriggerMode,
                        bookReadingOrder = state.bookReadingOrder,
                        capturedPageCount = state.pages.size,
                        onSelectPreset = viewModel::selectCapturePreset,
                        onSelectTriggerMode = viewModel::selectAutoTriggerMode,
                        onSelectBookReadingOrder = viewModel::selectBookReadingOrder,
                        onBitmapCaptured = viewModel::addCapturedBitmap,
                        onError = {
                            viewModel.setCameraOpen(false)
                            viewModel.showError(UiText.StringResource(R.string.doc_scan_camera_error))
                        },
                        onClose = {
                            viewModel.photoScanCoordinator?.resetSession()
                            viewModel.setCameraOpen(false)
                        },
                        isPhotoScanEnabled = state.isPhotoScanEnabled,
                        photoScanState = photoScanState,
                        onTogglePhotoScanGlareRemoval = { viewModel.photoScanCoordinator?.toggleGlareRemoval() },
                        onPhotoScanPreviewLuma = { l, w, h, ts, p, r ->
                            viewModel.photoScanCoordinator?.onPreviewLuma(l, w, h, ts, p, r)
                        },
                        onPhotoScanOrientationChanged = { p, r ->
                            viewModel.photoScanCoordinator?.updateLatestOrientation(p, r)
                        },
                        onPhotoScanAutoCaptureDispatched = { dotIdx ->
                            viewModel.photoScanCoordinator?.markAutoCaptureDispatched(dotIdx)
                        },
                        onPhotoScanBitmapCaptured = { bmp ->
                            viewModel.photoScanCoordinator?.onBitmapFrameCaptured(bmp)
                        },
                        onCancelPhotoScan = { viewModel.photoScanCoordinator?.resetSession() },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                state.pages.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(Icons.Rounded.DocumentScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
                        Text(stringResource(R.string.doc_scan_camera_perm_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.doc_scan_camera_perm_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SettingsDropdownRow(
                            title = stringResource(R.string.doc_scan_preset_label),
                            options = ScannerCapturePreset.entries.filter {
                                it != ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE || state.isPhotoScanEnabled
                            },
                            selectedOption = state.capturePreset,
                            optionLabel = { resources.getString(presetLabelRes(it)) },
                            onOptionSelected = viewModel::selectCapturePreset
                        )
                        Spacer(Modifier.heightIn(min = 2.dp))
                        Button(
                            onClick = { if (hasCameraPerm) viewModel.setCameraOpen(true) else cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Rounded.CameraAlt, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.doc_scan_grant_camera_btn))
                        }
                        OutlinedButton(onClick = ::launchSystemCamera, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                            Icon(Icons.Rounded.AddAPhoto, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.doc_scan_system_camera_btn))
                        }
                        OutlinedButton(
                            onClick = { markTransientLaunch(); importImagesLauncher.launch("image/*") },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Rounded.Collections, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.doc_scan_import_photos_btn))
                        }
                        OutlinedButton(
                            onClick = {
                                showGalleryFinderSheet = true
                                viewModel.scanGalleryForDocuments()
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        ) {
                            Icon(Icons.Rounded.FindInPage, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.doc_scan_find_gallery_btn))
                        }
                    }
                }

                else -> {
                    val activePage = state.activePage
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SettingsDropdownRow(
                            title = stringResource(R.string.doc_scan_preset_label),
                            options = ScannerCapturePreset.entries.filter {
                                it != ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE || state.isPhotoScanEnabled
                            },
                            selectedOption = state.capturePreset,
                            optionLabel = { resources.getString(presetLabelRes(it)) },
                            onOptionSelected = viewModel::selectCapturePreset
                        )

                        if (activePage != null) {
                            MagneticLoupeAndBrushCanvas(
                                pageId = activePage.id,
                                sourceBitmap = activePage.sourceBitmap,
                                displayBitmap = state.previewBitmap ?: activePage.sourceBitmap,
                                quad = activePage.quad,
                                editMode = state.canvasEditMode,
                                eraseStrokes = activePage.eraseStrokes,
                                brushRadiusNorm = state.brushRadiusNorm,
                                onCornerChanged = viewModel::updateActiveCorner,
                                onAddEraseStroke = viewModel::addEraseStroke
                            )

                            // Mode strip: Corners (Loupe) / Erase Brush / Preview
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = state.canvasEditMode == ScannerCanvasEditMode.CORNERS,
                                    onClick = { viewModel.setCanvasEditMode(ScannerCanvasEditMode.CORNERS) },
                                    label = { Text(stringResource(R.string.doc_scan_mode_corners)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = state.canvasEditMode == ScannerCanvasEditMode.ERASE_BRUSH,
                                    onClick = { viewModel.setCanvasEditMode(ScannerCanvasEditMode.ERASE_BRUSH) },
                                    label = { Text(stringResource(R.string.doc_scan_mode_brush)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = state.canvasEditMode == ScannerCanvasEditMode.PREVIEW,
                                    onClick = { viewModel.setCanvasEditMode(ScannerCanvasEditMode.PREVIEW) },
                                    label = { Text(stringResource(R.string.doc_scan_mode_preview)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                OutlinedButton(onClick = viewModel::autoDetectActivePage, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.doc_scan_auto_detect_btn))
                                }
                                OutlinedButton(onClick = viewModel::setFullPageQuad, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.doc_scan_full_page_btn))
                                }
                                OutlinedButton(onClick = viewModel::rotateActivePage, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.doc_scan_rotate_btn))
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (hasCameraPerm) viewModel.setCameraOpen(true, retakePageIndex = state.activePageIndex)
                                        else launchSystemCamera()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text(stringResource(R.string.doc_scan_retake_btn)) }
                            }

                            ScannerCleanupAndBrushControls(
                                editMode = state.canvasEditMode,
                                brushRadiusNorm = state.brushRadiusNorm,
                                hasBrushStrokes = activePage.eraseStrokes.isNotEmpty(),
                                autoRemoveFingers = activePage.autoRemoveFingers,
                                eraseHandwriting = activePage.eraseHandwriting,
                                onBrushRadiusChange = viewModel::setBrushRadiusNorm,
                                onUndoBrush = viewModel::undoEraseStroke,
                                onClearBrush = viewModel::clearEraseStrokes,
                                onToggleAutoRemoveFingers = viewModel::toggleAutoRemoveFingers,
                                onToggleEraseHandwriting = viewModel::toggleEraseHandwriting
                            )

                            // Filter presets (6)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    DocumentScanFilter.MAGIC_COLOR to R.string.doc_scan_filter_magic_color,
                                    DocumentScanFilter.BLACK_AND_WHITE to R.string.doc_scan_filter_bw,
                                    DocumentScanFilter.GRAYSCALE to R.string.doc_scan_filter_grayscale,
                                    DocumentScanFilter.WARM_PAPER to R.string.doc_scan_filter_warm_paper,
                                    DocumentScanFilter.WHITEBOARD to R.string.doc_scan_filter_whiteboard,
                                    DocumentScanFilter.ORIGINAL to R.string.doc_scan_filter_original
                                ).forEach { (filter, labelRes) ->
                                    FilterChip(
                                        selected = activePage.filter == filter,
                                        onClick = { viewModel.setFilter(filter) },
                                        label = { Text(stringResource(labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }

                            // Pro cleanup toggles: Shadow & Glare, Bleed-Through, Screen Moiré
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = activePage.cleanupOptions.removeShadowsAndGlare,
                                    onClick = viewModel::toggleShadowGlareRemoval,
                                    label = { Text(stringResource(R.string.doc_scan_cleanup_shadow_glare)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = activePage.cleanupOptions.suppressBleedThrough,
                                    onClick = viewModel::toggleBleedThroughSuppression,
                                    label = { Text(stringResource(R.string.doc_scan_cleanup_bleed_through)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = activePage.cleanupOptions.removeScreenMoire,
                                    onClick = viewModel::toggleScreenMoireRemoval,
                                    label = { Text(stringResource(R.string.doc_scan_cleanup_screen_moire)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }

                            // Preset-specific action bar
                            when (state.capturePreset) {
                                ScannerCapturePreset.BOOK_DUAL_PAGE -> {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        SettingsDropdownRow(
                                            title = stringResource(R.string.doc_scan_book_order_label),
                                            options = BookReadingOrder.entries.toList(),
                                            selectedOption = state.bookReadingOrder,
                                            optionLabel = { resources.getString(if (it == BookReadingOrder.RTL) R.string.doc_scan_book_rtl else R.string.doc_scan_book_ltr) },
                                            onOptionSelected = viewModel::selectBookReadingOrder
                                        )
                                        FilterChip(
                                            selected = state.applyCurvedDewarp,
                                            onClick = { viewModel.setApplyCurvedDewarp(!state.applyCurvedDewarp) },
                                            label = { Text(stringResource(R.string.doc_scan_book_dewarp_toggle)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                        Button(
                                            enabled = !state.isExporting,
                                            onClick = viewModel::splitActiveBookSpread,
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) { Text(stringResource(R.string.doc_scan_book_split_btn)) }
                                    }
                                }
                                ScannerCapturePreset.ID_PASSPORT_CARD -> Button(
                                    enabled = !state.isExporting,
                                    onClick = viewModel::composeIdCardSheet,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) { Text(stringResource(R.string.doc_scan_id_compose_btn)) }
                                ScannerCapturePreset.MULTI_ITEM_COLLAGE -> Button(
                                    enabled = !state.isExporting && state.pages.size >= 2,
                                    onClick = viewModel::composeMultiCardCollageSheet,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) { Text(stringResource(R.string.doc_scan_collage_compose_btn, state.pages.size.coerceAtMost(8))) }
                                ScannerCapturePreset.BUSINESS_CARD_VCF -> Button(
                                    enabled = !state.isExtractingBusinessCard && !state.isExporting,
                                    onClick = viewModel::extractBusinessCardVcf,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) {
                                    if (state.isExtractingBusinessCard) CircularProgressIndicator(Modifier.size(18.dp))
                                    else {
                                        Icon(Icons.Rounded.ContactPage, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.doc_scan_vcard_extract_btn))
                                    }
                                }
                                else -> Unit
                            }
                        }

                        // Thumbnail batch strip
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            itemsIndexed(state.pages, key = { _, p -> p.id }) { idx, page ->
                                val selected = idx == state.activePageIndex
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    tonalElevation = if (selected) 4.dp else 1.dp,
                                    modifier = Modifier
                                        .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                                        .clickable { viewModel.selectPage(idx) }
                                        .padding(6.dp)
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        if (!page.sourceBitmap.isRecycled) {
                                            Image(page.sourceBitmap.asImageBitmap(), stringResource(R.string.doc_scan_page_chip, idx + 1), contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp, 82.dp))
                                        }
                                        Text(stringResource(R.string.doc_scan_page_chip, idx + 1), style = MaterialTheme.typography.labelSmall)
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                            IconButton(onClick = { viewModel.movePage(idx, -1) }, enabled = idx > 0, modifier = Modifier.size(48.dp)) {
                                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.doc_scan_move_prev_cd), Modifier.size(16.dp))
                                            }
                                            IconButton(onClick = { viewModel.deletePage(idx) }, modifier = Modifier.size(48.dp)) {
                                                Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.doc_scan_delete_page_cd), Modifier.size(16.dp))
                                            }
                                            IconButton(onClick = { viewModel.movePage(idx, 1) }, enabled = idx < state.pages.lastIndex, modifier = Modifier.size(48.dp)) {
                                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.doc_scan_move_next_cd), Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.documentTitle,
                            onValueChange = viewModel::setDocumentTitle,
                            label = { Text(stringResource(R.string.doc_scan_doc_title_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        ScannerStampAndLayoutOptionsCard(
                            stampConfig = state.stampConfig,
                            sheetSizePreset = state.sheetSizePreset,
                            idStandard = state.idCardStandard,
                            idAddAntiCopyWatermark = state.idAntiCopyWatermark,
                            showIdControls = state.capturePreset == ScannerCapturePreset.ID_PASSPORT_CARD,
                            showSheetSize = state.capturePreset in setOf(ScannerCapturePreset.ID_PASSPORT_CARD, ScannerCapturePreset.MULTI_ITEM_COLLAGE),
                            onStampConfigChange = viewModel::setStampConfig,
                            onSheetSizeChange = viewModel::setSheetSizePreset,
                            onIdStandardChange = viewModel::setIdCardStandard,
                            onIdWatermarkToggle = viewModel::setIdAntiCopyWatermark
                        )

                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.doc_scan_cleanup_lama_toggle), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            SuiteSwitch(checked = state.preferLamaInpaint, onCheckedChange = viewModel::setPreferLamaInpaint)
                        }
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(stringResource(R.string.doc_scan_ocr_toggle_title), style = MaterialTheme.typography.bodyMedium)
                                Text(stringResource(R.string.doc_scan_ocr_toggle_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SuiteSwitch(checked = state.embedOcrTextLayer, onCheckedChange = viewModel::setEmbedOcrTextLayer)
                        }
                        if (state.ocrModelMissingNotice) {
                            Text(stringResource(R.string.doc_scan_ocr_missing_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        }
                        if (state.isExporting) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                CircularProgressIndicator(Modifier.size(20.dp))
                                Text(state.progressText?.asString() ?: stringResource(R.string.doc_scan_processing), style = MaterialTheme.typography.bodyMedium)
                            }
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(onClick = { viewModel.exportPdf() }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.PictureAsPdf, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.doc_scan_save_pdf_btn))
                            }
                            OutlinedButton(onClick = { viewModel.exportScansToDocx(state.documentTitle, OcrScript.ENGLISH) }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.doc_scan_export_docx_btn))
                            }
                            OutlinedButton(onClick = { viewModel.exportScansToXlsx(state.documentTitle, OcrScript.ENGLISH) }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.doc_scan_export_xlsx_btn))
                            }
                            if (isPaperlessConfigured && onArchiveToPaperless != null) {
                                Button(onClick = { viewModel.exportPdf(onCompleteArchive = onArchiveToPaperless) }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.CloudUpload, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.doc_scan_archive_paperless_btn))
                                }
                            }
                            OutlinedButton(onClick = { showWatermarkSheet = true }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.pdf_wm_menu_item))
                            }
                            OutlinedButton(onClick = { showOfficeExportSheet = true }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Slideshow, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.pdf_pptx_long_menu_item))
                            }
                            OutlinedButton(onClick = { showGalleryFinderSheet = true; viewModel.scanGalleryForDocuments() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.FindInPage, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.doc_scan_find_gallery_btn))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showWatermarkSheet) {
        PdfWatermarkAndBatesSheet(
            baseFileName = state.documentTitle,
            pageCount = state.pages.size,
            isBusy = state.isExporting,
            lastExportedUri = state.exportedPdfUri,
            onApply = { wm, num, _, name -> showWatermarkSheet = false; viewModel.exportWatermarkedScannedPdf(wm, num, name) },
            onOpenExported = { showWatermarkSheet = false; onOpenExportedPdf(it) },
            onDismiss = { showWatermarkSheet = false }
        )
    }
    if (showOfficeExportSheet) {
        PdfLongImageAndPptxSheet(
            baseFileName = state.documentTitle,
            pageCount = state.pages.size,
            initialScript = OcrScript.ENGLISH,
            isBusy = state.isExporting,
            lastExportedUri = state.exportedPdfUri,
            onExportPptx = { name, script -> showOfficeExportSheet = false; viewModel.exportScansToPptx(name, script) },
            onExportDocx = { name, script -> showOfficeExportSheet = false; viewModel.exportScansToDocx(name, script) },
            onExportXlsx = { name, script -> showOfficeExportSheet = false; viewModel.exportScansToXlsx(name, script) },
            onExportLongImage = { _, cap, fmt, divider, name -> showOfficeExportSheet = false; viewModel.exportScansToLongImage(cap, fmt, divider, name) },
            onOpenExported = { showOfficeExportSheet = false; onOpenExportedPdf(it) },
            onDismiss = { showOfficeExportSheet = false }
        )
    }
    state.businessCardContact?.let { contact ->
        BusinessCardVcfSheet(
            initialContact = contact,
            isBusy = state.isExporting,
            onExportVcf = viewModel::exportBusinessCardVcfFile,
            onNoContactsApp = { viewModel.showError(UiText.StringResource(R.string.doc_scan_vcard_no_contacts_app)) },
            onDismiss = viewModel::dismissBusinessCardSheet
        )
    }
    if (showGalleryFinderSheet) {
        FindGalleryDocumentsSheet(
            candidates = state.galleryDocumentCandidates,
            isScanning = state.isScanningGalleryDocs,
            onImportSelected = { uris -> showGalleryFinderSheet = false; viewModel.importImageUris(uris) },
            onDismiss = { showGalleryFinderSheet = false }
        )
    }
    val psCoordinator = viewModel.photoScanCoordinator
    val psReview = photoScanState?.reviewSession
    if (psCoordinator != null && psReview != null) {
        val activeTarget = state.photoScanSaveTargets.firstOrNull { it.id == state.selectedPhotoScanSaveTargetId }
            ?: state.photoScanSaveTargets.firstOrNull()
        PhotoScanReviewSheet(
            review = psReview,
            stickyArchivalDate = photoScanState.stickyArchivalDate,
            saveTargets = state.photoScanSaveTargets,
            selectedSaveTargetId = state.selectedPhotoScanSaveTargetId,
            isSaving = photoScanState.isSaving,
            onSelectSaveTarget = viewModel::setPhotoScanSaveTarget,
            onToggleCropToPhoto = psCoordinator::setCropToInnerPhoto,
            onToggleAdjustCorners = psCoordinator::setAdjustingCorners,
            onCornerChanged = psCoordinator::updateReviewCorner,
            onCommitCorners = psCoordinator::commitCornerAdjustment,
            onRotate90 = psCoordinator::rotateReview90Clockwise,
            onToggleRestoreVintageColors = psCoordinator::toggleRestoreVintageColors,
            onStickyDateChange = psCoordinator::setStickyArchivalDate,
            onSaveAndScanNext = {
                if (activeTarget != null) psCoordinator.saveReviewedPrint(activeTarget, scanAnother = true)
            },
            onSaveAndDone = {
                if (activeTarget != null) {
                    psCoordinator.saveReviewedPrint(activeTarget, scanAnother = false) {
                        viewModel.setCameraOpen(false)
                    }
                }
            },
            onRetake = { psCoordinator.resetSession() },
            onDismiss = { psCoordinator.resetSession() },
            onAddToPdfBatch = { viewModel.addReviewedPhotoScanToPdfBatch() },
            onHandoffToAiEnhancer = onOpenAiEnhancer?.let { openAi ->
                { preset ->
                    scope.launch {
                        val uri = psCoordinator.stageForAiHandoff(preset)
                        if (uri != null) {
                            psCoordinator.resetSession()
                            openAi(uri)
                        }
                    }
                }
            }
        )
    }
}
