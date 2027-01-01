package com.danielsapps.suite1337.ui.explorer.host

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanServerState
import com.danielsapps.suite1337.ui.components.SuiteSwitch

/**
 * Opt-in QR Browser LAN Web-Drop card rendered inside [DeviceHostServerScreen].
 * Generates an ephemeral UUID route + optional 6-digit PIN + ZXing QR code and provides
 * bidirectional clipboard exchange with zero client software installation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WebDropPortalCard(
    serverState: LanServerState,
    qrBitmap: Bitmap?,
    onToggle: (enable: Boolean, requirePin: Boolean) -> Unit,
    onRegenerateToken: (requirePin: Boolean) -> Unit,
    onPushClipboard: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onCopyClipboard: (String) -> Unit
) {
    var requirePin by remember { mutableStateOf(true) }
    var clipboardDraft by remember { mutableStateOf(serverState.webDropClipboardText) }

    LaunchedEffect(serverState.webDropClipboardText) {
        if (serverState.webDropClipboardText != clipboardDraft && serverState.webDropClipboardText.isNotEmpty()) {
            clipboardDraft = serverState.webDropClipboardText
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        tint = if (serverState.webDropActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.webdrop_card_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        val statusText = if (serverState.webDropActive) {
                            val remMin = ((serverState.webDropExpiresAtMs ?: 0L) - System.currentTimeMillis())
                                .coerceAtLeast(0L) / 60_000L + 1L
                            stringResource(R.string.webdrop_status_active, remMin.toInt())
                        } else {
                            stringResource(R.string.webdrop_status_stopped)
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                SuiteSwitch(
                    checked = serverState.webDropActive,
                    onCheckedChange = { enable -> onToggle(enable, requirePin) }
                )
            }

            Text(
                text = stringResource(R.string.webdrop_card_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HostSwitchRow(
                title = stringResource(R.string.webdrop_require_pin),
                subtitle = serverState.webDropPin?.takeIf { serverState.webDropActive }
                    ?.let { stringResource(R.string.webdrop_pin_label, it) }
                    .orEmpty(),
                checked = requirePin,
                onCheckedChange = { enabled ->
                    requirePin = enabled
                    if (serverState.webDropActive) onRegenerateToken(enabled)
                }
            )

            if (serverState.webDropActive && serverState.webDropUrl != null) {
                HorizontalDivider()
                val dropUrl = serverState.webDropUrl
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = dropUrl,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        IconButton(onClick = { onCopyUrl(dropUrl) }) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = stringResource(R.string.webdrop_clipboard_copy_btn)
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = { onRegenerateToken(requirePin) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.webdrop_regenerate_btn))
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.webdrop_received_count,
                                serverState.webDropReceivedCount,
                                serverState.webDropReceivedCount
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }

                qrBitmap?.let { bmp ->
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.webdrop_qr_cd),
                                modifier = Modifier.size(180.dp)
                            )
                        }
                    }
                }

                HorizontalDivider()
                OutlinedTextField(
                    value = clipboardDraft,
                    onValueChange = { clipboardDraft = it },
                    label = { Text(stringResource(R.string.webdrop_clipboard_label)) },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { onPushClipboard(clipboardDraft) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.webdrop_clipboard_update_btn))
                    }
                    OutlinedButton(
                        onClick = { onCopyClipboard(clipboardDraft) },
                        enabled = clipboardDraft.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.webdrop_clipboard_copy_btn))
                    }
                }
            }
        }
    }
}
