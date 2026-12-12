package com.danielsapps.suite1337.ui.gallery

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Event
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.gallery.DateFixSourceMode
import com.danielsapps.suite1337.ui.ai.components.AiExecutionTargetSelectorRow
import com.danielsapps.suite1337.ui.ai.components.AiProviderPrivacyBadge
import com.danielsapps.suite1337.ui.ai.components.CloudQuotaBlockedDialog
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchRenameScreen(
    viewModel: BatchRenameViewModel,
    initialUris: List<Uri> = emptyList(),
    onOpenQuotaSettings: () -> Unit = {},
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty() && state.items.isEmpty()) {
            viewModel.loadUris(initialUris)
        }
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
            viewModel.clearStatusMessage()
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.loadUris(uris)
    }

    val writeRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onWriteRequestCompleted(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(state.pendingWriteIntentSender) {
        val sender = state.pendingWriteIntentSender ?: return@LaunchedEffect
        writeRequestLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.batch_rename_screen_title),
                onBack = onNavigateBack
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            ScrollableTabRow(
                selectedTabIndex = state.activeTab.ordinal,
                edgePadding = 12.dp
            ) {
                BatchRenameTab.entries.forEach { tab ->
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.setActiveTab(tab) },
                        text = { Text(stringResource(tab.labelRes)) }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = { mediaPicker.launch(arrayOf("image/*", "video/*")) },
                    enabled = !state.isApplying,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        if (state.items.isEmpty()) {
                            stringResource(R.string.batch_rename_pick_media)
                        } else {
                            pluralStringResource(R.plurals.batch_rename_change_selection, state.items.size, state.items.size)
                        }
                    )
                }

                if (state.activeTab == BatchRenameTab.RENAME) {
                    if (state.availableAiTargets.isNotEmpty() && state.items.isNotEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.batch_rename_ai_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                AiExecutionTargetSelectorRow(
                                    availableTargets = state.availableAiTargets,
                                    selectedTarget = state.selectedAiTarget ?: state.availableAiTargets.first(),
                                    onSelectTarget = viewModel::selectAiTarget
                                )
                                state.selectedAiTarget?.let { target ->
                                    AiProviderPrivacyBadge(
                                        badge = CloudAiPrivacyGuard.badgeFor(target.serviceId, null),
                                        showSubtitle = false
                                    )
                                }
                                OutlinedTextField(
                                    value = state.aiStyleHint,
                                    onValueChange = viewModel::updateAiStyleHint,
                                    label = { Text(stringResource(R.string.batch_rename_ai_hint_label)) },
                                    placeholder = {
                                        Text(stringResource(R.string.batch_rename_ai_style_default))
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Button(
                                    onClick = {
                                        viewModel.suggestFilenamesWithAi(
                                            defaultStyleHint = resources.getString(R.string.batch_rename_ai_style_default),
                                            defaultQuotaReason = resources.getString(R.string.batch_rename_status_ai_quota_reached)
                                        )
                                    },
                                    enabled = !state.isSuggestingAiNames && !state.isApplying,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        if (state.isSuggestingAiNames) {
                                            stringResource(R.string.batch_rename_ai_generating)
                                        } else {
                                            pluralStringResource(
                                                R.plurals.batch_rename_suggest_smart_names,
                                                state.items.size,
                                                state.items.size
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = state.renameSpec.pattern,
                                onValueChange = viewModel::updatePattern,
                                label = { Text(stringResource(R.string.batch_rename_pattern_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf("{original}", "{date}", "{index}", "{folder}").forEach { token ->
                                    AssistChip(
                                        onClick = { viewModel.appendToken(token) },
                                        label = { Text(token) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.renameSpec.prefix,
                                    onValueChange = viewModel::updatePrefix,
                                    label = { Text(stringResource(R.string.batch_rename_prefix_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = state.renameSpec.suffix,
                                    onValueChange = viewModel::updateSuffix,
                                    label = { Text(stringResource(R.string.batch_rename_suffix_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.renameSpec.findText,
                                    onValueChange = viewModel::updateFindText,
                                    label = { Text(stringResource(R.string.batch_rename_find_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = state.renameSpec.replaceText,
                                    onValueChange = viewModel::updateReplaceText,
                                    label = { Text(stringResource(R.string.batch_rename_replace_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedTextField(
                                value = state.renameSpec.startIndex.toString(),
                                onValueChange = viewModel::updateStartIndex,
                                label = { Text(stringResource(R.string.batch_rename_start_index_label)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (state.renamePreviews.isNotEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.batch_rename_preview_header,
                                        state.renamePreviews.size,
                                        state.renamePreviews.size
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                state.renamePreviews.take(15).forEach { row ->
                                    Text(
                                        text = stringResource(
                                            R.string.batch_rename_preview_row,
                                            row.item.displayName,
                                            row.newDisplayName
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    HorizontalDivider()
                                }
                            }
                        }

                        Button(
                            onClick = viewModel::applyRename,
                            enabled = !state.isApplying,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(
                                pluralStringResource(
                                    R.plurals.batch_rename_apply_btn,
                                    state.renamePreviews.size,
                                    state.renamePreviews.size
                                )
                            )
                        }
                    }
                } else {
                    // EXIF / Date Fix tab
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.batch_rename_date_src_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            DateFixSourceMode.entries.forEach { mode ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = state.dateMode == mode,
                                        onClick = { viewModel.setDateMode(mode) }
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            stringResource(mode.labelRes),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            stringResource(mode.subtitleRes),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (state.dateMode == DateFixSourceMode.CUSTOM_DATE_TIME) {
                                OutlinedTextField(
                                    value = state.customDateInput,
                                    onValueChange = viewModel::updateCustomDateInput,
                                    label = { Text(stringResource(R.string.batch_rename_custom_date_label)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.batch_rename_write_exif_jpeg),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                )
                                SuiteSwitch(
                                    checked = state.writeExifJpeg,
                                    onCheckedChange = viewModel::setWriteExifJpeg
                                )
                            }
                        }
                    }

                    if (state.datePreviews.isNotEmpty()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.batch_rename_resolved_dates_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                state.datePreviews.take(15).forEach { row ->
                                    val resolved = row.parsedTimestampMs?.let { dateFmt.format(Date(it)) }
                                        ?: stringResource(R.string.batch_rename_date_not_found)
                                    Text(
                                        text = stringResource(
                                            R.string.batch_rename_resolved_row,
                                            row.item.displayName,
                                            resolved
                                        ),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    HorizontalDivider()
                                }
                            }
                        }

                        Button(
                            onClick = viewModel::applyDateFixes,
                            enabled = !state.isApplying,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Event, contentDescription = null)
                            Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.batch_rename_apply_dates))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    state.quotaBlockPrompt?.let { q ->
        CloudQuotaBlockedDialog(
            serviceId = q.serviceId,
            reason = q.reason,
            capMetric = q.capMetric,
            usedValue = q.usedValue,
            capValue = q.capValue,
            onOpenQuotaSettings = {
                viewModel.dismissQuotaBlockPrompt()
                onOpenQuotaSettings()
            },
            onDismiss = viewModel::dismissQuotaBlockPrompt
        )
    }
}
