package com.danielsapps.suite1337.ui.remote.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.discovery.DiscoveredLanServer
import com.danielsapps.suite1337.core.remote.discovery.LanScanProgress
import com.danielsapps.suite1337.core.remote.discovery.LanServerScanner
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.rememberLocalNetworkPermissionGate
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * 1-tap LAN and VPN discovery bottom sheet backed by [LanServerScanner] (bounded `/24` TCP
 * socket sweep + NetBIOS `UDP :137` NBSTAT hostname lookup, with zero `NsdManager` popups).
 * Automatically cancels and closes sockets when dismissed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanScanDiscoverySheet(
    serviceId: RemoteServiceId,
    onServerSelected: (DiscoveredLanServer) -> Unit,
    onDismiss: () -> Unit,
    currentServerInput: String = "",
    savedTier1Endpoints: List<String> = emptyList()
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val scanner = remember(context) { LanServerScanner(context) }
    var scanNonce by remember { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf(LanScanProgress()) }
    val lanPermissionGate = rememberLocalNetworkPermissionGate { scanNonce++ }

    LaunchedEffect(serviceId, scanNonce, currentServerInput, savedTier1Endpoints) {
        progress = LanScanProgress()
        scanner.scan(
            serviceId = serviceId,
            currentServerInput = currentServerInput,
            savedTier1Endpoints = savedTier1Endpoints
        ).collect { update ->
            progress = update
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.lan_scan_title),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!progress.isComplete) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            if (progress.totalHosts > 0 && !progress.isComplete) {
                val fraction = (progress.scannedHosts.toFloat() / progress.totalHosts.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.lan_scan_progress, progress.scannedHosts, progress.totalHosts),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (progress.isComplete) {
                Text(
                    text = stringResource(R.string.lan_scan_complete, progress.servers.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            progress.statusNote?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!LocalNetworkPermissionCoordinator.isGranted(context)) {
                Button(
                    onClick = { lanPermissionGate.runOrRequest { scanNonce++ } },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_allow_local_network))
                }
            }

            HorizontalDivider()

            if (progress.servers.isEmpty() && progress.isComplete) {
                Text(
                    text = stringResource(R.string.lan_scan_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    items(
                        items = progress.servers,
                        key = { "${it.host}:${it.port}" }
                    ) { server ->
                        val useCd = stringResource(R.string.lan_scan_use_host_cd, server.displayName)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable { onServerSelected(server) }
                                .semantics { contentDescription = useCd }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Dns,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = server.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        text = "${server.host}:${server.port}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            StatusBadgeChip(text = server.source, maxLines = 1)
                        }
                        HorizontalDivider()
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = { lanPermissionGate.runOrRequest { scanNonce++ } },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.lan_scan_rescan))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.lan_scan_close))
                }
            }
        }
    }
}
