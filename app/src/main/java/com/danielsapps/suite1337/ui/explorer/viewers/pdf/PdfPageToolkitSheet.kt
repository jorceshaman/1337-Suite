package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.ui.components.SuiteSwitch

enum class PdfToolkitTab {
    ORGANIZE,
    SPLIT,
    TO_IMAGES,
    MERGE,
    IMAGES_TO_PDF
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfPageToolkitSheet(
    state: PdfViewerUiState,
    initialTab: PdfToolkitTab = if (state.hasDocument) PdfToolkitTab.ORGANIZE else PdfToolkitTab.IMAGES_TO_PDF,
    onLoadThumbnails: () -> Unit,
    onRotatePage: (Int) -> Unit,
    onMovePage: (Int, Int) -> Unit,
    onDeletePage: (Int) -> Unit,
    onResetEdits: () -> Unit,
    onSaveEditedPdf: (String) -> Unit,
    onSplitPdf: (String, String) -> Unit,
    onExportImages: (allPages: Boolean, dpi: Int, format: ImageOutputFormat) -> Unit,
    onAddMergeUris: (List<Uri>) -> Unit,
    onRemoveMergeUri: (Uri) -> Unit,
    onClearMergeUris: () -> Unit,
    onMergePdfs: (String) -> Unit,
    onPickImagesForPdf: (List<Uri>) -> Unit,
    onConvertImagesToPdf: (PdfPageSizePreset, Boolean, String) -> Unit,
    onOpenExported: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    val availableTabs = remember(state.hasDocument) {
        if (state.hasDocument) {
            listOf(
                PdfToolkitTab.ORGANIZE,
                PdfToolkitTab.SPLIT,
                PdfToolkitTab.TO_IMAGES,
                PdfToolkitTab.MERGE,
                PdfToolkitTab.IMAGES_TO_PDF
            )
        } else {
            listOf(PdfToolkitTab.IMAGES_TO_PDF, PdfToolkitTab.MERGE)
        }
    }
    var selectedTab by remember(initialTab, availableTabs) {
        mutableStateOf(if (initialTab in availableTabs) initialTab else availableTabs.first())
    }
    var outputName by remember(state.displayName) {
        mutableStateOf(state.displayName.substringBeforeLast('.').ifBlank { "document" } + "_edited")
    }
    var splitRange by remember(state.pageCount) {
        mutableStateOf(if (state.pageCount > 1) "1-${state.pageCount}" else "1")
    }
    var selectedDpi by remember { mutableIntStateOf(150) }
    var selectedImgFormat by remember { mutableStateOf(ImageOutputFormat.PNG) }
    var exportAllPages by remember { mutableStateOf(true) }
    var imgPreset by remember { mutableStateOf(PdfPageSizePreset.A4) }
    var embedOcr by remember { mutableStateOf(false) }

    val mergePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onAddMergeUris(uris)
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) onPickImagesForPdf(uris)
    }

    LaunchedEffect(selectedTab, state.pageCount) {
        if (selectedTab == PdfToolkitTab.ORGANIZE && state.hasDocument && state.toolkitThumbnails.isEmpty()) {
            onLoadThumbnails()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.pdf_toolkit_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.pdf_viewer_action_close))
                }
            }

            ScrollableTabRow(
                selectedTabIndex = availableTabs.indexOf(selectedTab).coerceAtLeast(0),
                edgePadding = 12.dp
            ) {
                availableTabs.forEach { tab ->
                    Tab(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = {
                            Text(
                                text = stringResource(
                                    when (tab) {
                                        PdfToolkitTab.ORGANIZE -> R.string.pdf_toolkit_tab_organize
                                        PdfToolkitTab.SPLIT -> R.string.pdf_toolkit_tab_split
                                        PdfToolkitTab.TO_IMAGES -> R.string.pdf_toolkit_tab_export_imgs
                                        PdfToolkitTab.MERGE -> R.string.pdf_toolkit_tab_merge
                                        PdfToolkitTab.IMAGES_TO_PDF -> R.string.pdf_toolkit_tab_from_imgs
                                    }
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (state.isToolkitBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Text(
                        text = stringResource(R.string.pdf_toolkit_status_working),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            state.lastExportedUri?.let { exportedUri ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = { onOpenExported(exportedUri) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.pdf_toolkit_status_open))
                    }
                }
            }

            when (selectedTab) {
                PdfToolkitTab.ORGANIZE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 112.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 160.dp, max = 340.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(
                                items = state.toolkitEdits,
                                key = { idx, spec -> "${spec.sourcePageIndex}_$idx" }
                            ) { pos, spec ->
                                val thumb = state.toolkitThumbnails[spec.sourcePageIndex]
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        if (thumb != null && !thumb.isRecycled) {
                                            Image(
                                                bitmap = thumb.asImageBitmap(),
                                                contentDescription = null,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(0.75f)
                                                    .graphicsLayer { rotationZ = spec.extraRotationDegrees.toFloat() }
                                            )
                                        } else {
                                            Spacer(modifier = Modifier.heightIn(min = 84.dp))
                                        }
                                        Text(
                                            text = if (spec.extraRotationDegrees == 0) {
                                                stringResource(R.string.pdf_toolkit_page_label, spec.sourcePageIndex + 1)
                                            } else {
                                                stringResource(
                                                    R.string.pdf_toolkit_page_rotated,
                                                    spec.sourcePageIndex + 1,
                                                    spec.extraRotationDegrees
                                                )
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        FlowRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceEvenly
                                        ) {
                                            IconButton(
                                                onClick = { onMovePage(pos, -1) },
                                                enabled = pos > 0,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    Icons.AutoMirrored.Rounded.ArrowBack,
                                                    contentDescription = stringResource(R.string.pdf_toolkit_move_left_cd),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { onRotatePage(pos) },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.RotateRight,
                                                    contentDescription = stringResource(R.string.pdf_toolkit_rotate_cd),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { onMovePage(pos, 1) },
                                                enabled = pos < state.toolkitEdits.lastIndex,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    Icons.AutoMirrored.Rounded.ArrowForward,
                                                    contentDescription = stringResource(R.string.pdf_toolkit_move_right_cd),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            IconButton(
                                                onClick = { onDeletePage(pos) },
                                                enabled = state.toolkitEdits.size > 1,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = stringResource(R.string.pdf_toolkit_delete_cd),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onResetEdits,
                                enabled = !state.isToolkitBusy,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.pdf_toolkit_reset_btn))
                            }
                            Button(
                                onClick = { onSaveEditedPdf(outputName) },
                                enabled = !state.isToolkitBusy && state.toolkitEdits.isNotEmpty(),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.pdf_toolkit_save_pdf_btn))
                            }
                        }
                    }
                }

                PdfToolkitTab.SPLIT -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = splitRange,
                            onValueChange = { splitRange = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_split_ranges_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onSplitPdf(splitRange, outputName) },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_toolkit_split_extract_btn))
                        }
                    }
                }

                PdfToolkitTab.TO_IMAGES -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_toolkit_export_dpi_label),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(100, 150, 200, 300).forEach { dpi ->
                                FilterChip(
                                    selected = selectedDpi == dpi,
                                    onClick = { selectedDpi = dpi },
                                    label = { Text(stringResource(R.string.pdf_toolkit_dpi_chip, dpi)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.pdf_toolkit_export_format_label),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = selectedImgFormat == ImageOutputFormat.PNG,
                                onClick = { selectedImgFormat = ImageOutputFormat.PNG },
                                label = { Text(stringResource(R.string.image_format_png)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            FilterChip(
                                selected = selectedImgFormat == ImageOutputFormat.JPEG,
                                onClick = { selectedImgFormat = ImageOutputFormat.JPEG },
                                label = { Text(stringResource(R.string.image_format_jpeg)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = !exportAllPages,
                                onClick = { exportAllPages = false },
                                label = { Text(stringResource(R.string.pdf_toolkit_export_scope_current)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            FilterChip(
                                selected = exportAllPages,
                                onClick = { exportAllPages = true },
                                label = { Text(stringResource(R.string.pdf_toolkit_export_scope_all, state.pageCount)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        Button(
                            onClick = { onExportImages(exportAllPages, selectedDpi, selectedImgFormat) },
                            enabled = !state.isToolkitBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_toolkit_export_imgs_btn))
                        }
                    }
                }

                PdfToolkitTab.MERGE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_toolkit_merge_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    markTransientLaunch()
                                    mergePicker.launch(arrayOf("application/pdf"))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.pdf_toolkit_merge_add_btn))
                            }
                            if (state.mergeQueueUris.isNotEmpty()) {
                                TextButton(
                                    onClick = onClearMergeUris,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.pdf_toolkit_merge_clear_btn))
                                }
                            }
                        }
                        state.mergeQueueUris.forEach { uri ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { onRemoveMergeUri(uri) }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.pdf_toolkit_merge_remove_cd)
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onMergePdfs(outputName) },
                            enabled = !state.isToolkitBusy &&
                                ((if (state.hasDocument) 1 else 0) + state.mergeQueueUris.size >= 2),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_toolkit_merge_run_btn))
                        }
                    }
                }

                PdfToolkitTab.IMAGES_TO_PDF -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.pdf_toolkit_imgs_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = {
                                markTransientLaunch()
                                imagePicker.launch("image/*")
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.pdf_toolkit_imgs_pick_btn))
                        }
                        if (state.imagesToPdfUris.isNotEmpty()) {
                            Text(
                                text = "${state.imagesToPdfUris.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = stringResource(R.string.pdf_toolkit_imgs_page_size_label),
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                PdfPageSizePreset.A4 to R.string.pdf_toolkit_imgs_size_a4,
                                PdfPageSizePreset.US_LETTER to R.string.pdf_toolkit_imgs_size_letter,
                                PdfPageSizePreset.FIT_IMAGE to R.string.pdf_toolkit_imgs_size_auto
                            ).forEach { (preset, labelRes) ->
                                FilterChip(
                                    selected = imgPreset == preset,
                                    onClick = { imgPreset = preset },
                                    label = { Text(stringResource(labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = stringResource(R.string.pdf_toolkit_imgs_ocr_title),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = stringResource(R.string.pdf_toolkit_imgs_ocr_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(checked = embedOcr, onCheckedChange = { embedOcr = it })
                        }
                        OutlinedTextField(
                            value = outputName,
                            onValueChange = { outputName = it },
                            label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { onConvertImagesToPdf(imgPreset, embedOcr, outputName) },
                            enabled = !state.isToolkitBusy && state.imagesToPdfUris.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.pdf_toolkit_imgs_run_btn))
                        }
                    }
                }
            }
        }
    }
}
