package com.danielsapps.suite1337.core.radio.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.radio.RadioPlaylistCodec
import com.danielsapps.suite1337.core.radio.dvr.LiveDvrRequest
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver firing scheduled Internet Radio DVR recordings and auto-tune/volume timers.
 * Checks `AppFeature.INTERNET_RADIO` visibility before dispatching and reschedules recurring rows.
 */
class RadioScheduleTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val scheduleId = intent.getStringExtra(RadioScheduleCoordinator.EXTRA_SCHEDULE_ID) ?: return
        val app = context.applicationContext as? VideoEditorApplication ?: return
        val container = app.container
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = container.appSettingsPreferences.awaitLoadedSettings()
                if (!settings.isFeatureVisible(AppFeature.INTERNET_RADIO)) return@launch

                val dao = container.appDatabase.internetRadioDao()
                val sched = dao.getScheduleById(scheduleId) ?: return@launch
                if (!sched.isEnabled) return@launch

                val now = System.currentTimeMillis()
                val station = dao.getStationById(sched.stationId)
                val streamUrl = station?.effectiveStreamUrl?.ifBlank { sched.streamUrl } ?: sched.streamUrl
                val stationName = station?.name?.ifBlank { sched.stationName } ?: sched.stationName

                if (streamUrl.isNotBlank()) {
                    if (sched.scheduleMode == RadioScheduleEntity.MODE_RECORD ||
                        sched.scheduleMode == RadioScheduleEntity.MODE_RECORD_AND_PLAY
                    ) {
                        container.liveStreamDvrManager.startRecording(
                            LiveDvrRequest(
                                stationId = sched.stationId,
                                stationName = stationName.ifBlank { sched.label.ifBlank { "Radio" } },
                                streamUrl = streamUrl,
                                containerExt = sched.preferredContainerExt,
                                durationMinutes = sched.durationMinutes,
                                autoSplitOnIcyChange = sched.autoSplitOnIcyChange,
                                isHlsOrVideoStream = station?.isHls == true || RadioPlaylistCodec.looksLikeHlsUrl(streamUrl)
                            )
                        )
                    }
                    if (sched.scheduleMode == RadioScheduleEntity.MODE_PLAY ||
                        sched.scheduleMode == RadioScheduleEntity.MODE_RECORD_AND_PLAY
                    ) {
                        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        if (am != null && sched.targetVolumePercent in 0..100) {
                            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val targetVol = ((maxVol * sched.targetVolumePercent) / 100f).toInt().coerceIn(0, maxVol)
                            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0) }
                        }
                        val targetEntity = station ?: RadioStationEntity(
                            stationId = sched.stationId.ifBlank { "sched:$scheduleId" },
                            name = stationName.ifBlank { "Radio" },
                            streamUrl = streamUrl,
                            resolvedStreamUrl = streamUrl,
                            isHls = RadioPlaylistCodec.looksLikeHlsUrl(streamUrl)
                        )
                        launch(Dispatchers.Main.immediate) {
                            container.folderAudioSessionController.playRadioStation(targetEntity, streamUrl)
                            if (sched.durationMinutes > 0) {
                                container.folderAudioSessionController.setSleepTimerMinutes(sched.durationMinutes)
                            }
                        }
                    }
                }

                // Reschedule recurring schedules or disable one-time schedules.
                if (sched.recurrenceKind == RadioScheduleEntity.RECURRENCE_ONCE_DATE) {
                    dao.markScheduleRun(sched.scheduleId, lastRunAtMs = now, nextTriggerAtMs = 0L, isEnabled = false)
                } else {
                    val nextMs = RadioScheduleCoordinator.computeNextScheduleTriggerMs(sched, now + 2_000L)
                    if (nextMs != null) {
                        dao.markScheduleRun(sched.scheduleId, lastRunAtMs = now, nextTriggerAtMs = nextMs, isEnabled = true)
                        container.radioScheduleCoordinator.armAlarm(sched.scheduleId, nextMs)
                    } else {
                        dao.markScheduleRun(sched.scheduleId, lastRunAtMs = now, nextTriggerAtMs = 0L, isEnabled = false)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
