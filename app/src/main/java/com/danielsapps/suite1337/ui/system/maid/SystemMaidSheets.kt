package com.danielsapps.suite1337.ui.system.maid

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.system.maid.ApkInstallerAgeFlag
import com.danielsapps.suite1337.core.system.maid.AppCacheCleanerEngine
import com.danielsapps.suite1337.core.system.maid.BuiltInCleanerRuleId
import com.danielsapps.suite1337.core.system.maid.CorpseLocationBadge
import com.danielsapps.suite1337.core.system.maid.CustomCleanerRule
import com.danielsapps.suite1337.core.system.maid.MaidExclusionKind
import com.danielsapps.suite1337.core.system.maid.MaidModuleId
import com.danielsapps.suite1337.core.system.maid.MaidScheduleConfig
import com.danielsapps.suite1337.core.system.maid.MaidScheduleFrequency
import com.danielsapps.suite1337.core.system.maid.MaidScheduleMode
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@Composable
internal fun SystemMaidSheetsHost(
    state: SystemMaidUiState,
    viewModel: SystemMaidViewModel
) {
    state.reviewSheetModule?.let { mod ->
        MaidReviewCleanSheet(
            module = mod,
            state = state,
            onToggleCorpse = viewModel::toggleCorpseSelected,
            onToggleAppCache = viewModel::toggleAppCacheSelected,
            onToggleSystem = viewModel::toggleSystemFindingSelected,
            onToggleSqlite = viewModel::toggleSqliteFindingSelected,
            onSelectAll = { viewModel.setAllSelectedForModule(mod, it) },
            onExclude = viewModel::excludeItemAndRemove,
            onConfirmClean = { viewModel.cleanSelectedForModule(mod) },
            onDismiss = { viewModel.openReviewSheet(null) }
        )
    }

    if (state.showExclusionsSheet) {
        MaidExclusionsSheet(
            state = state,
            onAdd = viewModel::addExclusion,
            onRemove = viewModel::removeExclusion,
            onDismiss = { viewModel.setShowExclusionsSheet(false) }
        )
    }

    if (state.showRulesSheet) {
        SystemCleanerRulesSheet(
            state = state,
            onToggleBuiltIn = viewModel::setBuiltInRuleEnabled,
            onUpsertCustomRule = viewModel::upsertCustomRule,
            onDeleteCustomRule = viewModel::deleteCustomRule,
            onAddSqliteFolder = viewModel::addCustomSqliteFolder,
            onRemoveSqliteFolder = viewModel::removeCustomSqliteFolder,
            onToggleRootSqlite = viewModel::setIncludeRootSqliteDatabases,
            onDismiss = { viewModel.setShowRulesSheet(false) }
        )
    }

    if (state.showScheduleSheet) {
        MaidScheduleSheet(
            initial = state.config.schedule,
            onSave = viewModel::saveSchedule,
            onRunNow = viewModel::runScheduledMaintenanceNow,
            onDismiss = { viewModel.setShowScheduleSheet(false) }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MaidReviewCleanSheet(
    module: MaidModuleId,
    state: SystemMaidUiState,
    onToggleCorpse: (String) -> Unit,
    onToggleAppCache: (String) -> Unit,
    onToggleSystem: (String) -> Unit,
    onToggleSqlite: (String) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onExclude: (MaidExclusionKind, String) -> Unit,
    onConfirmClean: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val (selectedCount, selectedBytes) = when (module) {
        MaidModuleId.CORPSE_FINDER -> {
            val sel = state.corpseFindings.filter { it.isSelected }
            sel.size to sel.sumOf { it.sizeBytes }
        }
        MaidModuleId.APP_CLEANER -> {
            val sel = state.appCacheFindings.filter { it.isSelected }
            sel.size to sel.sumOf { it.reclaimableDirectBytes }
        }
        MaidModuleId.SYSTEM_CLEANER -> {
            val sel = state.systemFindings.filter { it.isSelected }
            sel.size to sel.sumOf { it.sizeBytes }
        }
        MaidModuleId.SQLITE_VACUUM -> {
            val sel = state.sqliteFindings.filter { it.isSelected && !it.isLockedOrActive }
            sel.size to sel.sumOf { it.reclaimableBytes }
        }
        MaidModuleId.SWIPER -> 0 to 0L
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    when (module) {
                        MaidModuleId.CORPSE_FINDER -> R.string.system_maid_mod_corpse_title
                        MaidModuleId.APP_CLEANER -> R.string.system_maid_mod_appcache_title
                        MaidModuleId.SYSTEM_CLEANER -> R.string.system_maid_mod_sysfilter_title
                        MaidModuleId.SQLITE_VACUUM -> R.string.system_maid_mod_sqlite_title
                        MaidModuleId.SWIPER -> R.string.system_maid_mod_swiper_title
                    }
                ),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = { onSelectAll(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.system_maid_btn_select_all))
                }
                TextButton(onClick = { onSelectAll(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.system_maid_btn_select_none))
                }
            }
            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                when (module) {
                    MaidModuleId.CORPSE_FINDER -> items(state.corpseFindings, key = { it.id }) { f ->
                        val badgeLabel = stringResource(
                            when (f.locationBadge) {
                                CorpseLocationBadge.PUBLIC_MEDIA -> R.string.system_maid_loc_public_media
                                CorpseLocationBadge.SD_CARD -> R.string.system_maid_loc_sd_card
                                CorpseLocationBadge.APP_DATA -> R.string.system_maid_loc_app_data
                                CorpseLocationBadge.OBB_RESOURCES -> R.string.system_maid_loc_obb
                                CorpseLocationBadge.DALVIK_CACHE -> R.string.system_maid_loc_dalvik
                            }
                        )
                        MaidFindingRow(
                            checked = f.isSelected,
                            title = "${f.formerLabel} (${f.displayName})",
                            subtitle = f.path,
                            meta = "${f.attributedPackage} • ${Formatter.formatShortFileSize(context, f.sizeBytes)}",
                            badge = badgeLabel,
                            onToggle = { onToggleCorpse(f.id) },
                            onExclude = { onExclude(MaidExclusionKind.PATH_PREFIX, f.path) }
                        )
                    }
                    MaidModuleId.APP_CLEANER -> items(state.appCacheFindings, key = { it.id }) { f ->
                        val canDirectClean = f.accessibleCachePaths.isNotEmpty()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canDirectClean) { onToggleAppCache(f.id) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = f.isSelected,
                                enabled = canDirectClean,
                                onCheckedChange = { onToggleAppCache(f.id) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(f.appLabel, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(f.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = Formatter.formatShortFileSize(context, f.displayBytes),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = {
                                runCatching {
                                    context.startActivity(AppCacheCleanerEngine.appStorageSettingsIntent(f.packageName))
                                }
                            }) {
                                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.system_maid_open_app_storage))
                            }
                            IconButton(onClick = { onExclude(MaidExclusionKind.PACKAGE_NAME, f.packageName) }) {
                                Icon(Icons.Rounded.Block, contentDescription = stringResource(R.string.system_maid_btn_exclude))
                            }
                        }
                    }
                    MaidModuleId.SYSTEM_CLEANER -> items(state.systemFindings, key = { it.id }) { f ->
                        val badge = when (f.apkAgeFlag) {
                            ApkInstallerAgeFlag.ALREADY_INSTALLED_SAME -> stringResource(R.string.system_maid_apk_same)
                            ApkInstallerAgeFlag.OLDER_THAN_INSTALLED -> stringResource(R.string.system_maid_apk_older)
                            ApkInstallerAgeFlag.NEWER_THAN_INSTALLED -> stringResource(R.string.system_maid_apk_newer)
                            ApkInstallerAgeFlag.NOT_INSTALLED -> stringResource(R.string.system_maid_apk_uninstalled)
                            ApkInstallerAgeFlag.INVALID_APK -> stringResource(R.string.system_maid_apk_invalid)
                            null -> builtInRuleLabel(f.builtInRuleId) ?: f.ruleLabel
                        }
                        MaidFindingRow(
                            checked = f.isSelected,
                            title = f.displayName,
                            subtitle = f.path,
                            meta = Formatter.formatShortFileSize(context, f.sizeBytes),
                            badge = badge,
                            onToggle = { onToggleSystem(f.id) },
                            onExclude = { onExclude(MaidExclusionKind.PATH_PREFIX, f.path) }
                        )
                    }
                    MaidModuleId.SQLITE_VACUUM -> items(state.sqliteFindings, key = { it.id }) { f ->
                        val badge = if (f.isLockedOrActive) {
                            stringResource(R.string.system_maid_db_locked_badge)
                        } else {
                            f.journalMode.uppercase()
                        }
                        MaidFindingRow(
                            checked = f.isSelected,
                            enabled = !f.isLockedOrActive,
                            title = f.displayName,
                            subtitle = f.path,
                            meta = stringResource(
                                R.string.system_maid_db_reclaim_meta,
                                Formatter.formatShortFileSize(context, f.reclaimableBytes),
                                Formatter.formatShortFileSize(context, f.sizeBytes)
                            ),
                            badge = badge,
                            onToggle = { onToggleSqlite(f.id) },
                            onExclude = { onExclude(MaidExclusionKind.PATH_PREFIX, f.path) }
                        )
                    }
                    MaidModuleId.SWIPER -> {}
                }
            }

            Button(
                onClick = onConfirmClean,
                enabled = selectedCount > 0 && !state.isCleaning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    text = pluralStringResource(
                        if (module == MaidModuleId.SQLITE_VACUUM) R.plurals.system_maid_confirm_vacuum_cta
                        else R.plurals.system_maid_confirm_clean_cta,
                        selectedCount,
                        selectedCount,
                        Formatter.formatShortFileSize(context, selectedBytes)
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.heightIn(min = 12.dp))
        }
    }
}

@Composable
private fun MaidFindingRow(
    checked: Boolean,
    title: String,
    subtitle: String,
    meta: String,
    badge: String,
    enabled: Boolean = true,
    onToggle: () -> Unit,
    onExclude: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusBadgeChip(text = badge, maxLines = 1)
                Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onExclude) {
            Icon(Icons.Rounded.Block, contentDescription = stringResource(R.string.system_maid_btn_exclude))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaidExclusionsSheet(
    state: SystemMaidUiState,
    onAdd: (MaidExclusionKind, String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var kind by remember { mutableStateOf(MaidExclusionKind.PATH_PREFIX) }
    var kindExpanded by remember { mutableStateOf(false) }
    var inputValue by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.system_maid_exclusions_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.system_maid_protected_defaults_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ExposedDropdownMenuBox(
                expanded = kindExpanded,
                onExpandedChange = { kindExpanded = !kindExpanded }
            ) {
                OutlinedTextField(
                    value = stringResource(
                        if (kind == MaidExclusionKind.PATH_PREFIX) R.string.system_maid_excl_kind_path
                        else R.string.system_maid_excl_kind_pkg
                    ),
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(kindExpanded) },
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = kindExpanded, onDismissRequest = { kindExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.system_maid_excl_kind_path)) },
                        onClick = { kind = MaidExclusionKind.PATH_PREFIX; kindExpanded = false }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.system_maid_excl_kind_pkg)) },
                        onClick = { kind = MaidExclusionKind.PACKAGE_NAME; kindExpanded = false }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = inputValue,
                    onValueChange = { inputValue = it },
                    placeholder = { Text(stringResource(R.string.system_maid_excl_input_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        if (inputValue.isNotBlank()) {
                            onAdd(kind, inputValue.trim())
                            inputValue = ""
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.system_maid_btn_add))
                }
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                items(state.config.exclusions, key = { it.id }) { ex ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ex.value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                            Text(
                                stringResource(
                                    if (ex.kind == MaidExclusionKind.PATH_PREFIX) R.string.system_maid_excl_kind_path
                                    else R.string.system_maid_excl_kind_pkg
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onRemove(ex.id) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.system_maid_btn_remove))
                        }
                    }
                }
            }
            Spacer(Modifier.heightIn(min = 12.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SystemCleanerRulesSheet(
    state: SystemMaidUiState,
    onToggleBuiltIn: (BuiltInCleanerRuleId, Boolean) -> Unit,
    onUpsertCustomRule: (CustomCleanerRule) -> Unit,
    onDeleteCustomRule: (String) -> Unit,
    onAddSqliteFolder: (String) -> Unit,
    onRemoveSqliteFolder: (String) -> Unit,
    onToggleRootSqlite: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var editingRule by remember { mutableStateOf<CustomCleanerRule?>(null) }
    var showAddRuleDialog by remember { mutableStateOf(false) }
    var newSqliteFolder by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .heightIn(max = 540.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(stringResource(R.string.system_maid_rules_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            items(BuiltInCleanerRuleId.entries) { ruleId ->
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = builtInRuleLabel(ruleId).orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(
                        checked = ruleId in state.config.enabledBuiltInRules,
                        onCheckedChange = { onToggleBuiltIn(ruleId, it) }
                    )
                }
            }
            item {
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.system_maid_custom_rules_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { editingRule = null; showAddRuleDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.system_maid_btn_add_rule))
                    }
                }
            }
            items(state.config.customRules, key = { it.id }) { rule ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingRule = rule; showAddRuleDialog = true }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(rule.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOf(rule.namePattern, rule.extensions.joinToString(","))
                                .filter { it.isNotBlank() }.joinToString(" • ").ifBlank { "*" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    SuiteSwitch(checked = rule.enabled, onCheckedChange = { onUpsertCustomRule(rule.copy(enabled = it)) })
                    IconButton(onClick = { onDeleteCustomRule(rule.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.system_maid_btn_remove))
                    }
                }
            }
            item {
                HorizontalDivider()
                Text(stringResource(R.string.system_maid_sqlite_folders_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (state.rootEnabledInSettings) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.system_maid_sqlite_include_root), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        SuiteSwitch(checked = state.config.includeRootSqliteDatabases, onCheckedChange = onToggleRootSqlite)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newSqliteFolder,
                        onValueChange = { newSqliteFolder = it },
                        placeholder = { Text(stringResource(R.string.system_maid_sqlite_folder_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (newSqliteFolder.isNotBlank()) {
                                onAddSqliteFolder(newSqliteFolder.trim())
                                newSqliteFolder = ""
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.system_maid_btn_add))
                    }
                }
            }
            items(state.config.customSqliteFolders) { folder ->
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(folder, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.StartEllipsis)
                    IconButton(onClick = { onRemoveSqliteFolder(folder) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.system_maid_btn_remove))
                    }
                }
            }
            item { Spacer(Modifier.heightIn(min = 16.dp)) }
        }
    }

    if (showAddRuleDialog) {
        CustomRuleEditorDialog(
            initial = editingRule,
            onSave = {
                onUpsertCustomRule(it)
                showAddRuleDialog = false
            },
            onDismiss = { showAddRuleDialog = false }
        )
    }
}

@Composable
private fun CustomRuleEditorDialog(
    initial: CustomCleanerRule?,
    onSave: (CustomCleanerRule) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var rootsCsv by remember { mutableStateOf(initial?.targetRoots?.joinToString(", ").orEmpty()) }
    var pattern by remember { mutableStateOf(initial?.namePattern.orEmpty()) }
    var useRegex by remember { mutableStateOf(initial?.useRegex ?: false) }
    var extensionsCsv by remember { mutableStateOf(initial?.extensions?.joinToString(", ").orEmpty()) }
    var minAgeDays by remember { mutableStateOf((initial?.minAgeDays ?: 0).takeIf { it > 0 }?.toString().orEmpty()) }
    var minSizeMb by remember { mutableStateOf(((initial?.minSizeBytes ?: 0L) / 1_048_576L).takeIf { it > 0L }?.toString().orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.system_maid_custom_rule_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.system_maid_rule_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = rootsCsv, onValueChange = { rootsCsv = it }, label = { Text(stringResource(R.string.system_maid_rule_roots_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = pattern, onValueChange = { pattern = it }, label = { Text(stringResource(R.string.system_maid_rule_pattern_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.system_maid_rule_use_regex), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    SuiteSwitch(checked = useRegex, onCheckedChange = { useRegex = it })
                }
                OutlinedTextField(value = extensionsCsv, onValueChange = { extensionsCsv = it }, label = { Text(stringResource(R.string.system_maid_rule_ext_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = minAgeDays, onValueChange = { minAgeDays = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.system_maid_rule_min_age_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = minSizeMb, onValueChange = { minSizeMb = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.system_maid_rule_min_size_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    val rule = CustomCleanerRule(
                        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
                        name = name.trim(),
                        enabled = initial?.enabled ?: true,
                        targetRoots = rootsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                        namePattern = pattern.trim(),
                        useRegex = useRegex,
                        extensions = extensionsCsv.split(',').map { it.trim().trimStart('.') }.filter { it.isNotEmpty() },
                        minAgeDays = minAgeDays.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                        minSizeBytes = (minSizeMb.toLongOrNull()?.coerceAtLeast(0L) ?: 0L) * 1_048_576L
                    )
                    onSave(rule)
                }
            ) {
                Text(stringResource(R.string.system_maid_btn_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.system_maid_btn_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaidScheduleSheet(
    initial: MaidScheduleConfig,
    onSave: (MaidScheduleConfig) -> Unit,
    onRunNow: () -> Unit,
    onDismiss: () -> Unit
) {
    var freq by remember { mutableStateOf(initial.frequency) }
    var freqExpanded by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(initial.mode) }
    var modeExpanded by remember { mutableStateOf(false) }
    var charging by remember { mutableStateOf(initial.requiresCharging) }
    var idle by remember { mutableStateOf(initial.requiresDeviceIdle) }
    var safeRules by remember { mutableStateOf(initial.autoCleanSafeRules) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.system_maid_sched_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (initial.lastRunSummary.isNotBlank()) {
                Text(initial.lastRunSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ExposedDropdownMenuBox(expanded = freqExpanded, onExpandedChange = { freqExpanded = !freqExpanded }) {
                OutlinedTextField(
                    value = scheduleFrequencyLabel(freq),
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text(stringResource(R.string.system_maid_sched_freq_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(freqExpanded) },
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = freqExpanded, onDismissRequest = { freqExpanded = false }) {
                    MaidScheduleFrequency.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(scheduleFrequencyLabel(option)) },
                            onClick = { freq = option; freqExpanded = false }
                        )
                    }
                }
            }
            ExposedDropdownMenuBox(expanded = modeExpanded, onExpandedChange = { modeExpanded = !modeExpanded }) {
                OutlinedTextField(
                    value = stringResource(
                        if (mode == MaidScheduleMode.SCAN_NOTIFY_ONLY) R.string.system_maid_sched_mode_scan_only
                        else R.string.system_maid_sched_mode_auto_safe
                    ),
                    onValueChange = {},
                    readOnly = true,
                    singleLine = true,
                    label = { Text(stringResource(R.string.system_maid_sched_mode_label)) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(modeExpanded) },
                    modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                )
                ExposedDropdownMenu(expanded = modeExpanded, onDismissRequest = { modeExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.system_maid_sched_mode_scan_only)) },
                        onClick = { mode = MaidScheduleMode.SCAN_NOTIFY_ONLY; modeExpanded = false }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.system_maid_sched_mode_auto_safe)) },
                        onClick = { mode = MaidScheduleMode.AUTO_CLEAN_SAFE_RULES; modeExpanded = false }
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.system_maid_sched_charging), modifier = Modifier.weight(1f))
                SuiteSwitch(checked = charging, onCheckedChange = { charging = it })
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.system_maid_sched_idle), modifier = Modifier.weight(1f))
                SuiteSwitch(checked = idle, onCheckedChange = { idle = it })
            }
            if (mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES) {
                BuiltInCleanerRuleId.entries.filter { it.safeForAutoClean }.forEach { ruleId ->
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(builtInRuleLabel(ruleId).orEmpty(), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Checkbox(
                            checked = ruleId in safeRules,
                            onCheckedChange = { on -> safeRules = if (on) safeRules + ruleId else safeRules - ruleId }
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onRunNow, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.system_maid_sched_run_now), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = {
                        onSave(
                            initial.copy(
                                frequency = freq,
                                mode = mode,
                                requiresCharging = charging,
                                requiresDeviceIdle = idle,
                                autoCleanSafeRules = safeRules
                            )
                        )
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.system_maid_btn_save), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.heightIn(min = 12.dp))
        }
    }
}

@Composable
private fun builtInRuleLabel(ruleId: BuiltInCleanerRuleId?): String? = when (ruleId) {
    BuiltInCleanerRuleId.EMPTY_DIRECTORIES -> stringResource(R.string.system_maid_rule_empty_dirs)
    BuiltInCleanerRuleId.TEMPORARY_FILES -> stringResource(R.string.system_maid_rule_temp_files)
    BuiltInCleanerRuleId.LOG_CRASH_FILES -> stringResource(R.string.system_maid_rule_logs)
    BuiltInCleanerRuleId.DOWNLOADED_APKS -> stringResource(R.string.system_maid_rule_apks)
    BuiltInCleanerRuleId.DESKTOP_METADATA_JUNK -> stringResource(R.string.system_maid_rule_desktop_junk)
    BuiltInCleanerRuleId.LOST_DIR_FRAGMENTS -> stringResource(R.string.system_maid_rule_lost_dir)
    null -> null
}

@Composable
private fun scheduleFrequencyLabel(freq: MaidScheduleFrequency): String = stringResource(
    when (freq) {
        MaidScheduleFrequency.OFF -> R.string.system_maid_sched_freq_off
        MaidScheduleFrequency.DAILY -> R.string.system_maid_sched_freq_daily
        MaidScheduleFrequency.EVERY_3_DAYS -> R.string.system_maid_sched_freq_3days
        MaidScheduleFrequency.WEEKLY -> R.string.system_maid_sched_freq_weekly
    }
)
