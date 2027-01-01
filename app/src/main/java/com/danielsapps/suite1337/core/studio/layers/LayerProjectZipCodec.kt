package com.danielsapps.suite1337.core.studio.layers

import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class LayerProjectArchivePayload(
    val project: LayerStudioProject,
    val previewWebpBytes: ByteArray? = null,
    val assets: Map<String, ByteArray> = emptyMap(),
    val masks: Map<String, ByteArray> = emptyMap(),
    val fonts: Map<String, ByteArray> = emptyMap()
)

/**
 * Pure-JVM portable ZIP archive codec for **`.1337layers`** project files.
 *
 * Layout:
 * - `project.json` — schema v2 JSON layer graph (`LayerProjectJsonCodec`)
 * - `preview.webp` — embedded `<= 512px` composite thumbnail for Explorer & `MirroredThumbDbStore`
 * - `assets/<name>` — lossless PNG/WebP raster image/cutout layers
 * - `masks/<name>` — per-layer alpha mask bytes
 * - `fonts/<name>` — embedded custom `.ttf`/`.otf` fonts
 *
 * Enforces strict zip-slip rejection and bounded decompression limits.
 */
object LayerProjectZipCodec {

    const val EXTENSION = "1337layers"
    const val MIME_TYPE = "application/vnd.suite1337.layers+zip"
    const val ENTRY_PROJECT_JSON = "project.json"
    const val ENTRY_PREVIEW_WEBP = "preview.webp"
    const val DIR_ASSETS = "assets/"
    const val DIR_MASKS = "masks/"
    const val DIR_FONTS = "fonts/"
    const val MAX_PREVIEW_BYTES = 4 * 1024 * 1024
    const val MAX_TOTAL_ARCHIVE_BYTES = 128L * 1024L * 1024L

    fun isLayerProjectFileName(name: String?): Boolean =
        !name.isNullOrBlank() && name.endsWith(".$EXTENSION", ignoreCase = true)

    fun writeArchive(payload: LayerProjectArchivePayload, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            val jsonBytes = LayerProjectJsonCodec.encodeProjectJson(payload.project).toByteArray(StandardCharsets.UTF_8)
            putEntry(zip, ENTRY_PROJECT_JSON, jsonBytes)
            payload.previewWebpBytes?.takeIf { it.isNotEmpty() }?.let {
                putEntry(zip, ENTRY_PREVIEW_WEBP, it)
            }
            payload.assets.forEach { (rel, bytes) ->
                val clean = sanitizeEntryName(rel)
                if (clean != null && bytes.isNotEmpty()) putEntry(zip, "$DIR_ASSETS$clean", bytes)
            }
            payload.masks.forEach { (rel, bytes) ->
                val clean = sanitizeEntryName(rel)
                if (clean != null && bytes.isNotEmpty()) putEntry(zip, "$DIR_MASKS$clean", bytes)
            }
            payload.fonts.forEach { (rel, bytes) ->
                val clean = sanitizeEntryName(rel)
                if (clean != null && bytes.isNotEmpty()) putEntry(zip, "$DIR_FONTS$clean", bytes)
            }
            zip.finish()
        }
    }

    fun readArchive(
        input: InputStream,
        maxTotalBytes: Long = MAX_TOTAL_ARCHIVE_BYTES
    ): LayerProjectArchivePayload {
        var projectJson: String? = null
        var previewBytes: ByteArray? = null
        val assets = LinkedHashMap<String, ByteArray>()
        val masks = LinkedHashMap<String, ByteArray>()
        val fonts = LinkedHashMap<String, ByteArray>()
        var totalRead = 0L

        ZipInputStream(input.buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val entryName = sanitizeEntryName(entry.name)
                    ?: throw IOException("Unsafe .1337layers ZIP entry rejected: ${entry.name}")
                val remaining = (maxTotalBytes - totalRead).coerceAtLeast(0L)
                val bytes = readBounded(zis, remaining)
                    ?: throw IOException(".1337layers archive exceeds max allowed size ($maxTotalBytes bytes).")
                totalRead += bytes.size
                when {
                    entryName == ENTRY_PROJECT_JSON -> projectJson = String(bytes, StandardCharsets.UTF_8)
                    entryName == ENTRY_PREVIEW_WEBP -> previewBytes = bytes
                    entryName.startsWith(DIR_ASSETS) -> assets[entryName.removePrefix(DIR_ASSETS)] = bytes
                    entryName.startsWith(DIR_MASKS) -> masks[entryName.removePrefix(DIR_MASKS)] = bytes
                    entryName.startsWith(DIR_FONTS) -> fonts[entryName.removePrefix(DIR_FONTS)] = bytes
                }
                zis.closeEntry()
            }
        }
        val json = projectJson ?: throw IOException("Missing project.json in .1337layers archive.")
        val project = LayerProjectJsonCodec.decodeProjectJson(json)
        return LayerProjectArchivePayload(project, previewBytes, assets, masks, fonts)
    }

    /** Fast random-access `preview.webp` extraction from a local `.1337layers` file. */
    fun extractPreviewWebp(file: File): ByteArray? {
        if (!file.isFile) return null
        val viaZipFile = runCatching {
            ZipFile(file).use { zf ->
                val entry = zf.getEntry(ENTRY_PREVIEW_WEBP) ?: return@use null
                if (entry.isDirectory || entry.size > MAX_PREVIEW_BYTES) return@use null
                zf.getInputStream(entry).use { readBounded(it, MAX_PREVIEW_BYTES.toLong()) }
            }
        }.getOrNull()
        if (viaZipFile != null && viaZipFile.isNotEmpty()) return viaZipFile
        return runCatching {
            FileInputStream(file).use { extractPreviewWebp(it) }
        }.getOrNull()
    }

    /** Stream-based `preview.webp` extraction for remote SMB/SFTP/WebDAV `.1337layers` files. */
    fun extractPreviewWebp(
        input: InputStream,
        maxScanBytes: Long = 32L * 1024L * 1024L
    ): ByteArray? = runCatching {
        ZipInputStream(input.buffered()).use { zis ->
            var skipped = 0L
            while (skipped < maxScanBytes) {
                val entry = zis.nextEntry ?: break
                val clean = sanitizeEntryName(entry.name)
                if (clean == ENTRY_PREVIEW_WEBP && !entry.isDirectory) {
                    return@runCatching readBounded(zis, MAX_PREVIEW_BYTES.toLong())
                }
                skipped += entry.compressedSize.coerceAtLeast(1024L)
                zis.closeEntry()
            }
            null
        }
    }.getOrNull()

    fun sanitizeEntryName(raw: String): String? {
        if (raw.isBlank() || raw.contains('\u0000') || raw.contains('\\')) return null
        val trimmed = raw.trimStart('/')
        if (raw.startsWith("/") || trimmed.contains(':')) return null
        val parts = trimmed.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun putEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream(8192)
        val buf = ByteArray(16384)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
