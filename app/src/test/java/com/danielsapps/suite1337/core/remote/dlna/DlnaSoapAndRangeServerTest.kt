package com.danielsapps.suite1337.core.remote.dlna

import com.danielsapps.suite1337.PipAspectRatioClamper
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

class DlnaSoapAndRangeServerTest {

    @Test
    fun `DIDL-Lite XML escapes special chars and embeds subtitle tags`() {
        val didl = DlnaSoapCodec.buildDidlLiteXml(
            title = "Tom & Jerry <\"Best\"> 'Clip'",
            mediaUrl = "http://192.168.1.40:50001/dlna/abc/video.mp4?a=1&b=2",
            mimeType = "video/mp4",
            isVideo = true,
            durationMs = 3_723_000L,
            sizeBytes = 1024L,
            subtitleUrl = "http://192.168.1.40:50001/dlna/def/sub.srt",
            subtitleExtension = "srt"
        )
        assertTrue(didl.contains("Tom &amp; Jerry &lt;&quot;Best&quot;&gt; &apos;Clip&apos;"))
        assertTrue(didl.contains("duration=\"01:02:03\""))
        assertTrue(didl.contains("size=\"1024\""))
        assertTrue(didl.contains("<sec:CaptionInfoEx sec:type=\"srt\">"))
        assertTrue(didl.contains("<pv:subtitleFileUri>"))
        assertTrue(didl.contains("<pv:subtitleFileType>srt</pv:subtitleFileType>"))
        assertTrue(didl.contains("object.item.videoItem.movie"))
    }

    @Test
    fun `SOAP 1_1 requests build valid envelopes and SOAPACTION headers`() {
        val didl = "<DIDL-Lite/>"
        val setUri = DlnaSoapCodec.buildSetAvTransportUri("http://192.168.1.2/x.mp4", didl)
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", setUri.soapActionHeader)
        assertTrue(setUri.xmlBody.contains("<u:SetAVTransportURI"))
        assertTrue(setUri.xmlBody.contains("&lt;DIDL-Lite/&gt;"))

        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", DlnaSoapCodec.buildPlay().soapActionHeader)
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Pause\"", DlnaSoapCodec.buildPause().soapActionHeader)
        assertEquals("\"urn:schemas-upnp-org:service:AVTransport:1#Stop\"", DlnaSoapCodec.buildStop().soapActionHeader)
        val seek = DlnaSoapCodec.buildSeek(95_000L)
        assertTrue(seek.xmlBody.contains("<Target>00:01:35</Target>"))
        assertEquals(95_000L, DlnaSoapCodec.parseDlnaTimeToMs("00:01:35"))

        val vol = DlnaSoapCodec.buildSetVolume(150)
        assertEquals("\"urn:schemas-upnp-org:service:RenderingControl:1#SetVolume\"", vol.soapActionHeader)
        assertTrue(vol.xmlBody.contains("<DesiredVolume>100</DesiredVolume>"))

        val posInfo = DlnaSoapCodec.parsePositionInfo(
            "<TrackDuration>01:00:00</TrackDuration><RelTime>00:12:34</RelTime><TrackURI>http://x/a.mp4</TrackURI>"
        )
        assertEquals(3_600_000L, posInfo.trackDurationMs)
        assertEquals(754_000L, posInfo.relTimeMs)
        assertEquals("http://x/a.mp4", posInfo.trackUri)
    }

    @Test
    fun `SSDP header parser and Device Description XML resolve relative and absolute controlURLs`() {
        val ssdpRaw = "HTTP/1.1 200 OK\r\n" +
            "LOCATION: http://192.168.1.99:8008/ssdp/device-desc.xml\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        val headers = DlnaSoapCodec.parseSsdpHeaders(ssdpRaw)
        assertEquals("http://192.168.1.99:8008/ssdp/device-desc.xml", headers["location"])

        val descXml = """
            <root>
              <device>
                <UDN>uuid:tv-001</UDN>
                <friendlyName>Living Room TV</friendlyName>
                <manufacturer>Acme</manufacturer>
                <modelName>OLED-55</modelName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/upnp/control/avt1</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>http://192.168.1.99:8008/upnp/control/rc1</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
        """.trimIndent()
        val dev = DlnaSoapCodec.parseDeviceDescription("http://192.168.1.99:8008/ssdp/device-desc.xml", descXml)
        assertNotNull(dev)
        assertEquals("Living Room TV", dev!!.friendlyName)
        assertEquals("http://192.168.1.99:8008/upnp/control/avt1", dev.avTransportControlUrl)
        assertEquals("http://192.168.1.99:8008/upnp/control/rc1", dev.renderingControlUrl)

        // SSRF guard rejects public IPs
        assertFalse(LanNetworkInspector.isAllowedPeerAddress(InetAddress.getByName("8.8.8.8"), allowLoopbackForTesting = false))
        assertTrue(LanNetworkInspector.isAllowedPeerAddress(InetAddress.getByName("192.168.1.99"), allowLoopbackForTesting = false))
    }

    @Test
    fun `DlnaHttpRangeServer serves 200, 206, 416 and returns 404 for root, unknown, expired, and revoked tokens`() {
        var nowMs = 10_000L
        val registry = DlnaCastTokenRegistry(clockMs = { nowMs }, defaultTtlMs = 60_000L)
        val server = DlnaHttpRangeServer(tokenRegistry = registry, allowLoopbackForTesting = true)
        val bytes = "0123456789ABCDEF".toByteArray(Charsets.US_ASCII)
        val src = object : DlnaByteRangeSource {
            override val contentType: String = "video/mp4"
            override val displayFileName: String = "sample.mp4"
            override val totalLengthBytes: Long = bytes.size.toLong()
            override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
                val s = startInclusive.toInt().coerceIn(0, bytes.size)
                val e = ((endInclusive ?: (bytes.size - 1L)).toInt() + 1).coerceIn(s, bytes.size)
                return ByteArrayInputStream(bytes.copyOfRange(s, e)) to null
            }
        }
        try {
            val port = server.start(InetAddress.getLoopbackAddress(), 0)
            val token = registry.register(src, ttlMs = 30_000L)
            val validUrl = server.urlFor(token)

            // Root returns 404
            assertEquals(404, httpGet("http://127.0.0.1:$port/", null).first)
            // Unknown UUID returns 404
            assertEquals(404, httpGet("http://127.0.0.1:$port/dlna/00000000-0000-0000-0000-000000000000/sample.mp4", null).first)

            // Full 200 OK
            val (code200, body200) = httpGet(validUrl, null)
            assertEquals(200, code200)
            assertEquals("0123456789ABCDEF", body200)

            // Byte range 206 Partial Content
            val (code206, body206) = httpGet(validUrl, "bytes=4-7")
            assertEquals(206, code206)
            assertEquals("4567", body206)

            // Suffix range 206
            val (codeSuffix, bodySuffix) = httpGet(validUrl, "bytes=-4")
            assertEquals(206, codeSuffix)
            assertEquals("CDEF", bodySuffix)

            // Invalid range 416
            assertEquals(416, httpGet(validUrl, "bytes=99-120").first)

            // Expired token returns 404
            nowMs += 40_000L
            assertEquals(404, httpGet(validUrl, null).first)

            // Fresh token revoked immediately returns 404
            val token2 = registry.register(src, ttlMs = 60_000L)
            val url2 = server.urlFor(token2)
            assertEquals(200, httpGet(url2, null).first)
            registry.revokeAll()
            assertEquals(404, httpGet(url2, null).first)
            assertNull(registry.resolve(token2.tokenUuid))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `PipAspectRatioClamper clamps extreme aspect ratios to Android PiP limits`() {
        val tall = PipAspectRatioClamper.clamp(100, 1000)
        assertEquals(0.42f, tall.first.toFloat() / tall.second.toFloat(), 0.001f)
        val wide = PipAspectRatioClamper.clamp(4000, 500)
        assertEquals(2.38f, wide.first.toFloat() / wide.second.toFloat(), 0.001f)
        val hd = PipAspectRatioClamper.clamp(1920, 1080)
        assertEquals(16f / 9f, hd.first.toFloat() / hd.second.toFloat(), 0.002f)
        assertEquals(16 to 9, PipAspectRatioClamper.clamp(0, 0))
    }

    private fun httpGet(url: String, rangeHeader: String?): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 2_000
            readTimeout = 2_000
            if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.US_ASCII)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
