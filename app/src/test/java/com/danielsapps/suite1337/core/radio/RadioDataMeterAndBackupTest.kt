package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.backup.SuiteBackupRadioCodec
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RadioDataMeterAndBackupTest {

    @Test
    fun radioDataUsageTracker_separatesWifiAndCellularAndHydratesRollingWindows() = runBlocking {
        val dao = InMemoryServiceUsageDao()
        var nowMs = 1_750_000_000_000L
        var activeTransport = RadioNetworkTransport.WIFI_OR_ETHERNET

        val tracker = RadioDataUsageTracker(
            usageDao = dao,
            transportProvider = { activeTransport },
            clockMs = { nowMs },
            flushThresholdBytes = 1024L * 1024L
        )

        tracker.onBytesRead(10_000L)
        activeTransport = RadioNetworkTransport.CELLULAR
        tracker.onBytesRead(25_000L)
        tracker.flushPendingNow(nowMs)

        // Advance 3 days (still in 30d window, outside 24h window)
        nowMs += 3L * 24L * 60L * 60L * 1000L
        activeTransport = RadioNetworkTransport.WIFI_OR_ETHERNET
        tracker.onBytesRead(5_000L)
        tracker.flushPendingNow(nowMs)

        val hydrated = RadioDataUsageTracker(
            usageDao = dao,
            transportProvider = { RadioNetworkTransport.WIFI_OR_ETHERNET },
            clockMs = { nowMs }
        )
        hydrated.hydrateFromDao(nowMs)
        val snap = hydrated.usageState.value
        assertEquals(5_000L, snap.rolling24hWifiBytes)
        assertEquals(0L, snap.rolling24hCellularBytes)
        assertEquals(15_000L, snap.rolling30dWifiBytes)
        assertEquals(25_000L, snap.rolling30dCellularBytes)

        hydrated.resetUsageCounters()
        val afterReset = hydrated.usageState.value
        assertEquals(0L, afterReset.rolling30dWifiBytes)
        assertEquals(0L, afterReset.rolling30dCellularBytes)
    }

    @Test
    fun suiteBackupRadioCodec_roundTripsAllFourEntities() {
        val stations = listOf(
            RadioStationEntity(
                stationId = "rb:abc",
                stationUuid = "abc",
                name = "Kestrel Radio",
                streamUrl = "http://192.168.47.182:8000/live.mp3",
                resolvedStreamUrl = "http://192.168.47.182:8000/live.mp3",
                folderName = "Favorites",
                isFavorite = true,
                eqPresetId = "JAZZ",
                codec = "MP3",
                bitrateKbps = 192
            )
        )
        val history = listOf(
            RadioSongHistoryEntity(
                id = 12L,
                stationId = "rb:abc",
                stationName = "Kestrel Radio",
                rawStreamTitle = "Artist - Song",
                artist = "Artist",
                title = "Song",
                sourceKind = RadioSongHistoryEntity.SOURCE_ICY,
                loggedAtMs = 999L
            )
        )
        val alarms = listOf(
            RadioAlarmEntity(
                alarmId = "alarm:1",
                label = "Morning",
                hourOfDay = 7,
                minute = 15,
                repeatDaysMask = RadioAlarmEntity.ALL_DAYS_MASK,
                isEnabled = true,
                stationId = "rb:abc",
                stationName = "Kestrel Radio",
                streamUrl = "http://192.168.47.182:8000/live.mp3",
                fallbackAudioUri = "content://media/fallback.ogg",
                progressiveFadeInSec = 30,
                snoozeMinutes = 9
            )
        )
        val schedules = listOf(
            RadioScheduleEntity(
                scheduleId = "sched:1",
                label = "Show DVR",
                scheduleMode = RadioScheduleEntity.MODE_RECORD,
                stationId = "rb:abc",
                stationName = "Kestrel Radio",
                streamUrl = "http://192.168.47.182:8000/live.mp3",
                recurrenceKind = RadioScheduleEntity.RECURRENCE_WEEKDAYS,
                hourOfDay = 20,
                minute = 0,
                repeatDaysMask = RadioAlarmEntity.DAY_FRI,
                durationMinutes = 120,
                autoSplitOnIcyChange = true,
                preferredContainerExt = "mp3",
                isEnabled = true
            )
        )

        assertEquals(stations, SuiteBackupRadioCodec.decodeStations(SuiteBackupRadioCodec.encodeStations(stations)))
        assertEquals(history, SuiteBackupRadioCodec.decodeSongHistory(SuiteBackupRadioCodec.encodeSongHistory(history)))
        assertEquals(alarms, SuiteBackupRadioCodec.decodeAlarms(SuiteBackupRadioCodec.encodeAlarms(alarms)))
        assertEquals(schedules, SuiteBackupRadioCodec.decodeSchedules(SuiteBackupRadioCodec.encodeSchedules(schedules)))
    }
}
