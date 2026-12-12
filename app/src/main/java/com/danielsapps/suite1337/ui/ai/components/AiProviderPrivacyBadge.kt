package com.danielsapps.suite1337.ui.ai.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.ai.privacy.AiProviderPrivacyTier
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.quota.CloudAiUsageLedgerSummary
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.ui.settings.displayNameRes

/**
 * Prominent privacy-tier badge clearly differentiating **On-Device**, **Local LAN Self-Hosted**,
 * **Remote Self-Hosted**, and **External Cloud BYOK**.
 */
@Composable
fun AiProviderPrivacyBadge(
    badge: AiProviderBadgeInfo,
    showSubtitle: Boolean = true,
    modifier: Modifier = Modifier
) {
    val (containerColor, contentColor, icon) = when (badge.tier) {
        AiProviderPrivacyTier.ON_DEVICE -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
            Icons.Default.Shield
        )
        AiProviderPrivacyTier.TIER_1_SELF_HOSTED -> Triple(
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
            Icons.Default.Dns
        )
        AiProviderPrivacyTier.TIER_2_SELF_HOSTED -> Triple(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            Icons.Default.Lock
        )
        AiProviderPrivacyTier.EXTERNAL_CLOUD_BYOK -> Triple(
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
            Icons.Default.CloudQueue
        )
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 10.dp, vertical = 7.dp)
                .heightIn(min = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = stringResource(badge.tier.displayLabelRes),
                modifier = Modifier.size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = badge.titleUiText?.asString() ?: badge.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                val subText = badge.subtitleUiText?.asString() ?: badge.subtitle
                if (showSubtitle && subText.isNotBlank()) {
                    Text(
                        text = subText,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiExecutionTargetSelectorRow(
    availableTargets: List<AiExecutionTarget>,
    selectedTarget: AiExecutionTarget,
    onSelectTarget: (AiExecutionTarget) -> Unit,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        availableTargets.forEach { target ->
            val icon = when (target) {
                AiExecutionTarget.ON_DEVICE -> Icons.Default.Shield
                AiExecutionTarget.SELF_HOSTED_LLM -> Icons.Default.Dns
                AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD,
                AiExecutionTarget.GEMINI_CLOUD -> Icons.Default.CloudQueue
            }
            FilterChip(
                selected = selectedTarget == target,
                onClick = { onSelectTarget(target) },
                leadingIcon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = { Text(stringResource(target.labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}

/**
 * Explicit warning dialog shown immediately when a user-configured daily or monthly hard BYOK
 * token, request, or image cap blocks further cloud API calls.
 */
@Composable
fun CloudQuotaBlockedDialog(
    serviceId: RemoteServiceId,
    reason: String,
    capMetric: String? = null,
    usedValue: Long? = null,
    capValue: Long? = null,
    onUseLocalOrSelfHosted: (() -> Unit)? = null,
    onOpenQuotaSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Block,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(stringResource(R.string.ai_quota_dlg_title, stringResource(serviceId.displayNameRes)))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reason, style = MaterialTheme.typography.bodyMedium)
                if (!capMetric.isNullOrBlank() && usedValue != null && capValue != null && capValue > 0L) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.ai_quota_dlg_metric_row, capMetric, usedValue, capValue),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.ai_quota_dlg_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onOpenQuotaSettings) {
                Text(stringResource(R.string.ai_quota_dlg_btn_adjust))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onUseLocalOrSelfHosted != null) {
                    OutlinedButton(onClick = onUseLocalOrSelfHosted) {
                        Text(stringResource(R.string.ai_quota_dlg_btn_local))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.ai_quota_dlg_btn_close))
                }
            }
        }
    )
}

/**
 * Pre-flight count, privacy, and remaining-budget confirmation dialog shown before multi-image
 * Cloud BYOK batches run.
 */
@Composable
fun CloudBatchPreFlightDialog(
    serviceId: RemoteServiceId,
    plannedItemsCount: Int,
    skippedProtectedCount: Int,
    ledgerSummary: CloudAiUsageLedgerSummary?,
    estimatedImageCalls: Int = 0,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text(stringResource(R.string.ai_preflight_dlg_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(
                        R.string.ai_preflight_dlg_provider,
                        stringResource(serviceId.displayNameRes)
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.ai_preflight_dlg_images_count, plannedItemsCount),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (skippedProtectedCount > 0) {
                    Text(
                        text = stringResource(R.string.ai_preflight_dlg_skipped_nomedia, skippedProtectedCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (ledgerSummary != null) {
                    if (ledgerSummary.dailyRequestCap > 0) {
                        Text(
                            text = stringResource(
                                R.string.ai_preflight_dlg_24h_reqs,
                                ledgerSummary.rolling24hRequests,
                                ledgerSummary.dailyRequestCap
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (ledgerSummary.monthlyTokenCap > 0L) {
                        Text(
                            text = stringResource(
                                R.string.ai_preflight_dlg_30d_tokens,
                                ledgerSummary.monthlyTotalTokens,
                                ledgerSummary.monthlyTokenCap
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (estimatedImageCalls > 0 && ledgerSummary.dailyImageCallCap > 0) {
                        Text(
                            text = stringResource(
                                R.string.ai_preflight_dlg_24h_img_calls,
                                ledgerSummary.rolling24hImageCalls,
                                ledgerSummary.dailyImageCallCap
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.ai_preflight_dlg_strip_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = plannedItemsCount > 0
            ) {
                Text(stringResource(R.string.ai_preflight_dlg_btn_proceed, plannedItemsCount))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

/**
 * Interactive privacy modal shown when an image/file belongs to a `.nomedia`, dot-hidden, or
 * biometric vault directory before transmitting to a non-LAN Cloud BYOK provider.
 */
@Composable
fun ProtectedMediaSessionOverrideDialog(
    reason: String,
    requiresUnlock: Boolean,
    itemLabel: String,
    onUnlockVault: () -> Unit,
    onUseLocalOrSelfHosted: () -> Unit,
    onGrantSingleSessionOverride: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = { Text(stringResource(R.string.ai_override_dlg_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.ai_override_dlg_item, itemLabel),
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = stringResource(
                        if (requiresUnlock) {
                            R.string.ai_override_dlg_vault_hint
                        } else {
                            R.string.ai_override_dlg_nomedia_hint
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            if (requiresUnlock) {
                Button(onClick = onUnlockVault) {
                    Text(stringResource(R.string.ai_override_dlg_btn_unlock))
                }
            } else {
                Button(onClick = onUseLocalOrSelfHosted) {
                    Text(stringResource(R.string.ai_override_dlg_btn_local))
                }
            }
        },
        dismissButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (!requiresUnlock) {
                    OutlinedButton(onClick = onGrantSingleSessionOverride) {
                        Text(stringResource(R.string.ai_override_dlg_btn_once))
                    }
                }
                Spacer(modifier = Modifier.size(4.dp))
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        }
    )
}
