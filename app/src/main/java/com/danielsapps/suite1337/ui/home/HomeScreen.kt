package com.danielsapps.suite1337.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.AppTopBar

data class ToolCardSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val badgeLabel: String? = null,
    val isLockedModelRequired: Boolean = false,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    primaryTools: List<ToolCardSpec>,
    extraSections: List<Pair<String, List<ToolCardSpec>>> = emptyList(),
    activeQueueCount: Int = 0,
    onOpenBatchQueue: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenLicenses: (() -> Unit)? = null
) {
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.tools_hub_title),
                actions = {
                    if (onOpenBatchQueue != null) {
                        IconButton(onClick = onOpenBatchQueue) {
                            BadgedBox(
                                badge = {
                                    if (activeQueueCount > 0) {
                                        Badge { Text(activeQueueCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(
                                    Icons.Default.Queue,
                                    contentDescription = stringResource(R.string.tools_hub_queue_cd)
                                )
                            }
                        }
                    }
                    if (onOpenSettings != null) {
                        IconButton(onClick = onOpenSettings) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = stringResource(R.string.tools_hub_settings_cd)
                            )
                        }
                    }
                    if (onOpenLicenses != null) {
                        IconButton(onClick = onOpenLicenses) {
                            Icon(
                                Icons.Default.Gavel,
                                contentDescription = stringResource(R.string.tools_hub_licenses_cd)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 160.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(28.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.tools_hub_banner_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = stringResource(R.string.tools_hub_banner_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        if (onOpenSettings != null) {
                            TextButton(onClick = onOpenSettings) {
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.tools_hub_customize))
                            }
                        }
                    }
                }
            }

            if (primaryTools.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.tools_hub_core_heading),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                items(primaryTools, key = { it.id }) { tool ->
                    ToolLauncherCard(tool = tool)
                }
            }

            extraSections.filter { it.second.isNotEmpty() }.forEach { (sectionTitle, sectionTools) ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = sectionTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
                items(sectionTools, key = { it.id }) { tool ->
                    ToolLauncherCard(tool = tool)
                }
            }
        }
    }
}

@Composable
private fun ToolLauncherCard(tool: ToolCardSpec) {
    val containerColor = if (tool.isLockedModelRequired) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val iconTint = if (tool.isLockedModelRequired) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.primary
    }
    val titleColor = if (tool.isLockedModelRequired) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = tool.onClick),
        colors = CardDefaults.cardColors(
            containerColor = containerColor
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = tool.icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(28.dp)
                )
                val effectiveBadge = if (tool.isLockedModelRequired) {
                    tool.badgeLabel ?: stringResource(R.string.home_tool_model_required_badge)
                } else {
                    tool.badgeLabel
                }
                effectiveBadge?.let { badge ->
                    AssistChip(
                        onClick = tool.onClick,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(start = 8.dp),
                        label = {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = tool.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = tool.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun defaultCoreTools(
    onOpenTrim: () -> Unit,
    onOpenSplit: () -> Unit,
    onOpenMerge: () -> Unit,
    onOpenConvert: () -> Unit,
    onOpenExtractAudio: () -> Unit,
    onOpenInspector: () -> Unit
): List<ToolCardSpec> = listOf(
    ToolCardSpec(
        id = "trim",
        title = stringResource(R.string.tools_hub_trim_title),
        subtitle = stringResource(R.string.tools_hub_trim_sub),
        icon = Icons.Default.ContentCut,
        badgeLabel = stringResource(R.string.tools_hub_badge_instant),
        onClick = onOpenTrim
    ),
    ToolCardSpec(
        id = "split",
        title = stringResource(R.string.tools_hub_split_title),
        subtitle = stringResource(R.string.tools_hub_split_sub),
        icon = Icons.AutoMirrored.Filled.CallSplit,
        badgeLabel = stringResource(R.string.tools_hub_badge_instant),
        onClick = onOpenSplit
    ),
    ToolCardSpec(
        id = "merge",
        title = stringResource(R.string.tools_hub_merge_title),
        subtitle = stringResource(R.string.tools_hub_merge_sub),
        icon = Icons.AutoMirrored.Filled.MergeType,
        onClick = onOpenMerge
    ),
    ToolCardSpec(
        id = "convert",
        title = stringResource(R.string.tools_hub_convert_title),
        subtitle = stringResource(R.string.tools_hub_convert_sub),
        icon = Icons.Default.Compress,
        onClick = onOpenConvert
    ),
    ToolCardSpec(
        id = "extract_audio",
        title = stringResource(R.string.tools_hub_extract_title),
        subtitle = stringResource(R.string.tools_hub_extract_sub),
        icon = Icons.Default.AudioFile,
        onClick = onOpenExtractAudio
    ),
    ToolCardSpec(
        id = "inspector",
        title = stringResource(R.string.tools_hub_inspector_title),
        subtitle = stringResource(R.string.tools_hub_inspector_sub),
        icon = Icons.Default.Info,
        onClick = onOpenInspector
    )
)
