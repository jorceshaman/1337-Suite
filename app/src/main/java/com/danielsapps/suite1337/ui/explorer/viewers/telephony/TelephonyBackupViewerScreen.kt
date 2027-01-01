package com.danielsapps.suite1337.ui.explorer.viewers.telephony

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CallMissed
import androidx.compose.material.icons.automirrored.rounded.CallReceived
import androidx.compose.material.icons.automirrored.rounded.CallMade
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.backup.telephony.CallLogRecord
import com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupRules
import com.danielsapps.suite1337.core.backup.telephony.TelephonyConversationMessage
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelephonyBackupViewerScreen(
    viewModel: TelephonyBackupViewerViewModel,
    initialMountId: String?,
    initialPath: String?,
    initialUri: Uri?,
    initialName: String?,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    var searchField by remember { mutableStateOf(TextFieldValue("")) }
    var showExportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(initialMountId, initialPath, initialUri, initialName) {
        viewModel.load(initialMountId, initialPath, initialUri, initialName)
    }
    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearSnackbar()
    }

    BackHandler(enabled = state.selectedThreadKey != null) {
        viewModel.selectThread(null)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = state.selectedThreadKey ?: state.fileName.ifBlank { stringResource(R.string.telephony_backup_title) },
                onBack = {
                    if (state.selectedThreadKey != null) viewModel.selectThread(null) else onBack()
                },
                actions = {
                    if (!state.isCallsBackup && state.stagedFile != null && !state.needsPassword) {
                        IconButton(onClick = { viewModel.extractAllMmsMedia() }) {
                            Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.telephony_viewer_extract_media))
                        }
                    }
                    if (state.stagedFile != null && !state.needsPassword) {
                        IconButton(onClick = { showExportDialog = true }) {
                            Icon(Icons.Rounded.Print, contentDescription = stringResource(R.string.telephony_viewer_export_print))
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .navigationBarsPadding()
        ) {
            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.telephony_viewer_loading),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            state.errorText?.let { err ->
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }

            if (state.needsPassword) {
                PasswordUnlockPane(onUnlock = viewModel::unlockWithPassword)
                return@Column
            }

            OutlinedTextField(
                value = searchField,
                onValueChange = { tfv ->
                    searchField = tfv
                    viewModel.updateSearchQuery(tfv.text)
                },
                placeholder = { Text(stringResource(R.string.telephony_viewer_search_hint)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )

            if (state.isCallsBackup) {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(state.calls) { call ->
                        CallTimelineRow(call)
                        HorizontalDivider()
                    }
                }
            } else if (state.selectedThreadKey != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { viewModel.selectThread(null) }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                        Text(stringResource(R.string.telephony_viewer_back_threads))
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.activeMessages) { msg ->
                        ChatBubbleRow(
                            msg = msg,
                            onOpenAttachment = { attName ->
                                viewModel.openAttachment(msg.dateMs, attName) { file, mime ->
                                    runCatching {
                                        val grantUri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file
                                        )
                                        val intent = Intent(Intent.ACTION_VIEW)
                                            .setDataAndType(grantUri, mime.ifBlank { "*/*" })
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        context.startActivity(
                                            Intent.createChooser(intent, resources.getString(R.string.telephony_viewer_open_attachment))
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            } else {
                if (!state.isLoading && state.threads.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.telephony_viewer_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(state.threads, key = { it.threadKey }) { thread ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable { viewModel.selectThread(thread.threadKey) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = thread.displayTitle,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = TelephonyBackupRules.formatSyncTechReadableDate(thread.lastDateMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = thread.lastSnippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StatusBadgeChip(
                                        text = pluralStringResource(
                                            R.plurals.telephony_viewer_message_count,
                                            thread.messageCount,
                                            thread.messageCount
                                        )
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text(stringResource(R.string.telephony_viewer_export_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showExportDialog = false; viewModel.exportConversation(FormatConversionRegistry.TELEPHONY_PDF) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.conversion_target_telephony_pdf)) }
                    OutlinedButton(
                        onClick = { showExportDialog = false; viewModel.exportConversation(FormatConversionRegistry.TELEPHONY_HTML) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.conversion_target_telephony_html)) }
                    OutlinedButton(
                        onClick = { showExportDialog = false; viewModel.exportConversation(FormatConversionRegistry.TELEPHONY_CSV) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.conversion_target_telephony_csv)) }
                    OutlinedButton(
                        onClick = { showExportDialog = false; viewModel.exportConversation(FormatConversionRegistry.TELEPHONY_JSON) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.conversion_target_telephony_json)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExportDialog = false }) { Text(stringResource(R.string.telephony_backup_close)) }
            }
        )
    }
}

@Composable
private fun PasswordUnlockPane(onUnlock: (CharArray) -> Unit) {
    var pwd by remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxWidth().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.telephony_viewer_password_required), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = pwd,
            onValueChange = { pwd = it },
            label = { Text(stringResource(R.string.telephony_backup_enter_password)) },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = { onUnlock(pwd.toCharArray()); pwd = "" }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.telephony_viewer_unlock))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatBubbleRow(
    msg: TelephonyConversationMessage,
    onOpenAttachment: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.isOutgoing) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (msg.isOutgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "${if (msg.isOutgoing) stringResource(R.string.telephony_viewer_you) else msg.contactName.takeIf { it != TelephonyBackupRules.UNKNOWN_CONTACT } ?: msg.address} • ${TelephonyBackupRules.formatSyncTechReadableDate(msg.dateMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (msg.body.isNotBlank()) {
                    Text(msg.body, style = MaterialTheme.typography.bodyMedium)
                }
                if (msg.attachments.isNotEmpty() || msg.isMms) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (msg.isMms) {
                            StatusBadgeChip(text = stringResource(R.string.telephony_viewer_rcs_badge))
                        }
                        msg.attachments.forEach { att ->
                            StatusBadgeChip(
                                text = att,
                                maxLines = 1,
                                modifier = Modifier.clickable { onOpenAttachment(att) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallTimelineRow(call: CallLogRecord) {
    val icon = when (call.type) {
        2 -> Icons.AutoMirrored.Rounded.CallMade
        3, 5 -> Icons.AutoMirrored.Rounded.CallMissed
        else -> Icons.AutoMirrored.Rounded.CallReceived
    }
    val dirLabel = stringResource(
        when (call.type) {
            2 -> R.string.telephony_viewer_call_out
            3 -> R.string.telephony_viewer_call_missed
            5 -> R.string.telephony_viewer_call_rejected
            else -> R.string.telephony_viewer_call_in
        }
    )
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = dirLabel)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = call.contactName.takeIf { it != TelephonyBackupRules.UNKNOWN_CONTACT } ?: call.number,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$dirLabel • ${call.number} • ${call.durationSec}s",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = call.readableDate,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}
