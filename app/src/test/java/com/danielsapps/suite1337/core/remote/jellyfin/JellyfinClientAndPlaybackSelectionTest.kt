package com.danielsapps.suite1337.core.remote.jellyfin

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfigCodec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.data.local.InMemoryJellyfinDao
import com.danielsapps.suite1337.data.local.JellyfinPendingSyncEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinClientAndPlaybackSelectionTest {

    @Test
    fun `MediaBrowser authorization header formats required fields and strips injection chars`() {
        val noToken = JellyfinAuthHeaderBuilder.buildAuthorizationHeader(
            deviceId = "dev-123\"456\r\n",
            token = null
        )
        assertEquals(
            "MediaBrowser Client=\"1337 Suite\", Device=\"Android\", DeviceId=\"dev-123456\", Version=\"1.0\"",
            noToken
        )

        val withToken = JellyfinAuthHeaderBuilder.buildAuthorizationHeader(
            deviceId = "dev-abc",
            token = "tok\"en\nsecret"
        )
        assertEquals(
            "MediaBrowser Client=\"1337 Suite\", Device=\"Android\", DeviceId=\"dev-abc\", Version=\"1.0\", Token=\"tokensecret\"",
            withToken
        )

        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            tier1LocalUrl = "http://192.168.1.50:8096",
            apiKeyOrToken = "super-secret-token",
            jellyfinDeviceId = "phone-uuid-1",
            customHeadersRaw = "X-Custom-Edge: yes\nAuthorization: Basic evil\nX-Emby-Token: spoof"
        )
        val headers = JellyfinAuthHeaderBuilder.buildHeaders(cfg, includeToken = true)
        assertEquals("yes", headers["X-Custom-Edge"])
        assertTrue(headers["Authorization"]!!.contains("Token=\"super-secret-token\""))
        assertFalse(headers.containsKey("X-Emby-Token"))
    }

    @Test
    fun `SensitiveErrorSanitizer scrubs MediaBrowser Token and X-Emby-Token headers`() {
        val raw = "Failed Authorization: MediaBrowser Client=\"1337 Suite\", Token=\"abcd1234secret\" and X-Emby-Token: zzz999"
        val scrubbed = SensitiveErrorSanitizer.sanitizeMessage(raw).orEmpty()
        assertFalse(scrubbed.contains("abcd1234secret"))
        assertFalse(scrubbed.contains("zzz999"))
        assertTrue(scrubbed.contains("Token=\"[redacted]\""))
    }

    @Test
    fun `RemoteServiceConfigCodec round-trips jellyfinUserId and jellyfinDeviceId`() {
        val original = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            isEnabled = true,
            tier1LocalUrl = "http://192.168.1.50:8096",
            tier2HostedUrl = "https://tv.example.com",
            apiKeyOrToken = "jf-tok-xyz",
            username = "alice",
            jellyfinUserId = "user-guid-77",
            jellyfinDeviceId = "dev-guid-99"
        )
        val encoded = RemoteServiceConfigCodec.serialize(original)
        val decoded = RemoteServiceConfigCodec.deserialize(RemoteServiceId.JELLYFIN, encoded)
        assertNotNull(decoded)
        assertEquals("user-guid-77", decoded!!.jellyfinUserId)
        assertEquals("dev-guid-99", decoded.jellyfinDeviceId)
        assertEquals("jf-tok-xyz", decoded.apiKeyOrToken)
        assertTrue(decoded.hasSavedCredentials)
    }

    @Test
    fun `Tier 1 Local Wi-Fi selects Direct Play without leaking api_key query param`() {
        val sampleResponse = JellyfinPlaybackInfoResponse(
            playSessionId = "ps-1",
            mediaSources = listOf(
                JellyfinMediaSource(
                    id = "ms-1",
                    container = "mkv",
                    bitrateBps = 12_000_000L,
                    supportsDirectPlay = true,
                    supportsDirectStream = true,
                    supportsTranscoding = true,
                    mediaStreams = listOf(
                        JellyfinMediaStream(index = 0, type = JellyfinStreamType.VIDEO, codec = "hevc", width = 3840, height = 2160),
                        JellyfinMediaStream(index = 1, type = JellyfinStreamType.AUDIO, codec = "eac3", language = "eng", isDefault = true),
                        JellyfinMediaStream(
                            index = 2,
                            type = JellyfinStreamType.SUBTITLE,
                            codec = "srt",
                            language = "eng",
                            displayTitle = "English",
                            isExternal = true,
                            deliveryUrl = "/Videos/item-1/ms-1/Subtitles/2/0/Stream.srt?api_key=leakme"
                        )
                    )
                )
            )
        )
        val plan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = "http://192.168.1.50:8096",
            itemId = "item-1",
            deviceId = "dev-1",
            tierState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
            playbackInfo = sampleResponse,
            headers = mapOf("Authorization" to "MediaBrowser Client=\"1337 Suite\""),
            selectedAudioStreamIndex = 1,
            selectedSubtitleStreamIndex = 2,
            remoteMaxBitrateMbps = 8,
            remoteMaxResolutionHeight = 1080
        )
        assertEquals(JellyfinStreamMode.DIRECT_PLAY, plan.mode)
        assertTrue(plan.streamUrl.contains("/Videos/item-1/stream.mkv"))
        assertTrue(plan.streamUrl.contains("Static=true"))
        assertFalse(plan.streamUrl.contains("api_key", ignoreCase = true))
        assertEquals(1, plan.externalSubtitles.size)
        assertEquals("srt", plan.externalSubtitles.first().extension)
        assertFalse(plan.externalSubtitles.first().url.contains("leakme"))
    }

    @Test
    fun `Tier 2 Remote Web and Live TV force HLS master m3u8 with bitrate, resolution, audio, and external subtitles`() {
        val sampleResponse = JellyfinPlaybackInfoResponse(
            playSessionId = "ps-2",
            mediaSources = listOf(
                JellyfinMediaSource(
                    id = "ms-2",
                    container = "mkv",
                    bitrateBps = 25_000_000L,
                    supportsDirectPlay = true,
                    supportsTranscoding = true,
                    mediaStreams = listOf(
                        JellyfinMediaStream(index = 0, type = JellyfinStreamType.VIDEO, codec = "h264", width = 1920, height = 1080),
                        JellyfinMediaStream(index = 1, type = JellyfinStreamType.AUDIO, codec = "aac", language = "eng"),
                        JellyfinMediaStream(index = 2, type = JellyfinStreamType.AUDIO, codec = "opus", language = "jpn"),
                        JellyfinMediaStream(index = 3, type = JellyfinStreamType.SUBTITLE, codec = "vtt", language = "eng", isExternal = true),
                        JellyfinMediaStream(index = 4, type = JellyfinStreamType.SUBTITLE, codec = "ass", language = "jpn", isExternal = true),
                        JellyfinMediaStream(index = 5, type = JellyfinStreamType.SUBTITLE, codec = "pgssub", language = "eng", isExternal = false)
                    )
                )
            )
        )
        val remotePlan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = "https://tv.example.com",
            itemId = "movie-9",
            deviceId = "dev-9",
            tierState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            playbackInfo = sampleResponse,
            headers = mapOf("Authorization" to "MediaBrowser Client=\"1337 Suite\""),
            selectedAudioStreamIndex = 2,
            selectedSubtitleStreamIndex = 4,
            remoteMaxBitrateMbps = 6,
            remoteMaxResolutionHeight = 720
        )
        assertEquals(JellyfinStreamMode.HLS_TRANSCODE, remotePlan.mode)
        assertTrue(remotePlan.streamUrl.contains("/Videos/movie-9/master.m3u8"))
        assertTrue(remotePlan.streamUrl.contains("VideoBitrate="))
        assertTrue(remotePlan.streamUrl.contains("MaxHeight=720"))
        assertTrue(remotePlan.streamUrl.contains("AudioStreamIndex=2"))
        // Text subtitles (.vtt / .ass) deliver externally instead of burning into the HLS video stream.
        assertFalse(remotePlan.streamUrl.contains("SubtitleStreamIndex=4"))
        assertEquals(2, remotePlan.externalSubtitles.size)
        assertEquals(listOf("vtt", "ass"), remotePlan.externalSubtitles.map { it.extension })
        assertFalse(remotePlan.streamUrl.contains("api_key", ignoreCase = true))

        // Image-based subtitles (PGS/DVD) are encoded into master.m3u8.
        val pgsPlan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = "https://tv.example.com",
            itemId = "movie-9",
            deviceId = "dev-9",
            tierState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            playbackInfo = sampleResponse,
            headers = mapOf("Authorization" to "MediaBrowser Client=\"1337 Suite\""),
            selectedAudioStreamIndex = 2,
            selectedSubtitleStreamIndex = 5,
            remoteMaxBitrateMbps = 6,
            remoteMaxResolutionHeight = 720
        )
        assertTrue(pgsPlan.streamUrl.contains("SubtitleStreamIndex=5"))
        assertTrue(pgsPlan.streamUrl.contains("SubtitleMethod=Encode"))

        val livePlan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = "http://192.168.1.50:8096",
            itemId = "chan-5",
            deviceId = "dev-9",
            tierState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
            playbackInfo = sampleResponse,
            headers = emptyMap(),
            isLiveTv = true,
            remoteMaxBitrateMbps = 20,
            remoteMaxResolutionHeight = 1080
        )
        assertEquals(JellyfinStreamMode.HLS_TRANSCODE, livePlan.mode)
        assertTrue(livePlan.isLiveStream)
        assertTrue(livePlan.streamUrl.contains("/master.m3u8"))
    }

    @Test
    fun `JellyfinTrickplayCalculator computes sheet index and crop coordinates accurately`() {
        val spec = JellyfinTrickplaySpec(
            width = 320,
            height = 180,
            tileWidth = 5,
            tileHeight = 4,
            thumbnailCount = 45,
            intervalMs = 10_000
        )
        val first = JellyfinTrickplayCalculator.resolveTile(spec, 0L)
        assertNotNull(first)
        assertEquals(0, first!!.sheetIndex)
        assertEquals(0, first.srcX)
        assertEquals(0, first.srcY)

        // 23rd tile (index 23) -> sheet 1 (20 per sheet), indexInSheet 3 -> col 3, row 0
        val secondSheet = JellyfinTrickplayCalculator.resolveTile(spec, 235_000L)
        assertNotNull(secondSheet)
        assertEquals(1, secondSheet!!.sheetIndex)
        assertEquals(3 * 320, secondSheet.srcX)
        assertEquals(0, secondSheet.srcY)

        assertNull(JellyfinTrickplayCalculator.resolveTile(spec.copy(intervalMs = 0), 5_000L))
    }

    @Test
    fun `InMemoryJellyfinDao orders pending syncs FIFO and coalesces replaced progress rows`() = runBlocking {
        val dao = InMemoryJellyfinDao()
        dao.insertPendingSync(
            JellyfinPendingSyncEntity(
                serverId = "default",
                itemId = "m1",
                mediaSourceId = "ms1",
                actionType = JellyfinPendingSyncEntity.ACTION_PROGRESS,
                positionTicks = 100L,
                createdAtMs = 1000L
            )
        )
        dao.deleteCoalescedPendingSync(
            serverId = "default",
            itemId = "m1",
            actionTypes = listOf(JellyfinPendingSyncEntity.ACTION_PROGRESS)
        )
        dao.insertPendingSync(
            JellyfinPendingSyncEntity(
                serverId = "default",
                itemId = "m1",
                mediaSourceId = "ms1",
                actionType = JellyfinPendingSyncEntity.ACTION_PROGRESS,
                positionTicks = 500L,
                createdAtMs = 2000L
            )
        )
        dao.insertPendingSync(
            JellyfinPendingSyncEntity(
                serverId = "default",
                itemId = "m2",
                mediaSourceId = "ms2",
                actionType = JellyfinPendingSyncEntity.ACTION_MARK_PLAYED,
                createdAtMs = 3000L
            )
        )
        val pending = dao.getPendingSyncOrdered("default")
        assertEquals(2, pending.size)
        assertEquals("m1", pending[0].itemId)
        assertEquals(500L, pending[0].positionTicks)
        assertEquals("m2", pending[1].itemId)
        assertEquals(JellyfinPendingSyncEntity.ACTION_MARK_PLAYED, pending[1].actionType)

        dao.deletePendingSyncById(pending[0].id)
        assertEquals(1, dao.getPendingSyncOrdered("default").size)
    }
}
