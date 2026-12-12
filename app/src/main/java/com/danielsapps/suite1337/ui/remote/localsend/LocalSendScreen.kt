package com.danielsapps.suite1337.ui.remote.localsend

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.localsend.LocalSendController
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch

private val IDLE_TIMEOUT_OPTIONS_MIN = listOf(5, 10, 15, 30)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalSendScreen(
    controller: LocalSendController,
    onBack: () -> Unit
) {
    val state by controller.uiState.collectAsStateWithLifecycle()
    val lanPermissionGate = rememberLocalNetworkPermissionGate()
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var manualIpInput by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = uris
            lanPermissionGate.runOrRequest { controller.startSendDiscovery() }
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.stopSendDiscoveryIfIdle()
        }
    }

    val subtitle = when {
        state.isReceiving -> stringResource(
            R.string.localsend_subtitle_receiving,
            state.boundPort,
            state.idleTimeoutMinutes
        )
        state.isScanning -> stringResource(R.string.localsend_subtitle_sending)
        else -> stringResource(R.string.localsend_subtitle_idle)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.localsend_screen_title),
                subtitle = subtitle,
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.localsend_ephemeral_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }

            LocalSendTransferStatusCard(transferState = state.transferState)

            // Receive Mode Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.localsend_receive_mode_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.localsend_receive_mode_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(
                            checked = state.isReceiving,
                            onCheckedChange = { enabled ->
                                if (enabled) {
                                    lanPermissionGate.runOrRequest { controller.setReceiveModeEnabled(true) }
                                } else {
                                    controller.setReceiveModeEnabled(false)
                                }
                            }
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IDLE_TIMEOUT_OPTIONS_MIN.forEach { minutes ->
                            SuiteFilterChip(
                                selected = state.idleTimeoutMinutes == minutes,
                                onClick = { controller.setIdleTimeoutMinutes(minutes) },
                                label = { Text(stringResource(R.string.localsend_idle_timeout_label, minutes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = state.deviceAlias,
                        onValueChange = controller::setDeviceAlias,
                        label = { Text(stringResource(R.string.localsend_alias_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.localsend_pin_toggle_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.localsend_pin_toggle_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(
                            checked = state.requirePin,
                            onCheckedChange = controller::setRequirePin
                        )
                    }

                    if (state.requirePin) {
                        OutlinedTextField(
                            value = state.pinCode,
                            onValueChange = controller::setPinCode,
                            label = { Text(stringResource(R.string.localsend_pin_field_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (state.isReceiving && state.fingerprintColonHex.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.VerifiedUser,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.localsend_fingerprint_short, state.shortVerifyCode),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.localsend_fingerprint_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = state.fingerprintColonHex,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Send Files Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.localsend_nearby_heading),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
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

                    Button(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            if (selectedUris.isEmpty()) {
                                stringResource(R.string.localsend_pick_files_btn)
                            } else {
                                pluralStringResource(R.plurals.localsend_file_count, selectedUris.size, selectedUris.size)
                            }
                        )
                    }

                    if (state.nearbyPeers.isEmpty()) {
                        Text(
                            text = stringResource(R.string.localsend_no_peers),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        state.nearbyPeers.forEach { peer ->
                            LocalSendPeerCard(
                                peer = peer,
                                onSendClick = {
                                    if (selectedUris.isEmpty()) {
                                        filePicker.launch(arrayOf("*/*"))
                                    } else {
                                        lanPermissionGate.runOrRequest { controller.sendUrisToPeer(peer, selectedUris) }
                                    }
                                }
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
                }
            }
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
