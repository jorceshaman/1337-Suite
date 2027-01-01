package com.danielsapps.suite1337.ui.system.openwith

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.openwith.DomainRuleAction
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCandidateTarget
import com.danielsapps.suite1337.core.system.openwith.SmartOpenCategory
import com.danielsapps.suite1337.core.system.openwith.SmartOpenDomainRule
import com.danielsapps.suite1337.core.system.openwith.SmartOpenGlobalDefaults
import com.danielsapps.suite1337.core.system.openwith.SmartOpenPopupLayout
import com.danielsapps.suite1337.core.system.openwith.SmartOpenSortOrder
import com.danielsapps.suite1337.core.system.openwith.SmartOpenTimerMode
import com.danielsapps.suite1337.core.system.openwith.TempOverrideMode
import com.danielsapps.suite1337.core.system.openwith.TrackingUrlCleaner
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartOpenWithScreen(viewModel: SmartOpenWithViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusNotice) {
        val msg = state.statusNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearNotice()
    }
    LaunchedEffect(state.pendingLaunchIntent) {
        val intent = state.pendingLaunchIntent ?: return@LaunchedEffect
        runCatching { context.startActivity(intent) }
        viewModel.consumePendingIntent()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.smart_open_screen_title),
                subtitle = stringResource(R.string.smart_open_screen_subtitle),
                onBack = onBack,
                actions = {
                    if (state.activeTab == SmartOpenTab.VERIFIED_LINKS) {
                        IconButton(onClick = viewModel::refreshVerifiedLinks) {
                            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.smart_open_links_refresh_cd))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(top = innerPadding.calculateTopPadding())) {
            PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                SmartOpenTab.entries.forEach { tab ->
                    val labelRes = when (tab) {
                        SmartOpenTab.CATEGORIES -> R.string.smart_open_tab_categories
                        SmartOpenTab.BROWSER_RULES -> R.string.smart_open_tab_browser_rules
                        SmartOpenTab.VERIFIED_LINKS -> R.string.smart_open_tab_verified_links
                    }
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(stringResource(labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
            if (state.isScanningLinks || state.isMutatingLinks) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            when (state.activeTab) {
                SmartOpenTab.CATEGORIES -> CategoriesTabContent(
                    state = state, onRequestBrowserRole = viewModel::requestBrowserRole,
                    onToggleCategory = viewModel::setCategoryEnabled, onOpenCategoryEditor = viewModel::openCategoryEditor,
                    onUpdateGlobalDefaults = viewModel::updateGlobalDefaults, onClearOverride = viewModel::clearTemporaryOverride
                )
                SmartOpenTab.BROWSER_RULES -> BrowserRulesTabContent(
                    state = state, onToggleCleaner = viewModel::setTrackingCleanerEnabled,
                    onAddCustomKey = viewModel::addCustomTrackingKey, onRemoveCustomKey = viewModel::removeCustomTrackingKey,
                    onSaveRule = viewModel::saveDomainRule, onToggleRuleEnabled = viewModel::setDomainRuleEnabled,
                    onDeleteRule = viewModel::deleteDomainRule
                )
                SmartOpenTab.VERIFIED_LINKS -> VerifiedLinksManagerSection(
                    entries = state.verifiedLinks, filter = state.linksFilter, backend = state.linkBackend,
                    isMutating = state.isMutatingLinks, onFilterChange = viewModel::setLinksFilter,
                    onToggleAppLinks = viewModel::setAppLinksAllowed, onBatchSetAppLinks = viewModel::setAppLinksAllowedBatch,
                    onOpenSystemLinkSettings = viewModel::openSystemLinkSettings
                )
            }
        }
    }

    state.editingCategory?.let { editingCat ->
        SmartOpenCategoryEditorSheet(
            category = editingCat, categoryConfig = state.config.categoryConfig(editingCat),
            globalDefaults = state.config.globalDefaults, candidates = state.editingCategoryCandidates,
            isLoadingApps = state.isLoadingCategoryApps,
            onToggleEnabled = { enabled -> viewModel.setCategoryEnabled(editingCat, enabled) },
            onUpdateConfig = { transform -> viewModel.updateCategoryConfig(editingCat, transform) },
            onToggleStar = { key -> viewModel.toggleStarredDefault(editingCat, key) },
            onToggleHidden = { key, hidden -> viewModel.toggleTargetHidden(editingCat, key, hidden) },
            onMoveTarget = { key, delta -> viewModel.moveTarget(editingCat, key, delta) },
            onDismiss = viewModel::closeCategoryEditor
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoriesTabContent(
    state: SmartOpenWithUiState, onRequestBrowserRole: () -> Unit,
    onToggleCategory: (SmartOpenCategory, Boolean) -> Unit, onOpenCategoryEditor: (SmartOpenCategory) -> Unit,
    onUpdateGlobalDefaults: ((SmartOpenGlobalDefaults) -> SmartOpenGlobalDefaults) -> Unit,
    onClearOverride: (SmartOpenCategory) -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val defaults = state.config.globalDefaults
    val activeOverrides = state.config.activeOverrides.values.toList()
    val timeFormatter = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Language, contentDescription = null)
                        Text(stringResource(R.string.smart_open_role_browser_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (state.isBrowserRoleHeld) StatusBadgeChip(text = stringResource(R.string.smart_open_role_browser_chip_active))
                    }
                    Text(
                        stringResource(
                            when {
                                state.isBrowserRoleHeld -> R.string.smart_open_role_browser_active
                                state.isBrowserRoleAvailable -> R.string.smart_open_role_browser_inactive
                                else -> R.string.smart_open_role_browser_unavailable
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onRequestBrowserRole, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(if (state.isBrowserRoleHeld) R.string.smart_open_role_browser_btn_change else R.string.smart_open_role_browser_btn_set), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (activeOverrides.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.smart_open_active_overrides_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        activeOverrides.forEach { ov ->
                            val cat = SmartOpenCategory.fromId(ov.categoryId) ?: return@forEach
                            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.smart_open_override_target_label, stringResource(cat.titleRes), ov.targetLabel.ifBlank { ov.targetKey }), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = when {
                                            ov.mode == TempOverrideMode.NEXT_5_OPENS && ov.remainingOpens != null ->
                                                pluralStringResource(R.plurals.smart_open_override_opens_left, ov.remainingOpens, ov.remainingOpens)
                                            ov.expiresAtEpochMs != null ->
                                                stringResource(R.string.smart_open_override_until_time, timeFormatter.format(Date(ov.expiresAtEpochMs)))
                                            else -> stringResource(ov.mode.labelRes)
                                        },
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { onClearOverride(cat) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.smart_open_override_clear_btn))
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.smart_open_global_defaults_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.smart_open_global_defaults_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SettingsDropdownRow(
                        title = stringResource(R.string.smart_open_timer_mode_label),
                        options = SmartOpenTimerMode.entries, selectedOption = defaults.timerMode,
                        optionLabel = { resources.getString(it.labelRes) },
                        onOptionSelected = { mode ->
                            onUpdateGlobalDefaults { it.copy(timerMode = mode, countdownSeconds = if (mode == SmartOpenTimerMode.INSTANT) 0 else it.countdownSeconds.coerceAtLeast(1)) }
                        }
                    )
                    if (defaults.timerMode == SmartOpenTimerMode.COUNTDOWN) {
                        val sliderSec = defaults.countdownSeconds.coerceIn(1, 30)
                        Text(stringResource(R.string.smart_open_countdown_seconds_label, sliderSec), style = MaterialTheme.typography.bodySmall)
                        SuiteSlider(value = sliderSec.toFloat(), onValueChange = { v -> onUpdateGlobalDefaults { it.copy(countdownSeconds = v.roundToInt().coerceIn(1, 30)) } }, valueRange = 1f..30f)
                    }
                    EditorSwitchRow(stringResource(R.string.smart_open_hide_countdown_bar_title), stringResource(R.string.smart_open_hide_countdown_bar_sub), defaults.hideCountdownBar) { checked -> onUpdateGlobalDefaults { it.copy(hideCountdownBar = checked) } }
                    SettingsDropdownRow(
                        title = stringResource(R.string.smart_open_layout_label),
                        options = SmartOpenPopupLayout.entries, selectedOption = defaults.layout,
                        optionLabel = { resources.getString(it.labelRes) },
                        onOptionSelected = { layout -> onUpdateGlobalDefaults { it.copy(layout = layout) } }
                    )
                    if (defaults.layout != SmartOpenPopupLayout.DETAILED_LIST) {
                        Text(stringResource(R.string.smart_open_columns_label, defaults.columns), style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            (SmartOpenGlobalDefaults.MIN_COLUMNS..SmartOpenGlobalDefaults.MAX_COLUMNS).forEach { cols ->
                                FilterChip(selected = defaults.columns == cols, onClick = { onUpdateGlobalDefaults { it.copy(columns = cols) } }, label = { Text(cols.toString()) }, modifier = Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    SettingsDropdownRow(
                        title = stringResource(R.string.smart_open_sort_order_label),
                        options = SmartOpenSortOrder.entries, selectedOption = defaults.sortOrder,
                        optionLabel = { resources.getString(it.labelRes) },
                        onOptionSelected = { sort -> onUpdateGlobalDefaults { it.copy(sortOrder = sort) } }
                    )
                    EditorSwitchRow(stringResource(R.string.smart_open_disable_anim_title), stringResource(R.string.smart_open_disable_anim_sub), defaults.disablePopupAnimation) { checked -> onUpdateGlobalDefaults { it.copy(disablePopupAnimation = checked) } }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.smart_open_categories_section_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.smart_open_categories_section_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        items(SmartOpenCategory.entries, key = { it.id }) { category ->
            val cfg = state.config.categoryConfig(category)
            Card(modifier = Modifier.fillMaxWidth().clickable { onOpenCategoryEditor(category) }) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(category.titleRes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(category.subtitleRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StatusBadgeChip(text = stringResource(if (cfg.enabled) R.string.smart_open_cat_status_enabled else R.string.smart_open_cat_status_disabled))
                            StatusBadgeChip(text = stringResource(if (cfg.useGlobalDefaults) R.string.smart_open_cat_status_global else R.string.smart_open_cat_status_custom))
                            if (cfg.hiddenTargetKeys.isNotEmpty()) {
                                StatusBadgeChip(text = stringResource(R.string.smart_open_cat_hidden_count, cfg.hiddenTargetKeys.size))
                            }
                        }
                    }
                    SuiteSwitch(checked = cfg.enabled, onCheckedChange = { enabled -> onToggleCategory(category, enabled) })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserRulesTabContent(
    state: SmartOpenWithUiState, onToggleCleaner: (Boolean) -> Unit,
    onAddCustomKey: (String) -> Unit, onRemoveCustomKey: (String) -> Unit,
    onSaveRule: (String?, String, String, String, String, DomainRuleAction) -> UiText?,
    onToggleRuleEnabled: (String, Boolean) -> Unit, onDeleteRule: (String) -> Unit
) {
    var customKeyInput by remember { mutableStateOf(TextFieldValue("")) }
    var testUrlInput by remember { mutableStateOf(TextFieldValue("")) }
    var editingRule by remember { mutableStateOf<SmartOpenDomainRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }

    val cleaner = state.config.trackingCleaner
    val testResult = remember(testUrlInput.text, cleaner.customKeys) {
        if (testUrlInput.text.isBlank()) null else TrackingUrlCleaner.cleanAlways(testUrlInput.text, cleaner.customKeys)
    }

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorSwitchRow(stringResource(R.string.smart_open_cleaner_title), stringResource(R.string.smart_open_cleaner_sub), cleaner.enabled, onToggleCleaner)
                    Text(stringResource(R.string.smart_open_cleaner_custom_label), style = MaterialTheme.typography.labelLarge)
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = customKeyInput, onValueChange = { customKeyInput = it }, singleLine = true,
                            placeholder = { Text(stringResource(R.string.smart_open_cleaner_custom_hint)) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        )
                        Button(
                            onClick = { if (customKeyInput.text.isNotBlank()) { onAddCustomKey(customKeyInput.text); customKeyInput = TextFieldValue("") } },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(stringResource(R.string.smart_open_cleaner_add_key_btn)) }
                    }
                    if (cleaner.customKeys.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            cleaner.customKeys.sorted().forEach { key ->
                                InputChip(
                                    selected = false, onClick = { onRemoveCustomKey(key) },
                                    label = { Text(key, fontFamily = FontFamily.Monospace) },
                                    trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.smart_open_cleaner_remove_key_cd, key)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = testUrlInput, onValueChange = { testUrlInput = it }, singleLine = true,
                        label = { Text(stringResource(R.string.smart_open_cleaner_test_label)) },
                        placeholder = { Text(stringResource(R.string.smart_open_cleaner_test_hint)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    )
                    testResult?.let { res ->
                        Text(
                            text = if (res.wasModified) stringResource(R.string.smart_open_cleaner_test_result_stripped, res.cleanedUrl)
                            else stringResource(R.string.smart_open_cleaner_test_result_clean),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = if (res.wasModified) FontFamily.Monospace else FontFamily.Default,
                            color = if (res.wasModified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.smart_open_domain_rules_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.smart_open_domain_rules_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { editingRule = null; showRuleDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null); Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.smart_open_domain_rules_add_btn))
                }
            }
        }

        if (state.config.domainRules.isEmpty()) {
            item {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.smart_open_domain_rules_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(14.dp))
                }
            }
        } else {
            items(state.config.domainRules, key = { it.id }) { rule ->
                Card(modifier = Modifier.fillMaxWidth().clickable { editingRule = rule; showRuleDialog = true }) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(rule.hostPattern + rule.pathPrefix, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(rule.targetLabel.ifBlank { rule.targetKey } + " · " + stringResource(rule.action.labelRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SuiteSwitch(checked = rule.enabled, onCheckedChange = { enabled -> onToggleRuleEnabled(rule.id, enabled) })
                        IconButton(onClick = { onDeleteRule(rule.id) }) { Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.smart_open_rule_delete_cd)) }
                    }
                }
            }
        }
    }

    if (showRuleDialog) {
        DomainRuleEditorDialog(editingRule, state.browserCandidates, onSaveRule) { showRuleDialog = false }
    }
}

@Composable
private fun DomainRuleEditorDialog(
    initialRule: SmartOpenDomainRule?, browserTargets: List<SmartOpenCandidateTarget>,
    onSave: (String?, String, String, String, String, DomainRuleAction) -> UiText?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    var hostValue by remember(initialRule) { mutableStateOf(TextFieldValue(initialRule?.hostPattern.orEmpty())) }
    var pathValue by remember(initialRule) { mutableStateOf(TextFieldValue(initialRule?.pathPrefix.orEmpty())) }
    var action by remember(initialRule) { mutableStateOf(initialRule?.action ?: DomainRuleAction.PRE_SELECT_COUNTDOWN) }
    var selectedTarget by remember(initialRule, browserTargets) {
        mutableStateOf(browserTargets.firstOrNull { it.targetKey == initialRule?.targetKey } ?: browserTargets.firstOrNull())
    }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initialRule == null) R.string.smart_open_rule_dialog_title_add else R.string.smart_open_rule_dialog_title_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = hostValue, onValueChange = { hostValue = it; errorText = null }, singleLine = true,
                    label = { Text(stringResource(R.string.smart_open_rule_host_label)) },
                    placeholder = { Text(stringResource(R.string.smart_open_rule_host_hint)) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pathValue, onValueChange = { pathValue = it }, singleLine = true,
                    label = { Text(stringResource(R.string.smart_open_rule_path_label)) },
                    placeholder = { Text(stringResource(R.string.smart_open_rule_path_hint)) },
                    modifier = Modifier.fillMaxWidth()
                )
                if (browserTargets.isNotEmpty() && selectedTarget != null) {
                    SettingsDropdownRow(
                        title = stringResource(R.string.smart_open_rule_target_label),
                        options = browserTargets, selectedOption = selectedTarget!!,
                        optionLabel = { it.displayLabel },
                        onOptionSelected = { selectedTarget = it; errorText = null }
                    )
                }
                SettingsDropdownRow(
                    title = stringResource(R.string.smart_open_rule_action_label),
                    options = DomainRuleAction.entries, selectedOption = action,
                    optionLabel = { resources.getString(it.labelRes) },
                    onOptionSelected = { action = it }
                )
                errorText?.let { err -> Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val target = selectedTarget
                val err = onSave(initialRule?.id, hostValue.text, pathValue.text, target?.targetKey.orEmpty(), target?.displayLabel.orEmpty(), action)
                if (err == null) onDismiss() else errorText = err.asString(context)
            }) { Text(stringResource(R.string.smart_open_rule_save_btn)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.smart_open_rule_cancel_btn)) } }
    )
}
