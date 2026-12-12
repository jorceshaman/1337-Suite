package com.danielsapps.suite1337.ui.remote.documents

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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.documents.PaperlessMetadataCatalogs
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.documents.PaperlessUploadRequest
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Reusable 1-tap **"Archive to Paperless-ngx"** modal sheet invoked from Document Scanner,
 * PDF Viewer, `ExplorerScreen`, `IncomingShareActionSheet`, and `PaperlessBrowserScreen`.
 * Streams the file with Title, Correspondent, Document Type & Tag pickers, then polls server
 * ingestion task status via `/api/tasks/?task_id=...`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PaperlessUploadSheet(
    file: File,
    displayFileName: String,
    mimeType: String = "application/pdf",
    apiClient: PaperlessNgxApiClient,
    onDismiss: () -> Unit,
    onArchivedSuccess: () -> Unit = {},
    remainingCount: Int = 0
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var title by remember(displayFileName) {
        mutableStateOf(displayFileName.substringBeforeLast('.').ifBlank { displayFileName })
    }
    var catalogs by remember { mutableStateOf(PaperlessMetadataCatalogs()) }
    var isLoadingCatalogs by remember { mutableStateOf(true) }
    var selectedCorrespondentId by remember { mutableStateOf<Int?>(null) }
    var selectedDocTypeId by remember { mutableStateOf<Int?>(null) }
    var selectedTagIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var corrExpanded by remember { mutableStateOf(false) }
    var typeExpanded by remember { mutableStateOf(false) }

    var isSubmitting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<UiText?>(null) }
    var isError by remember { mutableStateOf(false) }
    var isComplete by remember { mutableStateOf(false) }

    LaunchedEffect(apiClient) {
        isLoadingCatalogs = true
        runCatching { apiClient.fetchMetadataCatalogs() }
            .onSuccess { catalogs = it }
        isLoadingCatalogs = false
    }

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
                text = stringResource(R.string.paperless_upload_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.paperless_upload_file_label, displayFileName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (remainingCount > 0) {
                Text(
                    text = pluralStringResource(R.plurals.paperless_upload_queue_remaining, remainingCount, remainingCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(stringResource(R.string.paperless_upload_title_label)) },
                singleLine = true,
                enabled = !isSubmitting && !isComplete,
                modifier = Modifier.fillMaxWidth()
            )

            if (isLoadingCatalogs) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                }
            } else {
                // Correspondent Picker
                val selectedCorrName = catalogs.correspondents
                    .firstOrNull { it.id == selectedCorrespondentId }?.name
                    ?: stringResource(R.string.paperless_upload_none)
                ExposedDropdownMenuBox(
                    expanded = corrExpanded,
                    onExpandedChange = { if (!isSubmitting && !isComplete) corrExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedCorrName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.paperless_upload_correspondent_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = corrExpanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = corrExpanded,
                        onDismissRequest = { corrExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.paperless_upload_none)) },
                            onClick = {
                                selectedCorrespondentId = null
                                corrExpanded = false
                            }
                        )
                        catalogs.correspondents.forEach { corr ->
                            DropdownMenuItem(
                                text = { Text(corr.name) },
                                onClick = {
                                    selectedCorrespondentId = corr.id
                                    corrExpanded = false
                                }
                            )
                        }
                    }
                }

                // Document Type Picker
                val selectedTypeName = catalogs.documentTypes
                    .firstOrNull { it.id == selectedDocTypeId }?.name
                    ?: stringResource(R.string.paperless_upload_none)
                ExposedDropdownMenuBox(
                    expanded = typeExpanded,
                    onExpandedChange = { if (!isSubmitting && !isComplete) typeExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedTypeName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.paperless_upload_doc_type_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = typeExpanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = typeExpanded,
                        onDismissRequest = { typeExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.paperless_upload_none)) },
                            onClick = {
                                selectedDocTypeId = null
                                typeExpanded = false
                            }
                        )
                        catalogs.documentTypes.forEach { dt ->
                            DropdownMenuItem(
                                text = { Text(dt.name) },
                                onClick = {
                                    selectedDocTypeId = dt.id
                                    typeExpanded = false
                                }
                            )
                        }
                    }
                }

                // Tag Multi-Select Chips
                if (catalogs.tags.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.paperless_upload_tags_label),
                        style = MaterialTheme.typography.labelLarge
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        catalogs.tags.forEach { tag ->
                            FilterChip(
                                selected = tag.id in selectedTagIds,
                                enabled = !isSubmitting && !isComplete,
                                onClick = {
                                    selectedTagIds = if (tag.id in selectedTagIds) {
                                        selectedTagIds - tag.id
                                    } else {
                                        selectedTagIds + tag.id
                                    }
                                },
                                label = { Text(tag.name) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }

            statusText?.let { txt ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = txt.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(
                            if (isComplete) R.string.paperless_upload_done else R.string.paperless_upload_cancel
                        )
                    )
                }
                if (!isComplete) {
                    Button(
                        enabled = !isSubmitting,
                        onClick = {
                            scope.launch {
                                isSubmitting = true
                                isError = false
                                statusText = UiText.StringResource(R.string.paperless_upload_uploading)
                                try {
                                    val taskId = apiClient.uploadDocument(
                                        PaperlessUploadRequest(
                                            file = file,
                                            displayFileName = displayFileName,
                                            mimeType = mimeType,
                                            title = title,
                                            correspondentId = selectedCorrespondentId,
                                            documentTypeId = selectedDocTypeId,
                                            tagIds = selectedTagIds.toList()
                                        )
                                    )
                                    if (taskId.isBlank()) {
                                        statusText = UiText.StringResource(R.string.paperless_upload_queued_no_task)
                                        isComplete = true
                                        onArchivedSuccess()
                                    } else {
                                        var finished = false
                                        for (attempt in 1..20) {
                                            val task = runCatching { apiClient.pollTaskStatus(taskId) }.getOrNull()
                                            if (task != null) {
                                                statusText = UiText.StringResource(R.string.paperless_upload_polling, task.status)
                                                if (task.isSuccess) {
                                                    statusText = UiText.StringResource(R.string.paperless_upload_succeeded)
                                                    isComplete = true
                                                    finished = true
                                                    onArchivedSuccess()
                                                    break
                                                }
                                                if (task.isFailure) {
                                                    isError = true
                                                    statusText = UiText.StringResource(
                                                        R.string.paperless_upload_failed,
                                                        task.result
                                                    )
                                                    finished = true
                                                    break
                                                }
                                            }
                                            delay(1500L)
                                        }
                                        if (!finished) {
                                            statusText = UiText.StringResource(R.string.paperless_upload_queued_no_task)
                                            isComplete = true
                                            onArchivedSuccess()
                                        }
                                    }
                                } catch (c: kotlinx.coroutines.CancellationException) {
                                    throw c
                                } catch (t: Throwable) {
                                    isError = true
                                    statusText = UserFriendlyErrorMapper.map(t)
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.paperless_upload_submit_btn))
                    }
                }
            }
        }
    }
}
