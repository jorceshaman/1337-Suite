package com.danielsapps.suite1337.ui.studio

import android.net.Uri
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.video.EditableMediaChapter
import com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService
import com.danielsapps.suite1337.core.studio.video.ParsedFfmetadata
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChapterEditorSheet(
    sourceUri: Uri,
    displayName: String,
    durationMs: Long,
    currentPlayheadMs: Long,
    service: MediaChapterEditorService,
    onDismiss: () -> Unit
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val chapters = remember(sourceUri) { mutableStateListOf<EditableMediaChapter>() }
    var globalTags by remember(sourceUri) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var isLoading by remember(sourceUri) { mutableStateOf(true) }
    var isSaving by remember(sourceUri) { mutableStateOf(false) }
    var statusText by remember(sourceUri) { mutableStateOf<String?>(null) }

    LaunchedEffect(sourceUri) {
        isLoading = true
        runCatching { service.readFfmetadata(sourceUri) }
            .onSuccess { meta ->
                globalTags = meta.globalTags
                chapters.clear()
                chapters.addAll(meta.chapters)
            }
            .onFailure { statusText = it.message }
        isLoading = false
    }

    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.chapter_editor_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.chapter_editor_subtitle, displayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isLoading || isSaving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val start = currentPlayheadMs.coerceAtLeast(0L)
                        val end = durationMs.takeIf { it > start } ?: (start + 30_000L)
                        chapters.add(
                            EditableMediaChapter(
                                title = resources.getString(R.string.chapter_default_label, chapters.size + 1),
                                startMs = start,
                                endMs = end
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(" " + stringResource(R.string.chapter_btn_add_at_playhead))
                }

                OutlinedButton(
                    enabled = chapters.isNotEmpty(),
                    onClick = {
                        val sorted = chapters.sortedBy { it.startMs }
                        chapters.clear()
                        sorted.forEachIndexed { idx, ch ->
                            val nextStart = sorted.getOrNull(idx + 1)?.startMs
                                ?: durationMs.takeIf { it > ch.startMs }
                                ?: ch.endMs.coerceAtLeast(ch.startMs + 1_000L)
                            chapters.add(ch.copy(endMs = nextStart.coerceAtLeast(ch.startMs)))
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.chapter_btn_autofill_ends))
                }
            }

            chapters.forEachIndexed { idx, ch ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = ch.title,
                            onValueChange = { chapters[idx] = ch.copy(title = it) },
                            label = { Text(stringResource(R.string.chapter_field_title)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { chapters.removeAt(idx) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.common_delete))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = (ch.startMs / 1000L).toString(),
                            onValueChange = { s ->
                                val ms = (s.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1000L
                                chapters[idx] = ch.copy(startMs = ms)
                            },
                            label = { Text(stringResource(R.string.chapter_field_start_sec)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = (ch.endMs / 1000L).toString(),
                            onValueChange = { s ->
                                val ms = (s.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1000L
                                chapters[idx] = ch.copy(endMs = ms)
                            },
                            label = { Text(stringResource(R.string.chapter_field_end_sec)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    HorizontalDivider()
                }
            }

            Button(
                enabled = !isSaving && !isLoading,
                onClick = {
                    scope.launch {
                        isSaving = true
                        runCatching {
                            service.exportWithChapters(
                                sourceUri = sourceUri,
                                metadata = ParsedFfmetadata(globalTags = globalTags, chapters = chapters.toList()),
                                displayNameHint = displayName
                            )
                        }.onSuccess {
                            statusText = resources.getString(R.string.chapter_status_saved)
                        }.onFailure { err ->
                            statusText = err.message ?: resources.getString(R.string.chapter_err_failed)
                        }
                        isSaving = false
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.SaveAlt, contentDescription = null)
                Text(" " + stringResource(R.string.chapter_btn_export_lossless))
            }

            statusText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
