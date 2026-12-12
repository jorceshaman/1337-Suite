package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap
import com.danielsapps.suite1337.core.pdf.toolkit.OverlayTranslationLanguage
import com.danielsapps.suite1337.core.pdf.toolkit.PdfHeaderFooterSlot
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageAndBatesConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageNumberingMode
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.roundToInt

private enum class WatermarkColorPreset(val label: String, val argb: Int) {
    CRIMSON("Crimson", 0xFFD32F2F.toInt()),
    SLATE("Slate Gray", 0xFF455A64.toInt()),
    COBALT("Cobalt Blue", 0xFF1565C0.toInt()),
    CHARCOAL("Charcoal", 0xFF212121.toInt())
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfWatermarkAndBatesSheet(
    baseFileName: String,
    pageCount: Int,
    isBusy: Boolean,
    lastExportedUri: Uri? = null,
    onApply: (
        watermark: PdfTiledWatermarkConfig,
        numbering: PdfPageAndBatesConfig,
        pageRangeRaw: String,
        outputBaseName: String
    ) -> Unit,
    onOpenExported: ((Uri) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var wmEnabled by remember { mutableStateOf(true) }
    var wmText by remember { mutableStateOf(PdfTiledWatermarkConfig.DEFAULT_WATERMARK_TEXT) }
    var wmFontSize by remember { mutableFloatStateOf(26f) }
    var wmAngle by remember { mutableFloatStateOf(-35f) }
    var wmOpacity by remember { mutableFloatStateOf(0.22f) }
    var wmSpacing by remember { mutableFloatStateOf(210f) }
    var wmColor by remember { mutableStateOf(WatermarkColorPreset.CRIMSON) }
    var numMode by remember { mutableStateOf(PdfPageNumberingMode.PAGE_X_OF_Y) }
    var numSlot by remember { mutableStateOf(PdfHeaderFooterSlot.FOOTER_RIGHT) }
    var batesPrefix by remember { mutableStateOf("DOC-") }
    var batesDigits by remember { mutableIntStateOf(6) }
    var batesStart by remember { mutableStateOf("1") }
    var pageRangeDraft by remember { mutableStateOf("") }
    val defaultOut = remember(baseFileName) {
        baseFileName.substringBeforeLast('.').ifBlank { "document" } + "_watermarked"
    }
    var outputName by remember(defaultOut) { mutableStateOf(defaultOut) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.pdf_wm_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.pdf_wm_enable_label), modifier = Modifier.weight(1f))
                SuiteSwitch(checked = wmEnabled, onCheckedChange = { wmEnabled = it })
            }
            if (wmEnabled) {
                OutlinedTextField(
                    value = wmText,
                    onValueChange = { wmText = it },
                    label = { Text(stringResource(R.string.pdf_wm_text_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_wm_color_label),
                    options = WatermarkColorPreset.entries.toList(),
                    selectedOption = wmColor,
                    optionLabel = { it.label },
                    onOptionSelected = { wmColor = it }
                )
                Text(stringResource(R.string.pdf_wm_size_label, wmFontSize.roundToInt()), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = wmFontSize, onValueChange = { wmFontSize = it }, valueRange = 12f..56f)
                Text(stringResource(R.string.pdf_wm_angle_label, wmAngle.roundToInt()), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = wmAngle, onValueChange = { wmAngle = it }, valueRange = -90f..90f)
                Text(stringResource(R.string.pdf_wm_opacity_label, (wmOpacity * 100f).roundToInt()), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = wmOpacity, onValueChange = { wmOpacity = it }, valueRange = 0.05f..0.75f)
                Text(stringResource(R.string.pdf_wm_spacing_label, wmSpacing.roundToInt()), style = MaterialTheme.typography.bodySmall)
                SuiteSlider(value = wmSpacing, onValueChange = { wmSpacing = it }, valueRange = 90f..380f)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_bates_mode_label),
                options = PdfPageNumberingMode.entries.toList(),
                selectedOption = numMode,
                optionLabel = {
                    when (it) {
                        PdfPageNumberingMode.NONE -> "None"
                        PdfPageNumberingMode.PAGE_X_OF_Y -> "Page X of Y"
                        PdfPageNumberingMode.PAGE_X -> "Page X"
                        PdfPageNumberingMode.BATES -> "Bates Stamp"
                    }
                },
                onOptionSelected = { numMode = it }
            )
            if (numMode != PdfPageNumberingMode.NONE) {
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_bates_slot_label),
                    options = PdfHeaderFooterSlot.entries.toList(),
                    selectedOption = numSlot,
                    optionLabel = { it.name.replace('_', ' ') },
                    onOptionSelected = { numSlot = it }
                )
            }
            if (numMode == PdfPageNumberingMode.BATES) {
                OutlinedTextField(
                    value = batesPrefix,
                    onValueChange = { batesPrefix = it },
                    label = { Text(stringResource(R.string.pdf_bates_prefix_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = batesStart,
                    onValueChange = { batesStart = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.pdf_bates_start_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_bates_digits_label),
                    options = listOf(4, 5, 6, 8),
                    selectedOption = batesDigits,
                    optionLabel = { "$it digits" },
                    onOptionSelected = { batesDigits = it }
                )
            }
            OutlinedTextField(
                value = pageRangeDraft,
                onValueChange = { pageRangeDraft = it },
                label = { Text(stringResource(R.string.pdf_wm_range_label, pageCount.coerceAtLeast(1))) },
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (lastExportedUri != null && onOpenExported != null) {
                    TextButton(onClick = { onOpenExported(lastExportedUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pdf_toolkit_status_open))
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.pdf_viewer_cancel))
                }
                Button(
                    enabled = !isBusy,
                    onClick = {
                        onApply(
                            PdfTiledWatermarkConfig(
                                enabled = wmEnabled,
                                text = wmText.trim(),
                                fontSizePt = wmFontSize,
                                angleDegrees = wmAngle,
                                opacity = wmOpacity,
                                colorArgb = wmColor.argb,
                                horizontalSpacingPt = wmSpacing,
                                verticalSpacingPt = (wmSpacing * 0.72f).coerceAtLeast(72f)
                            ),
                            PdfPageAndBatesConfig(
                                mode = numMode,
                                slot = numSlot,
                                batesPrefix = batesPrefix,
                                batesDigits = batesDigits,
                                startNumber = batesStart.toIntOrNull()?.coerceAtLeast(0) ?: 1
                            ),
                            pageRangeDraft.trim(),
                            outputName.trim()
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    if (isBusy) CircularProgressIndicator(Modifier.size(18.dp))
                    else Text(stringResource(R.string.pdf_wm_apply_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfLongImageAndPptxSheet(
    baseFileName: String,
    pageCount: Int,
    initialScript: OcrScript,
    isBusy: Boolean,
    lastExportedUri: Uri? = null,
    onExportPptx: (outputBaseName: String, ocrScript: OcrScript) -> Unit,
    onExportDocx: ((outputBaseName: String, ocrScript: OcrScript) -> Unit)? = null,
    onExportXlsx: ((outputBaseName: String, ocrScript: OcrScript) -> Unit)? = null,
    onExportLongImage: (
        pageRangeRaw: String,
        widthCap: LongImageWidthCap,
        format: LongImageFormat,
        includeDivider: Boolean,
        outputBaseName: String
    ) -> Unit,
    onOpenExported: ((Uri) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var ocrScript by remember { mutableStateOf(initialScript) }
    var format by remember { mutableStateOf(LongImageFormat.JPG) }
    var widthCap by remember { mutableStateOf(LongImageWidthCap.W_1440) }
    var includeDivider by remember { mutableStateOf(true) }
    var pageRangeDraft by remember { mutableStateOf("") }
    val stem = remember(baseFileName) { baseFileName.substringBeforeLast('.').ifBlank { "document" } }
    var outputName by remember(stem) { mutableStateOf("${stem}_export") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.pdf_pptx_long_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = outputName,
                onValueChange = { outputName = it },
                label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_ocr_script_label),
                options = OcrScript.entries.toList(),
                selectedOption = ocrScript,
                optionLabel = { it.displayLabel },
                onOptionSelected = { ocrScript = it }
            )
            Button(
                enabled = !isBusy,
                onClick = { onExportPptx(outputName.ifBlank { "${stem}_slides" }, ocrScript) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pdf_export_pptx_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onExportDocx != null) {
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = { onExportDocx(outputName.ifBlank { "${stem}_word" }, ocrScript) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.pdf_export_docx_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onExportXlsx != null) {
                OutlinedButton(
                    enabled = !isBusy,
                    onClick = { onExportXlsx(outputName.ifBlank { "${stem}_sheet" }, ocrScript) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.pdf_export_xlsx_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(stringResource(R.string.pdf_long_img_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_long_img_format_label),
                options = LongImageFormat.entries.toList(),
                selectedOption = format,
                optionLabel = { it.label },
                onOptionSelected = { format = it }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.pdf_long_img_width_label),
                options = LongImageWidthCap.entries.toList(),
                selectedOption = widthCap,
                optionLabel = { it.label },
                onOptionSelected = { widthCap = it }
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.pdf_long_img_divider_label), modifier = Modifier.weight(1f))
                SuiteSwitch(checked = includeDivider, onCheckedChange = { includeDivider = it })
            }
            OutlinedTextField(
                value = pageRangeDraft,
                onValueChange = { pageRangeDraft = it },
                label = { Text(stringResource(R.string.pdf_wm_range_label, pageCount.coerceAtLeast(1))) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                enabled = !isBusy,
                onClick = {
                    onExportLongImage(
                        pageRangeDraft.trim(),
                        widthCap,
                        format,
                        includeDivider,
                        outputName.ifBlank { "${stem}_long" }
                    )
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.pdf_export_long_img_btn), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (lastExportedUri != null && onOpenExported != null) {
                TextButton(
                    onClick = { onOpenExported(lastExportedUri) },
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.pdf_toolkit_status_open))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PdfOverlayTranslationSheet(
    baseFileName: String,
    availableTargets: List<AiExecutionTarget>,
    previewBitmap: Bitmap?,
    isTranslating: Boolean,
    isExporting: Boolean,
    onTranslatePage: (target: AiExecutionTarget, languageName: String) -> Unit,
    onExportOverlay: (asPdf: Boolean, outputBaseName: String) -> Unit,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val remoteTargets = remember(availableTargets) {
        availableTargets.filter { it.serviceId != null }
    }
    var selectedTarget by remember(remoteTargets) { mutableStateOf(remoteTargets.firstOrNull()) }
    var selectedLang by remember { mutableStateOf(OverlayTranslationLanguage.PRESETS.first()) }
    val defaultOut = remember(baseFileName) {
        baseFileName.substringBeforeLast('.').ifBlank { "page" } + "_translated"
    }
    var outputName by remember(defaultOut) { mutableStateOf(defaultOut) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.pdf_overlay_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            if (remoteTargets.isEmpty() || selectedTarget == null) {
                Text(
                    text = stringResource(R.string.pdf_overlay_no_provider),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_overlay_provider_label),
                    options = remoteTargets,
                    selectedOption = selectedTarget!!,
                    optionLabel = { resources.getString(it.labelRes) },
                    onOptionSelected = { selectedTarget = it }
                )
                SettingsDropdownRow(
                    title = stringResource(R.string.pdf_overlay_lang_label),
                    options = OverlayTranslationLanguage.PRESETS,
                    selectedOption = selectedLang,
                    optionLabel = { it.displayLabel },
                    onOptionSelected = { selectedLang = it }
                )
                Button(
                    enabled = !isTranslating,
                    onClick = { onTranslatePage(selectedTarget!!, selectedLang.displayLabel) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    if (isTranslating) CircularProgressIndicator(Modifier.size(18.dp))
                    else Text(stringResource(R.string.pdf_overlay_translate_btn))
                }
            }
            if (previewBitmap != null && !previewBitmap.isRecycled) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.pdf_overlay_sheet_title),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)
                )
                OutlinedTextField(
                    value = outputName,
                    onValueChange = { outputName = it },
                    label = { Text(stringResource(R.string.pdf_toolkit_output_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = false,
                        enabled = !isExporting,
                        onClick = { onExportOverlay(false, outputName.trim()) },
                        label = { Text(stringResource(R.string.pdf_overlay_export_png_btn)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = false,
                        enabled = !isExporting,
                        onClick = { onExportOverlay(true, outputName.trim()) },
                        label = { Text(stringResource(R.string.pdf_overlay_export_pdf_btn)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}
