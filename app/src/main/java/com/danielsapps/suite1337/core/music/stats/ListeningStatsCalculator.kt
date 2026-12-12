package com.danielsapps.suite1337.core.music.stats

import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackSessionLogEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

enum class StatsTimeRange {
    DAYS_7,
    DAYS_30,
    YEAR,
    ALL_TIME;

    fun sinceEpochMs(nowMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): Long = when (this) {
        DAYS_7 -> nowMs - 7L * DAY_MS
        DAYS_30 -> nowMs - 30L * DAY_MS
        YEAR -> LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
            .withDayOfYear(1)
            .atStartOfDay(zoneId)
            .toInstant()
            .toEpochMilli()
        ALL_TIME -> 0L
    }

    companion object {
        const val DAY_MS = 24L * 60L * 60L * 1000L

        fun fromArg(raw: String?): StatsTimeRange =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DAYS_30
    }
}

enum class ListenerPersona {
    EARLY_BIRD,
    DAYTIME,
    EVENING,
    NIGHT_OWL
}

data class StatsRankEntry(
    val label: String,
    val subtitle: String = "",
    val playCount: Int,
    val totalMs: Long,
    val trackUri: String? = null
)

data class DailyStreakCell(
    val epochDay: Long,
    val playCount: Int,
    val totalMs: Long
)

data class ListeningStatsSnapshot(
    val range: StatsTimeRange = StatsTimeRange.DAYS_30,
    val totalPlays: Int = 0,
    val totalSkips: Int = 0,
    val totalListenedMs: Long = 0L,
    val distinctTracksPlayed: Int = 0,
    val distinctArtistsPlayed: Int = 0,
    val catalogTrackCount: Int = 0,
    val libraryHeardPercent: Int = 0,
    val skipRatePercent: Int = 0,
    val discoveryRatePercent: Int = 0,
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val topArtists: List<StatsRankEntry> = emptyList(),
    val topAlbums: List<StatsRankEntry> = emptyList(),
    val topTracks: List<StatsRankEntry> = emptyList(),
    val topGenres: List<StatsRankEntry> = emptyList(),
    val hourHistogram: IntArray = IntArray(24),
    val dailyHeatmapCells: List<DailyStreakCell> = emptyList(),
    val persona: ListenerPersona = ListenerPersona.DAYTIME
) {
    val totalHours: Double get() = totalListenedMs / 3_600_000.0
    val hasData: Boolean get() = totalPlays > 0
}

/**
 * 100% offline pure-Kotlin calculator producing Listening Stats & Wrapped insights from
 * Room [PlaybackSessionLogEntity] events + [MusicTrackEntity] catalog snapshots.
 */
object ListeningStatsCalculator {

    fun calculate(
        range: StatsTimeRange,
        logs: List<PlaybackSessionLogEntity>,
        catalogTracks: List<MusicTrackEntity>,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        heatmapDaysCount: Int = 84
    ): ListeningStatsSnapshot {
        val sinceMs = range.sinceEpochMs(nowMs, zoneId)
        val filtered = logs.filter { it.playedAtMs >= sinceMs && !it.isHiddenNomedia }
        val plays = filtered.filter { it.eventType == PlaybackSessionLogEntity.EVENT_PLAYED }
        val skips = filtered.filter { it.eventType == PlaybackSessionLogEntity.EVENT_SKIPPED }

        val totalPlays = plays.size
        val totalSkips = skips.size
        val totalListenedMs = plays.sumOf { row ->
            row.listenedMs.takeIf { it > 0L } ?: row.durationMs.coerceAtLeast(0L)
        }

        val skipRatePercent = if (totalPlays + totalSkips > 0) {
            ((totalSkips.toDouble() / (totalPlays + totalSkips)) * 100.0).roundToInt().coerceIn(0, 100)
        } else 0

        val discoveryPlays = plays.count { it.isFirstDiscovery }
        val discoveryRatePercent = if (totalPlays > 0) {
            ((discoveryPlays.toDouble() / totalPlays) * 100.0).roundToInt().coerceIn(0, 100)
        } else 0

        val visibleCatalog = catalogTracks.filter { !it.isHiddenNomedia }
        val catalogHeardCount = visibleCatalog.count { it.playCount > 0 }
        val libraryHeardPercent = if (visibleCatalog.isNotEmpty()) {
            ((catalogHeardCount.toDouble() / visibleCatalog.size) * 100.0).roundToInt().coerceIn(0, 100)
        } else 0

        val topArtists = plays
            .groupBy { it.albumArtist.ifBlank { it.artist }.ifBlank { ListenBrainzPayloadCodec.UNKNOWN_ARTIST } }
            .map { (artist, rows) ->
                StatsRankEntry(
                    label = artist,
                    playCount = rows.size,
                    totalMs = rows.sumOf { it.listenedMs.takeIf { m -> m > 0L } ?: it.durationMs.coerceAtLeast(0L) }
                )
            }
            .sortedWith(compareByDescending<StatsRankEntry> { it.playCount }.thenByDescending { it.totalMs })
            .take(10)

        val topAlbums = plays
            .filter { it.album.isNotBlank() }
            .groupBy { it.album to it.albumArtist.ifBlank { it.artist } }
            .map { (key, rows) ->
                StatsRankEntry(
                    label = key.first,
                    subtitle = key.second,
                    playCount = rows.size,
                    totalMs = rows.sumOf { it.listenedMs.takeIf { m -> m > 0L } ?: it.durationMs.coerceAtLeast(0L) }
                )
            }
            .sortedWith(compareByDescending<StatsRankEntry> { it.playCount }.thenByDescending { it.totalMs })
            .take(10)

        val topTracks = plays
            .groupBy { it.trackUri }
            .map { (uri, rows) ->
                val sample = rows.first()
                StatsRankEntry(
                    label = sample.title.ifBlank { uri.substringAfterLast('/') },
                    subtitle = sample.artist,
                    playCount = rows.size,
                    totalMs = rows.sumOf { it.listenedMs.takeIf { m -> m > 0L } ?: it.durationMs.coerceAtLeast(0L) },
                    trackUri = uri
                )
            }
            .sortedWith(compareByDescending<StatsRankEntry> { it.playCount }.thenByDescending { it.totalMs })
            .take(10)

        val topGenres = plays
            .filter { it.genre.isNotBlank() }
            .groupBy { it.genre.trim() }
            .map { (genre, rows) ->
                StatsRankEntry(
                    label = genre,
                    playCount = rows.size,
                    totalMs = rows.sumOf { it.listenedMs.takeIf { m -> m > 0L } ?: it.durationMs.coerceAtLeast(0L) }
                )
            }
            .sortedWith(compareByDescending<StatsRankEntry> { it.playCount }.thenByDescending { it.totalMs })
            .take(8)

        val hourHistogram = IntArray(24)
        val playsByDay = HashMap<Long, MutableList<PlaybackSessionLogEntity>>()
        plays.forEach { row ->
            val hour = if (row.localHourOfDay in 0..23) {
                row.localHourOfDay
            } else {
                Instant.ofEpochMilli(row.playedAtMs).atZone(zoneId).hour
            }
            hourHistogram[hour]++
            val day = if (row.localDayEpoch > 0L) {
                row.localDayEpoch
            } else {
                Instant.ofEpochMilli(row.playedAtMs).atZone(zoneId).toLocalDate().toEpochDay()
            }
            playsByDay.getOrPut(day) { mutableListOf() }.add(row)
        }

        val todayEpochDay = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toEpochDay()
        val activeDaysSorted = playsByDay.keys.sorted()
        val (currentStreak, longestStreak) = computeStreaks(activeDaysSorted, todayEpochDay)

        val heatmapCells = (0 until heatmapDaysCount).map { offset ->
            val day = todayEpochDay - (heatmapDaysCount - 1 - offset)
            val rows = playsByDay[day].orEmpty()
            DailyStreakCell(
                epochDay = day,
                playCount = rows.size,
                totalMs = rows.sumOf { it.listenedMs.takeIf { m -> m > 0L } ?: it.durationMs.coerceAtLeast(0L) }
            )
        }

        val peakHour = hourHistogram.indices.maxByOrNull { hourHistogram[it] } ?: 12
        val persona = when (peakHour) {
            in 5..10 -> ListenerPersona.EARLY_BIRD
            in 11..16 -> ListenerPersona.DAYTIME
            in 17..21 -> ListenerPersona.EVENING
            else -> ListenerPersona.NIGHT_OWL
        }

        return ListeningStatsSnapshot(
            range = range,
            totalPlays = totalPlays,
            totalSkips = totalSkips,
            totalListenedMs = totalListenedMs,
            distinctTracksPlayed = plays.map { it.trackUri }.toSet().size,
            distinctArtistsPlayed = plays.map { it.albumArtist.ifBlank { it.artist } }.filter { it.isNotBlank() }.toSet().size,
            catalogTrackCount = visibleCatalog.size,
            libraryHeardPercent = libraryHeardPercent,
            skipRatePercent = skipRatePercent,
            discoveryRatePercent = discoveryRatePercent,
            currentStreakDays = currentStreak,
            longestStreakDays = longestStreak,
            topArtists = topArtists,
            topAlbums = topAlbums,
            topTracks = topTracks,
            topGenres = topGenres,
            hourHistogram = hourHistogram,
            dailyHeatmapCells = heatmapCells,
            persona = persona
        )
    }

    fun computeStreaks(activeDaysSorted: List<Long>, todayEpochDay: Long): Pair<Int, Int> {
        if (activeDaysSorted.isEmpty()) return 0 to 0
        var longest = 1
        var running = 1
        for (i in 1 until activeDaysSorted.size) {
            if (activeDaysSorted[i] == activeDaysSorted[i - 1] + 1L) {
                running++
                if (running > longest) longest = running
            } else if (activeDaysSorted[i] > activeDaysSorted[i - 1] + 1L) {
                running = 1
            }
        }
        val daySet = activeDaysSorted.toHashSet()
        var current = 0
        var cursor = if (todayEpochDay in daySet) todayEpochDay else todayEpochDay - 1L
        while (cursor in daySet) {
            current++
            cursor--
        }
        return current to longest
    }
}
