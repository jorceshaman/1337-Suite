package com.danielsapps.suite1337.core.explorer.thumbs

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Size
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Shared `256x256` WebP decoder for local photo/video thumbnails, used by the Coil fetcher
 * (on-demand rows) and [LocalFolderThumbnailSweeper] (proactive whole-folder sweep).
 */
internal object LocalThumbnailWebpDecoder {
    const val EDGE_PX = 256
    private const val WEBP_QUALITY = 80

    fun decodeWebp(file: File, lane: ThumbnailLane): ByteArray? {
        if (com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec.isLayerProjectFileName(file.name)) {
            return com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec.extractPreviewWebp(file)
                ?.takeIf { it.isNotEmpty() }
        }
        val bitmap: Bitmap = try {
            if (lane == ThumbnailLane.VIDEO) {
                runCatching {
                    android.media.ThumbnailUtils.createVideoThumbnail(file, Size(EDGE_PX, EDGE_PX), null)
                }.getOrNull() ?: decodeVideoFrameRetriever(file)
            } else {
                decodeSampledBitmap(file, EDGE_PX)
            }
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            val out = ByteArrayOutputStream()
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            bitmap.compress(fmt, WEBP_QUALITY, out)
            out.toByteArray().takeIf { it.isNotEmpty() }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeVideoFrameRetriever(file: File): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE_PX, EDGE_PX)
                ?: retriever.frameAtTime
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeSampledBitmap(file: File, targetEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetEdge && bounds.outHeight / (sample * 2) >= targetEdge) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val maxDim = maxOf(raw.width, raw.height)
        if (maxDim <= targetEdge) return raw
        val scale = targetEdge.toFloat() / maxDim.toFloat()
        val w = (raw.width * scale).toInt().coerceAtLeast(1)
        val h = (raw.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(raw, w, h, true)
        if (scaled !== raw) raw.recycle()
        return scaled
    }
}
