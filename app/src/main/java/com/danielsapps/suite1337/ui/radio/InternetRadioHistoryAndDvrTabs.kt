package com.danielsapps.suite1337.ui.radio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun HistoryTabContent(
    state: InternetRadioUiState,
    onCopy: (String) -> Unit,
    onSearch: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onClearAll: () -> Unit
) {
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.songHistory.isNotEmpty()) {
            item(key = "header") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(pluralStringResource(R.plurals.radio_history_tracks_count, state.songHistory.size, state.songHistory.size), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = onClearAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.radio_history_clear_btn))
                    }
                }
            }
        }
        if (state.songHistory.isEmpty()) {
            item(key = "empty") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.radio_history_empty_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.radio_history_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(state.songHistory, key = { it.id }) { entry ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.rawStreamTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${entry.stationName} • ${dateFmt.format(Date(entry.loggedAtMs))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { onCopy(entry.rawStreamTitle) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.radio_action_copy_title))
                            }
                            TextButton(onClick = { onSearch(entry.title.ifBlank { entry.rawStreamTitle }) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.radio_action_search_title))
                            }
                            IconButton(onClick = { onDelete(entry.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DvrAndAlarmsTabContent(
    state: InternetRadioUiState,
    onStopDvr: (String) -> Unit,
    onChasePlay: (jobId: String, stationName: String) -> Unit,
    onOpenQueue: () -> Unit,
    onAddSchedule: () -> Unit,
    onToggleSchedule: (String, Boolean) -> Unit,
    onDeleteSchedule: (String) -> Unit,
    onAddAlarm: () -> Unit,
    onToggleAlarm: (String, Boolean) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onGrantExactAlarm: () -> Unit
) {
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "dvr_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_dvr_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = onOpenQueue, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.radio_action_open_queue))
                }
            }
        }
        if (state.activeDvrSessions.isEmpty()) {
            item(key = "dvr_empty") { Text(stringResource(R.string.radio_dvr_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.activeDvrSessions, key = { it.jobId }) { dvr ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.radio_dvr_active_banner, dvr.stationName, ServiceQuotaMonitor.formatBytes(dvr.capturedBytes)),
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (dvr.currentTrackTitle.isNotBlank()) {
                            Text(dvr.currentTrackTitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (dvr.trackSplits > 0) {
                            Text(pluralStringResource(R.plurals.radio_dvr_splits_count, dvr.trackSplits, dvr.trackSplits), style = MaterialTheme.typography.labelSmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!dvr.stagingFilePath.isNullOrBlank()) {
                                OutlinedButton(onClick = { onChasePlay(dvr.jobId, dvr.stationName) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Text(stringResource(R.string.radio_action_chase_play))
                                }
                            }
                            Button(onClick = { onStopDvr(dvr.jobId) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Stop, contentDescription = null)
                                Text(stringResource(R.string.radio_action_stop))
                            }
                        }
                    }
                }
            }
        }
        item(key = "sched_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_schedules_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onAddSchedule, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(stringResource(R.string.radio_schedule_add_btn))
                }
            }
        }
        if (state.schedules.isEmpty()) {
            item(key = "sched_empty") { Text(stringResource(R.string.radio_schedule_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.schedules, key = { it.scheduleId }) { sched ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sched.label.ifBlank { sched.stationName }, style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (sched.recurrenceKind == RadioScheduleEntity.RECURRENCE_ONCE_DATE) {
                                    stringResource(R.string.radio_schedule_summary_once, dateFmt.format(Date(sched.specificEpochMs)), sched.durationMinutes)
                                } else {
                                    stringResource(R.string.radio_schedule_summary_repeat, formatDaysMask(sched.repeatDaysMask), sched.hourOfDay, sched.minute, sched.durationMinutes)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(checked = sched.isEnabled, onCheckedChange = { onToggleSchedule(sched.scheduleId, it) })
                        IconButton(onClick = { onDeleteSchedule(sched.scheduleId) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                        }
                    }
                }
            }
        }
        item(key = "alarm_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_alarms_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onAddAlarm, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Alarm, contentDescription = null)
                    Text(stringResource(R.string.radio_alarm_add_btn))
                }
            }
        }
        if (!state.canScheduleExactAlarms) {
            item(key = "exact_perm") {
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.radio_alarm_exact_perm_banner), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = onGrantExactAlarm, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.radio_alarm_exact_perm_btn))
                        }
                    }
                }
            }
        }
        if (state.alarms.isEmpty()) {
            item(key = "alarm_empty") { Text(stringResource(R.string.radio_alarm_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.alarms, key = { it.alarmId }) { alarm ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(String.format("%02d:%02d — %s", alarm.hourOfDay, alarm.minute, alarm.label.ifBlank { alarm.stationName }), style = MaterialTheme.typography.titleSmall)
                            Text(formatDaysMask(alarm.repeatDaysMask), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SuiteSwitch(checked = alarm.isEnabled, onCheckedChange = { onToggleAlarm(alarm.alarmId, it) })
                        IconButton(onClick = { onDeleteAlarm(alarm.alarmId) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatDaysMask(mask: Int): String = when (mask) {
    0 -> stringResource(R.string.radio_day_once)
    RadioAlarmEntity.ALL_DAYS_MASK -> stringResource(R.string.radio_day_daily)
    else -> buildList {
        if ((mask and RadioAlarmEntity.DAY_SUN) != 0) add(stringResource(R.string.radio_day_sun))
        if ((mask and RadioAlarmEntity.DAY_MON) != 0) add(stringResource(R.string.radio_day_mon))
        if ((mask and RadioAlarmEntity.DAY_TUE) != 0) add(stringResource(R.string.radio_day_tue))
        if ((mask and RadioAlarmEntity.DAY_WED) != 0) add(stringResource(R.string.radio_day_wed))
        if ((mask and RadioAlarmEntity.DAY_THU) != 0) add(stringResource(R.string.radio_day_thu))
        if ((mask and RadioAlarmEntity.DAY_FRI) != 0) add(stringResource(R.string.radio_day_fri))
        if ((mask and RadioAlarmEntity.DAY_SAT) != 0) add(stringResource(R.string.radio_day_sat))
    }.joinToString(" ")
}
