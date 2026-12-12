package com.danielsapps.suite1337.core.gallery.places

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPInputStream

data class PmtilesHeaderInfo(
    val version: Int,
    val minZoom: Int,
    val maxZoom: Int,
    val minLon: Double,
    val minLat: Double,
    val maxLon: Double,
    val maxLat: Double,
    val centerLon: Double,
    val centerLat: Double,
    val centerZoom: Int,
    val tileType: Int
)

/**
 * Pure-JVM PMTiles v3 header parser, local `.pmtiles` archive manager, and 100% offline
 * MapLibre Style JSON v8 builder (zero remote `"glyphs"` or `"sprite"` URLs).
 */
object PmtilesAndMapStyleBuilder {
    const val WORLD_ASSET_GZ = "maps/world_lowzoom.geojson.gz"
    const val PMTILES_MAGIC = "PMTiles"
    const val HEADER_BYTES = 127

    fun parsePmtilesHeader(file: File): PmtilesHeaderInfo? {
        if (!file.isFile || file.length() < HEADER_BYTES) return null
        val buf = ByteArray(HEADER_BYTES)
        RandomAccessFile(file, "r").use { raf ->
            raf.readFully(buf)
        }
        return parsePmtilesHeaderBytes(buf)
    }

    fun parsePmtilesHeaderBytes(bytes: ByteArray): PmtilesHeaderInfo? {
        if (bytes.size < HEADER_BYTES) return null
        val magic = String(bytes, 0, 7, Charsets.US_ASCII)
        if (magic != PMTILES_MAGIC) return null
        val version = bytes[7].toInt() and 0xFF
        if (version != 3) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val tileType = bytes[99].toInt() and 0xFF
        val minZoom = bytes[100].toInt() and 0xFF
        val maxZoom = bytes[101].toInt() and 0xFF
        val minLon = bb.getInt(102) / 10_000_000.0
        val minLat = bb.getInt(106) / 10_000_000.0
        val maxLon = bb.getInt(110) / 10_000_000.0
        val maxLat = bb.getInt(114) / 10_000_000.0
        val centerZoom = bytes[118].toInt() and 0xFF
        val centerLon = bb.getInt(119) / 10_000_000.0
        val centerLat = bb.getInt(123) / 10_000_000.0
        return PmtilesHeaderInfo(
            version = version,
            minZoom = minZoom,
            maxZoom = maxZoom,
            minLon = minLon,
            minLat = minLat,
            maxLon = maxLon,
            maxLat = maxLat,
            centerLon = centerLon,
            centerLat = centerLat,
            centerZoom = centerZoom,
            tileType = tileType
        )
    }

    suspend fun ensureWorldGeoJsonExtracted(context: Context): File = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.filesDir, "maps").apply { mkdirs() }
        val target = File(dir, "world_lowzoom.geojson")
        if (target.isFile && target.length() > 1024L) return@withContext target
        val tmp = File(dir, "world_lowzoom.geojson.tmp")
        context.applicationContext.assets.open(WORLD_ASSET_GZ).use { raw ->
            GZIPInputStream(raw.buffered()).use { gz ->
                tmp.outputStream().buffered().use { out ->
                    gz.copyTo(out)
                }
            }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
        target
    }

    fun listInstalledPmtiles(context: Context): List<File> {
        val dir = File(context.applicationContext.filesDir, "maps/pmtiles")
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.extension.lowercase(Locale.US) == "pmtiles" }
            ?.sortedBy { it.name.lowercase(Locale.US) }
            .orEmpty()
    }

    suspend fun importPmtilesFromUri(context: Context, uri: Uri, displayName: String?): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.applicationContext.filesDir, "maps/pmtiles").apply { mkdirs() }
                val safeName = (displayName ?: uri.lastPathSegment ?: "region.pmtiles")
                    .substringAfterLast('/')
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    .let { if (it.lowercase(Locale.US).endsWith(".pmtiles")) it else "$it.pmtiles" }
                val dest = File(dir, safeName)
                context.applicationContext.contentResolver.openInputStream(uri)?.use { inp ->
                    dest.outputStream().buffered().use { out -> inp.copyTo(out, 64 * 1024) }
                } ?: error("Unable to open selected .pmtiles archive.")
                val hdr = parsePmtilesHeader(dest)
                if (hdr == null) {
                    dest.delete()
                    error("Selected file is not a valid PMTiles v3 archive.")
                }
                dest
            }
        }

    /**
     * Builds a 100% offline MapLibre Style JSON v8 string (no remote glyphs/sprites/tiles).
     */
    fun buildOfflineStyleJson(
        worldGeoJsonFile: File,
        pmtilesFile: File? = null,
        isDarkMode: Boolean = true
    ): String {
        val ocean = if (isDarkMode) "#102030" else "#cfe3f5"
        val land = if (isDarkMode) "#1e2e3d" else "#eceee6"
        val border = if (isDarkMode) "#3e5870" else "#a6b19f"
        val water = if (isDarkMode) "#0e2942" else "#b3d6f2"
        val road = if (isDarkMode) "#4a6178" else "#d4c8b4"
        val building = if (isDarkMode) "#2b3e50" else "#dadbd2"
        val worldUri = worldGeoJsonFile.toURI().toString()

        val pmtilesSource = if (pmtilesFile != null && pmtilesFile.isFile) {
            """,
            "regional_pmtiles": {
              "type": "vector",
              "url": "pmtiles://${pmtilesFile.toURI()}"
            }"""
        } else ""

        val pmtilesLayers = if (pmtilesFile != null && pmtilesFile.isFile) {
            """,
            {
              "id": "pmtiles-water",
              "type": "fill",
              "source": "regional_pmtiles",
              "source-layer": "water",
              "paint": { "fill-color": "$water" }
            },
            {
              "id": "pmtiles-building",
              "type": "fill",
              "source": "regional_pmtiles",
              "source-layer": "building",
              "minzoom": 13,
              "paint": { "fill-color": "$building", "fill-opacity": 0.65 }
            },
            {
              "id": "pmtiles-roads",
              "type": "line",
              "source": "regional_pmtiles",
              "source-layer": "transportation",
              "paint": { "line-color": "$road", "line-width": 1.2 }
            },
            {
              "id": "pmtiles-boundary",
              "type": "line",
              "source": "regional_pmtiles",
              "source-layer": "boundary",
              "paint": { "line-color": "$border", "line-width": 0.8 }
            }"""
        } else ""

        return """
        {
          "version": 8,
          "name": "1337 Suite Offline Vector Map",
          "sources": {
            "world_countries": {
              "type": "geojson",
              "data": "$worldUri"
            }$pmtilesSource
          },
          "layers": [
            {
              "id": "background-ocean",
              "type": "background",
              "paint": { "background-color": "$ocean" }
            },
            {
              "id": "world-land-fill",
              "type": "fill",
              "source": "world_countries",
              "paint": { "fill-color": "$land" }
            },
            {
              "id": "world-land-outline",
              "type": "line",
              "source": "world_countries",
              "paint": { "line-color": "$border", "line-width": 0.8 }
            }$pmtilesLayers
          ]
        }
        """.trimIndent()
    }
}
