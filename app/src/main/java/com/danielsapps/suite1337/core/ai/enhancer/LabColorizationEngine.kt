package com.danielsapps.suite1337.core.ai.enhancer

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.TensorInfo
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.local.OnnxTensorNameResolver
import com.danielsapps.suite1337.core.ai.local.ResolvedLocalModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * CIE D65 `sRGB <-> CIE L*a*b*` colorization helper and ONNX runner (`DDColor`-class).
 * Preserves exact original full-resolution `L*` luminance sharpness while predicting
 * `a* b*` chrominance and mapping back to sRGB. Pure-Kotlin pixel math is 100% JVM testable.
 */
object LabColorizationEngine {

    suspend fun colorizeRasterPreservingLuminance(
        raster: PixelRaster,
        resolvedModel: ResolvedLocalModel,
        sessionPool: OnnxSessionPool,
        preferHardwareEp: Boolean = true,
        saturation: Float = 1.0f,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ) {
        val w = raster.width
        val h = raster.height
        onProgress(15, "Preparing luminance input for ${resolvedModel.spec.name}…")

        val (gridW, gridH, abA, abB) = sessionPool.withResilientSession(
            modelFile = resolvedModel.primaryFile,
            slot = OnnxSessionPool.SLOT_SECONDARY,
            preferHardwareEp = preferHardwareEp
        ) { env, session, _ ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(
                session = session,
                preferredHint = resolvedModel.spec.inputTensorHint
            )
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(
                session = session,
                roleHint = "spatial"
            )
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val shapeHint = inputInfo?.shape
            val isNhwc = shapeHint != null && shapeHint.size == 4 &&
                (shapeHint[3] == 1L || shapeHint[3] == 3L) &&
                !(shapeHint[1] == 1L || shapeHint[1] == 3L)

            val inH = (shapeHint?.getOrNull(if (isNhwc) 1 else 2)?.toInt()?.takeIf { it in 64..1024 })
                ?: resolvedModel.spec.inputSize.coerceIn(256, 512)
            val inW = (shapeHint?.getOrNull(if (isNhwc) 2 else 3)?.toInt()?.takeIf { it in 64..1024 })
                ?: resolvedModel.spec.inputSize.coerceIn(256, 512)
            val inCh = (shapeHint?.getOrNull(if (isNhwc) 3 else 1)?.toInt()?.takeIf { it == 1 || it == 3 }) ?: 3

            val lumaInput = InMemoryPixelRaster(inW, inH)
            Lanczos3Resampler.resample(raster, lumaInput, preserveAlpha = false)
            val grayFloats = buildModelInputFloats(lumaInput, inCh, isNhwc)

            val inShape = if (isNhwc) {
                longArrayOf(1L, inH.toLong(), inW.toLong(), inCh.toLong())
            } else {
                longArrayOf(1L, inCh.toLong(), inH.toLong(), inW.toLong())
            }

            onProgress(45, "Predicting CIE ab chrominance (${resolvedModel.spec.name})…")
            val tensor = when (inputInfo?.type) {
                OnnxJavaType.FLOAT16 -> {
                    val buf = ByteBuffer.allocateDirect(grayFloats.size * 2)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                    for (v in grayFloats) buf.put(LocalAiMathAndTiling.floatToHalf(v))
                    buf.rewind()
                    OnnxTensor.createTensor(env, buf, inShape, OnnxJavaType.FLOAT16)
                }
                else -> OnnxTensor.createTensor(env, FloatBuffer.wrap(grayFloats), inShape)
            }

            tensor.use { inTensor ->
                session.run(mapOf(inputName to inTensor)).use { result ->
                    val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                    extractPredictedAbGrid(outTensor, fallbackW = inW, fallbackH = inH)
                }
            }
        }

        onProgress(75, "Blending predicted ab chrominance onto full-res luminance…")
        applyPredictedAbPreservingLuminance(
            raster = raster,
            abGridA = abA,
            abGridB = abB,
            gridW = gridW,
            gridH = gridH,
            saturation = saturation
        ) { pct ->
            onProgress(75 + (pct * 24f).roundToInt(), "Colorizing full-res image…")
        }
        onProgress(100, "Colorization complete")
    }

    /**
     * Pure-Kotlin full-resolution LAB merge: preserves exact `L*` of every pixel in [raster] while
     * bilinearly sampling `[abGridA, abGridB]` scaled by [saturation].
     */
    fun applyPredictedAbPreservingLuminance(
        raster: PixelRaster,
        abGridA: FloatArray,
        abGridB: FloatArray,
        gridW: Int,
        gridH: Int,
        saturation: Float = 1.0f,
        onProgress: (Float) -> Unit = {}
    ) {
        val w = raster.width
        val h = raster.height
        val row = IntArray(w)
        val scaleX = gridW.toFloat() / w.toFloat()
        val scaleY = gridH.toFloat() / h.toFloat()
        val sat = saturation.coerceIn(0f, 2f)

        for (y in 0 until h) {
            raster.readRow(y, row)
            val gy = (y * scaleY).coerceIn(0f, (gridH - 1).toFloat())
            val y0 = gy.toInt()
            val y1 = min(gridH - 1, y0 + 1)
            val fy = gy - y0

            for (x in 0 until w) {
                val px = row[x]
                val alpha = (px ushr 24) and 0xFF
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val origL = srgbToLab(r, g, b)[0]

                val gx = (x * scaleX).coerceIn(0f, (gridW - 1).toFloat())
                val x0 = gx.toInt()
                val x1 = min(gridW - 1, x0 + 1)
                val fx = gx - x0

                val idx00 = y0 * gridW + x0
                val idx10 = y0 * gridW + x1
                val idx01 = y1 * gridW + x0
                val idx11 = y1 * gridW + x1

                val aTop = abGridA[idx00] + (abGridA[idx10] - abGridA[idx00]) * fx
                val aBot = abGridA[idx01] + (abGridA[idx11] - abGridA[idx01]) * fx
                val predA = (aTop + (aBot - aTop) * fy) * sat

                val bTop = abGridB[idx00] + (abGridB[idx10] - abGridB[idx00]) * fx
                val bBot = abGridB[idx01] + (abGridB[idx11] - abGridB[idx01]) * fx
                val predB = (bTop + (bBot - bTop) * fy) * sat

                row[x] = labToSrgbArgb(origL, predA, predB, alpha)
            }
            raster.writeRow(y, row)
            if (y % 128 == 0) {
                onProgress((y + 1).toFloat() / h.toFloat())
            }
        }
        onProgress(1f)
    }

    fun srgbToLab(r8: Int, g8: Int, b8: Int): FloatArray {
        val lr = srgbToLinear(r8 / 255.0)
        val lg = srgbToLinear(g8 / 255.0)
        val lb = srgbToLinear(b8 / 255.0)

        // sRGB D65 -> XYZ (normalized to D65 white point: Xn=0.95047, Yn=1.0, Zn=1.08883)
        val x = (0.4124564 * lr + 0.3575761 * lg + 0.1804375 * lb) / 0.95047
        val y = (0.2126729 * lr + 0.7151522 * lg + 0.0721750 * lb) / 1.00000
        val z = (0.0193339 * lr + 0.1191920 * lg + 0.9503041 * lb) / 1.08883

        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)

        val l = (116.0 * fy - 16.0).toFloat()
        val a = (500.0 * (fx - fy)).toFloat()
        val b = (200.0 * (fy - fz)).toFloat()
        return floatArrayOf(l, a, b)
    }

    fun labToSrgbArgb(l: Float, a: Float, b: Float, alpha: Int = 255): Int {
        val fy = (l.toDouble() + 16.0) / 116.0
        val fx = a.toDouble() / 500.0 + fy
        val fz = fy - b.toDouble() / 200.0

        val x = 0.95047 * labInvF(fx)
        val y = 1.00000 * labInvF(fy)
        val z = 1.08883 * labInvF(fz)

        val lr = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val lg = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val lb = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z

        val r8 = (linearToSrgb(lr) * 255.0).roundToInt().coerceIn(0, 255)
        val g8 = (linearToSrgb(lg) * 255.0).roundToInt().coerceIn(0, 255)
        val b8 = (linearToSrgb(lb) * 255.0).roundToInt().coerceIn(0, 255)
        return ((alpha and 0xFF) shl 24) or (r8 shl 16) or (g8 shl 8) or b8
    }

    private fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun linearToSrgb(c: Double): Double {
        val clamped = c.coerceIn(0.0, 1.0)
        return if (clamped <= 0.0031308) {
            12.92 * clamped
        } else {
            1.055 * clamped.pow(1.0 / 2.4) - 0.055
        }
    }

    private fun labF(t: Double): Double =
        if (t > 0.008856451679) cbrt(t) else (7.787037037 * t + 16.0 / 116.0)

    private fun labInvF(ft: Double): Double {
        val ft3 = ft * ft * ft
        return if (ft3 > 0.008856451679) ft3 else (ft - 16.0 / 116.0) / 7.787037037
    }

    private fun buildModelInputFloats(
        raster: InMemoryPixelRaster,
        channels: Int,
        isNhwc: Boolean
    ): FloatArray {
        val w = raster.width
        val h = raster.height
        val plane = w * h
        val pixels = raster.pixels
        val out = FloatArray(plane * channels)

        for (i in 0 until plane) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val l = srgbToLab(r, g, b)[0]
            if (channels == 1) {
                out[i] = l
            } else {
                // Convert neutral luminance back to sRGB [0..1] grayscale
                val grayArgb = labToSrgbArgb(l, 0f, 0f)
                val gr = ((grayArgb ushr 16) and 0xFF) / 255f
                if (isNhwc) {
                    val base = i * 3
                    out[base] = gr
                    out[base + 1] = gr
                    out[base + 2] = gr
                } else {
                    out[i] = gr
                    out[plane + i] = gr
                    out[plane * 2 + i] = gr
                }
            }
        }
        return out
    }

    private data class PredictedAbGrid(
        val width: Int,
        val height: Int,
        val a: FloatArray,
        val b: FloatArray
    )

    private fun extractPredictedAbGrid(
        tensor: OnnxTensor,
        fallbackW: Int,
        fallbackH: Int
    ): PredictedAbGrid {
        val shape = tensor.info.shape
        val floats = readFloatsFromTensor(tensor)
        val isNhwc = shape.size == 4 && (shape[3] == 2L || shape[3] == 3L) && !(shape[1] == 2L || shape[1] == 3L)
        val outCh = if (shape.size == 4) {
            (if (isNhwc) shape[3] else shape[1]).toInt().coerceIn(2, 3)
        } else 3
        val h = (if (shape.size == 4) (if (isNhwc) shape[1] else shape[2]).toInt() else fallbackH).coerceAtLeast(1)
        val w = (if (shape.size == 4) (if (isNhwc) shape[2] else shape[3]).toInt() else fallbackW).coerceAtLeast(1)
        val plane = w * h

        val aArr = FloatArray(plane)
        val bArr = FloatArray(plane)

        if (outCh == 2) {
            var maxAbs = 0f
            for (v in floats) {
                val av = kotlin.math.abs(v)
                if (av > maxAbs) maxAbs = av
            }
            val scale = if (maxAbs <= 2.0f) 110f else 1f
            for (i in 0 until plane) {
                if (isNhwc) {
                    aArr[i] = floats.getOrElse(i * 2) { 0f } * scale
                    bArr[i] = floats.getOrElse(i * 2 + 1) { 0f } * scale
                } else {
                    aArr[i] = floats.getOrElse(i) { 0f } * scale
                    bArr[i] = floats.getOrElse(plane + i) { 0f } * scale
                }
            }
        } else {
            var maxVal = 0f
            val step = max(1, floats.size / 1024)
            var idx = 0
            while (idx < floats.size) {
                if (floats[idx] > maxVal) maxVal = floats[idx]
                idx += step
            }
            val normDiv = if (maxVal > 2.5f) 255f else 1f
            for (i in 0 until plane) {
                val rf: Float
                val gf: Float
                val bf: Float
                if (isNhwc) {
                    rf = floats.getOrElse(i * 3) { 0f } / normDiv
                    gf = floats.getOrElse(i * 3 + 1) { 0f } / normDiv
                    bf = floats.getOrElse(i * 3 + 2) { 0f } / normDiv
                } else {
                    rf = floats.getOrElse(i) { 0f } / normDiv
                    gf = floats.getOrElse(plane + i) { 0f } / normDiv
                    bf = floats.getOrElse(plane * 2 + i) { 0f } / normDiv
                }
                val r8 = (rf * 255f).roundToInt().coerceIn(0, 255)
                val g8 = (gf * 255f).roundToInt().coerceIn(0, 255)
                val b8 = (bf * 255f).roundToInt().coerceIn(0, 255)
                val lab = srgbToLab(r8, g8, b8)
                aArr[i] = lab[1]
                bArr[i] = lab[2]
            }
        }
        return PredictedAbGrid(w, h, aArr, bArr)
    }

    private fun readFloatsFromTensor(tensor: OnnxTensor): FloatArray {
        tensor.floatBuffer?.let { buf ->
            val arr = FloatArray(buf.remaining())
            buf.get(arr)
            return arr
        }
        val bb = tensor.byteBuffer ?: return FloatArray(0)
        return if (tensor.info.type == OnnxJavaType.FLOAT16) {
            bb.order(ByteOrder.LITTLE_ENDIAN)
            val count = bb.remaining() / 2
            FloatArray(count) {
                LocalAiMathAndTiling.halfToFloat(bb.short.toInt() and 0xFFFF)
            }
        } else FloatArray(0)
    }
}
