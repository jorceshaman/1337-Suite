package com.danielsapps.suite1337.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

@Composable
fun ResumeStudioDraftBanner(
    draftSummary: StudioDraftSummary?,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false
) {
    AnimatedVisibility(
        visible = draftSummary != null,
        modifier = modifier
    ) {
        if (draftSummary != null) {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Restore,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.draft_banner_title,
                                stringResource(draftSummary.domain.displayNameRes)
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    val untitledLabel = stringResource(R.string.draft_banner_untitled)
                    val maskText = if (draftSummary.maskOperationCount > 0) {
                        pluralStringResource(
                            R.plurals.draft_banner_mask_ops,
                            draftSummary.maskOperationCount,
                            draftSummary.maskOperationCount
                        )
                    } else null
                    val layersText = if (draftSummary.layerCount > 0) {
                        pluralStringResource(
                            R.plurals.draft_banner_layers,
                            draftSummary.layerCount,
                            draftSummary.layerCount
                        )
                    } else null
                    val savedText = formatDraftSavedTime(draftSummary.updatedAtEpochMs)
                    val details = buildList {
                        val fileName = draftSummary.sourceDisplayName.ifBlank { untitledLabel }
                        add(fileName)
                        if (draftSummary.pipelineOrModeLabel.isNotBlank()) {
                            add(draftSummary.pipelineOrModeLabel)
                        }
                        if (maskText != null) add(maskText)
                        if (layersText != null) add(layersText)
                        add(savedText)
                    }.joinToString(" • ")

                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 18.dp),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onResume,
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Restore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.draft_banner_resume),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = onDiscard,
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.draft_banner_discard),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatDraftSavedTime(updatedAtEpochMs: Long): String {
    if (updatedAtEpochMs <= 0L) return stringResource(R.string.draft_banner_just_now)
    val diffMs = (System.currentTimeMillis() - updatedAtEpochMs).coerceAtLeast(0L)
    val mins = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    return when {
        mins < 1L -> stringResource(R.string.draft_banner_just_now)
        mins < 60L -> pluralStringResource(R.plurals.draft_banner_minutes_ago, mins.toInt(), mins.toInt())
        mins < 24L * 60L -> {
            val hours = (mins / 60L).toInt()
            pluralStringResource(R.plurals.draft_banner_hours_ago, hours, hours)
        }
        else -> stringResource(
            R.string.draft_banner_saved_date,
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(updatedAtEpochMs))
        )
    }
}
