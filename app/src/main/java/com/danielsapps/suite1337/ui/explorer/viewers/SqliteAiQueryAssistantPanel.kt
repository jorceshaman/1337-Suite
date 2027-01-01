package com.danielsapps.suite1337.ui.explorer.viewers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.explorer.viewers.SqlValidationResult
import com.danielsapps.suite1337.core.explorer.viewers.SqliteSchemaObject
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SqliteAiQueryAssistantPanel(
    schemaObjects: List<SqliteSchemaObject>,
    assistantEngine: AiTextAssistantEngine,
    sourcePathOrUri: String? = null,
    onApplyValidatedSql: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()

    var expanded by remember { mutableStateOf(false) }
    var availableTargets by remember { mutableStateOf<List<AiExecutionTarget>>(emptyList()) }
    var selectedTarget by remember { mutableStateOf<AiExecutionTarget?>(null) }
    var promptText by remember { mutableStateOf("") }
    var isDrafting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var draftSql by remember { mutableStateOf<String?>(null) }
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

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                onClick = { expanded = !expanded },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.sqlite_ai_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.sqlite_ai_schema_only_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (availableTargets.isEmpty()) {
                        Text(
                            text = stringResource(R.string.doc_ai_no_provider_configured),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            availableTargets.forEach { t ->
                                SuiteFilterChip(
                                    selected = selectedTarget == t,
                                    enabled = !isDrafting,
                                    onClick = { selectedTarget = t },
                                    label = { Text(stringResource(t.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        selectedTarget?.let { t ->
                            StatusBadgeChip(text = stringResource(assistantEngine.badgeForTarget(t).tier.shortBadgeRes))
                        }

                        OutlinedTextField(
                            value = promptText,
                            onValueChange = { promptText = it },
                            enabled = !isDrafting,
                            label = { Text(stringResource(R.string.sqlite_ai_prompt_label)) },
                            placeholder = { Text(stringResource(R.string.sqlite_ai_prompt_hint)) },
                            minLines = 2,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                enabled = !isDrafting && selectedTarget != null && promptText.isNotBlank(),
                                onClick = {
                                    val target = selectedTarget ?: return@Button
                                    errorText = null
                                    statusText = null
                                    draftSql = null
                                    isDrafting = true
                                    val token = RemoteAiCancellationToken()
                                    cancelToken = token
                                    activeJob?.cancel()
                                    activeJob = scope.launch {
                                        try {
                                            val result = assistantEngine.draftReadOnlySqliteQuery(
                                                target = target,
                                                schemaObjects = schemaObjects,
                                                naturalLanguageGoal = promptText,
                                                sourcePathOrUri = sourcePathOrUri,
                                                cancellationToken = token
                                            )
                                            when (val v = result.validation) {
                                                is SqlValidationResult.Valid -> {
                                                    draftSql = v.sql
                                                    statusText = resources.getString(R.string.sqlite_ai_validated_ok, result.modelUsed)
                                                }
                                                is SqlValidationResult.Rejected -> {
                                                    errorText = resources.getString(R.string.sqlite_ai_rejected_msg, v.reason)
                                                }
                                            }
                                        } catch (_: RemoteAiPrivacyBlockedException) {
                                            errorText = resources.getString(R.string.doc_ai_privacy_blocked)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (err: Throwable) {
                                            errorText = UserFriendlyErrorMapper.map(err).asString(context)
                                        } finally {
                                            isDrafting = false
                                            cancelToken = null
                                        }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.sqlite_ai_btn_draft))
                            }

                            draftSql?.let { sql ->
                                OutlinedButton(
                                    onClick = { onApplyValidatedSql(sql, false) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.sqlite_ai_btn_load))
                                }
                                Button(
                                    onClick = { onApplyValidatedSql(sql, true) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.sqlite_ai_btn_load_and_run))
                                }
                            }
                        }
                    }

                    if (isDrafting) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    statusText?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    errorText?.let { err ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
