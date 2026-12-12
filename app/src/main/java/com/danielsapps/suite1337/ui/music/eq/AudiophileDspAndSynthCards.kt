package com.danielsapps.suite1337.ui.music.eq

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset
import com.danielsapps.suite1337.core.music.dsp.ParametricEqMath
import com.danielsapps.suite1337.core.music.dsp.PeqBand
import com.danielsapps.suite1337.core.music.dsp.PeqFilterType
import com.danielsapps.suite1337.core.music.synth.SynthPlaybackSessionController
import com.danielsapps.suite1337.core.player.AudioEffectsState
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Audiophile DSP cards rendered inside [MusicEqualizerPanel]:
 * - Live **libopenmpt / TinySoundFont / libgme** sub-song & per-channel mute sheet
 * - **Unlimited-Band Parametric Equalizer (PEQ)** with exact `Hz`, `dB`, `Q`, and filter types
 * - **Bauer (`bs2b`) Stereo-to-Binaural Headphone Crossfeed**
 * - **Android 14+ Bit-Perfect USB DAC Mode**
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SynthModuleControlsCard() {
    val activeModule by SynthPlaybackSessionController.activeModule.collectAsStateWithLifecycle()
    val module = activeModule ?: return

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = module.title.ifBlank { module.engineName },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = module.engineName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            module.soundFontName?.takeIf { it.isNotBlank() }?.let { sfName ->
                Text(
                    text = stringResource(R.string.synth_active_soundfont, sfName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }

            if (module.subSongNames.size > 1) {
                Text(
                    text = stringResource(R.string.synth_subsong_label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    module.subSongNames.forEachIndexed { idx, name ->
                        FilterChip(
                            selected = module.activeSubSongIndex == idx,
                            onClick = { SynthPlaybackSessionController.selectSubSong(idx) },
                            label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (module.channels.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.synth_channels_mute_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (module.channels.any { it.muted }) {
                        TextButton(
                            onClick = { SynthPlaybackSessionController.resetAllChannelMutes() },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.synth_unmute_all))
                        }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    module.channels.forEach { ch ->
                        FilterChip(
                            selected = !ch.muted,
                            onClick = { SynthPlaybackSessionController.setChannelMuted(ch.index, !ch.muted) },
                            label = { Text(ch.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ParametricEqAndAudiophileCards(
    effectsState: AudioEffectsState,
    onSetPeqEnabled: (Boolean) -> Unit,
    onSetPeqPreampDb: (Float) -> Unit,
    onAddPeqBand: (PeqFilterType, Float, Float, Float) -> Unit,
    onUpdatePeqBand: (PeqBand) -> Unit,
    onRemovePeqBand: (String) -> Unit,
    onClearPeqBands: () -> Unit,
    onSetBs2bPreset: (Bs2bCrossfeedPreset) -> Unit,
    onSetBs2bCustomParams: (Int, Float) -> Unit,
    onSetBitPerfectUsbDacEnabled: (Boolean) -> Unit
) {
    // 1. Unlimited-Band Parametric Equalizer (PEQ)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dsp_peq_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.dsp_peq_subtitle, effectsState.peqBands.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(checked = effectsState.peqEnabled, onCheckedChange = onSetPeqEnabled)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.dsp_peq_preamp_label), style = MaterialTheme.typography.labelMedium)
                Text(
                    String.format(Locale.US, "%+.1f dB", effectsState.peqPreampDb),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            SuiteSlider(
                value = effectsState.peqPreampDb,
                onValueChange = onSetPeqPreampDb,
                valueRange = ParametricEqMath.MIN_GAIN_DB..ParametricEqMath.MAX_GAIN_DB
            )

            effectsState.peqBands.forEachIndexed { idx, band ->
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                PeqBandEditorRow(
                    index = idx,
                    band = band,
                    onUpdate = onUpdatePeqBand,
                    onRemove = { onRemovePeqBand(band.id) }
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onAddPeqBand(PeqFilterType.PEAKING, 1000f, 0f, 1.0f) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(stringResource(R.string.dsp_peq_add_band), modifier = Modifier.padding(start = 6.dp))
                }
                if (effectsState.peqBands.isNotEmpty()) {
                    TextButton(
                        onClick = onClearPeqBands,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.dsp_peq_clear_bands))
                    }
                }
            }
        }
    }

    // 2. Bauer (bs2b) Stereo-to-Binaural Headphone Crossfeed
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.dsp_bs2b_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.dsp_bs2b_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Bs2bCrossfeedPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = effectsState.bs2bPreset == preset,
                        onClick = { onSetBs2bPreset(preset) },
                        label = {
                            Text(
                                when (preset) {
                                    Bs2bCrossfeedPreset.OFF -> stringResource(R.string.dsp_bs2b_off)
                                    Bs2bCrossfeedPreset.DEFAULT_700HZ_4_5DB -> stringResource(R.string.dsp_bs2b_default)
                                    Bs2bCrossfeedPreset.CMOY_700HZ_6_0DB -> stringResource(R.string.dsp_bs2b_cmoy)
                                    Bs2bCrossfeedPreset.JMEIER_650HZ_9_5DB -> stringResource(R.string.dsp_bs2b_jmeier)
                                    Bs2bCrossfeedPreset.CUSTOM -> stringResource(R.string.dsp_bs2b_custom)
                                }
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            if (effectsState.bs2bPreset == Bs2bCrossfeedPreset.CUSTOM) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.dsp_bs2b_cutoff_label), style = MaterialTheme.typography.labelMedium)
                    Text("${effectsState.bs2bCutoffHz} Hz", style = MaterialTheme.typography.labelMedium)
                }
                SuiteSlider(
                    value = effectsState.bs2bCutoffHz.toFloat(),
                    onValueChange = { onSetBs2bCustomParams(it.roundToInt(), effectsState.bs2bFeedDb) },
                    valueRange = 300f..2000f
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.dsp_bs2b_feed_label), style = MaterialTheme.typography.labelMedium)
                    Text(String.format(Locale.US, "%.1f dB", effectsState.bs2bFeedDb), style = MaterialTheme.typography.labelMedium)
                }
                SuiteSlider(
                    value = effectsState.bs2bFeedDb,
                    onValueChange = { onSetBs2bCustomParams(effectsState.bs2bCutoffHz, it) },
                    valueRange = 1f..15f
                )
            }
        }
    }

    // 3. Android 14+ Bit-Perfect USB DAC Mode
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Usb,
                contentDescription = null,
                tint = if (effectsState.usbDacStatus.bitPerfectActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.dsp_usb_dac_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                val statusText = when {
                    !effectsState.usbDacStatus.supportedByOs -> stringResource(R.string.dsp_usb_dac_os_unsupported)
                    effectsState.usbDacStatus.bitPerfectActive -> stringResource(
                        R.string.dsp_usb_dac_active,
                        effectsState.usbDacStatus.usbDacName ?: "USB DAC"
                    )
                    effectsState.usbDacStatus.usbDacConnected && !effectsState.usbDacStatus.bitPerfectSupported ->
                        stringResource(R.string.dsp_usb_dac_hw_unsupported)
                    effectsState.usbDacStatus.usbDacConnected ->
                        stringResource(R.string.dsp_usb_dac_ready, effectsState.usbDacStatus.usbDacName ?: "USB DAC")
                    else -> stringResource(R.string.dsp_usb_dac_disconnected)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SuiteSwitch(
                checked = effectsState.bitPerfectUsbDacEnabled,
                onCheckedChange = onSetBitPerfectUsbDacEnabled
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeqBandEditorRow(
    index: Int,
    band: PeqBand,
    onUpdate: (PeqBand) -> Unit,
    onRemove: () -> Unit
) {
    var freqText by remember(band.id, band.frequencyHz) {
        mutableStateOf(String.format(Locale.US, "%.0f", band.frequencyHz))
    }
    var qText by remember(band.id, band.q) {
        mutableStateOf(String.format(Locale.US, "%.2f", band.q))
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "#${index + 1}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            SuiteSwitch(
                checked = band.enabled,
                onCheckedChange = { onUpdate(band.copy(enabled = it)) }
            )
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.dsp_peq_remove_band)
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PeqFilterType.entries.forEach { t ->
                FilterChip(
                    selected = band.filterType == t,
                    onClick = { onUpdate(band.copy(filterType = t)) },
                    label = {
                        Text(
                            when (t) {
                                PeqFilterType.LOW_SHELF -> stringResource(R.string.dsp_peq_type_low_shelf)
                                PeqFilterType.PEAKING -> stringResource(R.string.dsp_peq_type_peaking)
                                PeqFilterType.HIGH_SHELF -> stringResource(R.string.dsp_peq_type_high_shelf)
                            }
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = freqText,
                onValueChange = { raw ->
                    freqText = raw
                    raw.toFloatOrNull()?.let { f ->
                        if (f in ParametricEqMath.MIN_FREQ_HZ..ParametricEqMath.MAX_FREQ_HZ) {
                            onUpdate(band.copy(frequencyHz = f))
                        }
                    }
                },
                label = { Text(stringResource(R.string.dsp_peq_freq_label)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = qText,
                onValueChange = { raw ->
                    qText = raw
                    raw.toFloatOrNull()?.let { q ->
                        if (q in ParametricEqMath.MIN_Q..ParametricEqMath.MAX_Q) {
                            onUpdate(band.copy(q = q))
                        }
                    }
                },
                label = { Text(stringResource(R.string.dsp_peq_q_label)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.dsp_peq_gain_label), style = MaterialTheme.typography.labelSmall)
            Text(String.format(Locale.US, "%+.1f dB", band.gainDb), style = MaterialTheme.typography.labelSmall)
        }
        SuiteSlider(
            value = band.gainDb,
            onValueChange = { onUpdate(band.copy(gainDb = it)) },
            valueRange = ParametricEqMath.MIN_GAIN_DB..ParametricEqMath.MAX_GAIN_DB
        )
    }
}
