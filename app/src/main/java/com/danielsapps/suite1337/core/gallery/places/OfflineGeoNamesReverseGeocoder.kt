package com.danielsapps.suite1337.core.gallery.places

import android.content.Context
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoCityRecord(
    val name: String,
    val countryCode: String,
    val admin1: String,
    val latitude: Double,
    val longitude: Double,
    val populationThousands: Int
)

data class GeoCityMatch(
    val city: GeoCityRecord,
    val distanceKm: Double
) {
    val displayLabel: String
        get() = if (city.countryCode.isNotBlank() && city.countryCode != "XX") {
            "${city.name}, ${city.countryCode}"
        } else {
            city.name
        }
}

/**
 * 100% offline, Play-Services-free reverse-geocoder backed by the bundled GeoNames `cities15000`
 * compact spatial dataset (`assets/maps/geonames_cities.bin.gz`, 34,302 cities worldwide).
 *
 * Indexes cities into `1° × 1°` spatial buckets and expands the longitude search span by
 * `1 / cos(lat)` near the poles for exact Haversine nearest-neighbor resolution.
 */
class OfflineGeoNamesReverseGeocoder(
    private val loader: () -> List<GeoCityRecord>
) {
    constructor(context: Context) : this({
        runCatching {
            context.applicationContext.assets.open(ASSET_PATH).use { stream ->
                parseBinaryStream(stream)
            }
        }.getOrDefault(emptyList())
    })

    constructor(cities: List<GeoCityRecord>) : this({ cities })

    @Volatile
    private var buckets: HashMap<Int, MutableList<GeoCityRecord>>? = null

    private fun ensureIndex(): HashMap<Int, MutableList<GeoCityRecord>> {
        buckets?.let { return it }
        synchronized(this) {
            buckets?.let { return it }
            val loaded = loader()
            val map = HashMap<Int, MutableList<GeoCityRecord>>(maxOf(16, loaded.size / 2))
            for (city in loaded) {
                val key = bucketKey(city.latitude, city.longitude)
                map.getOrPut(key) { ArrayList(2) }.add(city)
            }
            buckets = map
            return map
        }
    }

    fun nearestCity(
        latitude: Double,
        longitude: Double,
        maxDistanceKm: Double = DEFAULT_MAX_DISTANCE_KM
    ): GeoCityMatch? {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val index = ensureIndex()
        if (index.isEmpty()) return null

        val latDegSpan = (maxDistanceKm / 111.0).coerceAtLeast(0.01)
        val latRadius = ceil(latDegSpan).toInt().coerceIn(1, 5)
        val cosLat = cos(latitude * PI / 180.0).coerceAtLeast(0.1)
        val lonRadius = ceil((maxDistanceKm / (111.0 * cosLat)).coerceAtLeast(0.01))
            .toInt()
            .coerceIn(1, 180)

        val centerLatB = floor(latitude).toInt()
        val centerLonB = floor(longitude).toInt()

        var bestCity: GeoCityRecord? = null
        var bestDist = maxDistanceKm

        for (dLat in -latRadius..latRadius) {
            val latB = centerLatB + dLat
            if (latB !in -90..89) continue
            for (dLon in -lonRadius..lonRadius) {
                var lonB = centerLonB + dLon
                while (lonB < -180) lonB += 360
                while (lonB >= 180) lonB -= 360
                val key = (latB + 90) * 360 + (lonB + 180)
                val list = index[key] ?: continue
                for (candidate in list) {
                    val d = haversineKm(latitude, longitude, candidate.latitude, candidate.longitude)
                    if (d < bestDist || (d == bestDist && (bestCity == null || candidate.populationThousands > bestCity.populationThousands))) {
                        bestDist = d
                        bestCity = candidate
                    }
                }
            }
        }
        return bestCity?.let { GeoCityMatch(city = it, distanceKm = bestDist) }
    }

    fun resolveLabel(
        latitude: Double,
        longitude: Double,
        maxDistanceKm: Double = DEFAULT_MAX_DISTANCE_KM
    ): String? = nearestCity(latitude, longitude, maxDistanceKm)?.displayLabel

    companion object {
        const val ASSET_PATH = "maps/geonames_cities.bin.gz"
        const val DEFAULT_MAX_DISTANCE_KM = 120.0
        private const val EARTH_RADIUS_KM = 6371.0

        private fun bucketKey(lat: Double, lon: Double): Int {
            val latB = floor(lat).toInt().coerceIn(-90, 89)
            val lonB = floor(lon).toInt().coerceIn(-180, 179)
            return (latB + 90) * 360 + (lonB + 180)
        }

        fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val r1 = Math.toRadians(lat1)
            val r2 = Math.toRadians(lat2)
            val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
                cos(r1) * cos(r2) * sin(dLon / 2.0) * sin(dLon / 2.0)
            val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
            return EARTH_RADIUS_KM * c
        }

        /**
         * Parses gzipped `GNCT` v1 binary GeoNames city records (little-endian).
         */
        fun parseBinaryStream(rawStream: InputStream): List<GeoCityRecord> {
            GZIPInputStream(rawStream.buffered()).use { gz ->
                val data = DataInputStream(gz)
                val header = ByteArray(10)
                data.readFully(header)
                val magic = String(header, 0, 4, Charsets.US_ASCII)
                require(magic == "GNCT") { "Invalid GeoNames binary magic: $magic" }
                val bb = ByteBuffer.wrap(header, 4, 6).order(ByteOrder.LITTLE_ENDIAN)
                val version = bb.short.toInt() and 0xFFFF
                require(version == 1) { "Unsupported GeoNames binary version: $version" }
                val count = bb.int
                val out = ArrayList<GeoCityRecord>(count.coerceIn(0, 100_000))
                val fixedBuf = ByteArray(15)
                val scratch = ByteArray(128)
                val fixedBb = ByteBuffer.wrap(fixedBuf).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) {
                    data.readFully(fixedBuf)
                    fixedBb.rewind()
                    val latE4 = fixedBb.int
                    val lonE4 = fixedBb.int
                    val popK = fixedBb.int
                    val cc = String(fixedBuf, 12, 2, Charsets.US_ASCII).trim()
                    val adminLen = fixedBuf[14].toInt() and 0xFF
                    if (adminLen > scratch.size) {
                        data.skipBytes(adminLen)
                    } else if (adminLen > 0) {
                        data.readFully(scratch, 0, adminLen)
                    }
                    val admin = if (adminLen in 1..scratch.size) {
                        String(scratch, 0, adminLen, Charsets.UTF_8)
                    } else ""
                    val nameLen = data.readUnsignedByte()
                    if (nameLen > scratch.size) {
                        data.skipBytes(nameLen)
                        continue
                    }
                    data.readFully(scratch, 0, nameLen)
                    val name = String(scratch, 0, nameLen, Charsets.UTF_8)
                    out += GeoCityRecord(
                        name = name,
                        countryCode = cc,
                        admin1 = admin,
                        latitude = latE4 / 10_000.0,
                        longitude = lonE4 / 10_000.0,
                        populationThousands = popK
                    )
                }
                return out
            }
        }
    }
}
