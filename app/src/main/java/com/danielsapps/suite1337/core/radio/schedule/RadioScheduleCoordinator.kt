package com.danielsapps.suite1337.core.radio.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Coordinates scheduled Internet Radio DVR recordings and auto-tune playback timers via
 * `AlarmManager` with pure-JVM recurrence computation (`ONCE_DATE` and `WEEKDAYS`).
 */
class RadioScheduleCoordinator(
    context: Context,
    private val radioDao: InternetRadioDao
) {
    private val appContext = context.applicationContext
    private val alarmManager: AlarmManager?
        get() = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    suspend fun upsertAndArm(schedule: RadioScheduleEntity): RadioScheduleEntity {
        val nextMs = if (schedule.isEnabled) {
            computeNextScheduleTriggerMs(schedule, System.currentTimeMillis()) ?: 0L
        } else 0L
        val persisted = schedule.copy(
            nextTriggerAtMs = nextMs,
            isEnabled = schedule.isEnabled && nextMs > 0L
        )
        radioDao.upsertSchedule(persisted)
        if (persisted.isEnabled && nextMs > 0L) {
            armAlarm(persisted.scheduleId, nextMs)
        } else {
            cancelAlarm(persisted.scheduleId)
        }
        return persisted
    }

    suspend fun setEnabled(scheduleId: String, enabled: Boolean) {
        val existing = radioDao.getScheduleById(scheduleId) ?: return
        upsertAndArm(existing.copy(isEnabled = enabled))
    }

    suspend fun deleteSchedule(scheduleId: String) {
        cancelAlarm(scheduleId)
        radioDao.deleteSchedule(scheduleId)
    }

    suspend fun rescheduleAllEnabled() {
        val now = System.currentTimeMillis()
        radioDao.getEnabledSchedules().forEach { sched ->
            val next = computeNextScheduleTriggerMs(sched, now)
            if (next != null) {
                radioDao.updateScheduleState(sched.scheduleId, true, next)
                armAlarm(sched.scheduleId, next)
            } else {
                radioDao.updateScheduleState(sched.scheduleId, false, 0L)
                cancelAlarm(sched.scheduleId)
            }
        }
    }

    suspend fun cancelAllScheduled() {
        radioDao.getAllSchedules().forEach { cancelAlarm(it.scheduleId) }
    }

    fun armAlarm(scheduleId: String, triggerAtMs: Long) {
        val am = alarmManager ?: return
        val pi = buildPendingIntent(scheduleId)
        val canExact = runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        runCatching {
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
        }
    }

    fun cancelAlarm(scheduleId: String) {
        val am = alarmManager ?: return
        runCatching { am.cancel(buildPendingIntent(scheduleId)) }
    }

    private fun buildPendingIntent(scheduleId: String): PendingIntent {
        val intent = Intent(appContext, RadioScheduleTriggerReceiver::class.java).apply {
            action = ACTION_TRIGGER_SCHEDULE
            putExtra(EXTRA_SCHEDULE_ID, scheduleId)
        }
        return PendingIntent.getBroadcast(
            appContext,
            scheduleId.hashCode() and 0x7FFFFFFF,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val ACTION_TRIGGER_SCHEDULE = "com.danielsapps.suite1337.action.RADIO_SCHEDULE_TRIGGER"
        const val EXTRA_SCHEDULE_ID = "extra_schedule_id"

        /**
         * Pure-JVM next-trigger calculator supporting:
         * - `RECURRENCE_ONCE_DATE`: returns `specificEpochMs` if in the future (or `null` if past).
         * - `RECURRENCE_WEEKDAYS`: scans days 0..7 in [zoneId] matching `repeatDaysMask` (bit 0 = Sunday).
         */
        fun computeNextScheduleTriggerMs(
            schedule: RadioScheduleEntity,
            nowMs: Long,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): Long? {
            if (!schedule.isEnabled) return null
            if (schedule.recurrenceKind == RadioScheduleEntity.RECURRENCE_ONCE_DATE) {
                val target = schedule.specificEpochMs
                return target.takeIf { it > nowMs + 1_000L }
            }
            val mask = if (schedule.repeatDaysMask == 0) RadioAlarmEntity.ALL_DAYS_MASK else schedule.repeatDaysMask
            val nowZdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
            val hour = schedule.hourOfDay.coerceIn(0, 23)
            val min = schedule.minute.coerceIn(0, 59)
            for (dayOffset in 0..7) {
                val candidate = nowZdt.toLocalDate()
                    .plusDays(dayOffset.toLong())
                    .atTime(hour, min)
                    .atZone(zoneId)
                val bit = dayOfWeekToBit(candidate.dayOfWeek)
                if ((mask and bit) != 0) {
                    val millis = candidate.toInstant().toEpochMilli()
                    if (millis > nowMs + 1_000L) return millis
                }
            }
            return null
        }

        fun dayOfWeekToBit(dow: DayOfWeek): Int = when (dow) {
            DayOfWeek.SUNDAY -> RadioAlarmEntity.DAY_SUN
            DayOfWeek.MONDAY -> RadioAlarmEntity.DAY_MON
            DayOfWeek.TUESDAY -> RadioAlarmEntity.DAY_TUE
            DayOfWeek.WEDNESDAY -> RadioAlarmEntity.DAY_WED
            DayOfWeek.THURSDAY -> RadioAlarmEntity.DAY_THU
            DayOfWeek.FRIDAY -> RadioAlarmEntity.DAY_FRI
            DayOfWeek.SATURDAY -> RadioAlarmEntity.DAY_SAT
        }
    }
}
