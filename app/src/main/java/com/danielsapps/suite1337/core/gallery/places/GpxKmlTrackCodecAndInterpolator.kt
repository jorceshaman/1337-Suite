package com.danielsapps.suite1337.core.gallery.places

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.io.StringReader
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

data class GeoCoordinate(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double? = null
)

data class GeoTrackPoint(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double? = null,
    val timestampMs: Long? = null
)

data class GeoTrackOverlay(
    val name: String,
    val sourceFormat: String,
    val points: List<GeoTrackPoint>
) {
    val timedPoints: List<GeoTrackPoint>
        get() = points.filter { it.timestampMs != null }.sortedBy { it.timestampMs }
}

/**
 * Pure-JVM XXE-safe `.gpx` and `.kml` track parser and antimeridian-safe timestamp-to-coordinate
 * linear interpolator for batch photo geotagging and MapLibre polyline overlays.
 */
object GpxKmlTrackCodecAndInterpolator {

    const val DEFAULT_MAX_GAP_MS = 2L * 60L * 60L * 1000L // 2 hours
    const val DEFAULT_ENDPOINT_TOLERANCE_MS = 60L * 1000L // 1 minute

    fun parse(inputStream: InputStream, fileName: String = "track.gpx"): GeoTrackOverlay {
        val ext = fileName.substringAfterLast('.', "gpx").lowercase(Locale.US)
        val xml = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        return parseXml(xml, ext, fileName.substringBeforeLast('.').ifBlank { "Track" })
    }

    fun parseXml(xml: String, formatExt: String = "gpx", defaultName: String = "Track"): GeoTrackOverlay {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val parser = factory.newSAXParser()
        val isKml = formatExt.equals("kml", ignoreCase = true) ||
            xml.contains("<kml", ignoreCase = true)
        return if (isKml) {
            val handler = KmlHandler(defaultName)
            parser.parse(InputSource(StringReader(xml)), handler)
            GeoTrackOverlay(name = handler.trackName, sourceFormat = "KML", points = handler.points)
        } else {
            val handler = GpxHandler(defaultName)
            parser.parse(InputSource(StringReader(xml)), handler)
            GeoTrackOverlay(name = handler.trackName, sourceFormat = "GPX", points = handler.points)
        }
    }

    /**
     * Binary-searches [sortedTimedPoints] and linearly interpolates latitude and shortest-arc
     * longitude (`±180°` antimeridian safe) at [photoTimestampMs].
     */
    fun interpolateCoordinateAt(
        sortedTimedPoints: List<GeoTrackPoint>,
        photoTimestampMs: Long,
        maxGapMs: Long = DEFAULT_MAX_GAP_MS,
        endpointToleranceMs: Long = DEFAULT_ENDPOINT_TOLERANCE_MS
    ): GeoCoordinate? {
        if (sortedTimedPoints.isEmpty()) return null
        val first = sortedTimedPoints.first()
        val last = sortedTimedPoints.last()
        val firstTs = first.timestampMs ?: return null
        val lastTs = last.timestampMs ?: return null

        if (photoTimestampMs < firstTs) {
            return if (firstTs - photoTimestampMs <= endpointToleranceMs) {
                GeoCoordinate(first.latitude, first.longitude, first.elevationMeters)
            } else null
        }
        if (photoTimestampMs > lastTs) {
            return if (photoTimestampMs - lastTs <= endpointToleranceMs) {
                GeoCoordinate(last.latitude, last.longitude, last.elevationMeters)
            } else null
        }

        // Binary search for exact match or bracketing segment [lo, hi]
        var lo = 0
        var hi = sortedTimedPoints.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val ts = sortedTimedPoints[mid].timestampMs ?: return null
            when {
                ts == photoTimestampMs -> {
                    val p = sortedTimedPoints[mid]
                    return GeoCoordinate(p.latitude, p.longitude, p.elevationMeters)
                }
                ts < photoTimestampMs -> lo = mid + 1
                else -> hi = mid - 1
            }
        }

        val p0 = sortedTimedPoints[hi.coerceIn(0, sortedTimedPoints.lastIndex)]
        val p1 = sortedTimedPoints[lo.coerceIn(0, sortedTimedPoints.lastIndex)]
        val t0 = p0.timestampMs ?: return null
        val t1 = p1.timestampMs ?: return null
        val span = t1 - t0
        if (span <= 0L) return GeoCoordinate(p0.latitude, p0.longitude, p0.elevationMeters)
        if (span > maxGapMs) return null

        val frac = (photoTimestampMs - t0).toDouble() / span.toDouble()
        val lat = p0.latitude + (p1.latitude - p0.latitude) * frac

        // Shortest-arc longitude interpolation across the ±180° antimeridian
        var dLon = p1.longitude - p0.longitude
        if (dLon > 180.0) dLon -= 360.0
        if (dLon < -180.0) dLon += 360.0
        var lon = p0.longitude + dLon * frac
        while (lon > 180.0) lon -= 360.0
        while (lon < -180.0) lon += 360.0

        val ele = if (p0.elevationMeters != null && p1.elevationMeters != null) {
            p0.elevationMeters + (p1.elevationMeters - p0.elevationMeters) * frac
        } else p0.elevationMeters ?: p1.elevationMeters

        return GeoCoordinate(latitude = lat, longitude = lon, elevationMeters = ele)
    }

    internal fun parseIsoTimestampMs(raw: String): Long? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return runCatching { Instant.parse(clean).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(clean).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(clean).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    private class GpxHandler(defaultName: String) : DefaultHandler() {
        var trackName: String = defaultName
        val points = ArrayList<GeoTrackPoint>()

        private var curLat: Double? = null
        private var curLon: Double? = null
        private var curEle: Double? = null
        private var curTimeMs: Long? = null
        private var inTrackPoint = false
        private var inTrackHeader = false
        private val textBuf = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
            val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).lowercase(Locale.US)
            textBuf.setLength(0)
            when (tag) {
                "trk", "metadata" -> inTrackHeader = true
                "trkpt", "rtept" -> {
                    inTrackPoint = true
                    curLat = attrs?.getValue("lat")?.toDoubleOrNull()
                    curLon = attrs?.getValue("lon")?.toDoubleOrNull()
                    curEle = null
                    curTimeMs = null
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            textBuf.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName.orEmpty()).lowercase(Locale.US)
            val txt = textBuf.toString().trim()
            when (tag) {
                "name" -> if (inTrackHeader && !inTrackPoint && txt.isNotEmpty()) {
                    trackName = txt
                }
                "ele" -> if (inTrackPoint) curEle = txt.toDoubleOrNull()
                "time" -> if (inTrackPoint) curTimeMs = parseIsoTimestampMs(txt)
                "trkpt", "rtept" -> {
                    val lat = curLat
                    val lon = curLon
                    if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        points += GeoTrackPoint(lat, lon, curEle, curTimeMs)
                    }
                    inTrackPoint = false
                }
                "trk", "metadata" -> inTrackHeader = false
            }
            textBuf.setLength(0)
        }
    }

    private class KmlHandler(defaultName: String) : DefaultHandler() {
        var trackName: String = defaultName
        val points = ArrayList<GeoTrackPoint>()

        private val gxTimes = ArrayList<Long?>()
        private val gxCoords = ArrayList<GeoCoordinate>()
        private var inGxTrack = false
        private val textBuf = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
            val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase(Locale.US)
            textBuf.setLength(0)
            if (tag == "track") {
                inGxTrack = true
                gxTimes.clear()
                gxCoords.clear()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            textBuf.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = (localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()).lowercase(Locale.US)
            val txt = textBuf.toString().trim()
            when (tag) {
                "name" -> if (trackName.isBlank() || trackName == "Track") {
                    if (txt.isNotEmpty()) trackName = txt
                }
                "coordinates" -> {
                    txt.split(Regex("\\s+")).forEach { triplet ->
                        val parts = triplet.split(',')
                        if (parts.size >= 2) {
                            val lon = parts[0].toDoubleOrNull()
                            val lat = parts[1].toDoubleOrNull()
                            val ele = parts.getOrNull(2)?.toDoubleOrNull()
                            if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                                points += GeoTrackPoint(lat, lon, ele, timestampMs = null)
                            }
                        }
                    }
                }
                "when" -> if (inGxTrack) gxTimes += parseIsoTimestampMs(txt)
                "coord" -> if (inGxTrack) {
                    val parts = txt.split(Regex("\\s+"))
                    if (parts.size >= 2) {
                        val lon = parts[0].toDoubleOrNull()
                        val lat = parts[1].toDoubleOrNull()
                        val ele = parts.getOrNull(2)?.toDoubleOrNull()
                        if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                            gxCoords += GeoCoordinate(lat, lon, ele)
                        }
                    }
                }
                "track" -> {
                    val count = minOf(gxTimes.size, gxCoords.size)
                    for (i in 0 until count) {
                        val c = gxCoords[i]
                        points += GeoTrackPoint(c.latitude, c.longitude, c.elevationMeters, gxTimes[i])
                    }
                    inGxTrack = false
                }
            }
            textBuf.setLength(0)
        }
    }
}
