package com.danielsapps.suite1337.ui.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.FgsQuotaSummary
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.activity.FgsRuntimeQuotaCard
import com.danielsapps.suite1337.ui.activity.ServiceQuotaCard

/**
 * `TransfersQueueScreen` **Tab 4: Quotas & Limits** — renders [ServiceQuotaCard] meters strictly
 * for enabled (not in `hiddenFeatureIds`) and credentialed services, plus Radio Wi-Fi vs. Cellular
 * data counters and Android 15–17 `6h` `dataSync` / `mediaProcessing` FGS runtime gauges.
 */
@Composable
fun QuotasAndLimitsTab(
    serviceQuotas: List<ServiceQuotaSnapshot>,
    fgsQuotaSummary: FgsQuotaSummary,
    radioDataUsage: RadioDataUsageSnapshot,
    settings: AppSettings,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    onRetryService: (RemoteServiceId) -> Unit,
    onRetryAllUnreachable: () -> Unit,
    onRecheckLocalIp: (RemoteServiceId) -> Unit,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val visibleQuotas = remember(serviceQuotas, settings, serverConfigs) {
        serviceQuotas.filter { snapshot ->
            val cfg = serverConfigs[snapshot.serviceId] ?: return@filter false
            ServiceQuotaMonitor.isServiceEligibleForSettings(cfg, settings)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "fgs_runtime_card") {
            FgsRuntimeQuotaCard(summary = fgsQuotaSummary)
        }

        if (settings.isFeatureVisible(AppFeature.INTERNET_RADIO) &&
            (radioDataUsage.rolling30dWifiBytes > 0L ||
                radioDataUsage.rolling30dCellularBytes > 0L ||
                radioDataUsage.sessionWifiBytes > 0L ||
                radioDataUsage.sessionCellularBytes > 0L)
        ) {
            item(key = "radio_data_usage_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.quota_radio_data_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.quota_radio_data_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.quota_radio_data_wifi_row),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(
                                    R.string.quota_radio_data_pair,
                                    ServiceQuotaMonitor.formatBytes(radioDataUsage.rolling24hWifiBytes),
                                    ServiceQuotaMonitor.formatBytes(radioDataUsage.rolling30dWifiBytes)
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.quota_radio_data_cell_row),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(
                                    R.string.quota_radio_data_pair,
                                    ServiceQuotaMonitor.formatBytes(radioDataUsage.rolling24hCellularBytes),
                                    ServiceQuotaMonitor.formatBytes(radioDataUsage.rolling30dCellularBytes)
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.quota_radio_data_session,
                                ServiceQuotaMonitor.formatBytes(radioDataUsage.sessionWifiBytes),
                                ServiceQuotaMonitor.formatBytes(radioDataUsage.sessionCellularBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (visibleQuotas.any { it.connectionState == TwoTierConnectionState.UNREACHABLE }) {
            item(key = "retry_all_bar") {
                OutlinedButton(
                    onClick = onRetryAllUnreachable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.activity_scr_btn_retry_all_unreachable))
                }
            }
        }

        if (visibleQuotas.isEmpty()) {
            item(key = "no_configured_services") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.activity_scr_no_services_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.activity_scr_no_services_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (onOpenSettings != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Button(
                                onClick = onOpenSettings,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Settings, contentDescription = null)
                                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.activity_scr_btn_open_network_settings))
                            }
                        }
                    }
                }
            }
        } else {
            items(visibleQuotas, key = { it.serviceId.id }) { snapshot ->
                ServiceQuotaCard(
                    snapshot = snapshot,
                    onRetryNow = { onRetryService(snapshot.serviceId) },
                    onRecheckLocalIp = { onRecheckLocalIp(snapshot.serviceId) }
                )
            }
        }
    }
}
