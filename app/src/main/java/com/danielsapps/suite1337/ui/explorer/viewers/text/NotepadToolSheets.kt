package com.danielsapps.suite1337.ui.explorer.viewers.text

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.BatchReplaceFilePreview
import com.danielsapps.suite1337.core.explorer.texteditor.ColumnEditorSpec
import com.danielsapps.suite1337.core.explorer.texteditor.ColumnNumberFormat
import com.danielsapps.suite1337.core.explorer.texteditor.JsonTreeNode
import com.danielsapps.suite1337.core.explorer.texteditor.LineSortMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadCaseMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadEncoding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLanguage
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLineEnding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadOutlineItem
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadTextTransforms
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorUiState
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorViewModel
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnEditorSheet(
    onApply: (ColumnEditorSpec) -> Unit,
    onDismiss: () -> Unit
) {
    var numberMode by remember { mutableStateOf(true) }
    var fixedText by remember { mutableStateOf("") }
    var initialText by remember { mutableStateOf("1") }
    var stepText by remember { mutableStateOf("1") }
    var repeatText by remember { mutableStateOf("1") }
    var leadingZeros by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(ColumnNumberFormat.DECIMAL) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_column_editor_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !numberMode, onClick = { numberMode = false }, label = { Text(stringResource(R.string.notepad_column_mode_text)) })
                FilterChip(selected = numberMode, onClick = { numberMode = true }, label = { Text(stringResource(R.string.notepad_column_mode_number)) })
            }
            if (!numberMode) {
                OutlinedTextField(value = fixedText, onValueChange = { fixedText = it }, label = { Text(stringResource(R.string.notepad_column_text_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = initialText, onValueChange = { initialText = it }, label = { Text(stringResource(R.string.notepad_column_initial_label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = stepText, onValueChange = { stepText = it }, label = { Text(stringResource(R.string.notepad_column_step_label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(value = repeatText, onValueChange = { repeatText = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.notepad_column_repeat_label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                val resources = LocalResources.current
                SettingsDropdownRow(
                    title = stringResource(R.string.notepad_column_format_label),
                    options = ColumnNumberFormat.entries,
                    selectedOption = format,
                    optionLabel = { f ->
                        resources.getString(
                            when (f) {
                                ColumnNumberFormat.DECIMAL -> R.string.notepad_column_fmt_dec
                                ColumnNumberFormat.HEX_UPPER -> R.string.notepad_column_fmt_hex_upper
                                ColumnNumberFormat.HEX_LOWER -> R.string.notepad_column_fmt_hex_lower
                                ColumnNumberFormat.OCTAL -> R.string.notepad_column_fmt_oct
                                ColumnNumberFormat.BINARY -> R.string.notepad_column_fmt_bin
                            }
                        )
                    },
                    onOptionSelected = { format = it }
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.notepad_column_leading_zeros), style = MaterialTheme.typography.bodyMedium)
                    SuiteSwitch(checked = leadingZeros, onCheckedChange = { leadingZeros = it })
                }
            }
            Button(
                onClick = {
                    val spec = if (!numberMode) ColumnEditorSpec.FixedText(fixedText)
                    else ColumnEditorSpec.NumberSequence(
                        initialNumber = initialText.toLongOrNull() ?: 1L,
                        increaseBy = stepText.toLongOrNull() ?: 1L,
                        repeatCount = (repeatText.toIntOrNull() ?: 1).coerceAtLeast(1),
                        leadingZeros = leadingZeros,
                        format = format
                    )
                    onApply(spec); onDismiss()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(stringResource(R.string.notepad_column_apply)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EncodingAndFormatSheet(
    state: TextCodeEditorUiState,
    onReinterpret: (NotepadEncoding) -> Unit,
    onConvert: (NotepadEncoding) -> Unit,
    onSelectLineEnding: (NotepadLineEnding) -> Unit,
    onSelectTabWidth: (Int) -> Unit,
    onToggleAutoTrim: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingEnc by remember(state.encoding) { mutableStateOf(state.encoding) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_encoding_sheet_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            SettingsDropdownRow(
                title = stringResource(R.string.notepad_encoding_dropdown_label),
                options = NotepadEncoding.entries,
                selectedOption = pendingEnc,
                optionLabel = { it.displayLabel },
                onOptionSelected = { pendingEnc = it }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { onReinterpret(pendingEnc); onDismiss() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notepad_encoding_reinterpret), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Button(onClick = { onConvert(pendingEnc); onDismiss() }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notepad_encoding_convert), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            val resources = LocalResources.current
            SettingsDropdownRow(
                title = stringResource(R.string.notepad_eol_dropdown_label),
                options = NotepadLineEnding.entries,
                selectedOption = state.lineEnding,
                optionLabel = { resources.getString(it.labelRes) },
                onOptionSelected = { onSelectLineEnding(it) }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.notepad_tab_width_label),
                options = listOf(2, 4, 8),
                selectedOption = state.tabWidth,
                optionLabel = { "$it spaces" },
                onOptionSelected = onSelectTabWidth
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.notepad_auto_trim_ws_save), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                SuiteSwitch(checked = state.autoTrimWhitespaceOnSave, onCheckedChange = onToggleAutoTrim)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LanguagePickerSheet(
    current: NotepadLanguage,
    onSelect: (NotepadLanguage) -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf(TextFieldValue("")) }
    val filtered = remember(filter.text) {
        val q = filter.text.trim().lowercase()
        if (q.isEmpty()) NotepadLanguage.entries
        else NotepadLanguage.entries.filter { it.displayName.lowercase().contains(q) || it.id.contains(q) || it.extensions.any { e -> e.contains(q) } }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.notepad_lang_picker_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(value = filter, onValueChange = { filter = it }, label = { Text(stringResource(R.string.notepad_lang_search_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            LazyColumn(modifier = Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(filtered, key = { it.id }) { lang ->
                    Surface(
                        onClick = { onSelect(lang); onDismiss() },
                        color = if (lang == current) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(lang.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = if (lang == current) FontWeight.Bold else FontWeight.Normal)
                            Text(lang.extensions.take(3).joinToString(" "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MacroRecorderSheet(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    onDismiss: () -> Unit
) {
    var repeatStr by remember { mutableStateOf("5") }
    var saveName by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_macro_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Button(onClick = viewModel::toggleMacroRecording, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (state.isRecordingMacro) stringResource(R.string.notepad_macro_record_stop, state.recordedMacroStepCount) else stringResource(R.string.notepad_macro_record_start))
            }
            if (state.lastRecordedMacroSteps.isNotEmpty() && !state.isRecordingMacro) {
                OutlinedTextField(value = repeatStr, onValueChange = { repeatStr = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.notepad_macro_repeat_count_label)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { viewModel.runMacro(state.lastRecordedMacroSteps, 1) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_macro_play_once)) }
                    OutlinedButton(onClick = { viewModel.runMacro(state.lastRecordedMacroSteps, (repeatStr.toIntOrNull() ?: 1).coerceAtLeast(1)) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_macro_play_n, repeatStr.toIntOrNull() ?: 1)) }
                    Button(onClick = { viewModel.runMacro(state.lastRecordedMacroSteps, untilEof = true) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_macro_play_eof)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = saveName, onValueChange = { saveName = it }, label = { Text(stringResource(R.string.notepad_macro_save_name_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { viewModel.saveCurrentMacro(saveName); saveName = "" }, enabled = saveName.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_macro_save_btn)) }
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.notepad_macro_saved_heading), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            if (state.savedMacros.isEmpty()) {
                Text(stringResource(R.string.notepad_macro_none_saved), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.savedMacros.forEach { m ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${m.name} (${m.steps.size})", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = { viewModel.runMacro(m.steps, 1) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_macro_play_once)) }
                            TextButton(onClick = { viewModel.runMacro(m.steps, untilEof = true) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("EOF") }
                            IconButton(onClick = { viewModel.deleteSavedMacro(m.id) }) { Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.notepad_macro_delete_cd)) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DevToolsSheet(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    onDismiss: () -> Unit
) {
    var jsonPathExpr by remember { mutableStateOf("$.") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_dev_tools_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.prettyPrintJson(viewModel.readDocumentExcerptForAi(200_000)) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_json_pretty)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.minifyJson(viewModel.readDocumentExcerptForAi(200_000)) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_json_minify)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.sortJsonKeys(viewModel.readDocumentExcerptForAi(200_000)) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_json_sort)) }
                OutlinedButton(onClick = viewModel::inspectJsonTree, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_json_tree)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.prettyPrintXml(it) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_xml_pretty)) }
                OutlinedButton(onClick = viewModel::checkXmlBalance, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_xml_check)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.formatSql(it) } }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_sql_format)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = jsonPathExpr, onValueChange = { jsonPathExpr = it }, label = { Text(stringResource(R.string.notepad_dev_jsonpath_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                Button(onClick = { viewModel.runJsonPath(jsonPathExpr) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_dev_jsonpath_run)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { viewModel.runDevTool { Result.success(NotepadTextTransforms.encodeBase64(viewModel.readDocumentExcerptForAi(200_000), false)) } }) { Text(stringResource(R.string.notepad_dev_b64_enc)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.decodeBase64(viewModel.readDocumentExcerptForAi(200_000), false) } }) { Text(stringResource(R.string.notepad_dev_b64_dec)) }
                OutlinedButton(onClick = { viewModel.runDevTool { Result.success(NotepadTextTransforms.encodeBase64(viewModel.readDocumentExcerptForAi(200_000), true)) } }) { Text(stringResource(R.string.notepad_dev_b64url_enc)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.decodeBase64(viewModel.readDocumentExcerptForAi(200_000), true) } }) { Text(stringResource(R.string.notepad_dev_b64url_dec)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.encodeUrlPercent(it) } }) { Text(stringResource(R.string.notepad_dev_url_enc)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.decodeUrlPercent(viewModel.readDocumentExcerptForAi(200_000)) } }) { Text(stringResource(R.string.notepad_dev_url_dec)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.encodeHtmlEntities(it) } }) { Text(stringResource(R.string.notepad_dev_html_enc)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.decodeHtmlEntities(it) } }) { Text(stringResource(R.string.notepad_dev_html_dec)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.asciiToHex(it) } }) { Text(stringResource(R.string.notepad_dev_hex_enc)) }
                OutlinedButton(onClick = { viewModel.runDevTool { NotepadTextTransforms.hexToAscii(viewModel.readDocumentExcerptForAi(200_000)) } }) { Text(stringResource(R.string.notepad_dev_hex_dec)) }
                OutlinedButton(onClick = { viewModel.computeSelectionHash("MD5") }) { Text("MD5") }
                OutlinedButton(onClick = { viewModel.computeSelectionHash("SHA-1") }) { Text("SHA-1") }
                OutlinedButton(onClick = { viewModel.computeSelectionHash("SHA-256") }) { Text("SHA-256") }
            }
            state.jsonTreeRoot?.let { JsonTreeSection(it) }
            if (state.jsonPathOutput.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(state.jsonPathOutput.joinToString("\n"), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(10.dp))
                }
            }
            state.xmlBalanceReport?.let { rep ->
                Text(if (rep.isBalanced) stringResource(R.string.notepad_dev_xml_balanced) else rep.issues.joinToString("\n") { "L${it.line}: ${it.message}" }, style = MaterialTheme.typography.bodySmall, color = if (rep.isBalanced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            state.devToolOutput?.let { out ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(out.take(1000), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(10.dp))
                }
            }
        }
    }
}

@Composable
private fun JsonTreeSection(node: JsonTreeNode, depth: Int = 0) {
    var expanded by remember { mutableStateOf(depth < 1) }
    Column(modifier = Modifier.padding(start = (depth * 12).dp)) {
        Text(
            text = "${if (node.children.isEmpty()) "•" else if (expanded) "▾" else "▸"} ${node.key}: ${node.typeLabel} (${node.preview})",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.clickable(enabled = node.children.isNotEmpty()) { expanded = !expanded }.padding(vertical = 2.dp)
        )
        if (expanded) node.children.take(50).forEach { JsonTreeSection(it, depth + 1) }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TransformsAndBookmarksSheet(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    onCopyBookmarked: () -> Unit,
    onCutBookmarked: () -> Unit,
    onDismiss: () -> Unit
) {
    var sortMode by remember { mutableStateOf(LineSortMode.NATURAL_INTEGER) }
    var sortAsc by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_transforms_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.notepad_section_lines), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = viewModel::duplicateActiveLine) { Text(stringResource(R.string.notepad_tx_duplicate_line)) }
                OutlinedButton(onClick = { viewModel.moveActiveLine(true) }) { Text(stringResource(R.string.notepad_tx_move_up)) }
                OutlinedButton(onClick = { viewModel.moveActiveLine(false) }) { Text(stringResource(R.string.notepad_tx_move_down)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.joinLines(it) } }) { Text(stringResource(R.string.notepad_tx_join_lines)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.splitLinesAtWidth(it, 80) } }) { Text(stringResource(R.string.notepad_tx_split_lines)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.reverseLines(it) } }) { Text(stringResource(R.string.notepad_tx_reverse_lines)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.removeDuplicateLines(it, false) } }) { Text(stringResource(R.string.notepad_tx_dedup_all)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.removeDuplicateLines(it, true) } }) { Text(stringResource(R.string.notepad_tx_dedup_consec)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.removeEmptyLines(it, false) } }) { Text(stringResource(R.string.notepad_tx_rm_empty_strict)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.removeEmptyLines(it, true) } }) { Text(stringResource(R.string.notepad_tx_rm_empty_blank)) }
            }
            val resources = LocalResources.current
            SettingsDropdownRow(
                title = stringResource(R.string.notepad_tx_sort_mode_label),
                options = LineSortMode.entries,
                selectedOption = sortMode,
                optionLabel = { m ->
                    resources.getString(
                        when (m) {
                            LineSortMode.LEXICOGRAPHICAL -> R.string.notepad_tx_sort_lex
                            LineSortMode.NATURAL_INTEGER -> R.string.notepad_tx_sort_nat_int
                            LineSortMode.DECIMAL_NUMERIC -> R.string.notepad_tx_sort_dec
                            LineSortMode.LINE_LENGTH -> R.string.notepad_tx_sort_len
                            LineSortMode.RANDOM_SHUFFLE -> R.string.notepad_tx_sort_shuffle
                        }
                    )
                },
                onOptionSelected = { sortMode = it }
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.notepad_tx_sort_asc), style = MaterialTheme.typography.bodyMedium)
                SuiteSwitch(checked = sortAsc, onCheckedChange = { sortAsc = it })
                Spacer(Modifier.weight(1f))
                Button(onClick = { viewModel.applySortLines(sortMode, sortAsc); onDismiss() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_tx_sort_apply)) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.notepad_section_blank_indent), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.indentLines(it, state.tabWidth) } }) { Text(stringResource(R.string.notepad_tx_indent)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.unindentLines(it, state.tabWidth) } }) { Text(stringResource(R.string.notepad_tx_unindent)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.trimTrailingSpace(it) } }) { Text(stringResource(R.string.notepad_tx_trim_trailing)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.trimLeadingSpace(it) } }) { Text(stringResource(R.string.notepad_tx_trim_leading)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.trimBoth(it) } }) { Text(stringResource(R.string.notepad_tx_trim_both)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.eolToSpace(it) } }) { Text(stringResource(R.string.notepad_tx_eol_to_space)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.removeUnnecessaryBlankAndEol(it) } }) { Text(stringResource(R.string.notepad_tx_rm_unnecessary)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.tabsToSpaces(it, state.tabWidth) } }) { Text(stringResource(R.string.notepad_tx_tab_to_space)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.spacesToTabs(it, state.tabWidth, true) } }) { Text(stringResource(R.string.notepad_tx_space_to_tab_lead)) }
                OutlinedButton(onClick = { viewModel.applyTextTransform { NotepadTextTransforms.spacesToTabs(it, state.tabWidth, false) } }) { Text(stringResource(R.string.notepad_tx_space_to_tab_all)) }
                OutlinedButton(onClick = viewModel::toggleLineComment) { Text(stringResource(R.string.notepad_tx_toggle_line_comment)) }
                OutlinedButton(onClick = viewModel::toggleBlockComment) { Text(stringResource(R.string.notepad_tx_toggle_block_comment)) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.notepad_section_case), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    NotepadCaseMode.UPPERCASE to R.string.notepad_case_upper, NotepadCaseMode.LOWERCASE to R.string.notepad_case_lower,
                    NotepadCaseMode.PROPER_CASE to R.string.notepad_case_proper, NotepadCaseMode.SENTENCE_CASE to R.string.notepad_case_sentence,
                    NotepadCaseMode.CAMEL_CASE to R.string.notepad_case_camel, NotepadCaseMode.PASCAL_CASE to R.string.notepad_case_pascal,
                    NotepadCaseMode.SNAKE_CASE to R.string.notepad_case_snake, NotepadCaseMode.KEBAB_CASE to R.string.notepad_case_kebab,
                    NotepadCaseMode.INVERT_CASE to R.string.notepad_case_invert
                ).forEach { (m, lbl) -> OutlinedButton(onClick = { viewModel.applyCaseTransform(m) }) { Text(stringResource(lbl)) } }
            }
            HorizontalDivider()
            Text(stringResource(R.string.notepad_bookmarks_title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = viewModel::nextBookmark) { Text(stringResource(R.string.notepad_bookmark_next)) }
                OutlinedButton(onClick = viewModel::prevBookmark) { Text(stringResource(R.string.notepad_bookmark_prev)) }
                OutlinedButton(onClick = viewModel::inverseBookmarks) { Text(stringResource(R.string.notepad_bookmark_inverse)) }
                OutlinedButton(onClick = viewModel::clearAllBookmarks) { Text(stringResource(R.string.notepad_bookmark_clear_all)) }
                OutlinedButton(onClick = onCopyBookmarked) { Text(stringResource(R.string.notepad_bookmark_copy)) }
                OutlinedButton(onClick = onCutBookmarked) { Text(stringResource(R.string.notepad_bookmark_cut)) }
                OutlinedButton(onClick = viewModel::removeBookmarkedLines) { Text(stringResource(R.string.notepad_bookmark_remove_marked)) }
                OutlinedButton(onClick = viewModel::removeUnmarkedLines) { Text(stringResource(R.string.notepad_bookmark_remove_unmarked)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun OutlineAndFoldingSheet(
    outlineItems: List<NotepadOutlineItem>,
    onJumpLine: (Int) -> Unit,
    onFoldAll: () -> Unit,
    onUnfoldAll: () -> Unit,
    onFoldLevel: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_folding_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { onFoldAll(); onDismiss() }) { Text(stringResource(R.string.notepad_fold_all)) }
                OutlinedButton(onClick = { onUnfoldAll(); onDismiss() }) { Text(stringResource(R.string.notepad_unfold_all)) }
                (1..5).forEach { lvl -> OutlinedButton(onClick = { onFoldLevel(lvl); onDismiss() }) { Text(stringResource(R.string.notepad_fold_level, lvl)) } }
            }
            HorizontalDivider()
            Text(stringResource(R.string.notepad_outline_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (outlineItems.isEmpty()) {
                Text(stringResource(R.string.notepad_outline_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(outlineItems) { item ->
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onJumpLine(item.lineIndex + 1); onDismiss() }.padding(start = (item.depth * 12).dp, top = 8.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(item.kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Text(item.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("L${item.lineIndex + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FindInFilesSheet(
    defaultFolderPath: String,
    searchQuery: String,
    replaceQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onReplaceQueryChange: (String) -> Unit,
    onRunSearch: (folder: String, masks: String, includeSubfolders: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var folder by remember(defaultFolderPath) { mutableStateOf(defaultFolderPath) }
    var masks by remember { mutableStateOf("*.kt; *.xml; !*.min.js") }
    var includeSub by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notepad_find_in_files_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(value = folder, onValueChange = { folder = it }, label = { Text(stringResource(R.string.notepad_fif_folder_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = masks, onValueChange = { masks = it }, label = { Text(stringResource(R.string.notepad_fif_masks_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = searchQuery, onValueChange = onSearchQueryChange, label = { Text(stringResource(R.string.doc_editor_find_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = replaceQuery, onValueChange = onReplaceQueryChange, label = { Text(stringResource(R.string.doc_editor_replace_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.notepad_fif_include_subfolders), style = MaterialTheme.typography.bodyMedium)
                SuiteSwitch(checked = includeSub, onCheckedChange = { includeSub = it })
            }
            Button(onClick = { onRunSearch(folder, masks, includeSub); onDismiss() }, enabled = folder.isNotBlank() && searchQuery.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(stringResource(R.string.notepad_fif_search_btn))
            }
        }
    }
}

@Composable
internal fun BatchReplacePreviewDialog(
    previews: List<BatchReplaceFilePreview>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val totalMatches = previews.sumOf { it.matchCount }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.notepad_fif_preview_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.notepad_fif_preview_summary, previews.size, totalMatches), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(previews) { item ->
                        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text("${item.fileName} (${item.matchCount})", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(stringResource(R.string.diff_stats_summary, item.diffResult.addedCount, item.diffResult.deletedCount, item.diffResult.modifiedCount), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_fif_confirm_replace_btn)) } },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_cancel)) } }
    )
}
