package com.danielsapps.suite1337.ui.studio

import com.danielsapps.suite1337.ui.components.StatusChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.CompatibilityQuickFix
import com.danielsapps.suite1337.core.media.CompatibilityReport
import com.danielsapps.suite1337.core.media.CompatibilitySeverity
import com.danielsapps.suite1337.core.media.ExportEngineTarget

/**
 * Displays live [ContainerCodecCompatibilityGuard] routing status, inline conflict warnings,
 * and 1-tap auto-fix resolution chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompatibilityBannerCard(
    report: CompatibilityReport,
    onApplyQuickFix: (CompatibilityQuickFix) -> Unit,
    modifier: Modifier = Modifier
) {
    val hasBlocking = report.isExportBlocked
    val hasWarnings = report.advisoryIssues.isNotEmpty()

    val containerColor = when {
        hasBlocking -> MaterialTheme.colorScheme.errorContainer
        hasWarnings -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when {
        hasBlocking -> MaterialTheme.colorScheme.onErrorContainer
        hasWarnings -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val statusIcon = when {
        hasBlocking -> Icons.Default.ErrorOutline
        hasWarnings -> Icons.Default.WarningAmber
        else -> Icons.Default.CheckCircle
    }
    val headerTitle = stringResource(
        when {
            hasBlocking -> R.string.compat_banner_conflict
            hasWarnings -> R.string.compat_banner_advisory
            else -> R.string.compat_banner_ok
        }
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(statusIcon, contentDescription = null, tint = contentColor)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headerTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = contentColor
                    )
                    Text(
                        text = report.routing.reason.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor
                    )
                }
            }

            // Engine & Hardware Routing Badge
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusChip(
                    leadingIcon = {
                        Icon(
                            imageVector = if (report.routing.target == ExportEngineTarget.MEDIA3_HARDWARE) {
                                Icons.Default.Memory
                            } else {
                                Icons.Default.Build
                            },
                            contentDescription = null
                        )
                    },
                    label = {
                        Text(
                            stringResource(
                                R.string.compat_chip_routing,
                                stringResource(report.routing.target.badgeLabelRes),
                                report.routing.muxerOrEncoderLabel.asString()
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 34.dp)
                )
            }

            // Issue list + 1-tap Auto-Fix chips
            report.issues.forEach { issue ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val issueTitle = issue.title.asString()
                    val prefixedTitle = if (issue.severity == CompatibilitySeverity.BLOCKING) {
                        stringResource(R.string.compat_issue_blocked_prefix, issueTitle)
                    } else {
                        stringResource(R.string.compat_issue_note_prefix, issueTitle)
                    }
                    Text(
                        text = prefixedTitle,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor
                    )
                    Text(
                        text = issue.message.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor
                    )
                    if (issue.quickFixes.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            issue.quickFixes.forEach { fix ->
                                SuggestionChip(
                                    onClick = { onApplyQuickFix(fix) },
                                    label = { Text(fix.chipLabel.asString()) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
