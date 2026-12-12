package com.danielsapps.suite1337.ui.sync

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.sync.SameNameConflictChoice
import com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy
import com.danielsapps.suite1337.core.remote.sync.SyncHashConflictCandidate
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@get:StringRes
val SameNameDifferentHashPolicy.labelRes: Int
    get() = when (this) {
        SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND ->
            R.string.sync_hash_policy_ask_manual_rename_bg
        SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY ->
            R.string.sync_hash_policy_ask_manual_hold_bg
        SameNameDifferentHashPolicy.REPLACE -> R.string.sync_hash_policy_replace
        SameNameDifferentHashPolicy.RENAME_KEEP_BOTH -> R.string.sync_hash_policy_rename_keep_both
        SameNameDifferentHashPolicy.KEEP_NEWER_TIMESTAMP -> R.string.sync_hash_policy_keep_newer
    }

@get:StringRes
val SameNameDifferentHashPolicy.subtitleRes: Int
    get() = when (this) {
        SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND ->
            R.string.sync_hash_policy_ask_manual_rename_bg_sub
        SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY ->
            R.string.sync_hash_policy_ask_manual_hold_bg_sub
        SameNameDifferentHashPolicy.REPLACE -> R.string.sync_hash_policy_replace_sub
        SameNameDifferentHashPolicy.RENAME_KEEP_BOTH -> R.string.sync_hash_policy_rename_keep_both_sub
        SameNameDifferentHashPolicy.KEEP_NEWER_TIMESTAMP -> R.string.sync_hash_policy_keep_newer_sub
    }

/**
 * Reusable hash verification & duplicate-handling controls shared by `FolderSyncWizardSheet`
 * and `NetworkTransferPoliciesCard` (`SettingsScreen`).
 */
@Composable
fun SyncHashVerificationSettingsSection(
    useHashVerification: Boolean,
    ignoreDuplicateHashFiles: Boolean,
    sameNameDifferentHashPolicy: SameNameDifferentHashPolicy,
    onSetUseHashVerification: (Boolean) -> Unit,
    onSetIgnoreDuplicateHashFiles: (Boolean) -> Unit,
    onSetSameNameDifferentHashPolicy: (SameNameDifferentHashPolicy) -> Unit,
) {
    val policyLabels = SameNameDifferentHashPolicy.entries.associateWith { stringResource(it.labelRes) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = stringResource(R.string.sync_hash_verify_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(R.string.sync_hash_verify_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SuiteSwitch(checked = useHashVerification, onCheckedChange = onSetUseHashVerification)
        }
        if (useHashVerification) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.sync_hash_ignore_dups_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = stringResource(R.string.sync_hash_ignore_dups_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SuiteSwitch(checked = ignoreDuplicateHashFiles, onCheckedChange = onSetIgnoreDuplicateHashFiles)
            }
            SettingsDropdownRow(
                title = stringResource(R.string.sync_hash_same_name_policy_title),
                subtitle = stringResource(sameNameDifferentHashPolicy.subtitleRes),
                options = SameNameDifferentHashPolicy.entries,
                selectedOption = sameNameDifferentHashPolicy,
                optionLabel = { policyLabels[it] ?: it.name },
                onOptionSelected = onSetSameNameDifferentHashPolicy,
            )
        }
    }
}

/**
 * Interactive bottom sheet opened when manual Folder Sync encounters same-filename /
 * different-hash conflicts (or from a deep-linked background conflict notification).
 * Offers **Rename (Keep Both)**, **Replace**, or **Skip** per file or via **Apply to All**.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SyncHashConflictSheet(
    profileName: String,
    conflicts: List<SyncHashConflictCandidate>,
    onConfirmChoices: (Map<String, SameNameConflictChoice>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val dateFmt = remember { SimpleDateFormat("dd MMM yy HH:mm:ss", Locale.getDefault()) }
    val choices = remember(conflicts) {
        mutableStateMapOf<String, SameNameConflictChoice>().apply {
            conflicts.forEach { put(it.relativePath, SameNameConflictChoice.RENAME_KEEP_BOTH) }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Icons.Rounded.CompareArrows, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sync_hash_conflict_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.sync_hash_conflict_sheet_sub,
                            conflicts.size,
                            conflicts.size,
                            profileName,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Batch apply controls
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { conflicts.forEach { choices[it.relativePath] = SameNameConflictChoice.RENAME_KEEP_BOTH } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.sync_hash_apply_all_rename), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { conflicts.forEach { choices[it.relativePath] = SameNameConflictChoice.REPLACE } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.sync_hash_apply_all_replace), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = { conflicts.forEach { choices[it.relativePath] = SameNameConflictChoice.SKIP } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.sync_hash_apply_all_skip), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            HorizontalDivider()

            conflicts.forEach { item ->
                val selected = choices[item.relativePath] ?: SameNameConflictChoice.RENAME_KEEP_BOTH
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = item.relativePath,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.sync_hash_conflict_side_local,
                                    Formatter.formatFileSize(context, item.localSizeBytes),
                                    if (item.localModifiedMs > 0L) dateFmt.format(Date(item.localModifiedMs)) else "—",
                                    item.localHashPreview ?: "—",
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.sync_hash_conflict_side_remote,
                                    Formatter.formatFileSize(context, item.remoteSizeBytes),
                                    if (item.remoteModifiedMs > 0L) dateFmt.format(Date(item.remoteModifiedMs)) else "—",
                                    item.remoteHashPreview ?: "—",
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (selected == SameNameConflictChoice.RENAME_KEEP_BOTH) {
                                Text(
                                    text = stringResource(
                                        R.string.sync_hash_conflict_rename_preview,
                                        item.proposedRenameRelativePath.substringAfterLast('/'),
                                    ),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = selected == SameNameConflictChoice.RENAME_KEEP_BOTH,
                                onClick = { choices[item.relativePath] = SameNameConflictChoice.RENAME_KEEP_BOTH },
                                label = { Text(stringResource(R.string.sync_hash_choice_rename)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            FilterChip(
                                selected = selected == SameNameConflictChoice.REPLACE,
                                onClick = { choices[item.relativePath] = SameNameConflictChoice.REPLACE },
                                label = { Text(stringResource(R.string.sync_hash_choice_replace)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                            FilterChip(
                                selected = selected == SameNameConflictChoice.SKIP,
                                onClick = { choices[item.relativePath] = SameNameConflictChoice.SKIP },
                                label = { Text(stringResource(R.string.sync_hash_choice_skip)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = { onConfirmChoices(choices.toMap()) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.sync_hash_continue_sync), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
