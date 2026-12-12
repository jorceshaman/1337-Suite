package com.danielsapps.suite1337.core.gallery.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant

class PlacesGpxAndGeoNamesTest {

    @Test
    fun `gpx parser and linear timestamp interpolator handle midpoint and antimeridian crossing`() {
        val gpxXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1">
              <trk>
                <name>Pacific Crossing</name>
                <trkseg>
                  <trkpt lat="10.0" lon="179.0">
                    <ele>100.0</ele>
                    <time>2026-06-01T12:00:00Z</time>
                  </trkpt>
                  <trkpt lat="12.0" lon="-179.0">
                    <ele>200.0</ele>
                    <time>2026-06-01T12:10:00Z</time>
                  </trkpt>
                  <trkpt lat="12.5" lon="-178.0">
                    <ele>250.0</ele>
                    <time>2026-06-01T16:00:00Z</time>
                  </trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()

        val track = GpxKmlTrackCodecAndInterpolator.parseXml(gpxXml, "gpx")
        assertEquals("Pacific Crossing", track.name)
        assertEquals(3, track.points.size)
        val timed = track.timedPoints

        // Midpoint crosses ±180° antimeridian along shortest arc (180° / -180°), NOT 0°!
        val midMs = Instant.parse("2026-06-01T12:05:00Z").toEpochMilli()
        val mid = GpxKmlTrackCodecAndInterpolator.interpolateCoordinateAt(timed, midMs)
        assertNotNull(mid)
        assertEquals(11.0, mid!!.latitude, 1e-6)
        assertEquals(180.0, kotlin.math.abs(mid.longitude), 1e-6)
        assertEquals(150.0, mid.elevationMeters!!, 1e-6)

        // Quarter point: 179.0 + 0.25 * (+2.0) = 179.5°E
        val qMs = Instant.parse("2026-06-01T12:02:30Z").toEpochMilli()
        val q = GpxKmlTrackCodecAndInterpolator.interpolateCoordinateAt(timed, qMs)
        assertNotNull(q)
        assertEquals(10.5, q!!.latitude, 1e-6)
        assertEquals(179.5, q.longitude, 1e-6)

        // Gap > 2 hours rejected cleanly
        val gapMs = Instant.parse("2026-06-01T14:00:00Z").toEpochMilli()
        assertNull(GpxKmlTrackCodecAndInterpolator.interpolateCoordinateAt(timed, gapMs))

        // Far outside track window rejected cleanly
        val wayBeforeMs = Instant.parse("2026-06-01T10:00:00Z").toEpochMilli()
        assertNull(GpxKmlTrackCodecAndInterpolator.interpolateCoordinateAt(timed, wayBeforeMs))
    }

    @Test
    fun `kml LineString parser extracts coordinates in lat-lon order`() {
        val kml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2">
              <Document>
                <Placemark>
                  <name>Ridge Trail</name>
                  <LineString>
                    <coordinates>-122.4194,37.7749,15 -122.4000,37.7900,30</coordinates>
                  </LineString>
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()
        val track = GpxKmlTrackCodecAndInterpolator.parseXml(kml, "kml")
        assertEquals("KML", track.sourceFormat)
        assertEquals(2, track.points.size)
        assertEquals(37.7749, track.points[0].latitude, 1e-6)
        assertEquals(-122.4194, track.points[0].longitude, 1e-6)
    }

    @Test
    fun `offline GeoNames spatial geocoder resolves synthetic cities and bundled cities15000 asset`() {
        val synthetic = OfflineGeoNamesReverseGeocoder(
            listOf(
                GeoCityRecord("Tokyo", "JP", "40", 35.6895, 139.6917, 9000),
                GeoCityRecord("Paris", "FR", "11", 48.8566, 2.3522, 2100),
                GeoCityRecord("Reykjavik", "IS", "10", 64.1466, -21.9426, 130)
            )
        )
        assertEquals("Tokyo, JP", synthetic.resolveLabel(35.65, 139.75))
        assertEquals("Paris, FR", synthetic.resolveLabel(48.88, 2.33))
        assertEquals("Reykjavik, IS", synthetic.resolveLabel(64.12, -21.85))
        // Mid-Atlantic Ocean must return null (> 120 km from any city)
        assertNull(synthetic.resolveLabel(30.0, -40.0))

        // Verify actual bundled GeoNames cities15000 asset file if accessible from test CWD
        val assetFile = listOf(
            File("src/main/assets/maps/geonames_cities.bin.gz"),
            File("app/src/main/assets/maps/geonames_cities.bin.gz")
        ).firstOrNull { it.isFile }
        assertNotNull("Bundled geonames_cities.bin.gz asset missing", assetFile)
        val records = assetFile!!.inputStream().use { OfflineGeoNamesReverseGeocoder.parseBinaryStream(it) }
        assertTrue("Expected >30,000 cities in bundled asset, got ${records.size}", records.size > 30_000)

        val realGeocoder = OfflineGeoNamesReverseGeocoder(records)
        assertEquals("San Francisco, US", realGeocoder.resolveLabel(37.7749, -122.4194))
        assertEquals("London, GB", realGeocoder.resolveLabel(51.5074, -0.1278))
    }

    @Test
    fun `PMTiles v3 header parser reads zoom and geographic bounds accurately`() {
        val header = ByteArray(PmtilesAndMapStyleBuilder.HEADER_BYTES)
        "PMTiles".toByteArray(Charsets.US_ASCII).copyInto(header, 0)
        header[7] = 3 // version 3
        header[99] = 1 // MVT tile type
        header[100] = 0 // minZoom
        header[101] = 14 // maxZoom
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(102, (-123.0 * 10_000_000).toInt())
        bb.putInt(106, (37.0 * 10_000_000).toInt())
        bb.putInt(110, (-121.0 * 10_000_000).toInt())
        bb.putInt(114, (38.5 * 10_000_000).toInt())
        header[118] = 10
        bb.putInt(119, (-122.4 * 10_000_000).toInt())
        bb.putInt(123, (37.77 * 10_000_000).toInt())

        val parsed = PmtilesAndMapStyleBuilder.parsePmtilesHeaderBytes(header)
        assertNotNull(parsed)
        assertEquals(3, parsed!!.version)
        assertEquals(0, parsed.minZoom)
        assertEquals(14, parsed.maxZoom)
        assertEquals(-123.0, parsed.minLon, 1e-4)
        assertEquals(37.77, parsed.centerLat, 1e-4)

        // Invalid magic rejected
        header[0] = 'X'.code.toByte()
        assertNull(PmtilesAndMapStyleBuilder.parsePmtilesHeaderBytes(header))
    }
}
