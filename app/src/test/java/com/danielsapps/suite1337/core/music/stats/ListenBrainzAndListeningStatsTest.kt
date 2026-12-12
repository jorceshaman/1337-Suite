package com.danielsapps.suite1337.core.music.stats

import com.danielsapps.suite1337.data.local.ListenBrainzPendingScrobbleEntity
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackSessionLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class ListenBrainzAndListeningStatsTest {

    @Test
    fun `ListenBrainzPayloadCodec enforces privacy blocks and tracker metadata normalization`() {
        val hidden = ListenSubmissionTrack(
            trackTitle = "Secret Note",
            artistName = "Private",
            isHiddenNomedia = true
        )
        assertFalse(ListenBrainzPayloadCodec.isEligibleForScrobbling(hidden))

        val audiobook = ListenSubmissionTrack(
            trackTitle = "Chapter 3",
            artistName = "Narrator",
            isAudiobookOrPodcast = true
        )
        assertFalse(ListenBrainzPayloadCodec.isEligibleForScrobbling(audiobook))

        val (trackerTitle, trackerArtist) = ListenBrainzPayloadCodec.normalizeMetadata(
            rawTitle = "/sdcard/Mods/space_debris.mod",
            rawArtist = "<unknown>",
            extensionOrHint = "mod"
        )
        assertEquals("space debris", trackerTitle)
        assertEquals("Tracker Module", trackerArtist)
    }

    @Test
    fun `ListenBrainz payloads produce valid playing_now, single, import, and Maloja JSON`() {
        val track = ListenSubmissionTrack(
            trackTitle = "Starlight",
            artistName = "Synth Collective",
            releaseName = "Midnight",
            durationMs = 240_000L,
            trackNumber = 3,
            originSource = "TRACKER"
        )
        val playingNow = ListenBrainzPayloadCodec.buildPlayingNowJson(track)
        assertTrue(playingNow.contains(""""listen_type":"playing_now""""))
        assertFalse(playingNow.contains("listened_at"))
        assertTrue(playingNow.contains(""""track_name":"Starlight""""))

        val single = ListenBrainzPayloadCodec.buildSingleJson(track, listenedAtSec = 1_700_000_000L)
        assertTrue(single.contains(""""listen_type":"single""""))
        assertTrue(single.contains(""""listened_at":1700000000"""))
        assertTrue(single.contains(""""origin_source":"TRACKER""""))

        val importJson = ListenBrainzPayloadCodec.buildImportBatchJson(
            listOf(
                ListenBrainzPendingScrobbleEntity(
                    id = 1L,
                    listenedAtSec = 1_700_000_100L,
                    trackTitle = "Echo",
                    artistName = "Navidrome Artist",
                    originSource = "NAVIDROME"
                ),
                ListenBrainzPendingScrobbleEntity(
                    id = 2L,
                    listenedAtSec = 1_700_000_400L,
                    trackTitle = "Wave.xm",
                    artistName = "Tracker Module",
                    originSource = "TRACKER"
                )
            )
        )
        assertTrue(importJson.contains(""""listen_type":"import""""))
        assertTrue(importJson.contains(""""origin_source":"NAVIDROME""""))
        assertTrue(importJson.contains(""""track_name":"Wave.xm""""))

        val maloja = ListenBrainzPayloadCodec.buildMalojaNewListenJson(
            trackTitle = "Starlight",
            artistName = "Synth Collective",
            releaseName = "Midnight",
            durationMs = 240_000L,
            listenedAtSec = 1_700_000_000L,
            token = "mlj-key"
        )
        assertTrue(maloja.contains(""""artists":["Synth Collective"]"""))
        assertTrue(maloja.contains(""""length":240"""))
        assertTrue(maloja.contains(""""key":"mlj-key""""))
    }

    @Test
    fun `parseRateLimitHeaders handles 429 X-RateLimit-Reset-In and Retry-After`() {
        val parsed = ListenBrainzPayloadCodec.parseRateLimitHeaders(
            mapOf(
                "X-RateLimit-Remaining" to listOf("0"),
                "X-RateLimit-Reset-In" to listOf("42")
            )
        )
        assertEquals(0, parsed.remaining)
        assertEquals(42L, parsed.resetInSeconds)

        val fallback = ListenBrainzPayloadCodec.parseRateLimitHeaders(
            mapOf("Retry-After" to listOf("18"))
        )
        assertEquals(18L, fallback.resetInSeconds)
    }

    @Test
    fun `ListeningStatsCalculator computes ranges, charts, skip discovery rates, streaks, and persona`() {
        val zone = ZoneOffset.UTC
        val now = LocalDateTime.of(2026, 6, 15, 22, 0).toInstant(zone).toEpochMilli()
        val dayMs = StatsTimeRange.DAY_MS

        fun play(
            uri: String,
            title: String,
            artist: String,
            album: String,
            genre: String,
            daysAgo: Long,
            hour: Int,
            listenedMs: Long = 180_000L,
            discovery: Boolean = false,
            hidden: Boolean = false
        ): PlaybackSessionLogEntity {
            val ts = LocalDateTime.of(2026, 6, 15, hour, 0).toInstant(zone).toEpochMilli() - daysAgo * dayMs
            val dayEpoch = java.time.Instant.ofEpochMilli(ts).atZone(zone).toLocalDate().toEpochDay()
            return PlaybackSessionLogEntity(
                trackUri = uri,
                title = title,
                artist = artist,
                albumArtist = artist,
                album = album,
                genre = genre,
                durationMs = listenedMs,
                listenedMs = listenedMs,
                eventType = PlaybackSessionLogEntity.EVENT_PLAYED,
                isFirstDiscovery = discovery,
                isHiddenNomedia = hidden,
                playedAtMs = ts,
                localDayEpoch = dayEpoch,
                localHourOfDay = hour
            )
        }

        val logs = listOf(
            play("u1", "Night One", "Artist A", "Album 1", "Synthwave", daysAgo = 0, hour = 23, discovery = true),
            play("u1", "Night One", "Artist A", "Album 1", "Synthwave", daysAgo = 1, hour = 23, discovery = false),
            play("u2", "Midnight Run", "Artist A", "Album 1", "Synthwave", daysAgo = 2, hour = 22, discovery = true),
            play("u3", "Old Track", "Artist B", "Album 2", "Ambient", daysAgo = 20, hour = 22, discovery = false),
            play("u4", "Winter Song", "Artist C", "Album 3", "Jazz", daysAgo = 100, hour = 10, discovery = true),
            play("hidden:1", "Secret", "Hidden", "Vault", "Private", daysAgo = 0, hour = 22, hidden = true),
            PlaybackSessionLogEntity(
                trackUri = "u5",
                title = "Skipped Song",
                artist = "Artist B",
                eventType = PlaybackSessionLogEntity.EVENT_SKIPPED,
                playedAtMs = now - 3_600_000L,
                localDayEpoch = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay(),
                localHourOfDay = 21
            )
        )

        val catalog = listOf(
            MusicTrackEntity(trackUri = "u1", title = "Night One", artist = "Artist A", albumArtist = "Artist A", album = "Album 1", playCount = 2),
            MusicTrackEntity(trackUri = "u2", title = "Midnight Run", artist = "Artist A", albumArtist = "Artist A", album = "Album 1", playCount = 1),
            MusicTrackEntity(trackUri = "u3", title = "Old Track", artist = "Artist B", albumArtist = "Artist B", album = "Album 2", playCount = 0),
            MusicTrackEntity(trackUri = "u4", title = "Winter Song", artist = "Artist C", albumArtist = "Artist C", album = "Album 3", playCount = 0)
        )

        val week = ListeningStatsCalculator.calculate(StatsTimeRange.DAYS_7, logs, catalog, nowMs = now, zoneId = zone)
        assertEquals(3, week.totalPlays)
        assertEquals(1, week.totalSkips)
        assertEquals(25, week.skipRatePercent)
        assertEquals(67, week.discoveryRatePercent)
        assertEquals(50, week.libraryHeardPercent)
        assertEquals(3, week.currentStreakDays)
        assertEquals(3, week.longestStreakDays)
        assertEquals("Artist A", week.topArtists.first().label)
        assertEquals("Album 1", week.topAlbums.first().label)
        assertEquals("Synthwave", week.topGenres.first().label)
        assertEquals(ListenerPersona.NIGHT_OWL, week.persona)
        assertEquals(2, week.hourHistogram[23])

        val month = ListeningStatsCalculator.calculate(StatsTimeRange.DAYS_30, logs, catalog, nowMs = now, zoneId = zone)
        assertEquals(4, month.totalPlays)

        val year = ListeningStatsCalculator.calculate(StatsTimeRange.YEAR, logs, catalog, nowMs = now, zoneId = zone)
        assertEquals(5, year.totalPlays)

        val allTime = ListeningStatsCalculator.calculate(StatsTimeRange.ALL_TIME, logs, catalog, nowMs = now, zoneId = zone)
        assertEquals(5, allTime.totalPlays)
        assertEquals(900_000L, allTime.totalListenedMs)
    }
}
