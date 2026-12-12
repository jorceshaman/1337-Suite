package com.danielsapps.suite1337.ui.music.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.stats.ListenBrainzScrobbleManager
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig

/**
 * Reusable opt-in **ListenBrainz / Maloja** token scrobbling editor placed inside **Music Settings**
 * (stays compact/collapsed when unconfigured so zero clutter appears unless opted in).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListenBrainzMusicSettingsCard(
    config: RemoteServiceConfig,
    pendingScrobbleCount: Int,
    onSaveAndValidate: (RemoteServiceConfig) -> Unit,
    onFlushPending: () -> Unit,
    onDisconnect: () -> Unit
) {
    var expanded by remember(config.hasSavedCredentials) { mutableStateOf(config.isEnabled && config.hasSavedCredentials) }
    var enabled by remember(config) { mutableStateOf(config.isEnabled) }
    var backend by remember(config) { mutableStateOf(config.listenBrainzBackend) }
    var token by remember(config) { mutableStateOf(config.apiKeyOrToken) }
    var localUrl by remember(config) { mutableStateOf(config.tier1LocalUrl) }
    var remoteUrl by remember(config) { mutableStateOf(config.tier2HostedUrl) }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.listenbrainz_section_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.listenbrainz_section_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!expanded && !config.hasSavedCredentials) {
                OutlinedButton(
                    onClick = { expanded = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.listenbrainz_setup_btn))
                }
            } else {
                if (config.isEnabled && config.hasSavedCredentials) {
                    val label = if (config.listenBrainzBackend.equals(ListenBrainzScrobbleManager.BACKEND_MALOJA, true)) {
                        stringResource(R.string.listenbrainz_backend_maloja)
                    } else {
                        stringResource(R.string.listenbrainz_backend_lb)
                    }
                    Text(
                        text = if (config.username.isNotBlank()) {
                            stringResource(R.string.listenbrainz_status_connected, label, config.username)
                        } else {
                            stringResource(R.string.listenbrainz_status_connected_generic, label)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (pendingScrobbleCount > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.listenbrainz_pending_count,
                            pendingScrobbleCount,
                            pendingScrobbleCount
                        ),
                        style = MaterialTheme.typography.labelSmall
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.listenbrainz_enable_title), style = MaterialTheme.typography.bodyMedium)
                    SuiteSwitch(checked = enabled, onCheckedChange = { enabled = it })
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !backend.equals(ListenBrainzScrobbleManager.BACKEND_MALOJA, true),
                        onClick = { backend = ListenBrainzScrobbleManager.BACKEND_LISTENBRAINZ },
                        label = { Text(stringResource(R.string.listenbrainz_backend_lb)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = backend.equals(ListenBrainzScrobbleManager.BACKEND_MALOJA, true),
                        onClick = { backend = ListenBrainzScrobbleManager.BACKEND_MALOJA },
                        label = { Text(stringResource(R.string.listenbrainz_backend_maloja)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }

                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(stringResource(R.string.listenbrainz_token_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = localUrl,
                    onValueChange = { localUrl = it },
                    label = { Text(stringResource(R.string.listenbrainz_local_url_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = remoteUrl,
                    onValueChange = { remoteUrl = it },
                    label = { Text(stringResource(R.string.listenbrainz_remote_url_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveAndValidate(
                                com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer.normalizeConfig(
                                    config.copy(
                                        isEnabled = enabled,
                                        listenBrainzBackend = backend,
                                        apiKeyOrToken = token,
                                        tier1LocalUrl = localUrl,
                                        tier2HostedUrl = remoteUrl
                                    )
                                )
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.listenbrainz_save_validate_btn))
                    }
                    if (pendingScrobbleCount > 0) {
                        OutlinedButton(
                            onClick = onFlushPending,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.listenbrainz_flush_btn, pendingScrobbleCount))
                        }
                    }
                    if (config.hasSavedCredentials) {
                        TextButton(
                            onClick = {
                                onDisconnect()
                                enabled = false
                                token = ""
                                expanded = false
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.listenbrainz_disconnect_btn))
                        }
                    }
                }
            }
        }
    }
}
