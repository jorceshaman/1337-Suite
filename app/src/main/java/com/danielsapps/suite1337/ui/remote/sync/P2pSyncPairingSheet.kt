package com.danielsapps.suite1337.ui.remote.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.core.sync.p2p.P2pCertificatePinning
import com.danielsapps.suite1337.core.sync.p2p.P2pPairedPeer
import com.danielsapps.suite1337.core.sync.p2p.P2pPairingPayload
import com.danielsapps.suite1337.core.sync.p2p.P2pSyncController
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun P2pSyncPairingSheet(
    controller: P2pSyncController,
    onCreateSyncPairForPeer: (P2pPairedPeer) -> Unit,
    onStatusMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val lanGate = rememberLocalNetworkPermissionGate()
    val listener by controller.listenerState.collectAsStateWithLifecycle()
    val peers by controller.peerRepository.peersFlow.collectAsStateWithLifecycle()

    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var uriDraft by remember { mutableStateOf("") }
    var nameDraft by remember { mutableStateOf("") }
    var hostDraft by remember { mutableStateOf("") }
    var portDraft by remember { mutableStateOf(P2pPairedPeer.DEFAULT_P2P_PORT.toString()) }
    var fpDraft by remember { mutableStateOf("") }
    var inlineError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        controller.ensureIdentity()
        controller.refreshRegisteredProviders()
    }
    LaunchedEffect(listener.pairingUri) {
        qrBitmap = if (listener.pairingUri.isNotBlank()) {
            withContext(Dispatchers.Default) {
                runCatching { ColorPaletteAndQrEngine.generateQrBitmap(listener.pairingUri, 512) }.getOrNull()
            }
        } else null
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.p2p_sync_sheet_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.p2p_sync_sheet_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.p2p_sync_listener_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (listener.isRunning) stringResource(R.string.p2p_sync_listener_running, listener.hostIpv4, listener.port)
                        else stringResource(R.string.p2p_sync_listener_stopped),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (listener.isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (listener.fingerprintSha256Hex.isNotBlank()) {
                        Text(stringResource(R.string.p2p_sync_fingerprint_label), style = MaterialTheme.typography.labelSmall)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = P2pCertificatePinning.formatColonFingerprint(listener.fingerprintSha256Hex),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    listener.errorMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (listener.isRunning) {
                            OutlinedButton(onClick = { controller.stopListener() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Stop, contentDescription = null)
                                Text("  " + stringResource(R.string.stop_server))
                            }
                        } else {
                            Button(
                                onClick = {
                                    lanGate.runOrRequest {
                                        scope.launch { controller.startListener() }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Text("  " + stringResource(R.string.terminal_connect_btn))
                            }
                        }
                        if (listener.pairingUri.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("p2p_pair", listener.pairingUri))
                                    onStatusMessage(resources.getString(R.string.p2p_sync_pairing_copied))
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                Text("  " + stringResource(R.string.p2p_sync_copy_pairing_uri))
                            }
                        }
                    }
                    qrBitmap?.let { bmp ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .padding(8.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.p2p_sync_qr_cd),
                                modifier = Modifier.size(168.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider()
            Text(stringResource(R.string.p2p_sync_pair_section), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = uriDraft,
                onValueChange = { raw ->
                    uriDraft = raw
                    P2pPairingPayload.parseOrNull(raw)?.let { parsed ->
                        nameDraft = parsed.deviceName
                        hostDraft = parsed.host
                        portDraft = parsed.port.toString()
                        fpDraft = parsed.certSha256Hex
                        inlineError = null
                    }
                },
                label = { Text(stringResource(R.string.p2p_sync_pair_uri_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(nameDraft, { nameDraft = it }, label = { Text(stringResource(R.string.p2p_sync_pair_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(hostDraft, { hostDraft = it }, label = { Text(stringResource(R.string.p2p_sync_pair_host_label)) }, singleLine = true, modifier = Modifier.weight(1.6f))
                OutlinedTextField(portDraft, { portDraft = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.p2p_sync_pair_port_label)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(0.8f))
            }
            OutlinedTextField(fpDraft, { fpDraft = it }, label = { Text(stringResource(R.string.p2p_sync_pair_fp_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            inlineError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    val parsed = P2pPairingPayload.parseOrNull(uriDraft)
                    val normFp = P2pCertificatePinning.normalizeSha256HexOrNull(fpDraft.ifBlank { parsed?.certSha256Hex })
                    val cleanHost = hostDraft.trim().ifBlank { parsed?.host.orEmpty() }
                    val cleanPort = portDraft.toIntOrNull()?.takeIf { it in 1..65535 } ?: parsed?.port ?: P2pPairedPeer.DEFAULT_P2P_PORT
                    if (normFp == null || cleanHost.isEmpty()) {
                        inlineError = resources.getString(R.string.p2p_sync_error_invalid_uri)
                        return@Button
                    }
                    val peer = P2pPairedPeer(
                        peerId = parsed?.peerId ?: "peer_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                        deviceName = nameDraft.trim().ifBlank { parsed?.deviceName ?: cleanHost },
                        host = cleanHost,
                        port = cleanPort,
                        certSha256Hex = normFp,
                        sharedRootLabel = parsed?.sharedRootLabel ?: "Shared"
                    )
                    scope.launch {
                        controller.peerRepository.upsertPeer(peer)
                        controller.refreshRegisteredProviders()
                        uriDraft = ""; nameDraft = ""; hostDraft = ""; fpDraft = ""; inlineError = null
                        onStatusMessage(resources.getString(R.string.p2p_sync_paired_ok, peer.deviceName))
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.p2p_sync_pair_btn))
            }

            HorizontalDivider()
            Text(stringResource(R.string.p2p_sync_paired_devices), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (peers.isEmpty()) {
                Text(stringResource(R.string.p2p_sync_no_peers), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                peers.forEach { peer ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${peer.deviceName} (${peer.host}:${peer.port})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(P2pCertificatePinning.formatColonFingerprint(peer.certSha256Hex), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onCreateSyncPairForPeer(peer); onDismiss() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.p2p_sync_use_in_wizard))
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            controller.peerRepository.removePeer(peer.peerId)
                                            controller.refreshRegisteredProviders()
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null)
                                    Text("  " + stringResource(R.string.p2p_sync_unpair_btn))
                                }
                            }
                        }
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sync_wizard_close_cd))
            }
        }
    }
}
