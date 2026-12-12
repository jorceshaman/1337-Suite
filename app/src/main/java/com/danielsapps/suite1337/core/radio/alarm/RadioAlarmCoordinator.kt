package com.danielsapps.suite1337.core.radio.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator
import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Coordinates fail-safe wake-up Internet Radio alarms using `AlarmManager.setAlarmClock(...)`
 * when exact alarm permission is granted (checking `canScheduleExactAlarms()` on demand), with
 * clean fallback to `setAndAllowWhileIdle(...)` and full reboot/update re-registration.
 */
class RadioAlarmCoordinator(
    context: Context,
    private val radioDao: InternetRadioDao
) {
    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager?
        get() = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    fun canScheduleExactAlarms(): Boolean =
        runCatching { alarmManager?.canScheduleExactAlarms() == true }.getOrDefault(false)

    fun buildRequestExactAlarmIntent(): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:${appContext.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    suspend fun upsertAndArm(alarm: RadioAlarmEntity): RadioAlarmEntity {
        radioDao.upsertAlarm(alarm)
        if (alarm.isEnabled) {
            val nextMs = computeNextAlarmTriggerMs(alarm, System.currentTimeMillis())
            if (nextMs != null) armAlarm(alarm.alarmId, nextMs)
        } else {
            cancelAlarm(alarm.alarmId)
        }
        return alarm
    }

    suspend fun setEnabled(alarmId: String, enabled: Boolean) {
        val existing = radioDao.getAlarmById(alarmId) ?: return
        upsertAndArm(existing.copy(isEnabled = enabled))
    }

    suspend fun deleteAlarm(alarmId: String) {
        cancelAlarm(alarmId)
        radioDao.deleteAlarm(alarmId)
    }

    suspend fun rescheduleAllEnabled() {
        val now = System.currentTimeMillis()
        radioDao.getEnabledAlarms().forEach { alarm ->
            val nextMs = computeNextAlarmTriggerMs(alarm, now)
            if (nextMs != null) armAlarm(alarm.alarmId, nextMs)
        }
    }

    suspend fun cancelAllAlarms() {
        radioDao.getAllAlarms().forEach { cancelAlarm(it.alarmId) }
    }

    fun scheduleSnooze(alarmId: String, snoozeMinutes: Int) {
        val triggerMs = System.currentTimeMillis() + snoozeMinutes.coerceIn(1, 60) * 60_000L
        armAlarm(alarmId, triggerMs, isSnooze = true)
    }

    fun armAlarm(alarmId: String, triggerAtMs: Long, isSnooze: Boolean = false) {
        val am = alarmManager ?: return
        val pi = buildTriggerPendingIntent(alarmId, isSnooze)
        val canExact = canScheduleExactAlarms()
        runCatching {
            if (canExact) {
                val showIntent = PendingIntent.getActivity(
                    appContext,
                    (alarmId.hashCode() and 0x7FFFFFFF) xor 0x1000,
                    Intent(appContext, com.danielsapps.suite1337.ui.radio.RadioAlarmLockscreenActivity::class.java).apply {
                        putExtra(EXTRA_ALARM_ID, alarmId)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, showIntent), pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }
    }

    fun cancelAlarm(alarmId: String) {
        val am = alarmManager ?: return
        runCatching { am.cancel(buildTriggerPendingIntent(alarmId, false)) }
        runCatching { am.cancel(buildTriggerPendingIntent(alarmId, true)) }
    }

    private fun buildTriggerPendingIntent(alarmId: String, isSnooze: Boolean): PendingIntent {
        val intent = Intent(appContext, RadioAlarmTriggerReceiver::class.java).apply {
            action = if (isSnooze) ACTION_TRIGGER_SNOOZE else ACTION_TRIGGER_ALARM
            putExtra(EXTRA_ALARM_ID, alarmId)
        }
        val reqCode = (alarmId.hashCode() and 0x3FFFFFFF) + if (isSnooze) 0x40000000 else 0
        return PendingIntent.getBroadcast(
            appContext,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val ACTION_TRIGGER_ALARM = "com.danielsapps.suite1337.action.RADIO_ALARM_TRIGGER"
        const val ACTION_TRIGGER_SNOOZE = "com.danielsapps.suite1337.action.RADIO_ALARM_SNOOZE_TRIGGER"
        const val EXTRA_ALARM_ID = "extra_radio_alarm_id"

        fun computeNextAlarmTriggerMs(
            alarm: RadioAlarmEntity,
            nowMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): Long? {
            if (!alarm.isEnabled) return null
            val mask = alarm.repeatDaysMask
            val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
            val hour = alarm.hourOfDay.coerceIn(0, 23)
            val min = alarm.minute.coerceIn(0, 59)
            if (mask == 0) {
                val today = nowZdt.toLocalDate().atTime(hour, min).atZone(zoneId)
                val target = if (today.toInstant().toEpochMilli() > nowMs + 1_000L) {
                    today
                } else {
                    today.plusDays(1)
                }
                return target.toInstant().toEpochMilli()
            }
            for (dayOffset in 0..7) {
                val candidate = nowZdt.toLocalDate()
                    .plusDays(dayOffset.toLong())
                    .atTime(hour, min)
                    .atZone(zoneId)
                val bit = RadioScheduleCoordinator.dayOfWeekToBit(candidate.dayOfWeek)
                if ((mask and bit) != 0) {
                    val millis = candidate.toInstant().toEpochMilli()
                    if (millis > nowMs + 1_000L) return millis
                }
            }
            return null
        }
    }
}
