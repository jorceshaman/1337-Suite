package com.danielsapps.suite1337.core.music.smartplaylist

import com.danielsapps.suite1337.core.music.library.AudioTagHeaderProbe
import com.danielsapps.suite1337.core.music.library.MusicPlayLedgerTracker
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class SmartPlaylistSqlAndLedgerTest {

    private fun track(
        uri: String,
        title: String = "Track",
        artist: String = "Artist",
        album: String = "Album",
        genre: String = "Rock",
        year: Int = 2020,
        rating: Int = 0,
        fav: Boolean = false,
        plays: Int = 0,
        skips: Int = 0,
        lastPlayedMs: Long = 0L,
        durationMs: Long = 180_000L,
        format: String = "FLAC",
        bitrateKbps: Int = 900,
        bucketId: String = "music_1",
        hidden: Boolean = false,
        sourceType: String = MusicTrackEntity.SOURCE_LOCAL
    ) = MusicTrackEntity(
        trackUri = uri,
        title = title,
        artist = artist,
        albumArtist = artist,
        album = album,
        year = year,
        genre = genre,
        durationMs = durationMs,
        bitrateKbps = bitrateKbps,
        format = format,
        folderBucketId = bucketId,
        isHiddenNomedia = hidden,
        userRating = rating,
        isFavorite = fav,
        playCount = plays,
        skipCount = skips,
        lastPlayedAtMs = lastPlayedMs,
        sourceType = sourceType
    )

    @Test
    fun `all 8 built-in smart playlists compile safely with parameterized SQL and under 900 bind args`() {
        val nowMs = 1_760_000_000_000L
        val scope = MusicVisibilityScope(
            sourceFilter = AppSettings.DEFAULT_MUSIC_SOURCE_FILTER,
            includeHiddenNomedia = false,
            activeConfiguredRemoteServiceIds = setOf("smb")
        )
        assertEquals(8, BuiltInSmartPlaylists.all.size)
        for (spec in BuiltInSmartPlaylists.all) {
            val built = SmartPlaylistSqlBuilder.build(spec, scope, nowMs)
            assertTrue("SQL must start with SELECT for ${spec.id}", built.sql.startsWith("SELECT * FROM music_tracks"))
            assertTrue("SQL must filter hidden .nomedia for ${spec.id}", built.sql.contains("isHiddenNomedia = 0"))
            assertTrue("Bind args must be < 900 for ${spec.id}", built.bindArgs.size < 900)
            assertTrue("Order by missing for ${spec.id}", built.sql.contains(" ORDER BY "))
        }

        val gems = BuiltInSmartPlaylists.all.first { it.id == BuiltInSmartPlaylists.ID_FORGOTTEN_GEMS }
        val gemsQuery = SmartPlaylistSqlBuilder.build(gems, scope, nowMs)
        assertTrue(gemsQuery.sql.contains("userRating >= ? OR isFavorite = 1 OR playCount >= ?"))
        assertTrue(gemsQuery.sql.contains("lastPlayedAtMs > 0 AND lastPlayedAtMs <= ?"))

        val lossless = BuiltInSmartPlaylists.all.first { it.id == BuiltInSmartPlaylists.ID_LOSSLESS_AUDIO }
        val losslessQuery = SmartPlaylistSqlBuilder.build(lossless, scope, nowMs)
        assertTrue(losslessQuery.sql.contains("UPPER(format) IN"))
        assertTrue("FLAC" in losslessQuery.bindArgs)
        assertTrue("ALAC" in losslessQuery.bindArgs)
    }

    @Test
    fun `match ALL and match ANY rules parameterize malicious input strings safely`() {
        val injection = "'; DROP TABLE music_tracks; --"
        val custom = SmartPlaylistSpec(
            id = "custom:1",
            name = "Mixed",
            matchMode = SmartPlaylistMatchMode.ANY,
            rules = listOf(
                SmartPlaylistRule(field = SmartRuleField.ARTIST, operator = SmartRuleOperator.CONTAINS, textValue = injection),
                SmartPlaylistRule(field = SmartRuleField.YEAR, operator = SmartRuleOperator.BETWEEN, numberA = 1990, numberB = 1999),
                SmartPlaylistRule(field = SmartRuleField.BITRATE_KBPS, operator = SmartRuleOperator.GREATER_OR_EQUAL, numberA = 320),
                SmartPlaylistRule(field = SmartRuleField.SOURCE_TYPE, operator = SmartRuleOperator.IS_LOCAL)
            ),
            sortOrder = SmartPlaylistSortOrder.YEAR_DESC,
            maxItems = 50
        )

        val built = SmartPlaylistSqlBuilder.build(custom, MusicVisibilityScope())
        assertFalse(built.sql.contains("DROP TABLE"))
        assertTrue(built.sql.contains(" OR "))
        assertTrue(built.sql.contains("year BETWEEN ? AND ?"))
        assertTrue(built.sql.contains("bitrateKbps >= ?"))
        assertTrue(built.bindArgs.any { it is String && it.contains("drop table") })
    }

    @Test
    fun `visibility scope with 1500+ folders stays below 900 SQLite bind params and post-filters accurately`() {
        val hugeFolders = (1..1_500).map { "bucket_$it" }.toSet()
        val hiddenArtists = (1..600).map { "Hidden Artist $it" }.toSet()
        val scope = MusicVisibilityScope(
            allowedFolderBuckets = hugeFolders,
            hiddenArtists = hiddenArtists,
            sourceFilter = AppSettings.DEFAULT_MUSIC_SOURCE_FILTER,
            includeHiddenNomedia = false,
            activeConfiguredRemoteServiceIds = emptySet()
        )
        val spec = BuiltInSmartPlaylists.all.first { it.id == BuiltInSmartPlaylists.ID_RECENTLY_ADDED }.copy(
            maxItems = 2,
            maxDurationMinutes = 5
        )
        val built = SmartPlaylistSqlBuilder.build(spec, scope)
        assertTrue("Expected < 900 bind args, got ${built.bindArgs.size}", built.bindArgs.size < 900)
        assertTrue(built.requiresPostFilter)
        assertFalse("SQL must omit LIMIT when post-filtering is active", built.sql.contains("LIMIT ?"))

        val rows = listOf(
            track("u1", artist = "Hidden Artist 10", bucketId = "bucket_1", durationMs = 120_000L),
            track("u2", artist = "Good Artist", bucketId = "outside_bucket", durationMs = 120_000L),
            track("u3", artist = "Good Artist", bucketId = "bucket_5", durationMs = 180_000L),
            track("u4", artist = "Good Artist", bucketId = "bucket_6", durationMs = 180_000L) // exceeds 5 min cap
        )
        val filtered = SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(rows, built)
        assertEquals(listOf("u3"), filtered.map { it.trackUri })
    }

    @Test
    fun `m3u8 exporter formats standard UTF-8 EXTINF entries cleanly`() {
        val out = M3u8PlaylistExporter.formatM3u8(
            playlistName = "Top Rated",
            tracks = listOf(
                track("content://media/external/audio/media/42", title = "Song A", artist = "Artist A", durationMs = 215_000L)
            )
        )
        assertTrue(out.startsWith("#EXTM3U"))
        assertTrue(out.contains("#PLAYLIST:Top Rated"))
        assertTrue(out.contains("#EXTINF:215,Artist A - Song A"))
        assertTrue(out.contains("content://media/external/audio/media/42"))
    }

    @Test
    fun `play ledger tracker triggers play at 50 percent or 4 minutes and skip strictly under 15 seconds`() {
        val tracker = MusicPlayLedgerTracker()

        // 180s track -> play threshold is 90s (50%)
        tracker.onTrackStarted("t1", durationMs = 180_000L)
        var pos = 0L
        var playFired = 0
        repeat(90) {
            pos += 1_000L
            if (tracker.onPlaybackTick(pos, 180_000L, isPlaying = true)) playFired++
        }
        assertEquals(1, playFired)
        // Further ticks do not double-fire
        assertFalse(tracker.onPlaybackTick(120_000L, 180_000L, isPlaying = true))
        assertFalse(tracker.onManualSkip(120_000L))

        // 20-minute track -> capped at 4 minutes (240s)
        tracker.onTrackStarted("t2", durationMs = 1_200_000L)
        pos = 0L
        playFired = 0
        repeat(240) {
            pos += 1_000L
            if (tracker.onPlaybackTick(pos, 1_200_000L, isPlaying = true)) playFired++
        }
        assertEquals(1, playFired)

        // Manual skip at 8s (< 15s) records skip once
        tracker.onTrackStarted("t3", durationMs = 200_000L)
        tracker.onPlaybackTick(8_000L, 200_000L, isPlaying = true)
        assertTrue(tracker.onManualSkip(8_000L))
        assertFalse(tracker.onManualSkip(8_000L))

        // Manual skip at 22s (>= 15s) does NOT record skip
        tracker.onTrackStarted("t4", durationMs = 200_000L)
        assertFalse(tracker.onManualSkip(22_000L))
    }

    @Test
    fun `audio header probe reads synthetic FLAC STREAMINFO + ReplayGain and WAV fmt chunk`() {
        // Synthetic FLAC: fLaC + STREAMINFO(44100 Hz) + VORBIS_COMMENT(REPLAYGAIN_TRACK_GAIN=-5.25 dB)
        val flac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            // Block 0 (STREAMINFO, not last, length 34)
            write(byteArrayOf(0x00, 0x00, 0x00, 34))
            val streamInfo = ByteArray(34)
            val sr = 44_100
            streamInfo[10] = ((sr shr 12) and 0xFF).toByte()
            streamInfo[11] = ((sr shr 4) and 0xFF).toByte()
            streamInfo[12] = ((sr shl 4) and 0xF0).toByte()
            write(streamInfo)
            // Block 4 (VORBIS_COMMENT, last)
            val vendor = "test".toByteArray(StandardCharsets.UTF_8)
            val c1 = "REPLAYGAIN_TRACK_GAIN=-5.25 dB".toByteArray(StandardCharsets.UTF_8)
            val c2 = "REPLAYGAIN_ALBUM_GAIN=-3.50 dB".toByteArray(StandardCharsets.UTF_8)
            val vcBody = ByteArrayOutputStream().apply {
                write(intLE(vendor.size))
                write(vendor)
                write(intLE(2))
                write(intLE(c1.size))
                write(c1)
                write(intLE(c2.size))
                write(c2)
            }.toByteArray()
            write(byteArrayOf(0x84.toByte(), ((vcBody.size shr 16) and 0xFF).toByte(), ((vcBody.size shr 8) and 0xFF).toByte(), (vcBody.size and 0xFF).toByte()))
            write(vcBody)
        }.toByteArray()

        val flacResult = AudioTagHeaderProbe.probeBytes(flac, "FLAC")
        assertEquals(44_100, flacResult.sampleRateHz)
        assertNotNull(flacResult.replayGainTrackDb)
        assertEquals(-5.25f, flacResult.replayGainTrackDb!!, 0.01f)
        assertEquals(-3.50f, flacResult.replayGainAlbumDb!!, 0.01f)

        // Synthetic WAV: RIFF + WAVE + fmt (48000 Hz, 192000 B/s = 1536 kbps)
        val wav = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(StandardCharsets.US_ASCII))
            write(intLE(36))
            write("WAVE".toByteArray(StandardCharsets.US_ASCII))
            write("fmt ".toByteArray(StandardCharsets.US_ASCII))
            write(intLE(16))
            write(byteArrayOf(1, 0, 2, 0)) // PCM, stereo
            write(intLE(48_000))
            write(intLE(192_000))
            write(byteArrayOf(4, 0, 16, 0))
        }.toByteArray()

        val wavResult = AudioTagHeaderProbe.probeBytes(wav, "WAV")
        assertEquals(48_000, wavResult.sampleRateHz)
        assertEquals(1536, wavResult.bitrateKbps)
    }

    @Test
    fun `drawer registry exposes Music Surface and Smart Playlists and hides them when disabled`() {
        val visible = DrawerDestinationRegistry.resolveOrderedTopLevelEntries(AppSettings())
        val musicGroup = visible.firstOrNull {
            it.sectionId == DrawerDestinationRegistry.GROUP_MUSIC_AUDIOBOOKS
        } as com.danielsapps.suite1337.core.navigation.DrawerTopLevelEntry.Group
        assertTrue(musicGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_MUSIC_SURFACE_LIBRARY })
        assertTrue(musicGroup.items.any { it.id == DrawerDestinationRegistry.ITEM_SMART_PLAYLISTS })

        val hidden = AppSettings(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.MUSIC_SURFACE_LIBRARY.id, AppFeature.SMART_PLAYLISTS.id)
        )
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("music_surface?mode=SURFACE_2D", hidden))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("smart_playlists?playlistId=", hidden))
    }

    private fun intLE(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}
