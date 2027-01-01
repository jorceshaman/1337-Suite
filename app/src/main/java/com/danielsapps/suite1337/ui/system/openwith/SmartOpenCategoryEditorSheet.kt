package com.danielsapps.suite1337.ui.system.openwith

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCandidateTarget
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategory
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategoryConfig
import com.danielsapps.suite1337.core.system.openwith.SmartOpenGlobalDefaults
import com.danielsapps.suite1337.core.system.openwith.SmartOpenPopupLayout
import com.danielsapps.suite1337.core.system.openwith.SmartOpenSortOrder
import com.danielsapps.suite1337.core.system.openwith.SmartOpenTimerMode
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SmartOpenCategoryEditorSheet(
    category: SmartOpenCategory,
    categoryConfig: SmartOpenCategoryConfig,
    globalDefaults: SmartOpenGlobalDefaults,
    candidates: List<SmartOpenCandidateTarget>,
    isLoadingApps: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onUpdateConfig: ((SmartOpenCategoryConfig) -> SmartOpenCategoryConfig) -> Unit,
    onToggleStar: (String) -> Unit,
    onToggleHidden: (String, Boolean) -> Unit,
    onMoveTarget: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val effectiveTimerMode = categoryConfig.timerMode ?: globalDefaults.timerMode
    val effectiveCountdown = (categoryConfig.countdownSeconds ?: globalDefaults.countdownSeconds)
        .coerceIn(1, SmartOpenGlobalDefaults.MAX_COUNTDOWN_SECONDS)
    val effectiveHideBar = categoryConfig.hideCountdownBar ?: globalDefaults.hideCountdownBar
    val effectiveLayout = categoryConfig.layout ?: globalDefaults.layout
    val effectiveColumns = (categoryConfig.columns ?: globalDefaults.columns)
        .coerceIn(SmartOpenGlobalDefaults.MIN_COLUMNS, SmartOpenGlobalDefaults.MAX_COLUMNS)
    val effectiveSort = categoryConfig.sortOrder ?: globalDefaults.sortOrder
    val effectiveDisableAnim = categoryConfig.disablePopupAnimation ?: globalDefaults.disablePopupAnimation

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(category.titleRes),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(category.subtitleRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            item {
                EditorSwitchRow(
                    title = stringResource(R.string.smart_open_editor_alias_toggle_title),
                    subtitle = stringResource(R.string.smart_open_editor_alias_toggle_sub),
                    checked = categoryConfig.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            item {
                EditorSwitchRow(
                    title = stringResource(R.string.smart_open_editor_use_global_title),
                    subtitle = stringResource(R.string.smart_open_editor_use_global_sub),
                    checked = categoryConfig.useGlobalDefaults,
                    onCheckedChange = { useGlobal ->
                        onUpdateConfig { it.copy(useGlobalDefaults = useGlobal) }
                    }
                )
            }

            if (!categoryConfig.useGlobalDefaults) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SettingsDropdownRow(
                                title = stringResource(R.string.smart_open_timer_mode_label),
                                options = SmartOpenTimerMode.entries,
                                selectedOption = effectiveTimerMode,
                                optionLabel = { resources.getString(it.labelRes) },
                                onOptionSelected = { mode ->
                                    onUpdateConfig {
                                        it.copy(
                                            timerMode = mode,
                                            countdownSeconds = if (mode == SmartOpenTimerMode.INSTANT) 0
                                            else (it.countdownSeconds ?: globalDefaults.countdownSeconds).coerceAtLeast(1)
                                        )
                                    }
                                }
                            )
                            if (effectiveTimerMode == SmartOpenTimerMode.COUNTDOWN) {
                                Text(
                                    text = stringResource(R.string.smart_open_countdown_seconds_label, effectiveCountdown),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                SuiteSlider(
                                    value = effectiveCountdown.toFloat(),
                                    onValueChange = { v ->
                                        onUpdateConfig { it.copy(countdownSeconds = v.roundToInt().coerceIn(1, 30)) }
                                    },
                                    valueRange = 1f..30f
                                )
                            }
                            EditorSwitchRow(
                                title = stringResource(R.string.smart_open_hide_countdown_bar_title),
                                subtitle = stringResource(R.string.smart_open_hide_countdown_bar_sub),
                                checked = effectiveHideBar,
                                onCheckedChange = { checked ->
                                    onUpdateConfig { it.copy(hideCountdownBar = checked) }
                                }
                            )
                            SettingsDropdownRow(
                                title = stringResource(R.string.smart_open_layout_label),
                                options = SmartOpenPopupLayout.entries,
                                selectedOption = effectiveLayout,
                                optionLabel = { resources.getString(it.labelRes) },
                                onOptionSelected = { layout -> onUpdateConfig { it.copy(layout = layout) } }
                            )
                            if (effectiveLayout != SmartOpenPopupLayout.DETAILED_LIST) {
                                Text(
                                    text = stringResource(R.string.smart_open_columns_label, effectiveColumns),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    (SmartOpenGlobalDefaults.MIN_COLUMNS..SmartOpenGlobalDefaults.MAX_COLUMNS).forEach { cols ->
                                        FilterChip(
                                            selected = effectiveColumns == cols,
                                            onClick = { onUpdateConfig { it.copy(columns = cols) } },
                                            label = { Text(cols.toString()) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                            }
                            SettingsDropdownRow(
                                title = stringResource(R.string.smart_open_sort_order_label),
                                options = SmartOpenSortOrder.entries,
                                selectedOption = effectiveSort,
                                optionLabel = { resources.getString(it.labelRes) },
                                onOptionSelected = { sort -> onUpdateConfig { it.copy(sortOrder = sort) } }
                            )
                            EditorSwitchRow(
                                title = stringResource(R.string.smart_open_disable_anim_title),
                                subtitle = stringResource(R.string.smart_open_disable_anim_sub),
                                checked = effectiveDisableAnim,
                                onCheckedChange = { checked ->
                                    onUpdateConfig { it.copy(disablePopupAnimation = checked) }
                                }
                            )
                        }
                    }
                }
            }

            item {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.smart_open_editor_apps_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            if (isLoadingApps) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            } else if (candidates.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.smart_open_editor_apps_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                itemsIndexed(candidates, key = { _, item -> item.targetKey }) { index, target ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(
                            alpha = if (target.isHidden) 0.25f else 0.55f
                        ),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = target.displayLabel,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (target.isInternalSuiteTarget) {
                                        StatusBadgeChip(text = stringResource(R.string.smart_open_badge_suite))
                                    }
                                    if (target.isHidden) {
                                        StatusBadgeChip(text = stringResource(R.string.smart_open_editor_hidden_tag))
                                    }
                                }
                                Text(
                                    text = if (target.usageCount > 0) {
                                        stringResource(R.string.smart_open_editor_used_count, target.usageCount) +
                                            " · " + target.packageName
                                    } else {
                                        target.packageName
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (effectiveSort == SmartOpenSortOrder.MANUAL_ORDER) {
                                IconButton(
                                    onClick = { onMoveTarget(target.targetKey, -1) },
                                    enabled = index > 0
                                ) {
                                    Icon(
                                        Icons.Rounded.ArrowUpward,
                                        contentDescription = stringResource(R.string.smart_open_editor_move_up_cd),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onMoveTarget(target.targetKey, 1) },
                                    enabled = index < candidates.lastIndex
                                ) {
                                    Icon(
                                        Icons.Rounded.ArrowDownward,
                                        contentDescription = stringResource(R.string.smart_open_editor_move_down_cd),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onToggleStar(target.targetKey) },
                                enabled = !target.isHidden
                            ) {
                                Icon(
                                    if (target.isStarred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = stringResource(R.string.smart_open_editor_starred_cd),
                                    tint = if (target.isStarred) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onToggleHidden(target.targetKey, !target.isHidden) }) {
                                Icon(
                                    if (target.isHidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(R.string.smart_open_editor_hide_cd)
                                )
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(top = 6.dp, bottom = 8.dp)
                ) {
                    Text(stringResource(R.string.smart_open_editor_done_btn))
                }
            }
        }
    }
}

@Composable
internal fun EditorSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
