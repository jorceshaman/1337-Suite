package com.danielsapps.suite1337.ui.music.smartplaylist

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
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
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistMatchMode
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistRule
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSortOrder
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSpec
import com.danielsapps.suite1337.core.music.smartplaylist.SmartRuleField
import com.danielsapps.suite1337.core.music.smartplaylist.SmartRuleOperator
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SmartPlaylistEditorSheet(
    initialSpec: SmartPlaylistSpec,
    isExistingCustom: Boolean,
    previewCount: Int,
    onPreviewChanged: (SmartPlaylistSpec) -> Unit,
    onSave: (SmartPlaylistSpec) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember(initialSpec.id) { mutableStateOf(initialSpec.name) }
    var matchMode by remember(initialSpec.id) { mutableStateOf(initialSpec.matchMode) }
    var rules by remember(initialSpec.id) { mutableStateOf(initialSpec.rules) }
    var sortOrder by remember(initialSpec.id) { mutableStateOf(initialSpec.sortOrder) }
    var maxItemsText by remember(initialSpec.id) { mutableStateOf(initialSpec.maxItems?.toString().orEmpty()) }
    var maxDurationText by remember(initialSpec.id) { mutableStateOf(initialSpec.maxDurationMinutes?.toString().orEmpty()) }

    val draft = remember(initialSpec.id, name, matchMode, rules, sortOrder, maxItemsText, maxDurationText) {
        initialSpec.copy(
            name = name,
            matchMode = matchMode,
            rules = rules,
            sortOrder = sortOrder,
            maxItems = maxItemsText.toIntOrNull()?.takeIf { it > 0 },
            maxDurationMinutes = maxDurationText.toIntOrNull()?.takeIf { it > 0 }
        )
    }

    LaunchedEffect(draft) {
        onPreviewChanged(draft)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(
                    if (isExistingCustom) R.string.sp_editor_edit_title else R.string.sp_editor_new_title
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(
                        R.string.sp_editor_live_preview,
                        pluralStringResource(R.plurals.music_tracks_count, previewCount, previewCount)
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.sp_editor_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SmartPlaylistMatchMode.entries.forEach { mode ->
                    FilterChip(
                        selected = matchMode == mode,
                        onClick = { matchMode = mode },
                        label = { Text(stringResource(mode.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.sp_editor_rules_header),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedButton(
                    onClick = {
                        rules = rules + SmartPlaylistRule(
                            id = UUID.randomUUID().toString(),
                            field = SmartRuleField.ARTIST,
                            operator = SmartRuleOperator.CONTAINS
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.sp_editor_add_rule),
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            rules.forEachIndexed { idx, rule ->
                SmartPlaylistRuleEditorCard(
                    rule = rule,
                    onChange = { updated ->
                        rules = rules.toMutableList().apply { set(idx, updated) }
                    },
                    onRemove = {
                        rules = rules.filterIndexed { i, _ -> i != idx }
                    }
                )
            }

            HorizontalDivider()

            SmartPlaylistEnumDropdown(
                label = stringResource(R.string.sp_editor_sort_label),
                selectedLabel = stringResource(sortOrder.labelRes),
                options = SmartPlaylistSortOrder.entries,
                optionLabel = { stringResource(it.labelRes) },
                onSelect = { sortOrder = it }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = maxItemsText,
                    onValueChange = { maxItemsText = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.sp_editor_max_items_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = maxDurationText,
                    onValueChange = { maxDurationText = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.sp_editor_max_duration_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onSave(draft) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.sp_editor_save_btn))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                if (onDelete != null && isExistingCustom) {
                    TextButton(
                        onClick = onDelete,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = stringResource(R.string.smart_playlist_delete_btn),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartPlaylistRuleEditorCard(
    rule: SmartPlaylistRule,
    onChange: (SmartPlaylistRule) -> Unit,
    onRemove: () -> Unit
) {
    val operators = remember(rule.field) { SmartRuleOperator.applicableOperatorsFor(rule.field) }
    val activeOp = if (rule.operator in operators) rule.operator else operators.first()

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SmartPlaylistEnumDropdown(
                    label = stringResource(R.string.sp_editor_field_label),
                    selectedLabel = stringResource(rule.field.labelRes),
                    options = SmartRuleField.entries,
                    optionLabel = { stringResource(it.labelRes) },
                    onSelect = { newField ->
                        val nextOps = SmartRuleOperator.applicableOperatorsFor(newField)
                        onChange(
                            rule.copy(
                                field = newField,
                                operator = nextOps.first(),
                                textValue = "",
                                numberA = if (newField == SmartRuleField.RATING) 4L else if (newField == SmartRuleField.YEAR) 2000L else 0L,
                                numberB = if (newField == SmartRuleField.RATING) 5L else if (newField == SmartRuleField.YEAR) 2026L else 0L
                            )
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.sp_editor_remove_rule_cd)
                    )
                }
            }

            SmartPlaylistEnumDropdown(
                label = stringResource(R.string.sp_editor_operator_label),
                selectedLabel = stringResource(activeOp.labelRes),
                options = operators,
                optionLabel = { stringResource(it.labelRes) },
                onSelect = { newOp -> onChange(rule.copy(operator = newOp)) }
            )

            when {
                activeOp in setOf(
                    SmartRuleOperator.IS_TRUE,
                    SmartRuleOperator.IS_FALSE,
                    SmartRuleOperator.IS_NEVER,
                    SmartRuleOperator.IS_LOSSLESS,
                    SmartRuleOperator.IS_LOCAL,
                    SmartRuleOperator.IS_REMOTE
                ) -> Unit
                activeOp in setOf(
                    SmartRuleOperator.WITHIN_LAST_DAYS,
                    SmartRuleOperator.NOT_WITHIN_LAST_DAYS
                ) -> {
                    OutlinedTextField(
                        value = rule.numberA.takeIf { it > 0L }?.toString().orEmpty(),
                        onValueChange = { raw ->
                            onChange(rule.copy(numberA = raw.filter(Char::isDigit).toLongOrNull() ?: 0L))
                        },
                        label = { Text(stringResource(R.string.sp_editor_days_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                activeOp == SmartRuleOperator.BETWEEN -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = rule.numberA.toString(),
                            onValueChange = { raw ->
                                onChange(rule.copy(numberA = raw.filter(Char::isDigit).toLongOrNull() ?: 0L))
                            },
                            label = { Text(stringResource(R.string.sp_editor_value_min_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = rule.numberB.toString(),
                            onValueChange = { raw ->
                                onChange(rule.copy(numberB = raw.filter(Char::isDigit).toLongOrNull() ?: 0L))
                            },
                            label = { Text(stringResource(R.string.sp_editor_value_max_label)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                rule.field in setOf(
                    SmartRuleField.YEAR,
                    SmartRuleField.RATING,
                    SmartRuleField.PLAY_COUNT,
                    SmartRuleField.SKIP_COUNT,
                    SmartRuleField.BITRATE_KBPS,
                    SmartRuleField.DURATION_SEC
                ) -> {
                    OutlinedTextField(
                        value = rule.numberA.toString(),
                        onValueChange = { raw ->
                            onChange(rule.copy(numberA = raw.filter(Char::isDigit).toLongOrNull() ?: 0L))
                        },
                        label = { Text(stringResource(R.string.sp_editor_value_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                else -> {
                    OutlinedTextField(
                        value = rule.textValue,
                        onValueChange = { onChange(rule.copy(textValue = it)) },
                        label = { Text(stringResource(R.string.sp_editor_value_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SmartPlaylistEnumDropdown(
    label: String,
    selectedLabel: String,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    }
                )
            }
        }
    }
}
