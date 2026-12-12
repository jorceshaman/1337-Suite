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
 * Re-registers enabled wake-up radio alarms and scheduled DVR timers after device reboot,
 * package update (`MY_PACKAGE_REPLACED`), or wall-clock/timezone changes.
 */
class RadioBootAndUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in ALLOWED_ACTIONS) return
        val app = context.applicationContext as? VideoEditorApplication ?: return
        val container = app.container
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = container.appSettingsPreferences.awaitLoadedSettings()
                if (!settings.isFeatureVisible(AppFeature.INTERNET_RADIO)) {
                    container.radioAlarmCoordinator.cancelAllAlarms()
                    container.radioScheduleCoordinator.cancelAllScheduled()
                    return@launch
                }
                container.radioAlarmCoordinator.rescheduleAllEnabled()
                container.radioScheduleCoordinator.rescheduleAllEnabled()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val ALLOWED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        )
    }
}
