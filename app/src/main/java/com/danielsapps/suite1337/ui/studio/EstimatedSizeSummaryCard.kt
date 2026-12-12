package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.SavingsBadgeTone

/**
 * Real-time **Original -> ~Estimated** size & percent-saved summary card with Manual vs Target Size controls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EstimatedSizeSummaryCard(
    estimate: EstimatedSizeResult,
    useTargetSizeMode: Boolean,
    targetSizeMbInput: String,
    strictSizeCap: Boolean,
    lockResolution: Boolean,
    showVideoTargetOptions: Boolean,
    onToggleTargetSizeMode: (Boolean) -> Unit,
    onTargetSizeMbChange: (String) -> Unit,
    onSelectQuickTargetMb: (Double) -> Unit,
    onToggleStrictCap: (Boolean) -> Unit,
    onToggleLockResolution: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeBg = when (estimate.badgeTone) {
        SavingsBadgeTone.SAVINGS -> MaterialTheme.colorScheme.primaryContainer
        SavingsBadgeTone.NEUTRAL -> MaterialTheme.colorScheme.secondaryContainer
        SavingsBadgeTone.LARGER -> MaterialTheme.colorScheme.errorContainer
    }
    val badgeFg = when (estimate.badgeTone) {
        SavingsBadgeTone.SAVINGS -> MaterialTheme.colorScheme.onPrimaryContainer
        SavingsBadgeTone.NEUTRAL -> MaterialTheme.colorScheme.onSecondaryContainer
        SavingsBadgeTone.LARGER -> MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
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
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = stringResource(R.string.size_est_card_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val originalLabel = estimate.originalBytes?.let { MediaMetadataInfo.formatBytes(it) }
                        ?: stringResource(R.string.size_est_card_source_fallback)
                    val estLabel = stringResource(
                        R.string.size_est_card_approx,
                        MediaMetadataInfo.formatBytes(estimate.estimatedBytes)
                    )
                    Text(
                        text = stringResource(R.string.size_est_card_ratio, originalLabel, estLabel),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = estimate.badgeLabel.asString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Text(
                text = estimate.breakdownLabel.asString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Manual Quality vs Target Size Mode Switch
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = !useTargetSizeMode,
                    onClick = { onToggleTargetSizeMode(false) },
                    label = { Text(stringResource(R.string.size_est_mode_manual)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = useTargetSizeMode,
                    onClick = { onToggleTargetSizeMode(true) },
                    label = { Text(stringResource(R.string.size_est_mode_target)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            if (useTargetSizeMode) {
                OutlinedTextField(
                    value = targetSizeMbInput,
                    onValueChange = onTargetSizeMbChange,
                    label = { Text(stringResource(R.string.size_est_target_mb_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(8.0, 10.0, 25.0, 50.0, 100.0).forEach { mb ->
                        FilterChip(
                            selected = targetSizeMbInput.toDoubleOrNull() == mb,
                            onClick = { onSelectQuickTargetMb(mb) },
                            label = { Text(stringResource(R.string.size_est_quick_mb, mb.toInt())) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.size_est_strict_cap_title), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.size_est_strict_cap_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(checked = strictSizeCap, onCheckedChange = onToggleStrictCap)
                }
                if (showVideoTargetOptions) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(stringResource(R.string.size_est_lock_res_title), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.size_est_lock_res_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(checked = lockResolution, onCheckedChange = onToggleLockResolution)
                    }
                }
            }
        }
    }
}
