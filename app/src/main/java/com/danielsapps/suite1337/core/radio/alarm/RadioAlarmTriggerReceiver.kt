package com.danielsapps.suite1337.core.radio.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Fires wake-up radio alarms into [RadioAlarmService] (`USAGE_ALARM` + `6s` offline watchdog),
 * honoring `hiddenFeatureIds` and automatically re-arming repeating alarms.
 */
class RadioAlarmTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val alarmId = intent.getStringExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID) ?: return
        val isSnooze = intent.action == RadioAlarmCoordinator.ACTION_TRIGGER_SNOOZE
        val app = context.applicationContext as? VideoEditorApplication ?: return
        val container = app.container
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = container.appSettingsPreferences.awaitLoadedSettings()
                if (!settings.isFeatureVisible(AppFeature.INTERNET_RADIO)) return@launch

                val dao = container.appDatabase.internetRadioDao()
                val alarm = dao.getAlarmById(alarmId) ?: return@launch
                if (!isSnooze && !alarm.isEnabled) return@launch

                val now = System.currentTimeMillis()
                dao.markAlarmTriggered(alarmId, now)
                RadioAlarmService.startAlarm(context.applicationContext, alarmId)

                if (!isSnooze) {
                    if (alarm.repeatDaysMask == 0) {
                        dao.setAlarmEnabled(alarmId, false)
                    } else {
                        val nextMs = RadioAlarmCoordinator.computeNextAlarmTriggerMs(alarm, now + 2_000L)
                        if (nextMs != null) {
                            container.radioAlarmCoordinator.armAlarm(alarmId, nextMs)
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
