package com.danielsapps.suite1337.ui.radio

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.GraphicEqPreset
import com.danielsapps.suite1337.core.media.dsp.EqUserPreset
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID

@Composable
internal fun AddCustomStationDialog(
    onSave: (name: String, url: String, folder: String, faviconUrl: String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var favicon by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.radio_custom_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.radio_custom_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.radio_custom_url_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text(stringResource(R.string.radio_custom_folder_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = favicon,
                    onValueChange = { favicon = it },
                    label = { Text(stringResource(R.string.radio_custom_favicon_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(name, url, folder, favicon)
                    onDismiss()
                },
                enabled = url.isNotBlank()
            ) { Text(stringResource(R.string.radio_common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_common_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditStationDialog(
    station: RadioStationEntity,
    userEqPresets: List<EqUserPreset>,
    onSave: (name: String, folder: String, eqPresetId: String?) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(station) { mutableStateOf(station.name) }
    var folder by remember(station) { mutableStateOf(station.folderName) }
    var eqPresetId by remember(station) { mutableStateOf(station.eqPresetId.orEmpty()) }
    var eqExpanded by remember { mutableStateOf(false) }

    val eqOptions = remember(userEqPresets) {
        buildList {
            add("" to R.string.radio_eq_preset_none)
            GraphicEqPreset.entries.filter { it != GraphicEqPreset.CUSTOM }.forEach { preset ->
                add(preset.name to preset.labelRes)
            }
        }
    }
    val selectedEqLabel = userEqPresets.firstOrNull { it.id == eqPresetId }?.name
        ?: eqOptions.firstOrNull { it.first == eqPresetId }?.let { stringResource(it.second) }
        ?: stringResource(R.string.radio_eq_preset_none)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.radio_edit_station_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.radio_custom_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text(stringResource(R.string.radio_folder_custom_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ExposedDropdownMenuBox(
                    expanded = eqExpanded,
                    onExpandedChange = { eqExpanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedEqLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.radio_eq_preset_label)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(eqExpanded) },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = eqExpanded,
                        onDismissRequest = { eqExpanded = false }
                    ) {
                        eqOptions.forEach { (id, labelRes) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(labelRes)) },
                                onClick = { eqPresetId = id; eqExpanded = false }
                            )
                        }
                        userEqPresets.forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.name) },
                                onClick = { eqPresetId = preset.id; eqExpanded = false }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, folder, eqPresetId.ifBlank { null }); onDismiss() }) {
                Text(stringResource(R.string.radio_common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_common_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun StartDvrSheet(
    station: RadioStationEntity,
    onStart: (containerExt: String, durationMinutes: Int, autoSplit: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    val containers = listOf("mp3", "aac", "ogg", "opus", "m4a", "mkv", "ts")
    var selectedContainer by remember { mutableStateOf(if (station.isHls) "ts" else "mp3") }
    var durationText by remember { mutableStateOf("0") }
    var autoSplit by remember { mutableStateOf(!station.isHls) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(stringResource(R.string.radio_dvr_sheet_title), style = MaterialTheme.typography.titleMedium)
            Text(station.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.radio_dvr_container_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                containers.forEach { ext ->
                    FilterChip(
                        selected = selectedContainer == ext,
                        onClick = { selectedContainer = ext },
                        label = { Text(ext.uppercase()) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            OutlinedTextField(
                value = durationText,
                onValueChange = { raw -> durationText = raw.filter { it.isDigit() }.take(4) },
                label = { Text(stringResource(R.string.radio_dvr_duration_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.radio_dvr_autosplit_label), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(R.string.radio_dvr_autosplit_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(checked = autoSplit, onCheckedChange = { autoSplit = it })
            }
            Text(
                stringResource(R.string.radio_dvr_mute_speaker_label),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                stringResource(R.string.radio_dvr_export_folder_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Button(
                onClick = {
                    onStart(selectedContainer, durationText.toIntOrNull() ?: 0, autoSplit)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.radio_dvr_start_btn))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun RadioAlarmEditorDialog(
    stations: List<RadioStationEntity>,
    onSave: (RadioAlarmEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var label by remember { mutableStateOf("") }
    var selectedStation by remember { mutableStateOf(stations.firstOrNull()) }
    var hour by remember { mutableIntStateOf(7) }
    var minute by remember { mutableIntStateOf(0) }
    var daysMask by remember { mutableIntStateOf(RadioAlarmEntity.ALL_DAYS_MASK) }
    var fadeSec by remember { mutableIntStateOf(30) }
    var snoozeMin by remember { mutableIntStateOf(9) }
    var vibrate by remember { mutableStateOf(true) }
    var fallbackUri by remember { mutableStateOf("") }
    var fallbackName by remember { mutableStateOf("") }
    var stationMenuOpen by remember { mutableStateOf(false) }

    val fallbackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            fallbackUri = uri.toString()
            fallbackName = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.radio_alarm_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.radio_schedule_label_field)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (stations.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = stationMenuOpen,
                        onExpandedChange = { stationMenuOpen = it }
                    ) {
                        OutlinedTextField(
                            value = selectedStation?.name.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(stationMenuOpen) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = stationMenuOpen, onDismissRequest = { stationMenuOpen = false }) {
                            stations.forEach { st ->
                                DropdownMenuItem(
                                    text = { Text(st.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = { selectedStation = st; stationMenuOpen = false }
                                )
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        TimePickerDialog(context, { _, h, m -> hour = h; minute = m }, hour, minute, true).show()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_schedule_time_label, hour, minute))
                }
                DayOfWeekSelectorRow(mask = daysMask, onMaskChange = { daysMask = it })
                Text(
                    stringResource(R.string.radio_alarm_fade_label) + ": " +
                        if (fadeSec <= 0) stringResource(R.string.radio_alarm_fade_off)
                        else stringResource(R.string.radio_alarm_fade_sec, fadeSec),
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 15, 30, 60).forEach { sec ->
                        FilterChip(
                            selected = fadeSec == sec,
                            onClick = { fadeSec = sec },
                            label = { Text(if (sec == 0) stringResource(R.string.radio_alarm_fade_off) else "${sec}s") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(stringResource(R.string.radio_alarm_snooze_label) + ": " + stringResource(R.string.radio_alarm_snooze_min, snoozeMin), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 9, 10, 15).forEach { m ->
                        FilterChip(
                            selected = snoozeMin == m,
                            onClick = { snoozeMin = m },
                            label = { Text("${m}m") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(stringResource(R.string.radio_alarm_fallback_label), style = MaterialTheme.typography.labelMedium)
                Text(
                    fallbackName.ifBlank { stringResource(R.string.radio_alarm_fallback_bundled) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { fallbackPicker.launch(arrayOf("audio/*")) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_alarm_pick_fallback_btn))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.radio_alarm_vibrate_label))
                    SuiteSwitch(checked = vibrate, onCheckedChange = { vibrate = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val st = selectedStation
                    onSave(
                        RadioAlarmEntity(
                            alarmId = "alarm:${UUID.randomUUID()}",
                            label = label.trim().ifBlank { st?.name.orEmpty() },
                            hourOfDay = hour,
                            minute = minute,
                            repeatDaysMask = daysMask,
                            isEnabled = true,
                            stationId = st?.stationId.orEmpty(),
                            stationName = st?.name.orEmpty(),
                            streamUrl = st?.effectiveStreamUrl.orEmpty(),
                            fallbackAudioUri = fallbackUri,
                            fallbackDisplayName = fallbackName,
                            progressiveFadeInSec = fadeSec,
                            snoozeMinutes = snoozeMin,
                            vibrateEnabled = vibrate,
                            createdAtMs = System.currentTimeMillis()
                        )
                    )
                    onDismiss()
                }
            ) { Text(stringResource(R.string.radio_common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_common_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun RadioScheduleEditorDialog(
    stations: List<RadioStationEntity>,
    onSave: (RadioScheduleEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var label by remember { mutableStateOf("") }
    var selectedStation by remember { mutableStateOf(stations.firstOrNull()) }
    var mode by remember { mutableStateOf(RadioScheduleEntity.MODE_RECORD) }
    var recurrence by remember { mutableStateOf(RadioScheduleEntity.RECURRENCE_WEEKDAYS) }
    var hour by remember { mutableIntStateOf(8) }
    var minute by remember { mutableIntStateOf(0) }
    var daysMask by remember { mutableIntStateOf(RadioAlarmEntity.DAY_MON or RadioAlarmEntity.DAY_TUE or RadioAlarmEntity.DAY_WED or RadioAlarmEntity.DAY_THU or RadioAlarmEntity.DAY_FRI) }
    var specificEpochMs by remember { mutableLongStateOf(System.currentTimeMillis() + 3_600_000L) }
    var durationText by remember { mutableStateOf("60") }
    var volumePercent by remember { mutableIntStateOf(70) }
    var autoSplit by remember { mutableStateOf(true) }
    var stationMenuOpen by remember { mutableStateOf(false) }

    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.radio_schedule_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text(stringResource(R.string.radio_schedule_label_field)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (stations.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = stationMenuOpen,
                        onExpandedChange = { stationMenuOpen = it }
                    ) {
                        OutlinedTextField(
                            value = selectedStation?.name.orEmpty(),
                            onValueChange = {},
                            readOnly = true,
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(stationMenuOpen) },
                            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = stationMenuOpen, onDismissRequest = { stationMenuOpen = false }) {
                            stations.forEach { st ->
                                DropdownMenuItem(
                                    text = { Text(st.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    onClick = { selectedStation = st; stationMenuOpen = false }
                                )
                            }
                        }
                    }
                }
                Text(stringResource(R.string.radio_schedule_mode_label), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        RadioScheduleEntity.MODE_RECORD to R.string.radio_schedule_mode_record,
                        RadioScheduleEntity.MODE_PLAY to R.string.radio_schedule_mode_play,
                        RadioScheduleEntity.MODE_RECORD_AND_PLAY to R.string.radio_schedule_mode_both
                    ).forEach { (k, res) ->
                        FilterChip(
                            selected = mode == k,
                            onClick = { mode = k },
                            label = { Text(stringResource(res)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(stringResource(R.string.radio_schedule_recurrence_label), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = recurrence == RadioScheduleEntity.RECURRENCE_WEEKDAYS,
                        onClick = { recurrence = RadioScheduleEntity.RECURRENCE_WEEKDAYS },
                        label = { Text(stringResource(R.string.radio_schedule_weekdays)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = recurrence == RadioScheduleEntity.RECURRENCE_ONCE_DATE,
                        onClick = { recurrence = RadioScheduleEntity.RECURRENCE_ONCE_DATE },
                        label = { Text(stringResource(R.string.radio_schedule_once_date)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                if (recurrence == RadioScheduleEntity.RECURRENCE_WEEKDAYS) {
                    OutlinedButton(
                        onClick = {
                            TimePickerDialog(context, { _, h, m -> hour = h; minute = m }, hour, minute, true).show()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.radio_schedule_time_label, hour, minute)) }
                    DayOfWeekSelectorRow(mask = daysMask, onMaskChange = { daysMask = it })
                } else {
                    OutlinedButton(
                        onClick = {
                            val cal = Calendar.getInstance().apply { timeInMillis = specificEpochMs }
                            DatePickerDialog(
                                context,
                                { _, y, m, d ->
                                    TimePickerDialog(context, { _, h, min ->
                                        cal.set(y, m, d, h, min, 0)
                                        specificEpochMs = cal.timeInMillis
                                        hour = h; minute = min
                                    }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                                },
                                cal.get(Calendar.YEAR),
                                cal.get(Calendar.MONTH),
                                cal.get(Calendar.DAY_OF_MONTH)
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.radio_schedule_date_label, dateFmt.format(Date(specificEpochMs)))) }
                }
                OutlinedTextField(
                    value = durationText,
                    onValueChange = { durationText = it.filter { c -> c.isDigit() }.take(4) },
                    label = { Text(stringResource(R.string.radio_schedule_duration_field)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (mode != RadioScheduleEntity.MODE_RECORD) {
                    Text(stringResource(R.string.radio_schedule_volume_field, volumePercent), style = MaterialTheme.typography.labelMedium)
                    SuiteSlider(
                        value = volumePercent.toFloat(),
                        onValueChange = { volumePercent = it.toInt() },
                        valueRange = 0f..100f
                    )
                }
                if (mode != RadioScheduleEntity.MODE_PLAY) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.radio_dvr_autosplit_label), modifier = Modifier.weight(1f))
                        SuiteSwitch(checked = autoSplit, onCheckedChange = { autoSplit = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val st = selectedStation
                    onSave(
                        RadioScheduleEntity(
                            scheduleId = "sched:${UUID.randomUUID()}",
                            label = label.trim().ifBlank { st?.name.orEmpty() },
                            scheduleMode = mode,
                            stationId = st?.stationId.orEmpty(),
                            stationName = st?.name.orEmpty(),
                            streamUrl = st?.effectiveStreamUrl.orEmpty(),
                            recurrenceKind = recurrence,
                            specificEpochMs = specificEpochMs,
                            hourOfDay = hour,
                            minute = minute,
                            repeatDaysMask = daysMask,
                            durationMinutes = durationText.toIntOrNull()?.coerceAtLeast(1) ?: 60,
                            targetVolumePercent = volumePercent,
                            autoSplitOnIcyChange = autoSplit,
                            isEnabled = true,
                            createdAtMs = System.currentTimeMillis()
                        )
                    )
                    onDismiss()
                },
                enabled = selectedStation != null
            ) { Text(stringResource(R.string.radio_common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_common_cancel)) }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RadioQuickSettingsDialog(
    hideLogos: Boolean,
    pauseBehavior: RadioHeadsetPauseBehavior,
    onHideLogosChange: (Boolean) -> Unit,
    onPauseBehaviorChange: (RadioHeadsetPauseBehavior) -> Unit,
    onResetMeter: () -> Unit,
    onDismiss: () -> Unit
) {
    var pauseExpanded by remember { mutableStateOf(false) }
    val behaviorLabel = if (pauseBehavior == RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA) {
        stringResource(R.string.settings_radio_pause_stop_stream)
    } else stringResource(R.string.settings_radio_pause_timeshift)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.radio_action_settings_cd)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.radio_quick_hide_logos), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.radio_quick_hide_logos_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(checked = hideLogos, onCheckedChange = onHideLogosChange)
                }
                ExposedDropdownMenuBox(
                    expanded = pauseExpanded,
                    onExpandedChange = { pauseExpanded = it }
                ) {
                    OutlinedTextField(
                        value = behaviorLabel,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.radio_quick_headset_pause)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(pauseExpanded) },
                        modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = pauseExpanded, onDismissRequest = { pauseExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings_radio_pause_stop_stream)) },
                            onClick = { onPauseBehaviorChange(RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA); pauseExpanded = false }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings_radio_pause_timeshift)) },
                            onClick = { onPauseBehaviorChange(RadioHeadsetPauseBehavior.TIMESHIFT_BUFFER_PAUSE); pauseExpanded = false }
                        )
                    }
                }
                OutlinedButton(
                    onClick = onResetMeter,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_meter_reset_btn))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.radio_common_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayOfWeekSelectorRow(mask: Int, onMaskChange: (Int) -> Unit) {
    val days = listOf(
        RadioAlarmEntity.DAY_SUN to R.string.radio_day_sun,
        RadioAlarmEntity.DAY_MON to R.string.radio_day_mon,
        RadioAlarmEntity.DAY_TUE to R.string.radio_day_tue,
        RadioAlarmEntity.DAY_WED to R.string.radio_day_wed,
        RadioAlarmEntity.DAY_THU to R.string.radio_day_thu,
        RadioAlarmEntity.DAY_FRI to R.string.radio_day_fri,
        RadioAlarmEntity.DAY_SAT to R.string.radio_day_sat
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        days.forEach { (bit, labelRes) ->
            val selected = (mask and bit) != 0
            FilterChip(
                selected = selected,
                onClick = { onMaskChange(if (selected) mask and bit.inv() else mask or bit) },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}
