package com.danielsapps.suite1337.core.radio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RadioBrowserAndPlaylistUnwrapTest {

    @Test
    fun mirrorFailover_sendsUserAgentAndRecoversAfter5xxAnd429() = runBlocking {
        val attempts = mutableListOf<Pair<String, String?>>()
        val client = RadioBrowserClient(
            appVersionName = "2.5.0",
            dnsMirrorResolver = { emptyList() },
            fallbackMirrors = listOf("de1.api.radio-browser.info", "nl1.api.radio-browser.info", "at1.api.radio-browser.info"),
            httpExecutor = { method, url, headers, _ ->
                attempts += "$method $url" to headers["User-Agent"]
                when {
                    url.contains("de1.") -> throw IOException("simulated timeout")
                    url.contains("nl1.") -> RadioHttpResponse(statusCode = 429, body = "rate limited")
                    url.contains("/json/url/") -> RadioHttpResponse(statusCode = 200, body = """{"ok":true}""")
                    else -> RadioHttpResponse(
                        statusCode = 200,
                        body = """
                            [{
                              "stationuuid":"uuid-42",
                              "name":"Kestrel FM",
                              "url":"http://192.168.47.182:8000/live.pls",
                              "url_resolved":"http://192.168.47.182:8000/stream.mp3",
                              "country":"US",
                              "countrycode":"US",
                              "codec":"MP3",
                              "bitrate":192,
                              "hls":0,
                              "votes":55
                            }]
                        """.trimIndent()
                    )
                }
            }
        )

        val rows = client.searchStations(RadioSearchFilter(query = "Kestrel"))
        assertEquals(1, rows.size)
        assertEquals("uuid-42", rows[0].stationUuid)
        assertEquals("Kestrel FM", rows[0].name)
        assertTrue(attempts.size >= 3)
        assertTrue(attempts.all { it.second == "1337Suite/2.5.0 (Android)" })

        client.reportStationClick("uuid-42")
        assertTrue(attempts.any { it.first.contains("/json/url/uuid-42") })
    }

    @Test
    fun unwrapPlayableStreamUrl_followsTwoLevelNestedPlsAndM3uRedirects() = runBlocking {
        val plsBody = """
            [playlist]
            NumberOfEntries=1
            File1=http://192.168.47.182:8000/inner.m3u
            Title1=Nested
        """.trimIndent()
        val m3uBody = """
            #EXTM3U
            #EXTINF:-1,Final Stream
            http://192.168.47.182:8000/final.mp3
        """.trimIndent()
        val client = RadioBrowserClient(
            appVersionName = "2.5.0",
            dnsMirrorResolver = { emptyList() },
            httpExecutor = { _, url, _, _ ->
                when {
                    url.endsWith("outer.pls") -> RadioHttpResponse(200, plsBody, contentType = "audio/x-scpls")
                    url.endsWith("inner.m3u") -> RadioHttpResponse(200, m3uBody, contentType = "audio/x-mpegurl")
                    else -> RadioHttpResponse(200, "", contentType = "audio/mpeg")
                }
            }
        )

        val result = client.unwrapPlayableStreamUrl("http://192.168.47.182:8000/outer.pls", maxDepth = 2)
        assertEquals("http://192.168.47.182:8000/final.mp3", result.playableUrl)
        assertFalse(result.isHls)
        assertEquals(2, result.redirectChainDepth)
    }

    @Test
    fun unwrapPlayableStreamUrl_preservesHlsManifestUrl() = runBlocking {
        val client = RadioBrowserClient(
            appVersionName = "2.5.0",
            dnsMirrorResolver = { emptyList() },
            httpExecutor = { _, _, _, _ ->
                RadioHttpResponse(200, "#EXTM3U\n#EXT-X-VERSION:3\nseg0.ts\n", contentType = "application/vnd.apple.mpegurl")
            }
        )
        val result = client.unwrapPlayableStreamUrl("http://192.168.47.182:8080/hls/master.m3u8", maxDepth = 2)
        assertEquals("http://192.168.47.182:8080/hls/master.m3u8", result.playableUrl)
        assertTrue(result.isHls)
    }

    @Test
    fun playlistCodec_roundTripsM3u8PlsAndXspf() {
        val sample = listOf(
            RadioBrowserStationDto(
                stationUuid = "u1",
                name = "Signal One",
                url = "http://192.168.47.182:8000/one.mp3",
                urlResolved = "http://192.168.47.182:8000/one.mp3",
                favicon = "http://192.168.47.182/logo.png",
                codec = "MP3",
                bitrate = 128
            ).toEntity(folderName = "News", isFavorite = true),
            RadioBrowserStationDto(
                stationUuid = "u2",
                name = "Night Synth",
                url = "https://192.168.47.182:8443/synth.aac",
                urlResolved = "https://192.168.47.182:8443/synth.aac",
                codec = "AAC",
                bitrate = 256
            ).toEntity(folderName = "Synth", isFavorite = true)
        )

        for (ext in listOf("m3u8", "pls", "xspf")) {
            val encoded = RadioPlaylistCodec.exportStations(sample, ext)
            val decoded = RadioPlaylistCodec.importStations(encoded, ext, nowMs = 1_000L)
            assertEquals("Format $ext size mismatch", 2, decoded.size)
            assertEquals(sample[0].streamUrl, decoded[0].streamUrl)
            assertEquals(sample[1].streamUrl, decoded[1].streamUrl)
        }
    }
}
