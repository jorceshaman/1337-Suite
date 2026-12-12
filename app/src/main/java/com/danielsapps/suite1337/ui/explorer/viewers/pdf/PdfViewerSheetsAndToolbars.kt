package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.TableOcrExporter
import com.danielsapps.suite1337.core.documents.pdf.PdfColorTheme
import com.danielsapps.suite1337.core.documents.pdf.PdfOutlineNode
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

@Composable
internal fun PdfHubEmptyContent(
    onOpenPdf: () -> Unit,
    onScanDoc: () -> Unit,
    onImagesToPdf: () -> Unit,
    onMergePdfs: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
        Text(stringResource(R.string.pdf_viewer_hub_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.pdf_viewer_hub_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.heightIn(min = 4.dp))
        Button(onClick = onOpenPdf, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.pdf_viewer_action_open_pdf))
        }
        Button(onClick = onScanDoc, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.DocumentScanner, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.pdf_viewer_action_scan_doc))
        }
        OutlinedButton(onClick = onImagesToPdf, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.Collections, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.pdf_viewer_action_images_to_pdf))
        }
        OutlinedButton(onClick = onMergePdfs, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.MergeType, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.pdf_viewer_action_merge_pdfs))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfOutlineBookmarksSheet(
    outline: List<PdfOutlineNode>,
    bookmarks: List<AudiobookBookmarkEntity>,
    onJumpToPage: (Int) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var tabIndex by remember { mutableIntStateOf(if (outline.isNotEmpty()) 0 else 1) }
    val flatOutline = remember(outline) {
        buildList {
            fun flatten(nodes: List<PdfOutlineNode>) {
                for (n in nodes) {
                    add(n)
                    if (n.children.isNotEmpty()) flatten(n.children)
                }
            }
            flatten(outline)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                text = stringResource(R.string.pdf_viewer_outline_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            TabRow(selectedTabIndex = tabIndex) {
                Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text(stringResource(R.string.pdf_viewer_tab_outline)) }, modifier = Modifier.heightIn(min = 48.dp))
                Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text(stringResource(R.string.pdf_viewer_tab_bookmarks)) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            if (tabIndex == 0) {
                if (flatOutline.isEmpty()) {
                    Text(stringResource(R.string.pdf_viewer_outline_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(flatOutline) { node ->
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onJumpToPage(node.pageIndex) }
                                    .padding(start = (16 + node.depth * 16).dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(node.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${node.pageIndex + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            } else {
                if (bookmarks.isEmpty()) {
                    Text(stringResource(R.string.pdf_viewer_bookmarks_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onJumpToPage(bm.positionMs.toInt()) }
                                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(bm.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(stringResource(R.string.pdf_viewer_bookmark_label, bm.positionMs.toInt() + 1), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.pdf_viewer_bookmark_delete_cd))
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfThemeDialog(
    currentTheme: PdfColorTheme,
    onSelect: (PdfColorTheme) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_viewer_theme_title)) },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    PdfColorTheme.ORIGINAL to R.string.pdf_viewer_theme_original,
                    PdfColorTheme.SEPIA to R.string.pdf_viewer_theme_sepia,
                    PdfColorTheme.NIGHT_DARK to R.string.pdf_viewer_theme_night,
                    PdfColorTheme.AMOLED to R.string.pdf_viewer_theme_amoled
                ).forEach { (theme, labelRes) ->
                    FilterChip(
                        selected = currentTheme == theme,
                        onClick = { onSelect(theme) },
                        label = { Text(stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pdf_viewer_action_close)) } }
    )
}

@Composable
internal fun PdfGotoDialog(
    pageCount: Int,
    gotoDraft: String,
    onDraftChange: (String) -> Unit,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_viewer_goto_title)) },
        text = {
            OutlinedTextField(
                value = gotoDraft,
                onValueChange = { onDraftChange(it.filter(Char::isDigit)) },
                label = { Text(stringResource(R.string.pdf_viewer_goto_label, pageCount)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val pageNum = gotoDraft.toIntOrNull()
                if (pageNum != null && pageNum in 1..pageCount) onConfirm(pageNum - 1)
                onDismiss()
            }) { Text(stringResource(R.string.pdf_viewer_goto_btn)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pdf_viewer_cancel)) } }
    )
}

@Composable
internal fun PdfBookmarkDialog(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_viewer_bookmark_add_title)) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                label = { Text(stringResource(R.string.pdf_viewer_bookmark_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = onSave) { Text(stringResource(R.string.pdf_viewer_bookmark_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pdf_viewer_cancel)) } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfOcrResultDialog(
    state: PdfViewerUiState,
    onRunOcr: (OcrScript) -> Unit,
    onRunTableOcr: () -> Unit,
    onExportTable: (Boolean) -> Unit,
    onCopyText: (String) -> Unit,
    onOpenOcrModelManager: () -> Unit,
    onDismiss: () -> Unit
) {
    val ocr = state.ocrResult
    val tableGrid = state.ocrTableGrid
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_viewer_ocr_title, state.currentPageIndex + 1)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(stringResource(R.string.pdf_ocr_script_label), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OcrScript.entries.forEach { script ->
                        FilterChip(
                            selected = state.selectedOcrScript == script,
                            onClick = { onRunOcr(script) },
                            label = { Text(script.displayLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                OutlinedButton(onClick = onRunTableOcr, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pdf_ocr_run_table_btn))
                }
                if (state.ocrModelMissing) {
                    Text(stringResource(R.string.pdf_viewer_ocr_model_missing))
                } else if (tableGrid != null) {
                    Text(
                        text = stringResource(
                            R.string.pdf_ocr_table_summary,
                            tableGrid.rows,
                            tableGrid.cols,
                            stringResource(if (tableGrid.usedSlanetModel) R.string.pdf_ocr_table_slanet else R.string.pdf_ocr_table_geometric)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = { onExportTable(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pdf_ocr_export_csv_btn))
                        }
                        OutlinedButton(onClick = { onExportTable(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pdf_ocr_export_xlsx_btn))
                        }
                        TextButton(onClick = { onCopyText(TableOcrExporter.toHtml(tableGrid)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.pdf_ocr_export_html_btn))
                        }
                    }
                    Text(
                        text = TableOcrExporter.toCsv(tableGrid).ifBlank { stringResource(R.string.pdf_viewer_ocr_empty) },
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (ocr != null) {
                    Text(
                        text = stringResource(R.string.pdf_viewer_ocr_meta, ocr.modelName, ocr.inferenceMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(ocr.fullText.ifBlank { stringResource(R.string.pdf_viewer_ocr_empty) }, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            if (state.ocrModelMissing) {
                TextButton(onClick = { onDismiss(); onOpenOcrModelManager() }) {
                    Text(stringResource(R.string.pdf_viewer_ocr_open_manager))
                }
            } else if (ocr != null && ocr.fullText.isNotBlank()) {
                TextButton(onClick = { onCopyText(ocr.fullText); onDismiss() }) {
                    Text(stringResource(R.string.pdf_viewer_action_copy_all))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.pdf_viewer_action_close)) } }
    )
}

internal fun buildPdfColorFilter(theme: PdfColorTheme): ColorFilter? = when (theme) {
    PdfColorTheme.ORIGINAL -> null
    PdfColorTheme.SEPIA -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(0.96f, 0f, 0f, 0f, 0f, 0f, 0.90f, 0f, 0f, 0f, 0f, 0f, 0.78f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
    )
    PdfColorTheme.NIGHT_DARK -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(-0.88f, 0f, 0f, 0f, 235f, 0f, -0.88f, 0f, 0f, 235f, 0f, 0f, -0.88f, 0f, 235f, 0f, 0f, 0f, 1f, 0f))
    )
    PdfColorTheme.AMOLED -> ColorFilter.colorMatrix(
        ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
    )
}

internal fun copyPdfTextToClipboard(context: Context, text: String) {
    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cb.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.pdf_viewer_clipboard_label), text))
}
