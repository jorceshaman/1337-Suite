package com.danielsapps.suite1337.ui.activity

import com.danielsapps.suite1337.ui.components.StatusChip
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.FgsQuotaSummary
import com.danielsapps.suite1337.core.remote.policy.FgsRuntimeGauge
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.ui.ai.components.AiProviderPrivacyBadge
import com.danielsapps.suite1337.ui.settings.displayNameRes
import com.danielsapps.suite1337.ui.settings.labelRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServiceQuotaCard(
    snapshot: ServiceQuotaSnapshot,
    onRetryNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val (icon, tint) = when (snapshot.connectionState) {
                        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ->
                            Icons.Rounded.Lan to MaterialTheme.colorScheme.primary
                        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
                            Icons.Rounded.CloudDone to MaterialTheme.colorScheme.secondary
                        TwoTierConnectionState.CONNECTING ->
                            Icons.Rounded.Sync to MaterialTheme.colorScheme.tertiary
                        TwoTierConnectionState.UNREACHABLE ->
                            Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(20.dp)
                    )
                    val serviceName = stringResource(snapshot.serviceId.displayNameRes)
                    val stateLabel = stringResource(snapshot.connectionState.labelRes)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = serviceName,
                            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val latency = snapshot.activeLatencyMs
                        val tierLine = if (latency != null) {
                            stringResource(R.string.servers_state_with_latency, stateLabel, latency)
                        } else {
                            stateLabel
                        }
                        Text(
                            text = tierLine,
                            style = MaterialTheme.typography.labelMedium,
                            color = tint
                        )
                    }
                }
            }

            // Storage / Host VRAM meter
            val fraction = snapshot.storageUsageFraction
            val totalBytes = snapshot.totalBytes
            val availBytes = snapshot.effectiveAvailableBytes
            if (totalBytes != null && totalBytes > 0L) {
                val unknownLabel = stringResource(R.string.common_unknown)
                val usedLabel = snapshot.usedBytes?.let(ServiceQuotaMonitor::formatBytes)
                    ?: availBytes?.let { ServiceQuotaMonitor.formatBytes((totalBytes - it).coerceAtLeast(0L)) }
                    ?: unknownLabel
                val availLabel = availBytes?.let(ServiceQuotaMonitor::formatBytes) ?: unknownLabel
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                R.string.quota_used_of_total,
                                usedLabel,
                                ServiceQuotaMonitor.formatBytes(totalBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = stringResource(R.string.quota_available, availLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Rolling 24h Upload Budget (e.g. Google Drive 730 GB cap)
            snapshot.rolling24hUploadCapBytes?.let { cap24h ->
                val ratio = if (cap24h <= 0L) 0f else (snapshot.rolling24hUploadBytes.toFloat() / cap24h.toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.quota_rolling_24h_uploads),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = stringResource(
                                R.string.quota_ratio_bytes,
                                ServiceQuotaMonitor.formatBytes(snapshot.rolling24hUploadBytes),
                                ServiceQuotaMonitor.formatBytes(cap24h)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (snapshot.serviceId.isSelfHostedAi || snapshot.serviceId.isCloudByok) {
                AiProviderPrivacyBadge(
                    badge = CloudAiPrivacyGuard.badgeFor(
                        serviceId = snapshot.serviceId,
                        tierState = snapshot.connectionState
                    ),
                    showSubtitle = !compact,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Rolling 24h & 30d AI Token / Request / Image-Call Ledger & Hard Caps
            if (snapshot.serviceId.isCloudByok || snapshot.serviceId == RemoteServiceId.SELF_HOSTED_LLM) {
                val anyCapHit = (snapshot.dailyRequestCap > 0 && snapshot.dailyRequestsUsed >= snapshot.dailyRequestCap) ||
                    (snapshot.monthlyRequestCap > 0 && snapshot.monthlyRequestsUsed >= snapshot.monthlyRequestCap) ||
                    (snapshot.dailyTokenCap > 0L && snapshot.dailyTokensUsed >= snapshot.dailyTokenCap) ||
                    (snapshot.monthlyTokenCap > 0L && snapshot.monthlyTokensUsed >= snapshot.monthlyTokenCap) ||
                    (snapshot.dailyImageCallCap > 0 && snapshot.dailyImageCallsUsed >= snapshot.dailyImageCallCap) ||
                    (snapshot.monthlyImageCallCap > 0 && snapshot.monthlyImageCallsUsed >= snapshot.monthlyImageCallCap)

                if (anyCapHit) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.quota_cap_reached),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                val uncappedLabel = stringResource(R.string.quota_uncapped)
                val uncappedSelfHosted = stringResource(R.string.quota_uncapped_self_hosted)
                AiUsageMeterRow(
                    label = stringResource(R.string.quota_req_24h),
                    used = snapshot.dailyRequestsUsed.toLong(),
                    cap = snapshot.dailyRequestCap.toLong(),
                    uncappedLabel = if (snapshot.serviceId.isCloudByok) uncappedLabel else uncappedSelfHosted
                )
                AiUsageMeterRow(
                    label = stringResource(R.string.quota_req_30d),
                    used = snapshot.monthlyRequestsUsed.toLong(),
                    cap = snapshot.monthlyRequestCap.toLong(),
                    uncappedLabel = uncappedLabel
                )
                AiUsageMeterRow(
                    label = stringResource(
                        R.string.quota_tokens_24h,
                        snapshot.dailyPromptTokensUsed,
                        snapshot.dailyOutputTokensUsed
                    ),
                    used = snapshot.dailyTokensUsed,
                    cap = snapshot.dailyTokenCap,
                    uncappedLabel = uncappedLabel
                )
                AiUsageMeterRow(
                    label = stringResource(
                        R.string.quota_tokens_30d,
                        snapshot.monthlyPromptTokensUsed,
                        snapshot.monthlyOutputTokensUsed
                    ),
                    used = snapshot.monthlyTokensUsed,
                    cap = snapshot.monthlyTokenCap,
                    uncappedLabel = uncappedLabel
                )
                if (snapshot.serviceId.isCloudByok || snapshot.dailyImageCallsUsed > 0 || snapshot.monthlyImageCallsUsed > 0) {
                    AiUsageMeterRow(
                        label = stringResource(R.string.quota_img_24h),
                        used = snapshot.dailyImageCallsUsed.toLong(),
                        cap = snapshot.dailyImageCallCap.toLong(),
                        uncappedLabel = uncappedLabel
                    )
                    AiUsageMeterRow(
                        label = stringResource(R.string.quota_img_30d),
                        used = snapshot.monthlyImageCallsUsed.toLong(),
                        cap = snapshot.monthlyImageCallCap.toLong(),
                        uncappedLabel = uncappedLabel
                    )
                }
            }

            // Active slots + Tier payload ceiling chips
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusChip(
                    label = {
                        Text(
                            stringResource(
                                R.string.quota_active_slots,
                                snapshot.activeSlotsUsed,
                                snapshot.activeSlotsMax
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 32.dp)
                )
                snapshot.activePayloadCeilingBytes?.let { ceiling ->
                    StatusChip(
                        label = {
                            Text(
                                stringResource(
                                    R.string.quota_payload_limit,
                                    ServiceQuotaMonitor.formatBytes(ceiling)
                                )
                            )
                        },
                        modifier = Modifier.heightIn(min = 32.dp)
                    )
                }
            }

            if (!snapshot.statusNote.isNullOrBlank()) {
                Text(
                    text = snapshot.statusNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (snapshot.connectionState == TwoTierConnectionState.UNREACHABLE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            if (snapshot.connectionState == TwoTierConnectionState.UNREACHABLE ||
                (snapshot.connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && snapshot.hasTier1Configured)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (snapshot.connectionState == TwoTierConnectionState.UNREACHABLE) {
                        OutlinedButton(
                            onClick = onRetryNow,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.common_retry_now))
                        }
                    }
                    if (snapshot.connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && snapshot.hasTier1Configured) {
                        OutlinedButton(
                            onClick = onRecheckLocalIp,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.servers_recheck_local_ip))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FgsRuntimeQuotaCard(
    summary: FgsQuotaSummary,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.quota_bg_time_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.quota_bg_time_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FgsGaugeRow(gauge = summary.dataSync)
            FgsGaugeRow(gauge = summary.mediaProcessing)
        }
    }
}

@Composable
private fun FgsGaugeRow(gauge: FgsRuntimeGauge) {
    val usedStr = ForegroundServiceQuotaTracker.formatDurationCompact(gauge.usedMs)
    val budgetStr = ForegroundServiceQuotaTracker.formatDurationCompact(gauge.budgetMs)
    val remainingStr = ForegroundServiceQuotaTracker.formatDurationCompact(gauge.remainingMs)
    val barColor = if (gauge.isNearLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(gauge.fgsType.labelRes),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.quota_bg_time_progress, usedStr, budgetStr, remainingStr),
                style = MaterialTheme.typography.labelSmall,
                color = if (gauge.isNearLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LinearProgressIndicator(
            progress = { gauge.usedFraction },
            color = barColor,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServiceStatusHeaderBanner(
    snapshot: ServiceQuotaSnapshot,
    onRetryNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = when (snapshot.connectionState) {
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> MaterialTheme.colorScheme.primaryContainer
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> MaterialTheme.colorScheme.secondaryContainer
        TwoTierConnectionState.CONNECTING -> MaterialTheme.colorScheme.surfaceContainerHigh
        TwoTierConnectionState.UNREACHABLE -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when (snapshot.connectionState) {
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> MaterialTheme.colorScheme.onPrimaryContainer
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> MaterialTheme.colorScheme.onSecondaryContainer
        TwoTierConnectionState.CONNECTING -> MaterialTheme.colorScheme.onSurface
        TwoTierConnectionState.UNREACHABLE -> MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (snapshot.connectionState.isReachable) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
                val serviceName = stringResource(snapshot.serviceId.displayNameRes)
                val stateLabel = stringResource(snapshot.connectionState.labelRes)
                val latency = snapshot.activeLatencyMs
                Text(
                    text = if (latency != null) {
                        stringResource(
                            R.string.quota_banner_status_latency,
                            serviceName,
                            stateLabel,
                            latency,
                            snapshot.activeSlotsUsed,
                            snapshot.activeSlotsMax
                        )
                    } else {
                        stringResource(
                            R.string.quota_banner_status,
                            serviceName,
                            stateLabel,
                            snapshot.activeSlotsUsed,
                            snapshot.activeSlotsMax
                        )
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = contentColor
                )
            }
            if (snapshot.connectionState == TwoTierConnectionState.UNREACHABLE) {
                TextButton(
                    onClick = onRetryNow,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.common_retry_now))
                }
            } else if (snapshot.connectionState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && snapshot.hasTier1Configured) {
                TextButton(
                    onClick = onRecheckLocalIp,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  " + stringResource(R.string.servers_recheck_local_ip))
                }
            }
        }
    }
}

@Composable
private fun AiUsageMeterRow(
    label: String,
    used: Long,
    cap: Long,
    uncappedLabel: String
) {
    val isAtCap = cap > 0L && used >= cap
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Text(
                text = if (cap > 0L) {
                    stringResource(R.string.quota_meter_value_capped, used, cap)
                } else {
                    stringResource(R.string.quota_meter_value_uncapped, used, uncappedLabel)
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (isAtCap) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (isAtCap) FontWeight.Bold else FontWeight.Normal
            )
        }
        if (cap > 0L) {
            LinearProgressIndicator(
                progress = { (used.toFloat() / cap.toFloat()).coerceIn(0f, 1f) },
                color = if (isAtCap) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
