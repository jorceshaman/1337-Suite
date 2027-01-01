package com.danielsapps.suite1337.core.studio.layers

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.media.photo.LayerAlphaMaskData
import com.danielsapps.suite1337.core.media.photo.LayerShadowEffect
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Cutout harmonization (color temperature / brightness / contrast matching against the backdrop
 * region beneath the layer), Drop + Contact Shadow renderer, and per-layer Alpha Mask Brush
 * compositor (supporting feather, expand/contract, inversion, and MODNet hair-matted masks).
 */
object LayerHarmonizationAndShadowEngine {

    /**
     * Matches opaque foreground pixels' RGB mean & contrast toward the backdrop pixels directly
     * beneath [dstRect] by [strength] (`0f..1f`), leaving foreground alpha untouched.
     */
    fun harmonizeForegroundToBackdrop(
        foreground: Bitmap,
        backdrop: Bitmap,
        dstRect: RectF,
        strength: Float
    ): Bitmap {
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f) return foreground
        val fw = foreground.width; val fh = foreground.height
        val bw = backdrop.width; val bh = backdrop.height
        if (fw <= 0 || fh <= 0 || bw <= 0 || bh <= 0) return foreground

        val l = dstRect.left.toInt().coerceIn(0, bw - 1)
        val t = dstRect.top.toInt().coerceIn(0, bh - 1)
        val r = dstRect.right.toInt().coerceIn(l + 1, bw)
        val b = dstRect.bottom.toInt().coerceIn(t + 1, bh)

        // Subsample backdrop stats (~64x64 stride)
        val bStepX = max(1, (r - l) / 48)
        val bStepY = max(1, (b - t) / 48)
        var bgR = 0.0; var bgG = 0.0; var bgB = 0.0; var bgL2 = 0.0; var bgL = 0.0; var bgCnt = 0
        val bgRow = IntArray(r - l)
        var y = t
        while (y < b) {
            backdrop.getPixels(bgRow, 0, r - l, l, y, r - l, 1)
            var x = 0
            while (x < r - l) {
                val px = bgRow[x]
                if (((px ushr 24) and 0xFF) > 128) {
                    val pr = ((px ushr 16) and 0xFF) / 255.0
                    val pg = ((px ushr 8) and 0xFF) / 255.0
                    val pb = (px and 0xFF) / 255.0
                    val lum = 0.2126 * pr + 0.7152 * pg + 0.0722 * pb
                    bgR += pr; bgG += pg; bgB += pb; bgL += lum; bgL2 += lum * lum; bgCnt++
                }
                x += bStepX
            }
            y += bStepY
        }
        if (bgCnt == 0) return foreground
        val mBgR = bgR / bgCnt; val mBgG = bgG / bgCnt; val mBgB = bgB / bgCnt
        val mBgL = bgL / bgCnt
        val stdBg = sqrt(max(0.002, bgL2 / bgCnt - mBgL * mBgL))

        val fgPx = IntArray(fw * fh)
        foreground.getPixels(fgPx, 0, fw, 0, 0, fw, fh)
        var fgR = 0.0; var fgG = 0.0; var fgB = 0.0; var fgL = 0.0; var fgL2 = 0.0; var fgCnt = 0
        val stride = max(1, (fw * fh) / 4096)
        var idx = 0
        while (idx < fgPx.size) {
            val px = fgPx[idx]
            if (((px ushr 24) and 0xFF) > 180) {
                val pr = ((px ushr 16) and 0xFF) / 255.0
                val pg = ((px ushr 8) and 0xFF) / 255.0
                val pb = (px and 0xFF) / 255.0
                val lum = 0.2126 * pr + 0.7152 * pg + 0.0722 * pb
                fgR += pr; fgG += pg; fgB += pb; fgL += lum; fgL2 += lum * lum; fgCnt++
            }
            idx += stride
        }
        if (fgCnt == 0) return foreground
        val mFgR = (fgR / fgCnt).coerceAtLeast(0.04)
        val mFgG = (fgG / fgCnt).coerceAtLeast(0.04)
        val mFgB = (fgB / fgCnt).coerceAtLeast(0.04)
        val mFgL = fgL / fgCnt
        val stdFg = sqrt(max(0.002, fgL2 / fgCnt - mFgL * mFgL))

        val gainR = (1.0 + ((mBgR / mFgR).coerceIn(0.65, 1.45) - 1.0) * s * 0.65).toFloat()
        val gainG = (1.0 + ((mBgG / mFgG).coerceIn(0.65, 1.45) - 1.0) * s * 0.65).toFloat()
        val gainB = (1.0 + ((mBgB / mFgB).coerceIn(0.65, 1.45) - 1.0) * s * 0.65).toFloat()
        val ctGain = (1.0 + ((stdBg / stdFg).coerceIn(0.70, 1.35) - 1.0) * s * 0.45).toFloat()
        val lumOff = ((mBgL - mFgL) * s * 0.35).toFloat()

        for (i in fgPx.indices) {
            val px = fgPx[i]
            val a = (px ushr 24) and 0xFF
            if (a == 0) continue
            var pr = (((px ushr 16) and 0xFF) / 255f) * gainR
            var pg = (((px ushr 8) and 0xFF) / 255f) * gainG
            var pb = ((px and 0xFF) / 255f) * gainB
            pr = ((pr - mFgL.toFloat()) * ctGain + mFgL.toFloat() + lumOff).coerceIn(0f, 1f)
            pg = ((pg - mFgL.toFloat()) * ctGain + mFgL.toFloat() + lumOff).coerceIn(0f, 1f)
            pb = ((pb - mFgL.toFloat()) * ctGain + mFgL.toFloat() + lumOff).coerceIn(0f, 1f)
            fgPx[i] = (a shl 24) or ((pr * 255f).roundToInt() shl 16) or ((pg * 255f).roundToInt() shl 8) or (pb * 255f).roundToInt()
        }
        return Bitmap.createBitmap(fgPx, fw, fh, Bitmap.Config.ARGB_8888)
    }

    /** Draws optional grounded Contact Shadow and silhouette Drop Shadow behind [bitmap]. */
    fun drawDropAndContactShadow(
        canvas: Canvas,
        bitmap: Bitmap,
        targetW: Float,
        targetH: Float,
        canvasMinDim: Float,
        effect: LayerShadowEffect,
        layerAlphaInt: Int
    ) {
        if (!effect.isActive) return
        val alphaScale = layerAlphaInt / 255f
        if (effect.contactEnabled && effect.contactOpacity > 0.01f) {
            val spreadY = (targetH * effect.contactSpreadFraction.coerceIn(0.02f, 0.25f)).coerceAtLeast(6f)
            val rx = targetW * 0.42f
            val cy = targetH * 0.48f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    0f, 0f, max(1f, rx),
                    Color.argb((effect.contactOpacity * alphaScale * 220f).roundToInt().coerceIn(0, 255), 0, 0, 0),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.save()
            canvas.translate(0f, cy)
            canvas.scale(1f, spreadY / max(1f, rx))
            canvas.drawCircle(0f, 0f, rx, paint)
            canvas.restore()
        }
        if (effect.dropEnabled && effect.dropOpacity > 0.01f) {
            val blurPx = (canvasMinDim * effect.dropBlurFraction.coerceIn(0.002f, 0.12f)).coerceAtLeast(2f)
            val dx = canvasMinDim * effect.dropOffsetXFraction
            val dy = canvasMinDim * effect.dropOffsetYFraction
            val offset = IntArray(2)
            val shadowMask = runCatching { bitmap.extractAlpha(Paint(), offset) }.getOrNull()
            if (shadowMask != null) {
                try {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        colorFilter = PorterDuffColorFilter(effect.dropColorArgb, PorterDuff.Mode.SRC_IN)
                        alpha = (effect.dropOpacity * alphaScale * 255f).roundToInt().coerceIn(0, 255)
                        maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
                    }
                    canvas.drawBitmap(
                        shadowMask,
                        null,
                        RectF(-targetW / 2f + dx, -targetH / 2f + dy, targetW / 2f + dx, targetH / 2f + dy),
                        p
                    )
                } finally {
                    if (!shadowMask.isRecycled) shadowMask.recycle()
                }
            }
        }
    }

    /** Multiplies [maskData] (gzipped float/byte alpha or external raw bytes) into [layerBitmap]'s alpha. */
    fun applyLayerAlphaMask(
        layerBitmap: Bitmap,
        maskData: LayerAlphaMaskData,
        externalRawBytes: ByteArray? = null
    ): Bitmap {
        val w = layerBitmap.width; val h = layerBitmap.height
        val raw = externalRawBytes?.takeIf { it.size == maskData.width * maskData.height }
            ?: decodeMaskBytes(maskData.compressedAlphaBase64, maskData.width, maskData.height)
            ?: return layerBitmap
        var floats = FloatArray(raw.size) { (raw[it].toInt() and 0xFF) / 255f }
        if (maskData.featherPx > 0 || maskData.expandContractPx != 0) {
            floats = LocalAiMathAndTiling.refineAlphaMask(
                alpha = floats, width = maskData.width, height = maskData.height,
                expandShrinkPx = maskData.expandContractPx, featherPx = maskData.featherPx
            )
        }
        val pixels = IntArray(w * h)
        layerBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val mw = maskData.width; val mh = maskData.height
        val sxScale = (mw - 1).coerceAtLeast(0).toFloat() / max(1, w - 1)
        val syScale = (mh - 1).coerceAtLeast(0).toFloat() / max(1, h - 1)
        for (y in 0 until h) {
            val sy = y * syScale; val y0 = sy.toInt().coerceIn(0, mh - 1); val y1 = min(y0 + 1, mh - 1); val fy = sy - y0
            val off = y * w
            for (x in 0 until w) {
                val sx = x * sxScale; val x0 = sx.toInt().coerceIn(0, mw - 1); val x1 = min(x0 + 1, mw - 1); val fx = sx - x0
                val top = floats[y0 * mw + x0] * (1f - fx) + floats[y0 * mw + x1] * fx
                val bot = floats[y1 * mw + x0] * (1f - fx) + floats[y1 * mw + x1] * fx
                var m = (top * (1f - fy) + bot * fy).coerceIn(0f, 1f)
                if (maskData.inverted) m = 1f - m
                val px = pixels[off + x]
                val a = (((px ushr 24) and 0xFF) * m).roundToInt().coerceIn(0, 255)
                pixels[off + x] = (a shl 24) or (px and 0x00FFFFFF)
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    fun encodeMaskBytes(bytes: ByteArray): String {
        val baos = ByteArrayOutputStream((bytes.size / 4).coerceAtLeast(64))
        GZIPOutputStream(baos).use { it.write(bytes) }
        return Base64.getEncoder().encodeToString(baos.toByteArray())
    }

    fun decodeMaskBytes(b64: String, width: Int, height: Int): ByteArray? {
        if (b64.isBlank() || width <= 0 || height <= 0) return null
        val expected = width.toLong() * height.toLong()
        if (expected > 16L * 1024L * 1024L) return null
        val raw = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return null
        val out = ByteArrayOutputStream(expected.toInt().coerceAtMost(131072))
        val buf = ByteArray(4096)
        runCatching {
            GZIPInputStream(ByteArrayInputStream(raw)).use { gz ->
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    if (out.size() + n > expected) return null
                    out.write(buf, 0, n)
                }
            }
        }.onFailure { return null }
        val bytes = out.toByteArray()
        return bytes.takeIf { it.size == expected.toInt() }
    }
}
