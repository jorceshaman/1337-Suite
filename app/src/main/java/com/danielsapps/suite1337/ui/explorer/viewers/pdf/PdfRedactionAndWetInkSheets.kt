package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.pdf.security.PdfRedactionArea
import com.danielsapps.suite1337.core.pdf.security.SavedPdfSignatureStamp
import com.danielsapps.suite1337.core.pdf.security.SignatureStampKind
import com.danielsapps.suite1337.core.pdf.security.VectorInkPoint
import com.danielsapps.suite1337.core.pdf.security.VectorInkStroke
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class InkColorPreset(val label: String, val argb: Int) {
    ROYAL_BLUE("Blue Ink", 0xFF0D47A1.toInt()),
    BLACK("Black Ink", 0xFF111827.toInt()),
    CRIMSON("Red Stamp", 0xFFB71C1C.toInt()),
    FOREST("Green Stamp", 0xFF1B5E20.toInt())
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfWetInkSignatureAndStampSheet(
    baseFileName: String,
    currentPageIndex: Int,
    pageCount: Int,
    savedItems: List<SavedPdfSignatureStamp>,
    isBusy: Boolean,
    onSaveToVault: (SavedPdfSignatureStamp) -> Unit,
    onDeleteFromVault: (String) -> Unit,
    onApplyPlacement: (
        item: SavedPdfSignatureStamp,
        pageIndex: Int,
        boundsNorm: PdfNormRect,
        flatten: Boolean,
        outputBaseName: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var kind by remember { mutableStateOf(SignatureStampKind.WET_INK_SIGNATURE) }
    var inkColor by remember { mutableStateOf(InkColorPreset.ROYAL_BLUE) }
    var label by remember { mutableStateOf("Signature") }
    var stampText by remember { mutableStateOf("APPROVED ${LocalDate.now()}") }
    val strokes = remember { mutableStateListOf<VectorInkStroke>() }
    val livePoints = remember { mutableStateListOf<VectorInkPoint>() }
    var selectedVaultItem by remember { mutableStateOf<SavedPdfSignatureStamp?>(null) }

    var targetPageDraft by remember(currentPageIndex) { mutableStateOf((currentPageIndex + 1).toString()) }
    var posX by remember { mutableFloatStateOf(0.55f) }
    var posY by remember { mutableFloatStateOf(0.76f) }
    var widthFrac by remember { mutableFloatStateOf(0.32f) }
    var flattenForm by remember { mutableStateOf(false) }
    val defaultOut = remember(baseFileName) { baseFileName.substringBeforeLast('.').ifBlank { "document" } + "_signed_ink" }
    var outputName by remember(defaultOut) { mutableStateOf(defaultOut) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val needInkText = stringResource(R.string.pdf_wet_ink_need_ink)

    fun buildCurrentItem(): SavedPdfSignatureStamp? {
        selectedVaultItem?.let { return it }
        return if (kind == SignatureStampKind.DATE_TEXT_STAMP) {
            if (stampText.isBlank()) null else SavedPdfSignatureStamp(
                label = label.ifBlank { stampText.take(24) },
                kind = kind,
                stampText = stampText.trim(),
                colorArgb = inkColor.argb
            )
        } else {
            if (strokes.isEmpty()) null else SavedPdfSignatureStamp(
                label = label.ifBlank { kind.name },
                kind = kind,
                strokes = strokes.toList(),
                colorArgb = inkColor.argb
            )
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.pdf_wet_ink_sheet_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_wet_ink_kind_label),
                options = SignatureStampKind.entries.toList(),
                selectedOption = kind,
                optionLabel = {
                    resources.getString(
                        when (it) {
                            SignatureStampKind.WET_INK_SIGNATURE -> R.string.pdf_wet_ink_kind_sig
                            SignatureStampKind.INITIALS -> R.string.pdf_wet_ink_kind_initials
                            SignatureStampKind.DATE_TEXT_STAMP -> R.string.pdf_wet_ink_kind_date
                        }
                    )
                },
                onOptionSelected = { kind = it; selectedVaultItem = null }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_wet_ink_color_label),
                options = InkColorPreset.entries.toList(),
                selectedOption = inkColor,
                optionLabel = { it.label },
                onOptionSelected = { inkColor = it }
            )
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text(stringResource(R.string.pdf_wet_ink_label_field)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (kind == SignatureStampKind.DATE_TEXT_STAMP) {
                OutlinedTextField(
                    value = stampText,
                    onValueChange = { stampText = it; selectedVaultItem = null },
                    label = { Text(stringResource(R.string.pdf_wet_ink_stamp_text_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                val strokeColor = Color(inkColor.argb)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(Color.White, RoundedCornerShape(10.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                ) {
                    Canvas(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(inkColor) {
                                detectDragGestures(
                                    onDragStart = { off ->
                                        selectedVaultItem = null
                                        validationError = null
                                        livePoints.clear()
                                        livePoints += VectorInkPoint(
                                            (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                            (off.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        )
                                    },
                                    onDragEnd = {
                                        if (livePoints.size >= 2) {
                                            strokes += VectorInkStroke(livePoints.toList(), 2.4f, inkColor.argb)
                                        }
                                        livePoints.clear()
                                    },
                                    onDragCancel = { livePoints.clear() },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        livePoints += VectorInkPoint(
                                            (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                            (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        )
                                    }
                                )
                            }
                    ) {
                        fun render(pts: List<VectorInkPoint>, col: Color) {
                            if (pts.size < 2) return
                            val path = Path().apply {
                                moveTo(pts[0].xNorm * size.width, pts[0].yNorm * size.height)
                                for (i in 1 until pts.size) lineTo(pts[i].xNorm * size.width, pts[i].yNorm * size.height)
                            }
                            drawPath(path, col, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        strokes.forEach { render(it.points, Color(it.colorArgb)) }
                        render(livePoints, strokeColor)
                    }
                    if (strokes.isEmpty() && livePoints.isEmpty()) {
                        Text(
                            text = stringResource(R.string.pdf_wet_ink_pad_hint),
                            color = Color.Gray,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { strokes.clear(); selectedVaultItem = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pdf_wet_ink_clear_btn))
                    }
                    OutlinedButton(
                        onClick = {
                            val built = buildCurrentItem()
                            if (built != null) onSaveToVault(built) else validationError = needInkText
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.pdf_wet_ink_save_vault_btn)) }
                }
            }

            if (savedItems.isNotEmpty()) {
                Text(stringResource(R.string.pdf_wet_ink_saved_heading), style = MaterialTheme.typography.labelLarge)
                savedItems.forEach { item ->
                    val chosen = selectedVaultItem?.id == item.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .background(if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, RoundedCornerShape(8.dp))
                            .clickable { selectedVaultItem = item; validationError = null }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(item.stampText.ifBlank { item.kind.name }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { if (chosen) selectedVaultItem = null; onDeleteFromVault(item.id) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.pdf_pro_outline_delete_cd))
                        }
                    }
                    HorizontalDivider()
                }
            }

            OutlinedTextField(
                value = targetPageDraft,
                onValueChange = { targetPageDraft = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.pdf_wet_ink_page_label, pageCount.coerceAtLeast(1))) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Text(stringResource(R.string.pdf_wet_ink_pos_x_label, (posX * 100f).roundToInt()), style = MaterialTheme.typography.bodySmall)
            SuiteSlider(posX, { posX = it }, valueRange = 0.04f..0.75f)
            Text(stringResource(R.string.pdf_wet_ink_pos_y_label, (posY * 100f).roundToInt()), style = MaterialTheme.typography.bodySmall)
            SuiteSlider(posY, { posY = it }, valueRange = 0.05f..0.88f)
            Text(stringResource(R.string.pdf_wet_ink_width_label, (widthFrac * 100f).roundToInt()), style = MaterialTheme.typography.bodySmall)
            SuiteSlider(widthFrac, { widthFrac = it }, valueRange = 0.14f..0.55f)
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.pdf_pro_forms_flatten_label), modifier = Modifier.weight(1f))
                SuiteSwitch(flattenForm, { flattenForm = it })
            }
            OutlinedTextField(outputName, { outputName = it }, label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (validationError != null) Text(validationError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pdf_viewer_cancel)) }
                Button(
                    enabled = !isBusy,
                    onClick = {
                        val built = buildCurrentItem()
                        if (built == null) {
                            validationError = needInkText
                        } else {
                            val pg = ((targetPageDraft.toIntOrNull() ?: (currentPageIndex + 1)).coerceIn(1, pageCount.coerceAtLeast(1))) - 1
                            val heightFrac = if (built.kind == SignatureStampKind.DATE_TEXT_STAMP) 0.07f else 0.11f
                            val bounds = PdfNormRect(
                                left = posX.coerceIn(0.02f, 0.90f),
                                top = posY.coerceIn(0.02f, 0.92f),
                                right = (posX + widthFrac).coerceAtMost(0.98f),
                                bottom = (posY + heightFrac).coerceAtMost(0.98f)
                            )
                            onApplyPlacement(built, pg, bounds, flattenForm, outputName.ifBlank { "${baseFileName.substringBeforeLast('.')}_signed" })
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(18.dp))
                    else Text(stringResource(R.string.pdf_wet_ink_apply_btn))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfTrueRedactionSheet(
    baseFileName: String,
    markedAreas: List<PdfRedactionArea>,
    lastMatchCount: Int?,
    isBusy: Boolean,
    onPreviewMatches: (terms: List<String>, regexes: List<String>) -> Unit,
    onEnterBoxMode: () -> Unit,
    onClearBoxes: () -> Unit,
    onApplyRedaction: (terms: List<String>, regexes: List<String>, scrubMeta: Boolean, outputBaseName: String) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var termsDraft by remember { mutableStateOf("") }
    var regexDraft by remember { mutableStateOf("") }
    var scrubMeta by remember { mutableStateOf(true) }
    val defaultOut = remember(baseFileName) { baseFileName.substringBeforeLast('.').ifBlank { "document" } + "_redacted" }
    var outputName by remember(defaultOut) { mutableStateOf(defaultOut) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val needTargetText = stringResource(R.string.pdf_redact_need_target)

    fun parseTerms(): List<String> =
        termsDraft.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }

    fun parseRegexes(): List<String> =
        listOf(regexDraft.trim()).filter { it.isNotEmpty() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.pdf_redact_sheet_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.pdf_redact_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = termsDraft,
                onValueChange = { termsDraft = it; errorText = null },
                label = { Text(stringResource(R.string.pdf_redact_terms_label)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = regexDraft,
                onValueChange = { regexDraft = it; errorText = null },
                label = { Text(stringResource(R.string.pdf_redact_regex_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(false, { regexDraft = """\b\d{3}-\d{2}-\d{4}\b""" }, { Text(stringResource(R.string.pdf_redact_preset_ssn)) }, Modifier.heightIn(min = 48.dp))
                FilterChip(false, { regexDraft = """[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""" }, { Text(stringResource(R.string.pdf_redact_preset_email)) }, Modifier.heightIn(min = 48.dp))
                FilterChip(false, { regexDraft = """(?:\+?1[-.\s]?)?\(?\d{3}\)?[-.\s]\d{3}[-.\s]\d{4}""" }, { Text(stringResource(R.string.pdf_redact_preset_phone)) }, Modifier.heightIn(min = 48.dp))
                FilterChip(false, { regexDraft = """\b(?:\d{4}[-\s]?){3}\d{4}\b""" }, { Text(stringResource(R.string.pdf_redact_preset_card)) }, Modifier.heightIn(min = 48.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { onPreviewMatches(parseTerms(), parseRegexes()) }, enabled = !isBusy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pdf_redact_count_btn))
                }
                OutlinedButton(onClick = onEnterBoxMode, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pdf_redact_box_mode_btn))
                }
                if (markedAreas.isNotEmpty()) {
                    TextButton(onClick = onClearBoxes, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pdf_redact_clear_boxes_btn))
                    }
                }
            }
            if (lastMatchCount != null) {
                Text(stringResource(R.string.pdf_redact_match_count, lastMatchCount), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            if (markedAreas.isNotEmpty()) {
                Text(stringResource(R.string.pdf_redact_boxes_count, markedAreas.size), style = MaterialTheme.typography.labelMedium)
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.pdf_redact_scrub_meta_label), modifier = Modifier.weight(1f))
                SuiteSwitch(scrubMeta, { scrubMeta = it })
            }
            OutlinedTextField(outputName, { outputName = it }, label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (errorText != null) Text(errorText!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pdf_viewer_cancel)) }
                Button(
                    enabled = !isBusy,
                    onClick = {
                        val terms = parseTerms()
                        val regexes = parseRegexes()
                        if (terms.isEmpty() && regexes.isEmpty() && markedAreas.isEmpty()) {
                            errorText = needTargetText
                        } else {
                            onApplyRedaction(terms, regexes, scrubMeta, outputName.ifBlank { "${baseFileName.substringBeforeLast('.')}_redacted" })
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(18.dp))
                    else Text(stringResource(R.string.pdf_redact_apply_btn))
                }
            }
        }
    }
}

@Composable
internal fun PdfRedactionCanvasOverlay(
    currentPageIndex: Int,
    redactionAreas: List<PdfRedactionArea>,
    isRedactionBoxMode: Boolean,
    onAddBox: (PdfNormRect) -> Unit
) {
    val activeRedactionBoxes = remember(redactionAreas, currentPageIndex) {
        redactionAreas.filter { it.pageIndex == currentPageIndex }.map { it.boundsNorm }
    }
    if (activeRedactionBoxes.isNotEmpty()) {
        Canvas(Modifier.fillMaxSize()) {
            activeRedactionBoxes.forEach { r ->
                drawRect(
                    color = Color(0x88D32F2F),
                    topLeft = Offset(r.left * size.width, r.top * size.height),
                    size = Size((r.right - r.left) * size.width, (r.bottom - r.top) * size.height)
                )
            }
        }
    }
    if (isRedactionBoxMode) {
        var dragStart by remember { mutableStateOf<Offset?>(null) }
        var dragEnd by remember { mutableStateOf<Offset?>(null) }
        Canvas(
            Modifier.fillMaxSize().pointerInput(currentPageIndex) {
                detectDragGestures(
                    onDragStart = { dragStart = it; dragEnd = it },
                    onDrag = { change, _ -> change.consume(); dragEnd = change.position },
                    onDragCancel = { dragStart = null; dragEnd = null },
                    onDragEnd = {
                        val s = dragStart; val e = dragEnd
                        if (s != null && e != null) {
                            val w = size.width.coerceAtLeast(1).toFloat()
                            val h = size.height.coerceAtLeast(1).toFloat()
                            val box = PdfNormRect(
                                left = (minOf(s.x, e.x) / w).coerceIn(0f, 1f),
                                top = (minOf(s.y, e.y) / h).coerceIn(0f, 1f),
                                right = (maxOf(s.x, e.x) / w).coerceIn(0f, 1f),
                                bottom = (maxOf(s.y, e.y) / h).coerceIn(0f, 1f)
                            )
                            if (box.right - box.left > 0.01f && box.bottom - box.top > 0.01f) onAddBox(box)
                        }
                        dragStart = null; dragEnd = null
                    }
                )
            }
        ) {
            val s = dragStart; val e = dragEnd
            if (s != null && e != null) {
                drawRect(
                    color = Color(0x66000000),
                    topLeft = Offset(minOf(s.x, e.x), minOf(s.y, e.y)),
                    size = Size(abs(e.x - s.x), abs(e.y - s.y))
                )
            }
        }
    }
}

@Composable
internal fun PdfSecurityAndProSheetsHost(
    viewModel: PdfViewerViewModel,
    state: PdfViewerUiState,
    showProToolsSheet: Boolean,
    showWetInkSheet: Boolean,
    showRedactionSheet: Boolean,
    onDismissProTools: () -> Unit,
    onOpenWetInkFromPro: () -> Unit,
    onDismissWetInk: () -> Unit,
    onDismissRedaction: () -> Unit,
    onOpenExportedUri: (Uri) -> Unit
) {
    if (showProToolsSheet) {
        PdfProToolsSheet(
            state = state,
            onLoadFormFields = viewModel::loadAcroFormFields,
            onSaveFilledForm = viewModel::saveFilledAcroForm,
            onSaveOutline = viewModel::saveUpdatedOutline,
            onSaveEncrypted = viewModel::saveEncryptedPdf,
            onUnlockPdf = viewModel::saveUnlockedPdf,
            onExtractImages = viewModel::extractEmbeddedImages,
            onVerifySignatures = viewModel::verifyPdfSignatures,
            onOpenWetInkSigner = onOpenWetInkFromPro,
            onSignWithPkcs12 = viewModel::signPdfWithPkcs12,
            onExportPdfA2b = viewModel::exportPdfA2b,
            onOpenExported = { onDismissProTools(); onOpenExportedUri(it) },
            onDismiss = onDismissProTools
        )
    }
    if (showWetInkSheet) {
        PdfWetInkSignatureAndStampSheet(
            baseFileName = state.displayName,
            currentPageIndex = state.currentPageIndex,
            pageCount = state.pageCount,
            savedItems = state.savedSignatures,
            isBusy = state.isToolkitBusy,
            onSaveToVault = viewModel::saveSignatureToVault,
            onDeleteFromVault = viewModel::deleteSignatureFromVault,
            onApplyPlacement = { item, pg, bounds, flatten, name ->
                onDismissWetInk()
                viewModel.placeWetInkSignature(item, pg, bounds, flatten, name)
            },
            onDismiss = onDismissWetInk
        )
    }
    if (showRedactionSheet) {
        PdfTrueRedactionSheet(
            baseFileName = state.displayName,
            markedAreas = state.redactionAreas,
            lastMatchCount = state.redactionMatchCount,
            isBusy = state.isToolkitBusy,
            onPreviewMatches = viewModel::previewRedactionMatches,
            onEnterBoxMode = { onDismissRedaction(); viewModel.setRedactionBoxMode(true) },
            onClearBoxes = viewModel::clearRedactionBoxes,
            onApplyRedaction = { terms, regexes, scrubMeta, name ->
                onDismissRedaction()
                viewModel.applyTrueRedaction(terms, regexes, scrubMeta, name)
            },
            onDismiss = onDismissRedaction
        )
    }
}
