package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Saved Internet Radio station (from RadioBrowser, OpenSubsonic, custom URL, or playlist import).
 */
@Entity(
    tableName = "radio_stations",
    indices = [
        Index(value = ["folderName", "sortOrder"]),
        Index(value = ["isFavorite", "name"]),
        Index(value = ["sourceType"]),
        Index(value = ["lastPlayedAtMs"])
    ]
)
data class RadioStationEntity(
    @PrimaryKey val stationId: String,
    val stationUuid: String = "",
    val name: String,
    val streamUrl: String,
    val resolvedStreamUrl: String = "",
    val homepageUrl: String = "",
    val faviconUrl: String = "",
    val country: String = "",
    val countryCode: String = "",
    val stateRegion: String = "",
    val language: String = "",
    val tagsCsv: String = "",
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val isHls: Boolean = false,
    val votes: Int = 0,
    val clickCount: Int = 0,
    val clickTrend: Int = 0,
    val sourceType: String = SOURCE_RADIO_BROWSER,
    val folderName: String = "",
    val isFavorite: Boolean = false,
    val userRating: Int = 0,
    val localPlayCount: Int = 0,
    val lastVotedAtMs: Long = 0L,
    val eqPresetId: String? = null,
    val customUserAgent: String = "",
    val sortOrder: Int = 0,
    val lastIcyTitle: String = "",
    val lastPlayedAtMs: Long = 0L,
    val addedAtMs: Long = 0L
) {
    val effectiveStreamUrl: String
        get() = resolvedStreamUrl.trim().ifBlank { streamUrl.trim() }

    val genreTags: List<String>
        get() = tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    val communityVotes: Int
        get() = votes

    companion object {
        const val SOURCE_RADIO_BROWSER = "RADIO_BROWSER"
        const val SOURCE_SUBSONIC = "SUBSONIC"
        const val SOURCE_CUSTOM = "CUSTOM"
        const val SOURCE_IMPORTED = "IMPORTED"
    }
}

/**
 * Live parsed song title change observed from Media3 `IcyInfo` `StreamTitle` or HLS ID3 frames.
 */
@Entity(
    tableName = "radio_song_history",
    indices = [
        Index(value = ["loggedAtMs"]),
        Index(value = ["stationId", "loggedAtMs"])
    ]
)
data class RadioSongHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val stationId: String,
    val stationName: String,
    val rawStreamTitle: String,
    val artist: String = "",
    val title: String = "",
    val artworkUrl: String = "",
    val sourceKind: String = SOURCE_ICY,
    val loggedAtMs: Long = 0L
) {
    companion object {
        const val SOURCE_ICY = "ICY"
        const val SOURCE_HLS_ID3 = "HLS_ID3"
        const val SOURCE_DVR_SPLIT = "DVR_SPLIT"
    }
}

/**
 * Fail-safe wake-up Internet Radio alarm played on `AudioAttributes.USAGE_ALARM` with a `6_000 ms`
 * offline watchdog switching automatically to `fallbackAudioUri` or bundled tone.
 */
@Entity(
    tableName = "radio_alarms",
    indices = [
        Index(value = ["isEnabled", "hourOfDay", "minute"])
    ]
)
data class RadioAlarmEntity(
    @PrimaryKey val alarmId: String,
    val label: String = "",
    val hourOfDay: Int = 7,
    val minute: Int = 0,
    val repeatDaysMask: Int = 0,
    val isEnabled: Boolean = true,
    val stationId: String = "",
    val stationName: String = "",
    val streamUrl: String = "",
    val fallbackAudioUri: String = "",
    val fallbackDisplayName: String = "",
    val targetVolumePercent: Int = 80,
    val progressiveFadeInSec: Int = 30,
    val snoozeMinutes: Int = 9,
    val vibrateEnabled: Boolean = true,
    val autoStopMinutes: Int = 30,
    val lastTriggeredAtMs: Long = 0L,
    val createdAtMs: Long = 0L
) {
    companion object {
        const val DAY_SUN = 1 shl 0
        const val DAY_MON = 1 shl 1
        const val DAY_TUE = 1 shl 2
        const val DAY_WED = 1 shl 3
        const val DAY_THU = 1 shl 4
        const val DAY_FRI = 1 shl 5
        const val DAY_SAT = 1 shl 6
        const val ALL_DAYS_MASK = 0x7F
    }
}

/**
 * Scheduled Internet Radio DVR recording and/or auto-tune playback timer via `AlarmManager`.
 */
@Entity(
    tableName = "radio_schedules",
    indices = [
        Index(value = ["isEnabled", "nextTriggerAtMs"])
    ]
)
data class RadioScheduleEntity(
    @PrimaryKey val scheduleId: String,
    val label: String = "",
    val scheduleMode: String = MODE_RECORD,
    val stationId: String = "",
    val stationName: String = "",
    val streamUrl: String = "",
    val recurrenceKind: String = RECURRENCE_WEEKDAYS,
    val specificEpochMs: Long = 0L,
    val hourOfDay: Int = 8,
    val minute: Int = 0,
    val repeatDaysMask: Int = 0,
    val durationMinutes: Int = 60,
    val targetVolumePercent: Int = 70,
    val autoSplitOnIcyChange: Boolean = true,
    val preferredContainerExt: String = "mp3",
    val isEnabled: Boolean = true,
    val nextTriggerAtMs: Long = 0L,
    val lastRunAtMs: Long = 0L,
    val createdAtMs: Long = 0L
) {
    companion object {
        const val MODE_RECORD = "RECORD"
        const val MODE_PLAY = "PLAY"
        const val MODE_RECORD_AND_PLAY = "RECORD_AND_PLAY"
        const val RECURRENCE_ONCE_DATE = "ONCE_DATE"
        const val RECURRENCE_WEEKDAYS = "WEEKDAYS"
    }
}

@Dao
interface InternetRadioDao {
    // ---- Stations ----
    @Query("SELECT * FROM radio_stations ORDER BY isFavorite DESC, folderName ASC, sortOrder ASC, name ASC")
    fun observeAllStations(): Flow<List<RadioStationEntity>>

    @Query("SELECT * FROM radio_stations ORDER BY isFavorite DESC, folderName ASC, sortOrder ASC, name ASC")
    suspend fun getAllStations(): List<RadioStationEntity>

    @Query("SELECT * FROM radio_stations WHERE stationId = :stationId LIMIT 1")
    suspend fun getStationById(stationId: String): RadioStationEntity?

    @Query("SELECT * FROM radio_stations WHERE streamUrl = :streamUrl LIMIT 1")
    suspend fun getStationByUrl(streamUrl: String): RadioStationEntity?

    @Query("SELECT * FROM radio_stations WHERE stationUuid = :stationUuid LIMIT 1")
    suspend fun getStationByUuid(stationUuid: String): RadioStationEntity?

    @Query("UPDATE radio_stations SET userRating = :rating WHERE stationId = :stationId")
    suspend fun setStationUserRating(stationId: String, rating: Int)

    @Query("UPDATE radio_stations SET localPlayCount = localPlayCount + 1, lastPlayedAtMs = :playedAtMs WHERE stationId = :stationId")
    suspend fun incrementLocalPlayCount(stationId: String, playedAtMs: Long)

    @Query("UPDATE radio_stations SET votes = votes + 1, lastVotedAtMs = :votedAtMs WHERE stationId = :stationId")
    suspend fun recordStationUpvote(stationId: String, votedAtMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStation(station: RadioStationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStationsInternal(stations: List<RadioStationEntity>)

    suspend fun upsertStationsChunked(stations: List<RadioStationEntity>) {
        if (stations.isEmpty()) return
        stations.chunked(30).forEach { upsertStationsInternal(it) }
    }

    @Query("UPDATE radio_stations SET isFavorite = :favorite WHERE stationId = :stationId")
    suspend fun setStationFavorite(stationId: String, favorite: Boolean)

    @Query("UPDATE radio_stations SET folderName = :folderName WHERE stationId = :stationId")
    suspend fun setStationFolder(stationId: String, folderName: String)

    @Query("UPDATE radio_stations SET eqPresetId = :eqPresetId WHERE stationId = :stationId")
    suspend fun setStationEqPreset(stationId: String, eqPresetId: String?)

    @Query("UPDATE radio_stations SET lastIcyTitle = :title, lastPlayedAtMs = :playedAtMs WHERE stationId = :stationId")
    suspend fun updateStationPlaybackMeta(stationId: String, title: String, playedAtMs: Long)

    @Query("DELETE FROM radio_stations WHERE stationId = :stationId")
    suspend fun deleteStation(stationId: String)

    @Query("DELETE FROM radio_stations")
    suspend fun deleteAllStations()

    @Transaction
    suspend fun replaceStationsChunked(stations: List<RadioStationEntity>, merge: Boolean) {
        if (!merge) deleteAllStations()
        upsertStationsChunked(stations)
    }

    // ---- Song History ----
    @Query("SELECT * FROM radio_song_history ORDER BY loggedAtMs DESC, id DESC LIMIT :limit")
    fun observeSongHistory(limit: Int = 500): Flow<List<RadioSongHistoryEntity>>

    @Query("SELECT * FROM radio_song_history ORDER BY loggedAtMs DESC, id DESC LIMIT :limit")
    suspend fun getRecentSongHistory(limit: Int = 500): List<RadioSongHistoryEntity>

    @Query("SELECT * FROM radio_song_history WHERE stationId = :stationId ORDER BY loggedAtMs DESC, id DESC LIMIT 1")
    suspend fun getLatestSongForStation(stationId: String): RadioSongHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSongHistory(entry: RadioSongHistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSongHistoryInternal(entries: List<RadioSongHistoryEntity>)

    suspend fun insertSongHistoryChunked(entries: List<RadioSongHistoryEntity>) {
        if (entries.isEmpty()) return
        entries.chunked(80).forEach { insertSongHistoryInternal(it) }
    }

    @Query("DELETE FROM radio_song_history WHERE id = :id")
    suspend fun deleteSongHistoryEntry(id: Long)

    @Query("DELETE FROM radio_song_history")
    suspend fun clearSongHistory()

    @Query("DELETE FROM radio_song_history WHERE id NOT IN (SELECT id FROM radio_song_history ORDER BY loggedAtMs DESC, id DESC LIMIT :keepCount)")
    suspend fun trimSongHistory(keepCount: Int = 2000)

    @Transaction
    suspend fun replaceSongHistoryChunked(entries: List<RadioSongHistoryEntity>, merge: Boolean) {
        if (!merge) clearSongHistory()
        insertSongHistoryChunked(entries.map { if (merge) it.copy(id = 0L) else it })
    }

    // ---- Wake-Up Alarms ----
    @Query("SELECT * FROM radio_alarms ORDER BY hourOfDay ASC, minute ASC, label ASC")
    fun observeAlarms(): Flow<List<RadioAlarmEntity>>

    @Query("SELECT * FROM radio_alarms ORDER BY hourOfDay ASC, minute ASC, label ASC")
    suspend fun getAllAlarms(): List<RadioAlarmEntity>

    @Query("SELECT * FROM radio_alarms WHERE isEnabled = 1 ORDER BY hourOfDay ASC, minute ASC")
    suspend fun getEnabledAlarms(): List<RadioAlarmEntity>

    @Query("SELECT * FROM radio_alarms WHERE alarmId = :alarmId LIMIT 1")
    suspend fun getAlarmById(alarmId: String): RadioAlarmEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlarm(alarm: RadioAlarmEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlarmsInternal(alarms: List<RadioAlarmEntity>)

    suspend fun upsertAlarmsChunked(alarms: List<RadioAlarmEntity>) {
        if (alarms.isEmpty()) return
        alarms.chunked(40).forEach { upsertAlarmsInternal(it) }
    }

    @Query("UPDATE radio_alarms SET isEnabled = :enabled WHERE alarmId = :alarmId")
    suspend fun setAlarmEnabled(alarmId: String, enabled: Boolean)

    @Query("UPDATE radio_alarms SET lastTriggeredAtMs = :triggeredAtMs WHERE alarmId = :alarmId")
    suspend fun markAlarmTriggered(alarmId: String, triggeredAtMs: Long)

    @Query("DELETE FROM radio_alarms WHERE alarmId = :alarmId")
    suspend fun deleteAlarm(alarmId: String)

    @Query("DELETE FROM radio_alarms")
    suspend fun deleteAllAlarms()

    @Transaction
    suspend fun replaceAlarmsChunked(alarms: List<RadioAlarmEntity>, merge: Boolean) {
        if (!merge) deleteAllAlarms()
        upsertAlarmsChunked(alarms)
    }

    // ---- Scheduled DVR & Playback Timers ----
    @Query("SELECT * FROM radio_schedules ORDER BY isEnabled DESC, nextTriggerAtMs ASC, hourOfDay ASC, minute ASC")
    fun observeSchedules(): Flow<List<RadioScheduleEntity>>

    @Query("SELECT * FROM radio_schedules ORDER BY isEnabled DESC, nextTriggerAtMs ASC")
    suspend fun getAllSchedules(): List<RadioScheduleEntity>

    @Query("SELECT * FROM radio_schedules WHERE isEnabled = 1 ORDER BY nextTriggerAtMs ASC")
    suspend fun getEnabledSchedules(): List<RadioScheduleEntity>

    @Query("SELECT * FROM radio_schedules WHERE scheduleId = :scheduleId LIMIT 1")
    suspend fun getScheduleById(scheduleId: String): RadioScheduleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSchedule(schedule: RadioScheduleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSchedulesInternal(schedules: List<RadioScheduleEntity>)

    suspend fun upsertSchedulesChunked(schedules: List<RadioScheduleEntity>) {
        if (schedules.isEmpty()) return
        schedules.chunked(40).forEach { upsertSchedulesInternal(it) }
    }

    @Query("UPDATE radio_schedules SET isEnabled = :enabled, nextTriggerAtMs = :nextTriggerAtMs WHERE scheduleId = :scheduleId")
    suspend fun updateScheduleState(scheduleId: String, enabled: Boolean, nextTriggerAtMs: Long)

    @Query("UPDATE radio_schedules SET lastRunAtMs = :lastRunAtMs, nextTriggerAtMs = :nextTriggerAtMs, isEnabled = :isEnabled WHERE scheduleId = :scheduleId")
    suspend fun markScheduleRun(scheduleId: String, lastRunAtMs: Long, nextTriggerAtMs: Long, isEnabled: Boolean)

    @Query("DELETE FROM radio_schedules WHERE scheduleId = :scheduleId")
    suspend fun deleteSchedule(scheduleId: String)

    @Query("DELETE FROM radio_schedules")
    suspend fun deleteAllSchedules()

    @Transaction
    suspend fun replaceSchedulesChunked(schedules: List<RadioScheduleEntity>, merge: Boolean) {
        if (!merge) deleteAllSchedules()
        upsertSchedulesChunked(schedules)
    }
}

class InMemoryInternetRadioDao : InternetRadioDao {
    private val stations = MutableStateFlow<Map<String, RadioStationEntity>>(emptyMap())
    private val history = MutableStateFlow<List<RadioSongHistoryEntity>>(emptyList())
    private val alarms = MutableStateFlow<Map<String, RadioAlarmEntity>>(emptyMap())
    private val schedules = MutableStateFlow<Map<String, RadioScheduleEntity>>(emptyMap())
    private val nextHistoryId = AtomicLong(1L)

    override fun observeAllStations(): Flow<List<RadioStationEntity>> = stations.map { map ->
        map.values.sortedWith(
            compareByDescending<RadioStationEntity> { it.isFavorite }
                .thenBy { it.folderName }
                .thenBy { it.sortOrder }
                .thenBy { it.name.lowercase() }
        )
    }

    override suspend fun getAllStations(): List<RadioStationEntity> = stations.value.values.toList()
    override suspend fun getStationById(stationId: String): RadioStationEntity? = stations.value[stationId]
    override suspend fun getStationByUrl(streamUrl: String): RadioStationEntity? =
        stations.value.values.firstOrNull { it.streamUrl == streamUrl }
    override suspend fun getStationByUuid(stationUuid: String): RadioStationEntity? =
        if (stationUuid.isBlank()) null else stations.value.values.firstOrNull { it.stationUuid == stationUuid }
    override suspend fun setStationUserRating(stationId: String, rating: Int) {
        stations.update { m -> m[stationId]?.let { m + (stationId to it.copy(userRating = rating.coerceIn(0, 5))) } ?: m }
    }
    override suspend fun incrementLocalPlayCount(stationId: String, playedAtMs: Long) {
        stations.update { m ->
            m[stationId]?.let {
                m + (stationId to it.copy(localPlayCount = it.localPlayCount + 1, lastPlayedAtMs = playedAtMs))
            } ?: m
        }
    }
    override suspend fun recordStationUpvote(stationId: String, votedAtMs: Long) {
        stations.update { m ->
            m[stationId]?.let {
                m + (stationId to it.copy(votes = it.votes + 1, lastVotedAtMs = votedAtMs))
            } ?: m
        }
    }
    override suspend fun upsertStation(station: RadioStationEntity) { stations.update { it + (station.stationId to station) } }
    override suspend fun upsertStationsInternal(stations: List<RadioStationEntity>) {
        this.stations.update { cur -> cur + stations.associateBy { it.stationId } }
    }
    override suspend fun setStationFavorite(stationId: String, favorite: Boolean) {
        stations.update { m -> m[stationId]?.let { m + (stationId to it.copy(isFavorite = favorite)) } ?: m }
    }
    override suspend fun setStationFolder(stationId: String, folderName: String) {
        stations.update { m -> m[stationId]?.let { m + (stationId to it.copy(folderName = folderName)) } ?: m }
    }
    override suspend fun setStationEqPreset(stationId: String, eqPresetId: String?) {
        stations.update { m -> m[stationId]?.let { m + (stationId to it.copy(eqPresetId = eqPresetId)) } ?: m }
    }
    override suspend fun updateStationPlaybackMeta(stationId: String, title: String, playedAtMs: Long) {
        stations.update { m -> m[stationId]?.let { m + (stationId to it.copy(lastIcyTitle = title, lastPlayedAtMs = playedAtMs)) } ?: m }
    }
    override suspend fun deleteStation(stationId: String) { stations.update { it - stationId } }
    override suspend fun deleteAllStations() { stations.value = emptyMap() }

    override fun observeSongHistory(limit: Int): Flow<List<RadioSongHistoryEntity>> =
        history.map { list -> list.sortedWith(compareByDescending<RadioSongHistoryEntity> { it.loggedAtMs }.thenByDescending { it.id }).take(limit) }
    override suspend fun getRecentSongHistory(limit: Int): List<RadioSongHistoryEntity> =
        history.value.sortedWith(compareByDescending<RadioSongHistoryEntity> { it.loggedAtMs }.thenByDescending { it.id }).take(limit)
    override suspend fun getLatestSongForStation(stationId: String): RadioSongHistoryEntity? =
        history.value.filter { it.stationId == stationId }
            .maxWithOrNull(compareBy<RadioSongHistoryEntity> { it.loggedAtMs }.thenBy { it.id })
    override suspend fun insertSongHistory(entry: RadioSongHistoryEntity): Long {
        val id = if (entry.id == 0L) nextHistoryId.getAndIncrement() else entry.id
        history.update { it + entry.copy(id = id) }
        return id
    }
    override suspend fun insertSongHistoryInternal(entries: List<RadioSongHistoryEntity>) {
        entries.forEach { insertSongHistory(it) }
    }
    override suspend fun deleteSongHistoryEntry(id: Long) { history.update { list -> list.filterNot { it.id == id } } }
    override suspend fun clearSongHistory() { history.value = emptyList() }
    override suspend fun trimSongHistory(keepCount: Int) {
        history.update { list ->
            list.sortedWith(compareByDescending<RadioSongHistoryEntity> { it.loggedAtMs }.thenByDescending { it.id }).take(keepCount)
        }
    }

    override fun observeAlarms(): Flow<List<RadioAlarmEntity>> =
        alarms.map { m -> m.values.sortedWith(compareBy<RadioAlarmEntity> { it.hourOfDay }.thenBy { it.minute }.thenBy { it.label }) }
    override suspend fun getAllAlarms(): List<RadioAlarmEntity> = alarms.value.values.toList()
    override suspend fun getEnabledAlarms(): List<RadioAlarmEntity> = alarms.value.values.filter { it.isEnabled }
    override suspend fun getAlarmById(alarmId: String): RadioAlarmEntity? = alarms.value[alarmId]
    override suspend fun upsertAlarm(alarm: RadioAlarmEntity) { alarms.update { it + (alarm.alarmId to alarm) } }
    override suspend fun upsertAlarmsInternal(alarms: List<RadioAlarmEntity>) {
        this.alarms.update { cur -> cur + alarms.associateBy { it.alarmId } }
    }
    override suspend fun setAlarmEnabled(alarmId: String, enabled: Boolean) {
        alarms.update { m -> m[alarmId]?.let { m + (alarmId to it.copy(isEnabled = enabled)) } ?: m }
    }
    override suspend fun markAlarmTriggered(alarmId: String, triggeredAtMs: Long) {
        alarms.update { m -> m[alarmId]?.let { m + (alarmId to it.copy(lastTriggeredAtMs = triggeredAtMs)) } ?: m }
    }
    override suspend fun deleteAlarm(alarmId: String) { alarms.update { it - alarmId } }
    override suspend fun deleteAllAlarms() { alarms.value = emptyMap() }

    override fun observeSchedules(): Flow<List<RadioScheduleEntity>> =
        schedules.map { m -> m.values.sortedWith(compareByDescending<RadioScheduleEntity> { it.isEnabled }.thenBy { it.nextTriggerAtMs }) }
    override suspend fun getAllSchedules(): List<RadioScheduleEntity> = schedules.value.values.toList()
    override suspend fun getEnabledSchedules(): List<RadioScheduleEntity> = schedules.value.values.filter { it.isEnabled }
    override suspend fun getScheduleById(scheduleId: String): RadioScheduleEntity? = schedules.value[scheduleId]
    override suspend fun upsertSchedule(schedule: RadioScheduleEntity) { schedules.update { it + (schedule.scheduleId to schedule) } }
    override suspend fun upsertSchedulesInternal(schedules: List<RadioScheduleEntity>) {
        this.schedules.update { cur -> cur + schedules.associateBy { it.scheduleId } }
    }
    override suspend fun updateScheduleState(scheduleId: String, enabled: Boolean, nextTriggerAtMs: Long) {
        schedules.update { m -> m[scheduleId]?.let { m + (scheduleId to it.copy(isEnabled = enabled, nextTriggerAtMs = nextTriggerAtMs)) } ?: m }
    }
    override suspend fun markScheduleRun(scheduleId: String, lastRunAtMs: Long, nextTriggerAtMs: Long, isEnabled: Boolean) {
        schedules.update { m ->
            m[scheduleId]?.let { m + (scheduleId to it.copy(lastRunAtMs = lastRunAtMs, nextTriggerAtMs = nextTriggerAtMs, isEnabled = isEnabled)) } ?: m
        }
    }
    override suspend fun deleteSchedule(scheduleId: String) { schedules.update { it - scheduleId } }
    override suspend fun deleteAllSchedules() { schedules.value = emptyMap() }
}
