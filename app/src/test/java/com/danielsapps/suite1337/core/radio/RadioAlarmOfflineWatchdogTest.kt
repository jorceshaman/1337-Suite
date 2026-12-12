package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.radio.alarm.AlarmAudioBackend
import com.danielsapps.suite1337.core.radio.alarm.AlarmPlaybackMode
import com.danielsapps.suite1337.core.radio.alarm.AlarmVolumeRampCalculator
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmWatchdogController
import com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class RadioAlarmOfflineWatchdogTest {

    private class FakeBackend : AlarmAudioBackend {
        @Volatile var liveStartCount = 0
        @Volatile var liveStopCount = 0
        @Volatile var fallbackStartCount = 0
        @Volatile var fallbackStopCount = 0
        @Volatile var lastFallbackUri: String? = null

        override fun startLiveStream(streamUrl: String) { liveStartCount += 1 }
        override fun stopLiveStream() { liveStopCount += 1 }
        override fun startFallbackTone(fallbackAudioUri: String) {
            fallbackStartCount += 1
            lastFallbackUri = fallbackAudioUri
        }
        override fun stopFallbackTone() { fallbackStopCount += 1 }
        override fun applyVolume(volumeFraction: Float) = Unit
    }

    @Test
    fun offlineDevice_switchesImmediatelyToFallbackAt0ms() = runBlocking {
        assertEquals(6_000L, RadioAlarmWatchdogController.FAIL_SAFE_WATCHDOG_TIMEOUT_MS)
        val backend = FakeBackend()
        val ctrl = RadioAlarmWatchdogController(
            scope = this,
            backend = backend,
            isNetworkAvailable = { false }
        )

        ctrl.start("http://192.168.47.182:8000/live.mp3", "content://fallback/chime.ogg")
        assertEquals(0, backend.liveStartCount)
        assertEquals(1, backend.fallbackStartCount)
        assertEquals("content://fallback/chime.ogg", backend.lastFallbackUri)
        assertEquals(AlarmPlaybackMode.FALLBACK_TONE_ACTIVE, ctrl.state.value.mode)
        ctrl.stop()
    }

    @Test
    fun silentStreamWithoutPcm_triggersFallbackAfterWatchdogTimeout() = runBlocking {
        val backend = FakeBackend()
        val ctrl = RadioAlarmWatchdogController(
            scope = this,
            backend = backend,
            isNetworkAvailable = { true },
            watchdogTimeoutMs = 120L
        )

        ctrl.start("http://192.168.47.182:8000/stalled.mp3", "")
        assertEquals(1, backend.liveStartCount)
        assertEquals(AlarmPlaybackMode.CONNECTING_LIVE, ctrl.state.value.mode)

        delay(40L)
        assertEquals(0, backend.fallbackStartCount)

        delay(160L)
        assertEquals(1, backend.liveStopCount)
        assertEquals(1, backend.fallbackStartCount)
        assertEquals(AlarmPlaybackMode.FALLBACK_TONE_ACTIVE, ctrl.state.value.mode)
        ctrl.stop()
    }

    @Test
    fun decodedPcmBeforeTimeout_cancelsWatchdogAndMidStreamStallRecovers() = runBlocking {
        val backend = FakeBackend()
        val ctrl = RadioAlarmWatchdogController(
            scope = this,
            backend = backend,
            isNetworkAvailable = { true },
            watchdogTimeoutMs = 120L
        )

        ctrl.start("http://192.168.47.182:8000/live.mp3", "file:///fallback.mp3")
        delay(30L)
        ctrl.onDecodedPcmAudioEmitted(2048)
        assertEquals(AlarmPlaybackMode.LIVE_RADIO_ACTIVE, ctrl.state.value.mode)

        delay(200L)
        assertEquals(0, backend.fallbackStartCount)

        // Simulate a mid-stream stall exceeding watchdogTimeoutMs
        ctrl.onLiveStreamBuffering()
        delay(200L)
        assertEquals(1, backend.fallbackStartCount)
        assertEquals(AlarmPlaybackMode.FALLBACK_TONE_ACTIVE, ctrl.state.value.mode)
        ctrl.stop()
    }

    @Test
    fun volumeRampAndScheduleNextTriggerComputation() {
        assertEquals(0.8f, AlarmVolumeRampCalculator.computeVolume(0L, 0, 80), 0.001f)
        val startVol = AlarmVolumeRampCalculator.computeVolume(0L, 30, 100)
        val midVol = AlarmVolumeRampCalculator.computeVolume(15_000L, 30, 100)
        val endVol = AlarmVolumeRampCalculator.computeVolume(30_000L, 30, 100)
        assertTrue(startVol < midVol && midVol < endVol)
        assertEquals(1.0f, endVol, 0.001f)

        val zone = ZoneId.of("UTC")
        val mondayMorning = ZonedDateTime.of(2026, 5, 4, 7, 0, 0, 0, zone).toInstant().toEpochMilli()
        val oncePast = RadioScheduleEntity(
            scheduleId = "s1",
            recurrenceKind = RadioScheduleEntity.RECURRENCE_ONCE_DATE,
            specificEpochMs = mondayMorning - 60_000L
        )
        assertNull(RadioScheduleCoordinator.computeNextScheduleTriggerMs(oncePast, mondayMorning, zone))

        val weekday = RadioScheduleEntity(
            scheduleId = "s2",
            recurrenceKind = RadioScheduleEntity.RECURRENCE_WEEKDAYS,
            hourOfDay = 8,
            minute = 30,
            repeatDaysMask = RadioAlarmEntity.DAY_MON
        )
        val nextSched = RadioScheduleCoordinator.computeNextScheduleTriggerMs(weekday, mondayMorning, zone)
        assertNotNull(nextSched)
        val zdt = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nextSched!!), zone)
        assertEquals(8, zdt.hour)
        assertEquals(30, zdt.minute)

        val alarm = RadioAlarmEntity(alarmId = "a1", hourOfDay = 6, minute = 45, repeatDaysMask = 0, isEnabled = true)
        val nextAlarm = RadioAlarmCoordinator.computeNextAlarmTriggerMs(alarm, mondayMorning, zone)
        assertNotNull(nextAlarm)
        assertTrue(nextAlarm!! > mondayMorning)
    }
}
