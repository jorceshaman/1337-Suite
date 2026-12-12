package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderRulesSnapshot
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRuleMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * Fully labeled modal bottom sheet for overriding a folder's (or multi-selected batch's)
 * [FolderCategoryType] and configuring `GLOBAL_APP` or per-screen [FolderVisibilityScope] rules.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderCategoryAndVisibilitySheet(
    targetTitle: String,
    folderKeys: List<String>,
    rulesSnapshot: FolderRulesSnapshot,
    highlightScope: FolderVisibilityScope? = null,
    onApply: (
        categoryOverride: FolderCategoryType?,
        visibilityChanges: Map<FolderVisibilityScope, FolderVisibilityRuleMode?>
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val primaryKey = folderKeys.firstOrNull().orEmpty()
    var selectedCategory by remember(primaryKey, rulesSnapshot) {
        mutableStateOf(
            if (folderKeys.size == 1 && primaryKey.isNotEmpty()) {
                rulesSnapshot.categoryOverrides[primaryKey]
            } else {
                null
            }
        )
    }
    val scopeStates = remember(primaryKey, rulesSnapshot) {
        mutableStateMapOf<FolderVisibilityScope, FolderVisibilityRuleMode?>().apply {
            FolderVisibilityScope.entries.forEach { scope ->
                put(
                    scope,
                    if (folderKeys.size == 1 && primaryKey.isNotEmpty()) {
                        rulesSnapshot.getRuleMode(primaryKey, scope)
                    } else {
                        null
                    }
                )
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.folder_rules_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = targetTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            Text(
                text = stringResource(R.string.folder_rules_category_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.folder_rules_category_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text(stringResource(R.string.folder_rules_category_auto)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FolderCategoryType.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(stringResource(cat.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.folder_rules_visibility_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.folder_rules_visibility_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val orderedScopes = remember(highlightScope) {
                buildList {
                    add(FolderVisibilityScope.GLOBAL_APP)
                    if (highlightScope != null && highlightScope != FolderVisibilityScope.GLOBAL_APP) {
                        add(highlightScope)
                    }
                    FolderVisibilityScope.entries.forEach { if (it !in this) add(it) }
                }
            }

            orderedScopes.forEach { scope ->
                val currentMode = scopeStates[scope]
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(scope.labelRes),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (scope == highlightScope || scope == FolderVisibilityScope.GLOBAL_APP) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Medium
                        }
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = currentMode == null,
                            onClick = { scopeStates[scope] = null },
                            label = { Text(stringResource(R.string.folder_rules_mode_default)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        if (scope != FolderVisibilityScope.GLOBAL_APP) {
                            FilterChip(
                                selected = currentMode == FolderVisibilityRuleMode.INCLUDE,
                                onClick = { scopeStates[scope] = FolderVisibilityRuleMode.INCLUDE },
                                label = { Text(stringResource(R.string.folder_rules_mode_include)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        FilterChip(
                            selected = currentMode == FolderVisibilityRuleMode.EXCLUDE,
                            onClick = { scopeStates[scope] = FolderVisibilityRuleMode.EXCLUDE },
                            label = {
                                Text(
                                    stringResource(
                                        if (scope == FolderVisibilityScope.GLOBAL_APP) {
                                            R.string.folder_rules_mode_hide_global
                                        } else {
                                            R.string.folder_rules_mode_exclude
                                        }
                                    )
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            HorizontalDivider()

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onApply(selectedCategory, scopeStates.toMap())
                        onDismiss()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.folder_rules_save_btn))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    }
}
