package com.danielsapps.suite1337.ui.radio

import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.radio.alarm.AlarmPlaybackMode
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmService
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen wake-up radio alarm lockscreen UI (`setShowWhenLocked(true)`, `setTurnScreenOn(true)`).
 * Scales safely up to 200% font size with large Snooze and Dismiss controls.
 */
class RadioAlarmLockscreenActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        runCatching { km?.requestDismissKeyguard(this, null) }

        val fallbackAlarmId = intent.getStringExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID).orEmpty()
        setContent {
            _1337VideoEditorTheme {
                val alarmState by RadioAlarmService.activeAlarmState.collectAsState()
                val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                var clockText by remember { mutableStateOf(timeFmt.format(Date())) }
                LaunchedEffect(Unit) {
                    while (true) {
                        clockText = timeFmt.format(Date())
                        delay(1_000L)
                    }
                }
                val effectiveAlarmId = alarmState.alarmId.ifBlank { fallbackAlarmId }
                val modeText = when (alarmState.mode) {
                    AlarmPlaybackMode.LIVE_RADIO_ACTIVE -> stringResource(R.string.radio_alarm_lock_live)
                    AlarmPlaybackMode.FALLBACK_TONE_ACTIVE -> stringResource(R.string.radio_alarm_lock_fallback)
                    else -> stringResource(R.string.radio_alarm_lock_connecting)
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Alarm,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(64.dp)
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = clockText,
                            style = MaterialTheme.typography.displayLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = alarmState.label.ifBlank { stringResource(R.string.radio_alarm_default_label) },
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (alarmState.stationName.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = alarmState.stationName,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        StatusBadgeChip(text = modeText, maxLines = 2)
                        Spacer(Modifier.height(36.dp))
                        OutlinedButton(
                            onClick = {
                                RadioAlarmService.sendAction(
                                    applicationContext,
                                    RadioAlarmService.ACTION_SNOOZE,
                                    effectiveAlarmId
                                )
                                finish()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                        ) {
                            Icon(Icons.Rounded.Snooze, contentDescription = null)
                            Text(
                                text = stringResource(R.string.radio_alarm_btn_snooze, alarmState.snoozeMinutes),
                                modifier = Modifier.padding(start = 8.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = {
                                RadioAlarmService.sendAction(
                                    applicationContext,
                                    RadioAlarmService.ACTION_DISMISS,
                                    effectiveAlarmId
                                )
                                finish()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null)
                            Text(
                                text = stringResource(R.string.radio_alarm_btn_dismiss),
                                modifier = Modifier.padding(start = 8.dp),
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
