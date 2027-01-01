package com.danielsapps.suite1337.ui.music.booster

import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.LiveAudioLevelerProfiles
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private data class LaunchableAppEntry(
    val packageName: String,
    val label: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveMediaLevelerCard(
    state: VolumeBoosterRuntimeState,
    engine: VolumeBoosterEngine
) {
    val context = LocalContext.current
    val cfg = state.config
    var strengthDraft by remember(cfg.levelerStrengthPercent) {
        mutableIntStateOf(LiveAudioLevelerProfiles.clampStrengthPercent(cfg.levelerStrengthPercent))
    }
    var showExcludedAppsSheet by remember { mutableStateOf(false) }

    val resolvedLabels = remember(state.activeExternalSessions, state.excludedActiveExternalSessions) {
        val pm = context.packageManager
        (state.activeExternalSessions.values + state.excludedActiveExternalSessions.values)
            .distinct()
            .associateWith { pkg ->
                runCatching {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
            }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = if (cfg.levelerMode != LiveLevelerMode.OFF) {
                        MaterialTheme.colorScheme.primary
                    } else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.leveler_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.leveler_card_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusBadgeChip(
                    text = stringResource(cfg.levelerMode.shortLabelRes),
                    maxLines = 1
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LiveLevelerMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.levelerMode == mode,
                        onClick = { engine.setLevelerMode(mode) },
                        label = { Text(stringResource(mode.shortLabelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            val modeLabels = LiveLevelerMode.entries.associateWith { stringResource(it.labelRes) }
            val modeDescs = LiveLevelerMode.entries.associateWith { stringResource(it.descRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.leveler_card_title),
                subtitle = modeDescs[cfg.levelerMode],
                options = LiveLevelerMode.entries,
                selectedOption = cfg.levelerMode,
                optionLabel = { modeLabels[it] ?: it.name },
                optionSubtitle = { modeDescs[it] },
                onOptionSelected = engine::setLevelerMode
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.leveler_strength_label, strengthDraft),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    SuiteSlider(
                        value = strengthDraft.toFloat(),
                        onValueChange = { raw ->
                            val next = raw.roundToInt().coerceIn(
                                LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT,
                                LiveAudioLevelerProfiles.MAX_STRENGTH_PERCENT
                            )
                            strengthDraft = next
                            engine.setLevelerStrengthPercent(next)
                        },
                        valueRange = LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT.toFloat()..
                            LiveAudioLevelerProfiles.MAX_STRENGTH_PERCENT.toFloat(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            LevelerToggleRow(
                title = stringResource(R.string.leveler_voice_clarity_title),
                subtitle = stringResource(R.string.leveler_voice_clarity_sub),
                checked = cfg.voiceClarityLift,
                onCheckedChange = engine::setVoiceClarityLift
            )
            LevelerToggleRow(
                title = stringResource(R.string.leveler_auto_video_title),
                subtitle = stringResource(R.string.leveler_auto_video_sub),
                checked = cfg.autoEnableLevelerForInAppVideos,
                onCheckedChange = engine::setAutoEnableLevelerForInAppVideos
            )
            LevelerToggleRow(
                title = stringResource(R.string.leveler_external_service_title),
                subtitle = stringResource(R.string.leveler_external_service_sub),
                checked = cfg.boostExternalApps,
                onCheckedChange = engine::setBoostExternalApps
            )

            if (state.activeExternalSessions.isNotEmpty() || state.excludedActiveExternalSessions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.leveler_active_external_heading),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.activeExternalSessions.values.distinct().forEach { pkg ->
                            StatusBadgeChip(text = resolvedLabels[pkg] ?: pkg, maxLines = 1)
                        }
                        state.excludedActiveExternalSessions.values.distinct().forEach { pkg ->
                            StatusBadgeChip(
                                text = stringResource(R.string.leveler_external_excluded_tag, resolvedLabels[pkg] ?: pkg),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.leveler_excluded_apps_count,
                        cfg.levelerExcludedPackages.size,
                        cfg.levelerExcludedPackages.size
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { showExcludedAppsSheet = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.leveler_excluded_apps_btn),
                        modifier = Modifier.padding(start = 6.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (showExcludedAppsSheet) {
        ExcludedAppsPickerSheet(
            excludedPackages = cfg.levelerExcludedPackages,
            ownPackageName = context.packageName,
            onTogglePackage = engine::toggleExcludedPackage,
            onDismiss = { showExcludedAppsSheet = false }
        )
    }
}

@Composable
private fun LevelerToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExcludedAppsPickerSheet(
    excludedPackages: Set<String>,
    ownPackageName: String,
    onTogglePackage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    var manualPkg by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<LaunchableAppEntry>>(emptyList()) }

    LaunchedEffect(context, ownPackageName) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName?.trim()?.lowercase(Locale.US) ?: return@mapNotNull null
                        if (pkg.isEmpty() || pkg.equals(ownPackageName, ignoreCase = true)) return@mapNotNull null
                        val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                        LaunchableAppEntry(pkg, label)
                    }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label.lowercase(Locale.ROOT) }
            }.getOrDefault(emptyList())
        }
    }

    val combinedEntries = remember(apps, excludedPackages, searchQuery) {
        val known = apps.map { it.packageName }.toSet()
        val extraExcluded = excludedPackages
            .filter { it !in known }
            .sorted()
            .map { LaunchableAppEntry(it, it) }
        val all = extraExcluded + apps
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) all
        else all.filter { it.label.lowercase(Locale.ROOT).contains(q) || it.packageName.contains(q) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.leveler_excluded_apps_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.leveler_excluded_apps_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            StableSearchTextField(
                initialQuery = searchQuery,
                onQueryChanged = { searchQuery = it },
                placeholderText = stringResource(R.string.leveler_excluded_search_placeholder),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = manualPkg,
                    onValueChange = { manualPkg = it },
                    label = { Text(stringResource(R.string.leveler_excluded_add_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = manualPkg.isNotBlank() && manualPkg.contains('.'),
                    onClick = {
                        val pkg = manualPkg.trim().lowercase(Locale.US)
                        if (pkg !in excludedPackages) onTogglePackage(pkg)
                        manualPkg = ""
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.leveler_excluded_add_btn))
                }
            }
            if (combinedEntries.isEmpty()) {
                Text(
                    text = stringResource(R.string.leveler_excluded_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(combinedEntries, key = { it.packageName }) { entry ->
                        val isExcluded = entry.packageName in excludedPackages
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable { onTogglePackage(entry.packageName) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Checkbox(checked = isExcluded, onCheckedChange = { onTogglePackage(entry.packageName) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = entry.packageName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
