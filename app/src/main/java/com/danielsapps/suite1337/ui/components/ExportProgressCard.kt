package com.danielsapps.suite1337.ui.components

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportProgressCard(
    progress: MediaProgress?,
    onCancel: () -> Unit,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onOpenOutput: ((Uri) -> Unit)? = null,
    onAiEnhanceOutput: ((Uri) -> Unit)? = null,
    onTryRepair: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    onLocalSendOutput: ((List<Uri>) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (progress == null) return
    val context = LocalContext.current
    val resources = LocalResources.current

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            when (progress) {
                is MediaProgress.Queued -> {
                    Text(
                        text = stringResource(R.string.export_card_preparing),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Text("  " + stringResource(R.string.common_cancel))
                    }
                }

                is MediaProgress.Running -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = progress.statusMessage ?: stringResource(R.string.export_card_processing),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(
                                    if (progress.isRemuxing) {
                                        R.string.export_card_running_copy
                                    } else {
                                        R.string.export_card_running_active
                                    },
                                    progress.engine.displayName
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = stringResource(R.string.export_card_percent, progress.percent),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    if (progress.percent in 1..99) {
                        LinearProgressIndicator(
                            progress = { progress.percent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Cancel, contentDescription = null)
                        Text("  " + stringResource(R.string.export_card_cancel_export))
                    }
                }

                is MediaProgress.Success -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = if (progress.allOutputs.size > 1) {
                                pluralStringResource(
                                    R.plurals.export_card_complete_count,
                                    progress.allOutputs.size,
                                    progress.allOutputs.size
                                )
                            } else {
                                stringResource(R.string.export_card_complete_single)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    StatusChip(
                        label = {
                            Text(
                                stringResource(
                                    if (progress.wasRemuxed) {
                                        R.string.export_card_done_copy
                                    } else {
                                        R.string.export_card_done_encoded
                                    },
                                    progress.engineUsed.displayName
                                )
                            )
                        }
                    )
                    if (!progress.warningMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = progress.warningMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = {
                                val mime = context.contentResolver.getType(progress.outputUri) ?: "*/*"
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = mime
                                    putExtra(Intent.EXTRA_STREAM, progress.outputUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(
                                    Intent.createChooser(shareIntent, resources.getString(R.string.studio_share_export_chooser))
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null)
                            Text("  " + stringResource(R.string.export_card_share))
                        }

                        if (onOpenOutput != null) {
                            OutlinedButton(
                                onClick = { onOpenOutput(progress.outputUri) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                                Text("  " + stringResource(R.string.export_card_open))
                            }
                        }

                        if (onAiEnhanceOutput != null) {
                            OutlinedButton(
                                onClick = { onAiEnhanceOutput(progress.outputUri) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.AutoFixHigh, contentDescription = null)
                                Text("  " + stringResource(R.string.export_card_ai_enhance))
                            }
                        }

                        if (onLocalSendOutput != null) {
                            OutlinedButton(
                                onClick = {
                                    onLocalSendOutput(progress.allOutputs.ifEmpty { listOf(progress.outputUri) })
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.WifiTethering, contentDescription = null)
                                Text("  " + stringResource(R.string.localsend_send_action))
                            }
                        }

                        if (onInspectOutput != null) {
                            OutlinedButton(
                                onClick = { onInspectOutput(progress.outputUri) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Info, contentDescription = null)
                                Text("  " + stringResource(R.string.export_card_inspect))
                            }
                        }

                        if (onDismiss != null) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.common_dismiss))
                            }
                        }
                    }
                }

                is MediaProgress.Error -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = stringResource(R.string.export_card_failed_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = UserFriendlyErrorMapper.map(progress.throwable).asString(),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onTryRepair != null) {
                            Button(
                                onClick = onTryRepair,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.Build, contentDescription = null)
                                Text("  " + stringResource(R.string.export_card_try_repair))
                            }
                        }
                        if (onDismiss != null) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.common_dismiss))
                            }
                        }
                    }
                }
            }
        }
    }
}
