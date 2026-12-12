package com.danielsapps.suite1337.ui.music.eq

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.media.dsp.EqUserPreset
import com.danielsapps.suite1337.core.media.dsp.RoomReverbPreset
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.player.AudioEffectsState
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.GraphicEqPreset
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.player.ReplayGainMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicEqualizerPanel(
    effectsState: AudioEffectsState,
    fftSpectrumTap: LazyFftSpectrumTap?,
    onSetEqEnabled: (Boolean) -> Unit,
    onApplyPreset: (GraphicEqPreset) -> Unit,
    onResetFlat: () -> Unit,
    onSetBandGain: (Int, Float) -> Unit,
    onSetPreampDb: (Float) -> Unit,
    onSetSoftLimiterEnabled: (Boolean) -> Unit,
    onSetBassBoostPercent: (Int) -> Unit,
    onSetTrebleEnhancePercent: (Int) -> Unit,
    onSetVirtualizerPercent: (Int) -> Unit,
    onSetRoomReverbPreset: (RoomReverbPreset) -> Unit,
    onSetChannelBalancePercent: (Float) -> Unit,
    onSetMonoDownmix: (Boolean) -> Unit,
    onSaveUserPreset: (String) -> Unit,
    onApplyUserPreset: (EqUserPreset) -> Unit,
    onDeleteUserPreset: (String) -> Unit,
    onImportAutoEqCurve: (String) -> Unit,
    onSetReplayGainMode: (ReplayGainMode) -> Unit,
    onSetReplayGainPreventClipping: (Boolean) -> Unit,
    onSetCrossfadeDurationSec: (Int) -> Unit,
    onSetSmoothPauseResumeFade: (Boolean) -> Unit,
    onSetAutoOutputProfilesEnabled: (Boolean) -> Unit,
    onSetPerBluetoothDeviceProfiles: (Boolean) -> Unit,
    onSelectOutputProfileForEditing: (AudioOutputProfileType) -> Unit,
    onSetLevelingMode: (AudioLevelingMode) -> Unit,
    onSetVoiceFocusMode: (VoiceFocusMode) -> Unit,
    onSetVisualizerEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onSetPeqEnabled: (Boolean) -> Unit = {},
    onSetPeqPreampDb: (Float) -> Unit = {},
    onAddPeqBand: (com.danielsapps.suite1337.core.music.dsp.PeqFilterType, Float, Float, Float) -> Unit = { _, _, _, _ -> },
    onUpdatePeqBand: (com.danielsapps.suite1337.core.music.dsp.PeqBand) -> Unit = {},
    onRemovePeqBand: (String) -> Unit = {},
    onClearPeqBands: () -> Unit = {},
    onSetBs2bPreset: (com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset) -> Unit = {},
    onSetBs2bCustomParams: (Int, Float) -> Unit = { _, _ -> },
    onSetBitPerfectUsbDacEnabled: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetNameDraft by remember { mutableStateOf("") }
    var showAutoEqDialog by remember { mutableStateOf(false) }
    var autoEqDraft by remember { mutableStateOf("") }

    val autoEqFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (!content.isNullOrBlank()) {
                autoEqDraft = content
            }
        }
    }

    // Lazily attach zero-permission TeeAudioProcessor FFT tap ONLY while EQ tab is visible and resumed.
    DisposableEffect(fftSpectrumTap, effectsState.visualizerEnabled, lifecycleOwner) {
        val syncTap: () -> Unit = {
            val isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            fftSpectrumTap?.setEnabled(effectsState.visualizerEnabled && isResumed)
        }
        syncTap()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                fftSpectrumTap?.setEnabled(false)
            } else if (event == Lifecycle.Event.ON_RESUME) {
                syncTap()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            fftSpectrumTap?.setEnabled(false)
        }
    }

    val frame by (fftSpectrumTap?.visualizerFrame ?: remember {
        MutableStateFlow(com.danielsapps.suite1337.core.music.dsp.VisualizerFrame())
    }).collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.music_eq_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

        SynthModuleControlsCard()

        // Master EQ Toggle + Reset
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
                            text = stringResource(R.string.music_eq_enable_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.music_eq_enable_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(checked = effectsState.eqEnabled, onCheckedChange = onSetEqEnabled)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onResetFlat,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_eq_preset_reset_flat),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            presetNameDraft = ""
                            showSavePresetDialog = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_eq_save_user_preset),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            autoEqDraft = ""
                            showAutoEqDialog = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_eq_autoeq_import),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }

        // Lazy zero-permission FFT spectrum visualizer card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                            text = stringResource(R.string.music_eq_visualizer_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.music_eq_visualizer_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = effectsState.visualizerEnabled,
                        onCheckedChange = onSetVisualizerEnabled
                    )
                }
                if (effectsState.visualizerEnabled) {
                    val barColor = MaterialTheme.colorScheme.primary
                    val peakColor = MaterialTheme.colorScheme.tertiary
                    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(78.dp)
                    ) {
                        val bars = frame.bars.size.coerceAtLeast(1)
                        val gap = 4f
                        val barW = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(2f)
                        for (i in 0 until bars) {
                            val x = i * (barW + gap)
                            drawRoundRect(
                                color = trackColor,
                                topLeft = Offset(x, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            val frac = frame.bars[i].coerceIn(0.03f, 1f)
                            val h = size.height * frac
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(x, size.height - h),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            val pk = frame.peaks.getOrElse(i) { frac }.coerceIn(frac, 1f)
                            val peakY = (size.height * (1f - pk)).coerceIn(0f, size.height - 3f)
                            drawRect(
                                color = peakColor,
                                topLeft = Offset(x, peakY),
                                size = Size(barW, 3f)
                            )
                        }
                    }
                }
            }
        }

        // 16 Genre Presets + Flat + Headphones
        Text(
            text = stringResource(R.string.music_eq_presets_label),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GraphicEqPreset.entries.filter { it != GraphicEqPreset.CUSTOM }.forEach { preset ->
                FilterChip(
                    selected = effectsState.eqPreset == preset && effectsState.activeUserPresetId == null && effectsState.eqEnabled,
                    onClick = { onApplyPreset(preset) },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Saved User Presets
        Text(
            text = stringResource(R.string.music_eq_user_presets_label),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        if (effectsState.userPresets.isEmpty()) {
            Text(
                text = stringResource(R.string.music_eq_no_user_presets),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                effectsState.userPresets.forEach { preset ->
                    FilterChip(
                        selected = effectsState.activeUserPresetId == preset.id,
                        onClick = { onApplyUserPreset(preset) },
                        label = { Text(preset.name) },
                        trailingIcon = {
                            IconButton(onClick = { onDeleteUserPreset(preset.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.music_eq_delete_preset_cd, preset.name)
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        // Preamp + Soft-Knee Limiter + 10-Band EQ Sliders (-15 dB .. +15 dB)
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.music_eq_preamp_label, effectsState.preampDb),
                style = MaterialTheme.typography.labelLarge
            )
            SuiteSlider(
                value = effectsState.preampDb,
                onValueChange = onSetPreampDb,
                valueRange = PlaybackAudioEffectsController.MIN_BAND_DB..PlaybackAudioEffectsController.MAX_BAND_DB
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.music_eq_soft_limiter_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.music_eq_soft_limiter_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = effectsState.softLimiterEnabled,
                    onCheckedChange = onSetSoftLimiterEnabled
                )
            }
        }

        PlaybackAudioEffectsController.EQ_BAND_LABELS.forEachIndexed { idx, bandLabel ->
            val gain = effectsState.eqBandGainsDb.getOrElse(idx) { 0f }
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.music_eq_band_gain_label, bandLabel, gain),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = gain,
                    onValueChange = { onSetBandGain(idx, it) },
                    valueRange = PlaybackAudioEffectsController.MIN_BAND_DB..PlaybackAudioEffectsController.MAX_BAND_DB
                )
            }
        }

        // Tone & Spatial Card (Bass Boost, Treble Enhancer, Stereo Virtualizer, Room Reverb)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.music_eq_tone_spatial_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.music_eq_bass_boost_label, effectsState.bassBoostPercent),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = effectsState.bassBoostPercent.toFloat(),
                    onValueChange = { onSetBassBoostPercent(it.roundToInt()) },
                    valueRange = 0f..100f
                )
                Text(
                    text = stringResource(R.string.music_eq_treble_enhancer_label, effectsState.trebleEnhancePercent),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = effectsState.trebleEnhancePercent.toFloat(),
                    onValueChange = { onSetTrebleEnhancePercent(it.roundToInt()) },
                    valueRange = 0f..100f
                )
                Text(
                    text = stringResource(R.string.music_eq_virtualizer_label, effectsState.virtualizerPercent),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = effectsState.virtualizerPercent.toFloat(),
                    onValueChange = { onSetVirtualizerPercent(it.roundToInt()) },
                    valueRange = 0f..100f
                )
                Text(
                    text = stringResource(R.string.music_eq_reverb_label),
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RoomReverbPreset.entries.forEach { reverb ->
                        FilterChip(
                            selected = effectsState.roomReverbPreset == reverb,
                            onClick = { onSetRoomReverbPreset(reverb) },
                            label = { Text(stringResource(reverb.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }

        // Channel Balance & Mono Downmix
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.music_eq_channel_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                val balInt = effectsState.channelBalancePercent.roundToInt()
                val balText = when {
                    balInt < 0 -> stringResource(R.string.music_eq_balance_left, abs(balInt))
                    balInt > 0 -> stringResource(R.string.music_eq_balance_right, balInt)
                    else -> stringResource(R.string.music_eq_balance_center)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = balText, style = MaterialTheme.typography.labelMedium)
                    TextButton(
                        onClick = { onSetChannelBalancePercent(0f) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.music_eq_balance_reset_center))
                    }
                }
                SuiteSlider(
                    value = effectsState.channelBalancePercent,
                    onValueChange = onSetChannelBalancePercent,
                    valueRange = -100f..100f
                )
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.music_eq_mono_downmix_label),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(R.string.music_eq_mono_downmix_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = effectsState.monoDownmix,
                        onCheckedChange = onSetMonoDownmix
                    )
                }
            }
        }

        // Per-Output Audio Profiles
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.music_eq_output_profiles_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                val activeLabel = buildString {
                    append(stringResource(effectsState.activeOutputRoute.type.labelRes))
                    effectsState.activeOutputRoute.bluetoothDeviceName?.let { append(" ($it)") }
                }
                Text(
                    text = stringResource(R.string.music_eq_output_active_badge, activeLabel),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.music_eq_output_auto_label),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = stringResource(R.string.music_eq_output_auto_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = effectsState.autoOutputProfilesEnabled,
                        onCheckedChange = onSetAutoOutputProfilesEnabled
                    )
                }
                if (effectsState.autoOutputProfilesEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.music_eq_output_bt_per_device_label),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(R.string.music_eq_output_bt_per_device_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(
                            checked = effectsState.perBluetoothDeviceProfiles,
                            onCheckedChange = onSetPerBluetoothDeviceProfiles
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AudioOutputProfileType.entries.forEach { profileType ->
                            FilterChip(
                                selected = effectsState.activeOutputRoute.type == profileType,
                                onClick = { onSelectOutputProfileForEditing(profileType) },
                                label = { Text(stringResource(profileType.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // ReplayGain Mode + Peak Guard
        Text(
            text = stringResource(R.string.music_eq_replaygain_label),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReplayGainMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.replayGainMode == mode,
                    onClick = { onSetReplayGainMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        if (effectsState.replayGainMode != ReplayGainMode.OFF) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.music_eq_rg_peak_guard_label),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.music_eq_rg_peak_guard_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = effectsState.replayGainPreventClipping,
                    onCheckedChange = onSetReplayGainPreventClipping
                )
            }
            Text(
                text = stringResource(R.string.music_eq_rg_active_offset, effectsState.activeReplayGainOffsetDb),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // Gapless, Crossfade (Off, 1s–12s) & Smooth Pause/Resume Fade
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.music_eq_transitions_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (effectsState.crossfadeDurationSec == 0) {
                        stringResource(R.string.music_eq_crossfade_off)
                    } else {
                        stringResource(R.string.music_eq_crossfade_seconds, effectsState.crossfadeDurationSec)
                    },
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = effectsState.crossfadeDurationSec.toFloat(),
                    onValueChange = { onSetCrossfadeDurationSec(it.roundToInt()) },
                    valueRange = 0f..PlaybackAudioEffectsController.MAX_CROSSFADE_SECONDS.toFloat(),
                    steps = PlaybackAudioEffectsController.MAX_CROSSFADE_SECONDS - 1
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0, 2, 4, 6, 8, 12).forEach { sec ->
                        FilterChip(
                            selected = effectsState.crossfadeDurationSec == sec,
                            onClick = { onSetCrossfadeDurationSec(sec) },
                            label = {
                                Text(
                                    if (sec == 0) {
                                        stringResource(R.string.music_eq_crossfade_chip_off)
                                    } else {
                                        stringResource(R.string.music_eq_crossfade_chip_sec, sec)
                                    }
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.music_eq_smooth_fade_label),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = stringResource(R.string.music_eq_smooth_fade_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = effectsState.smoothPauseResumeFade,
                        onCheckedChange = onSetSmoothPauseResumeFade
                    )
                }
            }
        }

        // Dialogue Leveling & Voice Clarity
        Text(
            text = stringResource(R.string.music_eq_leveling_section),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioLevelingMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.levelingMode == mode,
                    onClick = { onSetLevelingMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VoiceFocusMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.voiceFocusMode == mode,
                    onClick = { onSetVoiceFocusMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        ParametricEqAndAudiophileCards(
            effectsState = effectsState,
            onSetPeqEnabled = onSetPeqEnabled,
            onSetPeqPreampDb = onSetPeqPreampDb,
            onAddPeqBand = onAddPeqBand,
            onUpdatePeqBand = onUpdatePeqBand,
            onRemovePeqBand = onRemovePeqBand,
            onClearPeqBands = onClearPeqBands,
            onSetBs2bPreset = onSetBs2bPreset,
            onSetBs2bCustomParams = onSetBs2bCustomParams,
            onSetBitPerfectUsbDacEnabled = onSetBitPerfectUsbDacEnabled
        )
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(stringResource(R.string.music_eq_save_preset_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = presetNameDraft,
                    onValueChange = { presetNameDraft = it },
                    label = { Text(stringResource(R.string.music_eq_save_preset_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSavePresetDialog = false
                        onSaveUserPreset(presetNameDraft)
                    },
                    enabled = presetNameDraft.isNotBlank()
                ) {
                    Text(stringResource(R.string.player_action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showAutoEqDialog) {
        AlertDialog(
            onDismissRequest = { showAutoEqDialog = false },
            title = { Text(stringResource(R.string.music_eq_autoeq_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.music_eq_autoeq_dialog_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = { autoEqFileLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_eq_autoeq_pick_file),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    OutlinedTextField(
                        value = autoEqDraft,
                        onValueChange = { autoEqDraft = it },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAutoEqDialog = false
                        onImportAutoEqCurve(autoEqDraft)
                    },
                    enabled = autoEqDraft.isNotBlank()
                ) {
                    Text(stringResource(R.string.music_eq_autoeq_apply))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAutoEqDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
