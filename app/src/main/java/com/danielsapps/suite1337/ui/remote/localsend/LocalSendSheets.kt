package com.danielsapps.suite1337.ui.remote.localsend

import android.net.Uri
import android.text.format.Formatter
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.localsend.IncomingLocalSendPrompt
import com.danielsapps.suite1337.core.remote.localsend.LocalSendController
import com.danielsapps.suite1337.core.remote.localsend.LocalSendFingerprintFormatter
import com.danielsapps.suite1337.core.remote.localsend.LocalSendPeer
import com.danielsapps.suite1337.core.remote.localsend.LocalSendTransferState
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalSendQuickSendSheet(
    uris: List<Uri>,
    controller: LocalSendController,
    onOpenFullLocalSend: () -> Unit,
    onDismiss: () -> Unit
) {
    val state by controller.uiState.collectAsStateWithLifecycle()
    val lanPermissionGate = rememberLocalNetworkPermissionGate()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var manualIpInput by remember { mutableStateOf("") }

    LaunchedEffect(controller) {
        lanPermissionGate.runOrRequest { controller.startSendDiscovery() }
    }
    DisposableEffect(controller) {
        onDispose {
            controller.stopSendDiscoveryIfIdle()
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
                        text = stringResource(R.string.localsend_screen_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = pluralStringResource(R.plurals.localsend_file_count, uris.size, uris.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenFullLocalSend()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text(stringResource(R.string.localsend_receive_mode_title))
                }
            }

            LocalSendTransferStatusCard(transferState = state.transferState)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { lanPermissionGate.runOrRequest { controller.startSendDiscovery() } },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(
                        stringResource(
                            if (state.isScanning) R.string.localsend_scanning else R.string.localsend_scan_btn
                        )
                    )
                }
            }

            if (state.nearbyPeers.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.localsend_no_peers),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                state.nearbyPeers.forEach { peer ->
                    LocalSendPeerCard(
                        peer = peer,
                        onSendClick = { lanPermissionGate.runOrRequest { controller.sendUrisToPeer(peer, uris) } }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = manualIpInput,
                    onValueChange = { manualIpInput = it },
                    label = { Text(stringResource(R.string.localsend_manual_ip_label)) },
                    placeholder = { Text(stringResource(R.string.localsend_manual_ip_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        val target = manualIpInput
                        lanPermissionGate.runOrRequest {
                            controller.addManualPeer(target)
                            manualIpInput = ""
                        }
                    },
                    enabled = manualIpInput.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.localsend_manual_connect_btn))
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    state.pendingPinChallenge?.let { challenge ->
        LocalSendPinPromptDialog(
            peerAlias = challenge.peer.alias,
            onSubmitPin = controller::submitPinChallenge,
            onDismiss = controller::dismissPinChallenge
        )
    }
}

@Composable
fun LocalSendPeerCard(
    peer: LocalSendPeer,
    onSendClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Devices,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.alias,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        if (!peer.deviceModel.isNullOrBlank()) {
                            append(peer.deviceModel).append(" · ")
                        }
                        append(peer.ipAddress).append(':').append(peer.port)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (peer.verifiedTls) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = stringResource(R.string.localsend_fingerprint_verified),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = stringResource(
                            R.string.localsend_fingerprint_short,
                            LocalSendFingerprintFormatter.shortVerifyCode(peer.fingerprint)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Button(
                onClick = onSendClick,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text(stringResource(R.string.localsend_btn_send))
            }
        }
    }
}

@Composable
fun LocalSendTransferStatusCard(
    transferState: LocalSendTransferState,
    modifier: Modifier = Modifier
) {
    when (transferState) {
        LocalSendTransferState.Idle -> Unit
        is LocalSendTransferState.WaitingForReceiver -> {
            Card(modifier = modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.localsend_transfer_waiting, transferState.peerAlias),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
        is LocalSendTransferState.Sending -> {
            Card(modifier = modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.localsend_transfer_sending, transferState.fileName, transferState.percent),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(
                        progress = { transferState.percent.coerceIn(0, 100) / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        is LocalSendTransferState.Receiving -> {
            Card(modifier = modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.localsend_transfer_receiving, transferState.fileName, transferState.percent),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(
                        progress = { transferState.percent.coerceIn(0, 100) / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        is LocalSendTransferState.Completed -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.localsend_transfer_done, transferState.fileCount),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        LocalSendTransferState.Declined -> {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.localsend_transfer_declined),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        is LocalSendTransferState.Failed -> {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.localsend_transfer_error, transferState.reason),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

@Composable
fun LocalSendIncomingPromptDialog(
    prompt: IncomingLocalSendPrompt,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val context = LocalContext.current
    val totalBytes = remember(prompt.files) { prompt.files.sumOf { it.size.coerceAtLeast(0L) } }
    AlertDialog(
        onDismissRequest = onDecline,
        title = {
            Text(stringResource(R.string.localsend_incoming_title))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.localsend_incoming_sender,
                        prompt.senderAlias,
                        prompt.senderModel.ifBlank { prompt.senderIp }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.localsend_fingerprint_short,
                                LocalSendFingerprintFormatter.shortVerifyCode(prompt.senderFingerprint)
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.localsend_fingerprint_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = LocalSendFingerprintFormatter.formatColonHex(prompt.senderFingerprint),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "${pluralStringResource(R.plurals.localsend_file_count, prompt.files.size, prompt.files.size)} · ${
                        Formatter.formatShortFileSize(context, totalBytes)
                    }",
                    style = MaterialTheme.typography.labelLarge
                )
                prompt.files.take(6).forEach { file ->
                    Text(
                        text = "• ${file.fileName} (${Formatter.formatShortFileSize(context, file.size)})",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.localsend_btn_accept))
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDecline,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.localsend_btn_decline))
            }
        }
    )
}

@Composable
fun LocalSendPinPromptDialog(
    peerAlias: String,
    onSubmitPin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pinText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.localsend_pin_prompt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.localsend_pin_prompt_body, peerAlias))
                OutlinedTextField(
                    value = pinText,
                    onValueChange = { pinText = it.filter { ch -> !ch.isWhitespace() }.take(12) },
                    label = { Text(stringResource(R.string.localsend_pin_field_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmitPin(pinText) },
                enabled = pinText.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.localsend_btn_send))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
