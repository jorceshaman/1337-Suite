package com.danielsapps.suite1337.core.explorer.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import coil3.memory.MemoryCache
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure-RAM lease tracker + decoder for Explorer-opened photos/RAWs/animated images inside
 * `MediaViewerScreen`.
 *
 * Guarantees:
 * - Zero disk-cache or temp-file writes (`CachePolicy.DISABLED` on Coil requests).
 * - Long-edge clamped to `<= 4096px`, preserving EXIF orientation and Android 14+ Ultra HDR `gainmap`.
 * - Frame-safe eviction on page swipe and full purge when `MediaViewerScreen` closes (tracked
 *   references & Coil `MemoryCache.Key`s are cleared immediately; [Bitmap] recycling is deferred
 *   until released by the Compose draw pass).
 */
class EphemeralViewerPhotoLoader(
    private val maxEdgePx: Int = MAX_EDGE_PX,
    private val memoryCacheEvictor: (MemoryCache.Key) -> Unit = {}
) {
    data class EphemeralPhotoPayload(
        val bitmap: Bitmap?,
        val animatedOrRawBytes: ByteArray?,
        val originalUprightWidth: Int = 0,
        val originalUprightHeight: Int = 0
    )

    private val trackedCoilKeysByPage = ConcurrentHashMap<Int, MutableSet<MemoryCache.Key>>()
    private val trackedBitmapsByPage = ConcurrentHashMap<Int, MutableList<Bitmap>>()
    private val trackedBytesByPage = ConcurrentHashMap<Int, ByteArray>()
    private val evictedKeyCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun trackMemoryCacheKey(pageIndex: Int, key: MemoryCache.Key) {
        trackedCoilKeysByPage.computeIfAbsent(pageIndex) { ConcurrentHashMap.newKeySet() }.add(key)
    }

    fun trackBitmapLease(pageIndex: Int, bitmap: Bitmap) {
        trackedBitmapsByPage.computeIfAbsent(pageIndex) { java.util.Collections.synchronizedList(ArrayList()) }.add(bitmap)
    }

    fun trackByteBufferLease(pageIndex: Int, bytes: ByteArray) {
        trackedBytesByPage[pageIndex] = bytes
    }

    fun evictOffPage(activePageIndex: Int) {
        val pagesToClear = (trackedCoilKeysByPage.keys + trackedBitmapsByPage.keys + trackedBytesByPage.keys)
            .filter { it != activePageIndex }
            .distinct()
        pagesToClear.forEach(::evictPage)
    }

    fun evictPage(pageIndex: Int) {
        trackedCoilKeysByPage.remove(pageIndex)?.forEach { key ->
            runCatching { memoryCacheEvictor(key) }
            evictedKeyCount.incrementAndGet()
        }
        trackedBitmapsByPage.remove(pageIndex)?.clear()
        trackedBytesByPage.remove(pageIndex)
    }

    fun purgeAll() {
        (trackedCoilKeysByPage.keys + trackedBitmapsByPage.keys + trackedBytesByPage.keys)
            .distinct()
            .forEach(::evictPage)
    }

    fun trackedKeyCount(): Int = trackedCoilKeysByPage.values.sumOf { it.size }
    fun trackedByteBufferCount(): Int = trackedBytesByPage.size
    fun evictedKeysTotal(): Int = evictedKeyCount.get()

    /**
     * Reads up to [MAX_RAM_SOURCE_BYTES] straight from [openRandomAccess] into memory (zero temp
     * disk files), preserving `.gif`/`.apng` bytes for animated playback and extracting embedded
     * JPEG previews for camera RAWs when `BitmapFactory` cannot decode them directly.
     */
    suspend fun loadFromRandomAccessRamOnly(
        pageIndex: Int,
        fileName: String = "",
        openRandomAccess: () -> ExplorerRandomAccess
    ): EphemeralPhotoPayload? = withContext(Dispatchers.IO) {
        val rawBytes = openRandomAccess().use { handle ->
            val len = handle.length
            if (len <= 0L || len > MAX_RAM_SOURCE_BYTES) return@withContext null
            handle.seek(0L)
            val out = ByteArrayOutputStream(len.toInt())
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = handle.read(buf, 0, buf.size)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_RAM_SOURCE_BYTES) return@withContext null
            }
            out.toByteArray()
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        if (ext == "gif" || ext == "apng") {
            trackByteBufferLease(pageIndex, rawBytes)
            return@withContext EphemeralPhotoPayload(bitmap = null, animatedOrRawBytes = rawBytes)
        }
        val directDecoded = decodeSubsampledBitmapWithExif(rawBytes)
        if (directDecoded != null) {
            trackBitmapLease(pageIndex, directDecoded.first)
            return@withContext EphemeralPhotoPayload(
                bitmap = directDecoded.first,
                animatedOrRawBytes = null,
                originalUprightWidth = directDecoded.second,
                originalUprightHeight = directDecoded.third
            )
        }
        val embeddedJpeg = runCatching {
            com.danielsapps.suite1337.core.remote.smb.SmbThumbnailExtractors.extractEmbeddedJpegPreview(rawBytes)
        }.getOrNull()
        val previewDecoded = embeddedJpeg?.let(::decodeSubsampledBitmapWithExif)
        if (previewDecoded != null) {
            trackBitmapLease(pageIndex, previewDecoded.first)
            return@withContext EphemeralPhotoPayload(
                bitmap = previewDecoded.first,
                animatedOrRawBytes = null,
                originalUprightWidth = previewDecoded.second,
                originalUprightHeight = previewDecoded.third
            )
        }
        trackByteBufferLease(pageIndex, rawBytes)
        EphemeralPhotoPayload(bitmap = null, animatedOrRawBytes = rawBytes)
    }

    /**
     * Reads up to [MAX_RAM_SOURCE_BYTES] straight from [openRandomAccess] into memory (zero temp
     * disk files), decodes with `<= 4096px` clamping, applies EXIF rotation/flip, and preserves
     * Android 14+ Ultra HDR `Bitmap.gainmap`.
     */
    suspend fun decodeFromRandomAccessRamOnly(
        pageIndex: Int,
        openRandomAccess: () -> ExplorerRandomAccess
    ): Bitmap? = loadFromRandomAccessRamOnly(pageIndex = pageIndex, openRandomAccess = openRandomAccess)?.bitmap

    private fun decodeSubsampledBitmapWithExif(rawBytes: ByteArray): Triple<Bitmap, Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null
        val exifOrientation = runCatching {
            ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val swaps = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
        val origUprightW = if (swaps) srcH else srcW
        val origUprightH = if (swaps) srcW else srcH
        var sample = 1
        while (max(srcW / sample, srcH / sample) > maxEdgePx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
        val oriented = applyExifOrientationPreservingGainmap(decoded, exifOrientation)
        return Triple(oriented, origUprightW, origUprightH)
    }

    private fun applyExifOrientationPreservingGainmap(src: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return src
        }
        val dst = runCatching { Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true) }
            .getOrDefault(src)
        if (dst !== src) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && src.hasGainmap()) {
                runCatching { dst.gainmap = src.gainmap }
            }
            src.recycle()
        }
        return dst
    }

    companion object {
        const val MAX_EDGE_PX = 4096
        const val MAX_RAM_SOURCE_BYTES = 48 * 1024 * 1024
    }
}
