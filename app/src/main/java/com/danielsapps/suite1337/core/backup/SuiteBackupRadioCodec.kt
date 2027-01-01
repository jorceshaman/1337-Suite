package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity

internal object SuiteBackupRadioCodec {

    fun encodeStations(list: List<RadioStationEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeStation))

    fun decodeStations(arr: ImmichJsonArray?): List<RadioStationEntity> =
        arr?.objects()?.mapNotNull(::decodeStation).orEmpty()

    fun encodeSongHistory(list: List<RadioSongHistoryEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeSongHistoryItem))

    fun decodeSongHistory(arr: ImmichJsonArray?): List<RadioSongHistoryEntity> =
        arr?.objects()?.mapNotNull(::decodeSongHistoryItem).orEmpty()

    fun encodeAlarms(list: List<RadioAlarmEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeAlarm))

    fun decodeAlarms(arr: ImmichJsonArray?): List<RadioAlarmEntity> =
        arr?.objects()?.mapNotNull(::decodeAlarm).orEmpty()

    fun encodeSchedules(list: List<RadioScheduleEntity>): ImmichJsonArray =
        ImmichJson.arr(list.map(::encodeSchedule))

    fun decodeSchedules(arr: ImmichJsonArray?): List<RadioScheduleEntity> =
        arr?.objects()?.mapNotNull(::decodeSchedule).orEmpty()

    private fun encodeStation(s: RadioStationEntity): ImmichJsonObject = ImmichJson.obj(
        "stationId" to s.stationId,
        "stationUuid" to s.stationUuid,
        "name" to s.name,
        "streamUrl" to s.streamUrl,
        "resolvedStreamUrl" to s.resolvedStreamUrl,
        "homepageUrl" to s.homepageUrl,
        "faviconUrl" to s.faviconUrl,
        "country" to s.country,
        "countryCode" to s.countryCode,
        "stateRegion" to s.stateRegion,
        "language" to s.language,
        "tagsCsv" to s.tagsCsv,
        "codec" to s.codec,
        "bitrateKbps" to s.bitrateKbps,
        "isHls" to s.isHls,
        "votes" to s.votes,
        "clickCount" to s.clickCount,
        "clickTrend" to s.clickTrend,
        "sourceType" to s.sourceType,
        "folderName" to s.folderName,
        "isFavorite" to s.isFavorite,
        "userRating" to s.userRating,
        "localPlayCount" to s.localPlayCount,
        "lastVotedAtMs" to s.lastVotedAtMs,
        "eqPresetId" to s.eqPresetId,
        "customUserAgent" to s.customUserAgent,
        "sortOrder" to s.sortOrder,
        "lastIcyTitle" to s.lastIcyTitle,
        "lastPlayedAtMs" to s.lastPlayedAtMs,
        "addedAtMs" to s.addedAtMs
    )

    private fun decodeStation(o: ImmichJsonObject): RadioStationEntity? {
        val id = o.nonBlankString("stationId") ?: return null
        val name = o.string("name").orEmpty()
        val url = o.nonBlankString("streamUrl") ?: return null
        return RadioStationEntity(
            stationId = id,
            stationUuid = o.string("stationUuid").orEmpty(),
            name = name.ifBlank { url },
            streamUrl = url,
            resolvedStreamUrl = o.string("resolvedStreamUrl").orEmpty(),
            homepageUrl = o.string("homepageUrl").orEmpty(),
            faviconUrl = o.string("faviconUrl").orEmpty(),
            country = o.string("country").orEmpty(),
            countryCode = o.string("countryCode").orEmpty(),
            stateRegion = o.string("stateRegion").orEmpty(),
            language = o.string("language").orEmpty(),
            tagsCsv = o.string("tagsCsv").orEmpty(),
            codec = o.string("codec").orEmpty(),
            bitrateKbps = (o.int("bitrateKbps") ?: 0).coerceAtLeast(0),
            isHls = o.boolean("isHls") ?: false,
            votes = o.int("votes") ?: 0,
            clickCount = o.int("clickCount") ?: 0,
            clickTrend = o.int("clickTrend") ?: 0,
            sourceType = o.nonBlankString("sourceType") ?: RadioStationEntity.SOURCE_CUSTOM,
            folderName = o.string("folderName").orEmpty(),
            isFavorite = o.boolean("isFavorite") ?: false,
            userRating = (o.int("userRating") ?: 0).coerceIn(0, 5),
            localPlayCount = (o.int("localPlayCount") ?: 0).coerceAtLeast(0),
            lastVotedAtMs = (o.long("lastVotedAtMs") ?: 0L).coerceAtLeast(0L),
            eqPresetId = o.nonBlankString("eqPresetId"),
            customUserAgent = o.string("customUserAgent").orEmpty(),
            sortOrder = o.int("sortOrder") ?: 0,
            lastIcyTitle = o.string("lastIcyTitle").orEmpty(),
            lastPlayedAtMs = o.long("lastPlayedAtMs") ?: 0L,
            addedAtMs = o.long("addedAtMs") ?: 0L
        )
    }

    private fun encodeSongHistoryItem(h: RadioSongHistoryEntity): ImmichJsonObject = ImmichJson.obj(
        "id" to h.id,
        "stationId" to h.stationId,
        "stationName" to h.stationName,
        "rawStreamTitle" to h.rawStreamTitle,
        "artist" to h.artist,
        "title" to h.title,
        "artworkUrl" to h.artworkUrl,
        "sourceKind" to h.sourceKind,
        "loggedAtMs" to h.loggedAtMs
    )

    private fun decodeSongHistoryItem(o: ImmichJsonObject): RadioSongHistoryEntity? {
        val rawTitle = o.nonBlankString("rawStreamTitle") ?: return null
        return RadioSongHistoryEntity(
            id = o.long("id") ?: 0L,
            stationId = o.string("stationId").orEmpty(),
            stationName = o.string("stationName").orEmpty(),
            rawStreamTitle = rawTitle,
            artist = o.string("artist").orEmpty(),
            title = o.string("title").orEmpty(),
            artworkUrl = o.string("artworkUrl").orEmpty(),
            sourceKind = o.nonBlankString("sourceKind") ?: RadioSongHistoryEntity.SOURCE_ICY,
            loggedAtMs = o.long("loggedAtMs") ?: 0L
        )
    }

    private fun encodeAlarm(a: RadioAlarmEntity): ImmichJsonObject = ImmichJson.obj(
        "alarmId" to a.alarmId,
        "label" to a.label,
        "hourOfDay" to a.hourOfDay,
        "minute" to a.minute,
        "repeatDaysMask" to a.repeatDaysMask,
        "isEnabled" to a.isEnabled,
        "stationId" to a.stationId,
        "stationName" to a.stationName,
        "streamUrl" to a.streamUrl,
        "fallbackAudioUri" to a.fallbackAudioUri,
        "fallbackDisplayName" to a.fallbackDisplayName,
        "targetVolumePercent" to a.targetVolumePercent,
        "progressiveFadeInSec" to a.progressiveFadeInSec,
        "snoozeMinutes" to a.snoozeMinutes,
        "vibrateEnabled" to a.vibrateEnabled,
        "autoStopMinutes" to a.autoStopMinutes,
        "lastTriggeredAtMs" to a.lastTriggeredAtMs,
        "createdAtMs" to a.createdAtMs
    )

    private fun decodeAlarm(o: ImmichJsonObject): RadioAlarmEntity? {
        val id = o.nonBlankString("alarmId") ?: return null
        return RadioAlarmEntity(
            alarmId = id,
            label = o.string("label").orEmpty(),
            hourOfDay = (o.int("hourOfDay") ?: 7).coerceIn(0, 23),
            minute = (o.int("minute") ?: 0).coerceIn(0, 59),
            repeatDaysMask = (o.int("repeatDaysMask") ?: 0) and RadioAlarmEntity.ALL_DAYS_MASK,
            isEnabled = o.boolean("isEnabled") ?: false,
            stationId = o.string("stationId").orEmpty(),
            stationName = o.string("stationName").orEmpty(),
            streamUrl = o.string("streamUrl").orEmpty(),
            fallbackAudioUri = o.string("fallbackAudioUri").orEmpty(),
            fallbackDisplayName = o.string("fallbackDisplayName").orEmpty(),
            targetVolumePercent = (o.int("targetVolumePercent") ?: 80).coerceIn(5, 100),
            progressiveFadeInSec = (o.int("progressiveFadeInSec") ?: 30).coerceIn(0, 180),
            snoozeMinutes = (o.int("snoozeMinutes") ?: 9).coerceIn(1, 60),
            vibrateEnabled = o.boolean("vibrateEnabled") ?: true,
            autoStopMinutes = (o.int("autoStopMinutes") ?: 30).coerceIn(1, 240),
            lastTriggeredAtMs = o.long("lastTriggeredAtMs") ?: 0L,
            createdAtMs = o.long("createdAtMs") ?: 0L
        )
    }

    private fun encodeSchedule(s: RadioScheduleEntity): ImmichJsonObject = ImmichJson.obj(
        "scheduleId" to s.scheduleId,
        "label" to s.label,
        "scheduleMode" to s.scheduleMode,
        "stationId" to s.stationId,
        "stationName" to s.stationName,
        "streamUrl" to s.streamUrl,
        "recurrenceKind" to s.recurrenceKind,
        "specificEpochMs" to s.specificEpochMs,
        "hourOfDay" to s.hourOfDay,
        "minute" to s.minute,
        "repeatDaysMask" to s.repeatDaysMask,
        "durationMinutes" to s.durationMinutes,
        "targetVolumePercent" to s.targetVolumePercent,
        "autoSplitOnIcyChange" to s.autoSplitOnIcyChange,
        "preferredContainerExt" to s.preferredContainerExt,
        "isEnabled" to s.isEnabled,
        "nextTriggerAtMs" to s.nextTriggerAtMs,
        "lastRunAtMs" to s.lastRunAtMs,
        "createdAtMs" to s.createdAtMs
    )

    private fun decodeSchedule(o: ImmichJsonObject): RadioScheduleEntity? {
        val id = o.nonBlankString("scheduleId") ?: return null
        val url = o.nonBlankString("streamUrl") ?: return null
        return RadioScheduleEntity(
            scheduleId = id,
            label = o.string("label").orEmpty(),
            scheduleMode = o.nonBlankString("scheduleMode") ?: RadioScheduleEntity.MODE_RECORD,
            stationId = o.string("stationId").orEmpty(),
            stationName = o.string("stationName").orEmpty(),
            streamUrl = url,
            recurrenceKind = o.nonBlankString("recurrenceKind") ?: RadioScheduleEntity.RECURRENCE_WEEKDAYS,
            specificEpochMs = o.long("specificEpochMs") ?: 0L,
            hourOfDay = (o.int("hourOfDay") ?: 8).coerceIn(0, 23),
            minute = (o.int("minute") ?: 0).coerceIn(0, 59),
            repeatDaysMask = (o.int("repeatDaysMask") ?: 0) and RadioAlarmEntity.ALL_DAYS_MASK,
            durationMinutes = (o.int("durationMinutes") ?: 60).coerceIn(0, 1440),
            targetVolumePercent = (o.int("targetVolumePercent") ?: 70).coerceIn(0, 100),
            autoSplitOnIcyChange = o.boolean("autoSplitOnIcyChange") ?: true,
            preferredContainerExt = o.nonBlankString("preferredContainerExt") ?: "mp3",
            isEnabled = o.boolean("isEnabled") ?: false,
            nextTriggerAtMs = o.long("nextTriggerAtMs") ?: 0L,
            lastRunAtMs = o.long("lastRunAtMs") ?: 0L,
            createdAtMs = o.long("createdAtMs") ?: 0L
        )
    }
}
