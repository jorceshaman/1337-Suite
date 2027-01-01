package com.danielsapps.suite1337.ui.music.booster

import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.VolumeBoostCurve
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterMath
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterScopeStatus
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterTileService
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VolumeBoosterScreen(
    engine: VolumeBoosterEngine,
    onBack: (() -> Unit)? = null
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val cfg = state.config
    val maxCap = VolumeBoosterMath.clampMaxCapPercent(cfg.maxAllowedBoostPercent)

    var pendingFirstBoostPercent by remember { mutableStateOf<Int?>(null) }
    var pendingHighCapPercent by remember { mutableStateOf<Int?>(null) }
    var sliderDraft by remember(state.boostPercent) { mutableIntStateOf(state.boostPercent) }

    fun requestBoost(targetPercent: Int) {
        val clamped = VolumeBoosterMath.clampBoostPercent(targetPercent, maxCap)
        if (VolumeBoosterMath.requiresFirstBoostWarning(cfg, clamped)) {
            pendingFirstBoostPercent = clamped
        } else {
            sliderDraft = clamped
            engine.setBoostPercent(clamped)
        }
    }

    fun requestMaxCap(targetCap: Int) {
        val clamped = VolumeBoosterMath.clampMaxCapPercent(targetCap)
        if (VolumeBoosterMath.requiresHighCapWarning(cfg, clamped)) {
            pendingHighCapPercent = clamped
        } else {
            engine.setMaxAllowedBoostPercent(clamped)
        }
    }

    val scopeBadgeText = when (state.scopeStatus) {
        VolumeBoosterScopeStatus.IN_APP_AND_EXTERNAL_SESSIONS ->
            stringResource(R.string.booster_scope_in_app_and_external, state.activeExternalSessions.size)
        else -> stringResource(state.scopeStatus.labelRes)
    }
    val routeBadgeText = stringResource(
        when (state.activeOutputRoute) {
            AudioOutputProfileType.SPEAKER -> R.string.booster_route_speaker
            AudioOutputProfileType.WIRED_HEADSET -> R.string.booster_route_wired
            AudioOutputProfileType.BLUETOOTH -> R.string.booster_route_bluetooth
            AudioOutputProfileType.USB_DAC_CAR -> R.string.booster_route_usb_car
        }
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.booster_screen_title),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            state.lastSafetyResetReason?.let { reason ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = reason.asString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = engine::clearSafetyResetNotice,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.booster_dismiss_notice))
                        }
                    }
                }
            }

            // Live Multi-Band Media Leveler Card (Top)
            LiveMediaLevelerCard(state = state, engine = engine)

            // Hero Boost Card
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val draftGainMb = VolumeBoosterMath.computeGainMillibels(sliderDraft, maxCap, cfg.curve)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = null,
                            tint = if (sliderDraft > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    R.string.booster_hero_gain_label,
                                    sliderDraft,
                                    VolumeBoosterMath.formatGainDb(draftGainMb)
                                ),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.booster_hero_cap_note, maxCap),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusBadgeChip(text = scopeBadgeText, maxLines = 1)
                        StatusBadgeChip(text = routeBadgeText, maxLines = 1)
                        if (state.antiClipLimiterActive) {
                            StatusBadgeChip(text = stringResource(R.string.booster_anti_clip_active_badge), maxLines = 1)
                        }
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        SuiteSlider(
                            value = sliderDraft.toFloat().coerceIn(0f, maxCap.toFloat()),
                            onValueChange = { raw ->
                                val next = raw.roundToInt().coerceIn(0, maxCap)
                                sliderDraft = next
                                if (next == 0 || cfg.safetyWarningAccepted) {
                                    engine.setBoostPercent(next)
                                }
                            },
                            onValueChangeFinished = {
                                if (sliderDraft > 0 && !cfg.safetyWarningAccepted) {
                                    val requested = sliderDraft
                                    sliderDraft = state.boostPercent
                                    pendingFirstBoostPercent = requested
                                }
                            },
                            valueRange = 0f..maxCap.toFloat(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0, 15, 30, 50).filter { it <= maxCap }.forEach { preset ->
                            FilterChip(
                                selected = state.boostPercent == preset,
                                onClick = { requestBoost(preset) },
                                label = { Text("$preset%") },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        FilterChip(
                            selected = state.boostPercent == maxCap,
                            onClick = { requestBoost(maxCap) },
                            label = { Text(stringResource(R.string.booster_preset_max, maxCap)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }

                    if (!state.isActive) {
                        Text(
                            text = stringResource(R.string.booster_hero_off_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Gain Curve Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.booster_curve_section_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VolumeBoostCurve.entries.forEach { curve ->
                            FilterChip(
                                selected = cfg.curve == curve,
                                onClick = { engine.setCurve(curve) },
                                label = { Text(stringResource(curve.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(cfg.curve.descRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Scope & Hardware Protection Card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BoosterToggleRow(
                        title = stringResource(R.string.booster_external_apps_title),
                        subtitle = if (state.activeExternalSessions.isNotEmpty()) {
                            pluralStringResource(
                                R.plurals.booster_external_sessions_count,
                                state.activeExternalSessions.size,
                                state.activeExternalSessions.size
                            )
                        } else {
                            stringResource(R.string.booster_external_apps_sub)
                        },
                        checked = cfg.boostExternalApps,
                        onCheckedChange = engine::setBoostExternalApps
                    )
                    BoosterToggleRow(
                        title = stringResource(R.string.booster_anti_clip_title),
                        subtitle = stringResource(R.string.booster_anti_clip_sub),
                        checked = cfg.antiClipLimiterEnabled,
                        onCheckedChange = engine::setAntiClipLimiterEnabled
                    )
                    BoosterToggleRow(
                        title = stringResource(R.string.booster_auto_reset_headset_title),
                        subtitle = stringResource(R.string.booster_auto_reset_headset_sub),
                        checked = cfg.autoResetOnHeadsetConnect,
                        onCheckedChange = engine::setAutoResetOnHeadsetConnect
                    )
                    BoosterToggleRow(
                        title = stringResource(R.string.booster_per_output_memory_title),
                        subtitle = stringResource(R.string.booster_per_output_memory_sub),
                        checked = cfg.perOutputBoostMemoryEnabled,
                        onCheckedChange = engine::setPerOutputBoostMemoryEnabled
                    )
                    val capLabels = VolumeBoosterMath.CAP_OPTIONS.associateWith { cap ->
                        stringResource(R.string.booster_max_cap_option, cap)
                    }
                    SettingsDropdownRow(
                        title = stringResource(R.string.booster_max_cap_title),
                        subtitle = stringResource(R.string.booster_max_cap_sub),
                        options = VolumeBoosterMath.CAP_OPTIONS,
                        selectedOption = maxCap,
                        optionLabel = { capLabels[it] ?: "$it%" },
                        onOptionSelected = { requestMaxCap(it) }
                    )
                }
            }

            // Quick Settings Tile Pin Card (API 33+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.booster_qs_tile_card_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.booster_qs_tile_card_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    val sbm = context.getSystemService(StatusBarManager::class.java)
                                    sbm?.requestAddTileService(
                                        ComponentName(context, VolumeBoosterTileService::class.java),
                                        resources.getString(R.string.booster_qs_tile_label),
                                        Icon.createWithResource(context, R.drawable.ic_qs_volume_booster),
                                        context.mainExecutor
                                    ) {}
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.booster_qs_tile_add_btn))
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(R.string.leveler_qs_tile_card_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.leveler_qs_tile_card_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    val sbm = context.getSystemService(StatusBarManager::class.java)
                                    sbm?.requestAddTileService(
                                        ComponentName(context, MediaLevelerTileService::class.java),
                                        resources.getString(R.string.leveler_qs_tile_label),
                                        Icon.createWithResource(context, R.drawable.ic_qs_media_leveler),
                                        context.mainExecutor
                                    ) {}
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.booster_qs_tile_add_btn))
                            }
                        }
                    }
                }
            }
        }
    }

    pendingFirstBoostPercent?.let { requested ->
        AlertDialog(
            onDismissRequest = { pendingFirstBoostPercent = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.booster_warning_title)) },
            text = { Text(stringResource(R.string.booster_warning_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingFirstBoostPercent = null
                        sliderDraft = requested
                        engine.setBoostPercent(requested, forceAcceptSafety = true)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.booster_warning_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingFirstBoostPercent = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_common_cancel))
                }
            }
        )
    }

    pendingHighCapPercent?.let { requestedCap ->
        AlertDialog(
            onDismissRequest = { pendingHighCapPercent = null },
            icon = { Icon(Icons.Rounded.WarningAmber, contentDescription = null) },
            title = { Text(stringResource(R.string.booster_high_cap_title)) },
            text = { Text(stringResource(R.string.booster_high_cap_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingHighCapPercent = null
                        engine.setMaxAllowedBoostPercent(requestedCap, forceAcceptHighCap = true)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.booster_high_cap_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingHighCapPercent = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_common_cancel))
                }
            }
        )
    }
}

@Composable
private fun BoosterToggleRow(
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
