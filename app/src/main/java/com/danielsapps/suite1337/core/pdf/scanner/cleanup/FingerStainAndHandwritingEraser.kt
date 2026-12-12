package com.danielsapps.suite1337.core.pdf.scanner.cleanup

import android.graphics.Bitmap
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Interactive brush stroke in normalized `[0f..1f]` page coordinates for erasing stains,
 * creases, staples, or stray marks.
 */
data class ScannerEraseStroke(
    val pointsNorm: List<Point2D>,
    val radiusNorm: Float = 0.032f
)

/**
 * Pure-Kotlin inpainting, border finger/hole-punch/staple removal, and **"Erase Handwriting /
 * Clean Worksheet"** processor.
 *
 * All pixel pipelines run purely on ARGB `IntArray` buffers (host-JVM testable) with an optional
 * sequential `LaMa` ONNX inpaint delegate when installed on device.
 */
object FingerStainAndHandwritingEraser {

    fun rasterizeStrokesToMask(
        strokes: List<ScannerEraseStroke>,
        width: Int,
        height: Int
    ): BooleanArray {
        val mask = BooleanArray(width * height)
        if (strokes.isEmpty() || width <= 0 || height <= 0) return mask
        val minDim = min(width, height).toFloat()
        for (stroke in strokes) {
            val pts = stroke.pointsNorm
            if (pts.isEmpty()) continue
            val radPx = (stroke.radiusNorm.coerceIn(0.005f, 0.12f) * minDim).coerceAtLeast(2f)
            val radSq = radPx * radPx
            if (pts.size == 1) {
                stampCircle(mask, width, height, pts[0].x * (width - 1), pts[0].y * (height - 1), radPx, radSq)
            } else {
                for (i in 0 until pts.lastIndex) {
                    val ax = pts[i].x * (width - 1)
                    val ay = pts[i].y * (height - 1)
                    val bx = pts[i + 1].x * (width - 1)
                    val by = pts[i + 1].y * (height - 1)
                    val dist = hypot(bx - ax, by - ay)
                    val steps = max(1, (dist / max(1f, radPx * 0.4f)).roundToInt())
                    for (s in 0..steps) {
                        val t = s.toFloat() / steps
                        stampCircle(mask, width, height, ax + (bx - ax) * t, ay + (by - ay) * t, radPx, radSq)
                    }
                }
            }
        }
        return mask
    }

    private fun stampCircle(mask: BooleanArray, w: Int, h: Int, cx: Float, cy: Float, rad: Float, radSq: Float) {
        val x0 = max(0, (cx - rad).toInt())
        val x1 = min(w - 1, (cx + rad).toInt())
        val y0 = max(0, (cy - rad).toInt())
        val y1 = min(h - 1, (cy + rad).toInt())
        for (y in y0..y1) {
            val dy = y - cy
            val row = y * w
            for (x in x0..x1) {
                val dx = x - cx
                if (dx * dx + dy * dy <= radSq) mask[row + x] = true
            }
        }
    }

    /**
     * Fills masked regions via multi-pass inward harmonic boundary diffusion matching local
     * surrounding paper luminance and color gradients plus subtle deterministic paper grain.
     */
    fun fillMaskWithPaperGrain(
        argb: IntArray,
        width: Int,
        height: Int,
        mask: BooleanArray
    ): IntArray {
        val count = width * height
        if (width < 4 || height < 4 || argb.size < count || mask.size < count) return argb.copyOf()
        val hasAny = mask.any { it }
        if (!hasAny) return argb.copyOf()

        val out = argb.copyOf()
        val filled = BooleanArray(count) { !mask[it] }
        val rBuf = FloatArray(count) { ((argb[it] ushr 16) and 0xFF).toFloat() }
        val gBuf = FloatArray(count) { ((argb[it] ushr 8) and 0xFF).toFloat() }
        val bBuf = FloatArray(count) { (argb[it] and 0xFF).toFloat() }

        // Estimate local paper micro-grain std-dev from unmasked bright paper pixels
        var grainSum = 0.0
        var grainSumSq = 0.0
        var grainCount = 0
        val step = max(1, count / 8_192)
        var s = 0
        while (s < count) {
            if (filled[s]) {
                val lum = 0.299 * rBuf[s] + 0.587 * gBuf[s] + 0.114 * bBuf[s]
                if (lum > 180.0 && s + 1 < count && filled[s + 1]) {
                    val lumN = 0.299 * rBuf[s + 1] + 0.587 * gBuf[s + 1] + 0.114 * bBuf[s + 1]
                    val diff = lum - lumN
                    if (abs(diff) < 16.0) {
                        grainSum += diff
                        grainSumSq += diff * diff
                        grainCount++
                    }
                }
            }
            s += step
        }
        val grainStd = if (grainCount > 16) {
            val mean = grainSum / grainCount
            sqrt(max(0.0, (grainSumSq / grainCount) - mean * mean)).toFloat().coerceIn(0f, 3.5f)
        } else 0f

        // Inward onion-peel fill
        val frontier = ArrayList<Int>()
        val nextPass = ArrayList<Int>()
        var remaining = mask.count { it }
        var guard = 0
        val maxPasses = max(width, height) + 4
        while (remaining > 0 && guard++ < maxPasses) {
            frontier.clear()
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    val idx = row + x
                    if (filled[idx]) continue
                    val hasKnown = (x > 0 && filled[idx - 1]) ||
                        (x < width - 1 && filled[idx + 1]) ||
                        (y > 0 && filled[idx - width]) ||
                        (y < height - 1 && filled[idx + width])
                    if (hasKnown) frontier += idx
                }
            }
            if (frontier.isEmpty()) break
            nextPass.clear()
            for (idx in frontier) {
                val x = idx % width
                val y = idx / width
                var sr = 0f; var sg = 0f; var sb = 0f; var wSum = 0f
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until width || (dx == 0 && dy == 0)) continue
                        val nIdx = ny * width + nx
                        if (!filled[nIdx]) continue
                        val w = if (dx == 0 || dy == 0) 1.0f else 0.7f
                        sr += rBuf[nIdx] * w; sg += gBuf[nIdx] * w; sb += bBuf[nIdx] * w; wSum += w
                    }
                }
                if (wSum > 0f) {
                    val inv = 1f / wSum
                    val noise = if (grainStd > 0.25f) deterministicGrain(x, y) * grainStd * 0.65f else 0f
                    rBuf[idx] = (sr * inv + noise).coerceIn(0f, 255f)
                    gBuf[idx] = (sg * inv + noise).coerceIn(0f, 255f)
                    bBuf[idx] = (sb * inv + noise).coerceIn(0f, 255f)
                    nextPass += idx
                }
            }
            for (idx in nextPass) {
                filled[idx] = true
                remaining--
            }
        }

        // Smooth interior of masked pixels slightly (2 Jacobi iterations) to eliminate seam halos
        repeat(2) {
            for (y in 1 until height - 1) {
                val row = y * width
                for (x in 1 until width - 1) {
                    val idx = row + x
                    if (!mask[idx]) continue
                    rBuf[idx] = (rBuf[idx - 1] + rBuf[idx + 1] + rBuf[idx - width] + rBuf[idx + width]) * 0.25f
                    gBuf[idx] = (gBuf[idx - 1] + gBuf[idx + 1] + gBuf[idx - width] + gBuf[idx + width]) * 0.25f
                    bBuf[idx] = (bBuf[idx - 1] + bBuf[idx + 1] + bBuf[idx - width] + bBuf[idx + width]) * 0.25f
                }
            }
        }

        for (i in 0 until count) {
            if (mask[i]) {
                out[i] = (0xFF shl 24) or
                    (rBuf[i].roundToInt().coerceIn(0, 255) shl 16) or
                    (gBuf[i].roundToInt().coerceIn(0, 255) shl 8) or
                    bBuf[i].roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /**
     * Delegates masked region erase to on-device `LaMa` / `MI-GAN` via [LocalAiImageEngine] when
     * [preferLamaOnnx] is true and a model is installed; otherwise falls back deterministically to
     * [fillMaskWithPaperGrain].
     */
    suspend fun eraseMaskWithOptionalLama(
        source: Bitmap,
        mask: BooleanArray,
        preferLamaOnnx: Boolean,
        localAiImageEngine: LocalAiImageEngine?
    ): Bitmap {
        val w = source.width
        val h = source.height
        if (mask.size < w * h || !mask.any { it }) return source
        if (preferLamaOnnx && localAiImageEngine != null) {
            val alpha = FloatArray(w * h) { if (mask[it]) 1f else 0f }
            val result = localAiImageEngine.eraseMaskedRegion(
                sourceBitmap = source,
                maskAlpha = alpha,
                maskWidth = w,
                maskHeight = h
            ).getOrNull()
            if (result != null) return result.outputBitmap
        }
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val healed = fillMaskWithPaperGrain(pixels, w, h, mask)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(healed, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * 1-tap **Auto-Remove Edge Fingers, Hole-Punches & Corner Staples**:
     * scans border-connected intrusions in the outer `14%` margin matching human skin tone
     * (`YCbCr` + `HSV`), dark circular binder hole punches, or corner metallic staples, dilates
     * by `4 px`, and fills seamlessly with surrounding paper tone/grain.
     */
    fun autoRemoveEdgeFingers(
        argb: IntArray,
        width: Int,
        height: Int
    ): Pair<IntArray, BooleanArray> {
        val count = width * height
        if (width < 24 || height < 24 || argb.size < count) return argb.copyOf() to BooleanArray(count)

        val marginX = max(6, (width * 0.14f).roundToInt())
        val marginY = max(6, (height * 0.14f).roundToInt())
        val candidate = BooleanArray(count)

        // Compute interior paper median luminance for contrast comparison
        val lumSamples = ArrayList<Int>()
        for (y in marginY until height - marginY step max(1, (height - 2 * marginY) / 16)) {
            val row = y * width
            for (x in marginX until width - marginX step max(1, (width - 2 * marginX) / 16)) {
                val px = argb[row + x]
                val lum = (((px ushr 16) and 0xFF) * 77 + ((px ushr 8) and 0xFF) * 150 + (px and 0xFF) * 29) ushr 8
                lumSamples += lum
            }
        }
        val paperLum = lumSamples.sorted().getOrElse(lumSamples.size / 2) { 235 }

        for (y in 0 until height) {
            val nearYEdge = y < marginY || y >= height - marginY
            val row = y * width
            for (x in 0 until width) {
                val nearXEdge = x < marginX || x >= width - marginX
                if (!nearXEdge && !nearYEdge) continue
                val px = argb[row + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val isSkin = isSkinTonePixel(r, g, b, paperLum)
                val isCornerStaple = (x < marginX / 2 || x >= width - marginX / 2) &&
                    (y < marginY / 2 || y >= height - marginY / 2) &&
                    abs(r - g) < 16 && abs(g - b) < 16 && ((r + g + b) / 3) < (paperLum - 55)
                val isHolePunch = nearXEdge && x < width * 0.08f &&
                    ((r + g + b) / 3) < (paperLum * 0.35f) && abs(r - g) < 22
                if (isSkin || isCornerStaple || isHolePunch) {
                    candidate[row + x] = true
                }
            }
        }

        // Keep only border-connected finger / edge blobs so interior photos/stamps stay untouched.
        val connected = BooleanArray(count)
        val queue = IntArray(count)
        var head = 0
        var tail = 0
        for (x in 0 until width) {
            if (candidate[x] && !connected[x]) { connected[x] = true; queue[tail++] = x }
            val bot = (height - 1) * width + x
            if (candidate[bot] && !connected[bot]) { connected[bot] = true; queue[tail++] = bot }
        }
        for (y in 0 until height) {
            val l = y * width
            if (candidate[l] && !connected[l]) { connected[l] = true; queue[tail++] = l }
            val r = l + width - 1
            if (candidate[r] && !connected[r]) { connected[r] = true; queue[tail++] = r }
        }
        // Also seed tiny near-edge hole punches within 6% of left edge
        for (y in 0 until height) {
            for (x in 0 until min(marginX, max(4, (width * 0.06f).roundToInt()))) {
                val idx = y * width + x
                if (candidate[idx] && !connected[idx]) {
                    connected[idx] = true; queue[tail++] = idx
                }
            }
        }
        while (head < tail) {
            val idx = queue[head++]
            val x = idx % width
            val y = idx / width
            val nbs = intArrayOf(idx - 1, idx + 1, idx - width, idx + width)
            for (n in nbs) {
                if (n !in 0 until count || connected[n] || !candidate[n]) continue
                val nx = n % width
                if (abs(nx - x) > 1) continue
                connected[n] = true
                queue[tail++] = n
            }
        }

        val dilated = dilateMask(connected, width, height, radius = min(4, max(2, min(width, height) / 140)))
        val cleaned = fillMaskWithPaperGrain(argb, width, height, dilated)
        return cleaned to dilated
    }

    /**
     * 1-tap **"Erase Handwriting / Clean Worksheet"**:
     * - Detects **colored pen / marker / highlighter ink** (blue/red/green/purple HSV saturation
     *   & chroma `>= 22`, plus adjacent `1–2 px` chromatic halo pixels).
     * - Detects **lighter graphite pencil / hand-drawn circle annotations** via connected-component
     *   reflectance distribution (`p25(luma / B_luma) >= 0.47f`, achromatic).
     * - **Strictly protects high-density printed black typography** (`luma / B_luma <= 0.40f` and
     *   achromatic `chroma < 20`), even when colored pen marks touch or cross over black letters!
     */
    fun eraseHandwritingCleanWorksheet(
        argb: IntArray,
        width: Int,
        height: Int
    ): Pair<IntArray, BooleanArray> {
        val count = width * height
        if (width < 8 || height < 8 || argb.size < count) return argb.copyOf() to BooleanArray(count)

        val (bgR, bgG, bgB) = DocumentIlluminationAndMoireProcessor.estimatePaperBackgroundRgb(argb, width, height)
        val eraseMask = BooleanArray(count)
        val isPrintedBlack = BooleanArray(count)
        val isDarkAchromatic = BooleanArray(count)
        val reflectance = FloatArray(count)

        // Pass 1: Identify definite colored pen ink + protected dense printed black typography
        val colorSeed = BooleanArray(count)
        for (i in 0 until count) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val chroma = maxC - minC
            val sat = if (maxC > 0) chroma.toFloat() / maxC.toFloat() else 0f

            val bLum = (0.299f * bgR[i] + 0.587f * bgG[i] + 0.114f * bgB[i]).coerceAtLeast(36f)
            val pLum = 0.299f * r + 0.587f * g + 0.114f * b
            val rho = (pLum / bLum).coerceIn(0f, 1.5f)
            reflectance[i] = rho

            val isColoredInk = sat >= 0.21f && chroma >= 22 && rho < 0.94f
            val isBlackTextCore = rho <= 0.40f && chroma < 20
            if (isBlackTextCore) {
                isPrintedBlack[i] = true
            } else if (isColoredInk) {
                colorSeed[i] = true
                eraseMask[i] = true
            } else if (rho in 0.42f..0.84f && chroma < 22) {
                isDarkAchromatic[i] = true
            }
        }

        // Pass 2: Catch anti-aliased 1px chromatic pen halos adjacent to colorSeed without touching printed black
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val idx = row + x
                if (isPrintedBlack[idx] || eraseMask[idx]) continue
                val nearColor = colorSeed[idx - 1] || colorSeed[idx + 1] ||
                    colorSeed[idx - width] || colorSeed[idx + width]
                if (!nearColor) continue
                val px = argb[idx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (chroma >= 14 && reflectance[idx] > 0.36f) {
                    eraseMask[idx] = true
                }
            }
        }

        // Pass 3: Connected-component classification for lighter graphite pencil marks vs black printed glyphs
        val visited = BooleanArray(count)
        val queue = IntArray(count)
        for (start in 0 until count) {
            if (!isDarkAchromatic[start] || visited[start] || eraseMask[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var touchesPrintedBlack = false
            val rhos = ArrayList<Float>()
            while (head < tail) {
                val idx = queue[head++]
                rhos += reflectance[idx]
                val x = idx % width
                val y = idx / width
                val nbs = intArrayOf(idx - 1, idx + 1, idx - width, idx + width)
                for (n in nbs) {
                    if (n !in 0 until count) continue
                    if (abs((n % width) - x) > 1) continue
                    if (isPrintedBlack[n]) {
                        touchesPrintedBlack = true
                    } else if (isDarkAchromatic[n] && !visited[n]) {
                        visited[n] = true
                        queue[tail++] = n
                    }
                }
            }
            if (!touchesPrintedBlack && rhos.size >= 4) {
                rhos.sort()
                val p25 = rhos[(rhos.size * 0.25f).toInt().coerceIn(0, rhos.lastIndex)]
                // Pencil strokes remain noticeably lighter than laser/offset printed black ink
                if (p25 >= 0.47f) {
                    for (k in 0 until tail) eraseMask[queue[k]] = true
                }
            }
        }

        // Pass 4: Bridge 1–2 px erased pen strokes crossing directly over dense printed black glyphs
        val reconstructed = ArrayList<Pair<Int, Int>>()
        for (idx in 0 until count) {
            if (!eraseMask[idx]) continue
            val x = idx % width
            val y = idx / width
            val row = y * width

            var leftIdx = -1
            var leftDist = 0
            for (lx in 1..2) {
                if (x - lx < 0) break
                val cand = row + (x - lx)
                if (isPrintedBlack[cand]) { leftIdx = cand; leftDist = lx; break }
            }
            var rightIdx = -1
            var rightDist = 0
            for (rx in 1..2) {
                if (x + rx >= width) break
                val cand = row + (x + rx)
                if (isPrintedBlack[cand]) { rightIdx = cand; rightDist = rx; break }
            }
            val hBridge = leftIdx != -1 && rightIdx != -1 && (leftDist + rightDist <= 3)

            var upIdx = -1
            var upDist = 0
            for (uy in 1..2) {
                if (y - uy < 0) break
                val cand = (y - uy) * width + x
                if (isPrintedBlack[cand]) { upIdx = cand; upDist = uy; break }
            }
            var downIdx = -1
            var downDist = 0
            for (dy in 1..2) {
                if (y + dy >= height) break
                val cand = (y + dy) * width + x
                if (isPrintedBlack[cand]) { downIdx = cand; downDist = dy; break }
            }
            val vBridge = upIdx != -1 && downIdx != -1 && (upDist + downDist <= 3)

            if (hBridge || vBridge) {
                var sumR = 0
                var sumG = 0
                var sumB = 0
                var samples = 0
                fun addSample(sampleIdx: Int) {
                    val s = argb[sampleIdx]
                    sumR += (s ushr 16) and 0xFF
                    sumG += (s ushr 8) and 0xFF
                    sumB += s and 0xFF
                    samples++
                }
                if (hBridge) { addSample(leftIdx); addSample(rightIdx) }
                if (vBridge) { addSample(upIdx); addSample(downIdx) }
                val avgR = (sumR / samples).coerceIn(0, 255)
                val avgG = (sumG / samples).coerceIn(0, 255)
                val avgB = (sumB / samples).coerceIn(0, 255)
                reconstructed += idx to ((0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB)
            }
        }

        // Replace erased handwriting pixels smoothly with local paper background tone + grain
        val out = argb.copyOf()
        for ((idx, rebuiltArgb) in reconstructed) {
            eraseMask[idx] = false
            out[idx] = rebuiltArgb
        }
        for (i in 0 until count) {
            if (!eraseMask[i]) continue
            val x = i % width
            val y = i / width
            val g = deterministicGrain(x, y) * 1.4f
            val nr = (bgR[i] + g).roundToInt().coerceIn(0, 255)
            val ng = (bgG[i] + g).roundToInt().coerceIn(0, 255)
            val nb = (bgB[i] + g).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        return out to eraseMask
    }

    private fun isSkinTonePixel(r: Int, g: Int, b: Int, paperLum: Int): Boolean {
        val y = 0.299 * r + 0.587 * g + 0.114 * b
        val cb = 128.0 - 0.168736 * r - 0.331264 * g + 0.5 * b
        val cr = 128.0 + 0.5 * r - 0.418688 * g - 0.081312 * b
        val ycbcrSkin = y in 45.0..235.0 && cb in 77.0..127.0 && cr in 133.0..176.0
        val rgbSkin = r > 75 && g > 35 && b > 20 && r > g && r > b && abs(r - g) >= 12
        val darkerThanPaper = y < (paperLum - 12).coerceAtLeast(160)
        return ycbcrSkin && rgbSkin && darkerThanPaper
    }

    private fun dilateMask(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return src
        val out = src.copyOf()
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (!src[row + x]) continue
                for (ny in max(0, y - radius)..min(h - 1, y + radius)) {
                    val nRow = ny * w
                    for (nx in max(0, x - radius)..min(w - 1, x + radius)) {
                        out[nRow + nx] = true
                    }
                }
            }
        }
        return out
    }

    private fun deterministicGrain(x: Int, y: Int): Float {
        var n = x * 374761393 + y * 668265263
        n = (n xor (n ushr 13)) * 1274126177
        n = n xor (n ushr 16)
        return ((n and 0xFFFF) / 32768f) - 1f
    }
}
