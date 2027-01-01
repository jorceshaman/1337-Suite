package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine
import com.danielsapps.suite1337.core.ai.providers.DocumentAiTaskMode
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentAiAssistantSheet(
    documentTitle: String,
    excerptLoader: suspend () -> String,
    assistantEngine: AiTextAssistantEngine,
    isEmailDocument: Boolean = false,
    sourcePathOrUri: String? = null,
    onInsertResult: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)

    var availableTargets by remember { mutableStateOf<List<AiExecutionTarget>>(emptyList()) }
    var selectedTarget by remember { mutableStateOf<AiExecutionTarget?>(null) }
    var taskMode by remember { mutableStateOf(DocumentAiTaskMode.SUMMARIZE) }
    var questionText by remember { mutableStateOf("") }
    var outputText by remember { mutableStateOf<String?>(null) }
    var modelLabel by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isRunning by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var cancelToken by remember { mutableStateOf<RemoteAiCancellationToken?>(null) }

    LaunchedEffect(assistantEngine) {
        val targets = assistantEngine.getAvailableTextTargets()
        availableTargets = targets
        selectedTarget = targets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM } ?: targets.firstOrNull()
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelToken?.cancel()
            activeJob?.cancel()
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (isEmailDocument) R.string.doc_ai_title_email else R.string.doc_ai_title
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = documentTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_cancel))
                }
            }

            if (availableTargets.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.doc_ai_no_provider_configured),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    availableTargets.forEach { target ->
                        SuiteFilterChip(
                            selected = selectedTarget == target,
                            enabled = !isRunning,
                            onClick = { selectedTarget = target },
                            label = { Text(stringResource(target.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                selectedTarget?.let { t ->
                    val badge = assistantEngine.badgeForTarget(t)
                    StatusBadgeChip(text = stringResource(badge.tier.shortBadgeRes))
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SuiteFilterChip(
                        selected = taskMode == DocumentAiTaskMode.SUMMARIZE,
                        enabled = !isRunning,
                        onClick = { taskMode = DocumentAiTaskMode.SUMMARIZE },
                        label = { Text(stringResource(R.string.doc_ai_mode_summarize)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    SuiteFilterChip(
                        selected = taskMode == DocumentAiTaskMode.ASK_QUESTION,
                        enabled = !isRunning,
                        onClick = { taskMode = DocumentAiTaskMode.ASK_QUESTION },
                        label = { Text(stringResource(R.string.doc_ai_mode_ask)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }

                if (taskMode == DocumentAiTaskMode.ASK_QUESTION) {
                    OutlinedTextField(
                        value = questionText,
                        onValueChange = { questionText = it },
                        enabled = !isRunning,
                        label = { Text(stringResource(R.string.doc_ai_question_label)) },
                        placeholder = { Text(stringResource(R.string.doc_ai_question_hint)) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        enabled = !isRunning && selectedTarget != null &&
                            (taskMode == DocumentAiTaskMode.SUMMARIZE || questionText.isNotBlank()),
                        onClick = {
                            val target = selectedTarget ?: return@Button
                            errorText = null
                            isRunning = true
                            val token = RemoteAiCancellationToken()
                            cancelToken = token
                            activeJob?.cancel()
                            activeJob = scope.launch {
                                try {
                                    val excerpt = excerptLoader()
                                    val res = assistantEngine.summarizeOrAskDocument(
                                        target = target,
                                        documentTitle = documentTitle,
                                        excerptText = excerpt,
                                        mode = taskMode,
                                        question = questionText,
                                        isEmailDocument = isEmailDocument,
                                        sourcePathOrUri = sourcePathOrUri,
                                        cancellationToken = token
                                    )
                                    outputText = res.text
                                    modelLabel = res.modelUsed
                                } catch (_: RemoteAiPrivacyBlockedException) {
                                    errorText = resources.getString(R.string.doc_ai_privacy_blocked)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (err: Throwable) {
                                    errorText = UserFriendlyErrorMapper.map(err).asString(context)
                                } finally {
                                    isRunning = false
                                    cancelToken = null
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(
                                if (taskMode == DocumentAiTaskMode.SUMMARIZE) R.string.doc_ai_btn_summarize
                                else R.string.doc_ai_btn_ask
                            ),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    if (isRunning) {
                        OutlinedButton(
                            onClick = {
                                cancelToken?.cancel()
                                activeJob?.cancel()
                                isRunning = false
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }

            if (isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            errorText?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            outputText?.let { answer ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        modelLabel?.let { model ->
                            Text(
                                text = stringResource(R.string.doc_ai_model_caption, model),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = answer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText(documentTitle, answer))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(R.string.doc_ai_btn_copy),
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                            if (onInsertResult != null) {
                                Button(
                                    onClick = {
                                        onInsertResult(answer)
                                        onDismiss()
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.doc_ai_btn_insert))
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
