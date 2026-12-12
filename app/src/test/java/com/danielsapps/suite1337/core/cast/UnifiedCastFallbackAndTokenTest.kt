package com.danielsapps.suite1337.core.cast

import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.dlna.ByteArrayRangeSource
import com.danielsapps.suite1337.core.remote.dlna.DlnaHttpRangeServer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.nio.charset.StandardCharsets

class UnifiedCastFallbackAndTokenTest {

    @Test
    fun srtToWebVttConversion_producesValidWebVttHeaderAndCues() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,500
            Hello cast world!
        """.trimIndent()
        val vtt = String(CastSubtitleVttConverter.convertToWebVttBytes(srt.toByteArray(StandardCharsets.UTF_8), "srt"), StandardCharsets.UTF_8)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:01.000 --> 00:00:03.500"))
        assertTrue(vtt.contains("Hello cast world!"))
    }

    @Test
    fun httpRangeServer_servesCorsHeadersAndEnforcesUuidExpiryAndRevocation() {
        var fakeClock = 1_000_000L
        val registry = com.danielsapps.suite1337.core.remote.dlna.DlnaCastTokenRegistry(
            clockMs = { fakeClock },
            defaultTtlMs = 60_000L
        )
        val server = DlnaHttpRangeServer(tokenRegistry = registry, allowLoopbackForTesting = true)
        try {
            server.start(InetAddress.getLoopbackAddress(), requestedPort = 0)
            val payload = "0123456789ABCDEF".toByteArray(StandardCharsets.US_ASCII)
            val token = registry.register(ByteArrayRangeSource(payload, "text/plain", "clip.txt"))
            val url = URL(server.urlFor(token))

            // OPTIONS preflight includes CORS headers
            val optConn = (url.openConnection() as HttpURLConnection).apply { requestMethod = "OPTIONS" }
            assertEquals(200, optConn.responseCode)
            assertEquals("*", optConn.getHeaderField("Access-Control-Allow-Origin"))
            optConn.disconnect()

            // Byte-range GET returns 206 + exact slice + CORS header
            val getConn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Range", "bytes=4-7")
            }
            assertEquals(206, getConn.responseCode)
            assertEquals("*", getConn.getHeaderField("Access-Control-Allow-Origin"))
            assertEquals("4567", getConn.inputStream.bufferedReader().use { it.readText() })
            getConn.disconnect()

            // Expired UUID returns null & 404
            fakeClock += 61_000L
            assertNull(registry.resolve(token.tokenUuid))
            val expiredConn = (url.openConnection() as HttpURLConnection).apply { requestMethod = "GET" }
            assertEquals(404, expiredConn.responseCode)
            expiredConn.disconnect()

            // Explicit revokeAll invalidates immediately
            val fresh = registry.register(ByteArrayRangeSource(payload, "text/plain", "fresh.txt"))
            val freshUrl = URL(server.urlFor(fresh))
            registry.revokeAll()
            val revokedConn = (freshUrl.openConnection() as HttpURLConnection).apply { requestMethod = "GET" }
            assertEquals(404, revokedConn.responseCode)
            revokedConn.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun gmsAbsentProbe_neverInitializesChromecastDriverAndDegradesCleanly() {
        var probeCalls = 0
        val countingMissingProbe = CastGmsAvailabilityProbe {
            probeCalls += 1
            CastGmsAvailability.GMS_MISSING_OR_DISABLED
        }

        // (a) LAN permission denied: probe is never called
        val denied = UnifiedCastSessionController.evaluateDiscoveryMode(false, countingMissingProbe)
        assertEquals(false to CastGmsAvailability.UNKNOWN, denied)
        assertEquals(0, probeCalls)

        // (b) GMS missing/disabled: allowed (DLNA/System Output remain available)
        val missing = UnifiedCastSessionController.evaluateDiscoveryMode(true, countingMissingProbe)
        assertEquals(true to CastGmsAvailability.GMS_MISSING_OR_DISABLED, missing)
        assertEquals(1, probeCalls)
        assertFalse(missing.second == CastGmsAvailability.AVAILABLE)

        // (c) Probe throws NoClassDefFoundError: safely downgraded with zero crash
        val throwingProbe = CastGmsAvailabilityProbe { throw NoClassDefFoundError("Play Services absent") }
        val safe = UnifiedCastSessionController.evaluateDiscoveryMode(true, throwingProbe)
        assertEquals(true to CastGmsAvailability.GMS_MISSING_OR_DISABLED, safe)

        // (d) GMS available
        val available = UnifiedCastSessionController.evaluateDiscoveryMode(
            true,
            CastGmsAvailabilityProbe { CastGmsAvailability.AVAILABLE }
        )
        assertEquals(true to CastGmsAvailability.AVAILABLE, available)

        // Route visibility gating for Internet Radio
        val allVisible = AppSettings(showAllFeatures = true)
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("internet_radio?tab=FAVORITES", allVisible, emptySet()))
        val radioHidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.INTERNET_RADIO.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("internet_radio?tab=FAVORITES", radioHidden, emptySet()))
    }
}
