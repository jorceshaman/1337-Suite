package com.danielsapps.suite1337.core.ai.enhancer

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.local.OnnxTensorNameResolver
import com.danielsapps.suite1337.core.ai.local.ResolvedLocalModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.DoubleBuffer
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Offline portrait face enhancer (`GFPGAN v1.4` / `CodeFormer`-class ONNX).
 * 1. Detects faces on a bounded `<= 1280px` snapshot via Android's offline `FaceDetector`.
 * 2. Similarity-aligns each face crop into `512×512` FFHQ canonical coordinates (eye midpoint + roll).
 * 3. Runs blind face restoration (`[-1, 1]` normalization, handling optional CodeFormer `w` fidelity input).
 * 4. Inverse-warps restored eyes, skin, and hair back onto [PixelRaster] with an elliptical raised-cosine feather mask.
 */
object PortraitFaceEnhancer {

    private const val MAX_DETECT_EDGE_PX = 1280
    private const val MAX_FACES = 12
    private const val PATCH_SIDE = 512
    private const val FFHQ_EYE_MID_X = 256f
    private const val FFHQ_EYE_MID_Y = 223f
    private const val FFHQ_EYE_DIST = 132f

    suspend fun enhanceFacesOnRaster(
        raster: PixelRaster,
        resolvedModel: ResolvedLocalModel,
        sessionPool: OnnxSessionPool,
        preferHardwareEp: Boolean = true,
        blendStrength: Float = 0.85f,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): Int {
        onProgress(10, "Detecting portrait faces…")
        val faces = detectFacesOnRaster(raster)
        if (faces.isEmpty()) {
            onProgress(100, "No faces detected — skipping portrait pass")
            return 0
        }

        val strength = blendStrength.coerceIn(0.1f, 1.0f)
        sessionPool.withResilientSession(
            modelFile = resolvedModel.primaryFile,
            slot = OnnxSessionPool.SLOT_SECONDARY,
            preferHardwareEp = preferHardwareEp
        ) { env, session, _ ->
            faces.forEachIndexed { idx, face ->
                val pct = 15 + ((idx * 80) / faces.size)
                onProgress(pct, "Restoring face ${idx + 1}/${faces.size} (${resolvedModel.spec.name})…")

                val cropSpec = computeFaceWarpSpec(
                    eyeMidX = face.eyeMidX,
                    eyeMidY = face.eyeMidY,
                    eyeDist = face.eyeDist,
                    rollRadians = face.rollRadians
                )
                val patchPixels = sampleAlignedFacePatch(raster, cropSpec)
                val restoredPatch = runFaceModelOnPatch(
                    env = env,
                    session = session,
                    patchPixels = patchPixels,
                    side = PATCH_SIDE,
                    isCodeFormer = resolvedModel.spec.architectureFamily.equals("CodeFormer", ignoreCase = true) ||
                        "codeformer" in resolvedModel.spec.id.lowercase(),
                    fidelityW = (1.0f - strength * 0.4f).coerceIn(0.3f, 0.9f)
                )
                featherBlendFaceBackToRaster(
                    raster = raster,
                    spec = cropSpec,
                    restoredPatch = restoredPatch,
                    blendStrength = strength
                )
            }
        }
        onProgress(100, "Restored ${faces.size} face(s)")
        return faces.size
    }

    private data class DetectedFace(
        val eyeMidX: Float,
        val eyeMidY: Float,
        val eyeDist: Float,
        val rollRadians: Float
    )

    private fun detectFacesOnRaster(raster: PixelRaster): List<DetectedFace> {
        val longest = max(raster.width, raster.height)
        val scale = min(1.0, MAX_DETECT_EDGE_PX.toDouble() / longest.coerceAtLeast(1).toDouble())
        // FaceDetector requires an even width for RGB_565 on many devices
        val rawDetW = (raster.width * scale).roundToInt().coerceAtLeast(64)
        val detW = (rawDetW / 2 * 2).coerceAtLeast(64)
        val detH = (raster.height * (detW.toDouble() / raster.width.toDouble())).roundToInt().coerceAtLeast(64)

        val detRaster = InMemoryPixelRaster(detW, detH)
        Lanczos3Resampler.resample(raster, detRaster, preserveAlpha = false)

        val rgb565 = Bitmap.createBitmap(detW, detH, Bitmap.Config.RGB_565)
        try {
            val argbBmp = detRaster.toBitmap()
            try {
                android.graphics.Canvas(rgb565).drawBitmap(argbBmp, 0f, 0f, null)
            } finally {
                argbBmp.recycle()
            }
            val detector = FaceDetector(detW, detH, MAX_FACES)
            val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
            val count = detector.findFaces(rgb565, found)
            val mapBackX = raster.width.toFloat() / detW.toFloat()
            val mapBackY = raster.height.toFloat() / detH.toFloat()

            return buildList {
                for (i in 0 until count) {
                    val f = found[i] ?: continue
                    if (f.confidence() < FaceDetector.Face.CONFIDENCE_THRESHOLD) continue
                    val mid = PointF()
                    f.getMidPoint(mid)
                    val eyeDistDet = f.eyesDistance()
                    if (eyeDistDet < 4f) continue
                    val eulerZDeg = runCatching { f.pose(FaceDetector.Face.EULER_Z) }.getOrDefault(0f)
                    add(
                        DetectedFace(
                            eyeMidX = mid.x * mapBackX,
                            eyeMidY = mid.y * mapBackY,
                            eyeDist = eyeDistDet * ((mapBackX + mapBackY) * 0.5f),
                            rollRadians = Math.toRadians(eulerZDeg.toDouble()).toFloat()
                        )
                    )
                }
            }
        } finally {
            rgb565.recycle()
        }
    }

    private data class FaceWarpSpec(
        val eyeMidX: Float,
        val eyeMidY: Float,
        val rasterPerPatchScale: Float,
        val cosA: Float,
        val sinA: Float
    ) {
        fun patchToRaster(px: Float, py: Float): Pair<Float, Float> {
            val dx = (px - FFHQ_EYE_MID_X) * rasterPerPatchScale
            val dy = (py - FFHQ_EYE_MID_Y) * rasterPerPatchScale
            val rx = eyeMidX + (dx * cosA - dy * sinA)
            val ry = eyeMidY + (dx * sinA + dy * cosA)
            return rx to ry
        }

        fun rasterToPatch(rx: Float, ry: Float): Pair<Float, Float> {
            val dx = rx - eyeMidX
            val dy = ry - eyeMidY
            val invScale = 1f / rasterPerPatchScale.coerceAtLeast(1e-4f)
            val lx = (dx * cosA + dy * sinA) * invScale
            val ly = (-dx * sinA + dy * cosA) * invScale
            return (FFHQ_EYE_MID_X + lx) to (FFHQ_EYE_MID_Y + ly)
        }
    }

    private fun computeFaceWarpSpec(
        eyeMidX: Float,
        eyeMidY: Float,
        eyeDist: Float,
        rollRadians: Float
    ): FaceWarpSpec {
        val scale = (eyeDist / FFHQ_EYE_DIST).coerceAtLeast(0.05f)
        return FaceWarpSpec(
            eyeMidX = eyeMidX,
            eyeMidY = eyeMidY,
            rasterPerPatchScale = scale,
            cosA = cos(rollRadians),
            sinA = sin(rollRadians)
        )
    }

    private fun sampleAlignedFacePatch(raster: PixelRaster, spec: FaceWarpSpec): IntArray {
        val corners = listOf(
            spec.patchToRaster(0f, 0f),
            spec.patchToRaster(PATCH_SIDE - 1f, 0f),
            spec.patchToRaster(0f, PATCH_SIDE - 1f),
            spec.patchToRaster(PATCH_SIDE - 1f, PATCH_SIDE - 1f)
        )
        val x0 = floor(corners.minOf { it.first }).toInt().coerceIn(0, raster.width - 1)
        val y0 = floor(corners.minOf { it.second }).toInt().coerceIn(0, raster.height - 1)
        val x1 = ceil(corners.maxOf { it.first }).toInt().coerceIn(x0, raster.width - 1)
        val y1 = ceil(corners.maxOf { it.second }).toInt().coerceIn(y0, raster.height - 1)

        val regW = x1 - x0 + 1
        val regH = y1 - y0 + 1
        val regPixels = raster.readRegion(x0, y0, regW, regH)

        val patch = IntArray(PATCH_SIDE * PATCH_SIDE)
        for (py in 0 until PATCH_SIDE) {
            val rowOff = py * PATCH_SIDE
            for (px in 0 until PATCH_SIDE) {
                val (rx, ry) = spec.patchToRaster(px.toFloat(), py.toFloat())
                patch[rowOff + px] = bilinearSampleRegion(regPixels, regW, regH, rx - x0, ry - y0)
            }
        }
        return patch
    }

    private fun runFaceModelOnPatch(
        env: ai.onnxruntime.OrtEnvironment,
        session: ai.onnxruntime.OrtSession,
        patchPixels: IntArray,
        side: Int,
        isCodeFormer: Boolean,
        fidelityW: Float
    ): IntArray {
        val inputNames = session.inputNames.toList()
        val imageInputName = OnnxTensorNameResolver.resolveSingleImageInputName(session)
        val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "spatial")
        val imgInfo = session.inputInfo[imageInputName]?.info as? TensorInfo
        val shapeHint = imgInfo?.shape
        val isNhwc = shapeHint != null && shapeHint.size == 4 && shapeHint[3] == 3L && shapeHint[1] != 3L
        val plane = side * side
        val floatIn = FloatArray(plane * 3)

        // GFPGAN & CodeFormer both normalize RGB to [-1, 1]
        for (i in 0 until plane) {
            val px = patchPixels[i]
            val r = (((px ushr 16) and 0xFF) / 127.5f) - 1f
            val g = (((px ushr 8) and 0xFF) / 127.5f) - 1f
            val b = ((px and 0xFF) / 127.5f) - 1f
            if (isNhwc) {
                val base = i * 3
                floatIn[base] = r
                floatIn[base + 1] = g
                floatIn[base + 2] = b
            } else {
                floatIn[i] = r
                floatIn[plane + i] = g
                floatIn[plane * 2 + i] = b
            }
        }

        val shape = if (isNhwc) longArrayOf(1, side.toLong(), side.toLong(), 3)
        else longArrayOf(1, 3, side.toLong(), side.toLong())

        val tensorsToClose = mutableListOf<OnnxTensor>()
        val feeds = LinkedHashMap<String, OnnxTensor>()
        try {
            val imgTensor = when (imgInfo?.type) {
                OnnxJavaType.FLOAT16 -> {
                    val buf = ByteBuffer.allocateDirect(floatIn.size * 2)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                    for (v in floatIn) buf.put(LocalAiMathAndTiling.floatToHalf(v))
                    buf.rewind()
                    OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.FLOAT16)
                }
                else -> OnnxTensor.createTensor(env, FloatBuffer.wrap(floatIn), shape)
            }
            tensorsToClose += imgTensor
            feeds[imageInputName] = imgTensor

            for (name in inputNames) {
                if (name == imageInputName) continue
                val extraInfo = session.inputInfo[name]?.info as? TensorInfo ?: continue
                val scalarShape = extraInfo.shape.map { if (it <= 0L) 1L else it }.toLongArray()
                val count = scalarShape.fold(1L) { a, d -> a * d }.toInt().coerceIn(1, 16)
                val wVal = if (isCodeFormer) fidelityW else 0.5f
                val extraTensor = when (extraInfo.type) {
                    OnnxJavaType.DOUBLE -> OnnxTensor.createTensor(
                        env,
                        DoubleBuffer.wrap(DoubleArray(count) { wVal.toDouble() }),
                        scalarShape
                    )
                    OnnxJavaType.FLOAT -> OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(FloatArray(count) { wVal }),
                        scalarShape
                    )
                    else -> continue
                }
                tensorsToClose += extraTensor
                feeds[name] = extraTensor
            }

            return session.run(feeds).use { res ->
                val outTensor = OnnxTensorNameResolver.extractOutputTensor(res, outputName)
                extractFaceOutputArgb(outTensor, side)
            }
        } finally {
            tensorsToClose.forEach { runCatching { it.close() } }
        }
    }

    private fun extractFaceOutputArgb(tensor: OnnxTensor, side: Int): IntArray {
        val floats = tensor.floatBuffer?.let { buf ->
            FloatArray(buf.remaining()).also { buf.get(it) }
        } ?: tensor.byteBuffer?.let { bb ->
            if (tensor.info.type == OnnxJavaType.FLOAT16) {
                bb.order(ByteOrder.LITTLE_ENDIAN)
                FloatArray(bb.remaining() / 2) {
                    LocalAiMathAndTiling.halfToFloat(bb.short.toInt() and 0xFFFF)
                }
            } else FloatArray(0)
        } ?: FloatArray(0)

        val shape = tensor.info.shape
        val isNhwc = shape.size == 4 && shape[3] == 3L && shape[1] != 3L
        val plane = side * side
        var minV = 0f
        var maxV = 0f
        val step = max(1, floats.size / 1024)
        var i = 0
        while (i < floats.size) {
            val v = floats[i]
            if (v < minV) minV = v
            if (v > maxV) maxV = v
            i += step
        }
        val is255 = maxV > 2.5f
        val isSigned = !is255 && minV < -0.15f

        val out = IntArray(plane)
        for (idx in 0 until plane) {
            val rf: Float
            val gf: Float
            val bf: Float
            if (isNhwc) {
                val base = idx * 3
                rf = floats.getOrElse(base) { 0f }
                gf = floats.getOrElse(base + 1) { 0f }
                bf = floats.getOrElse(base + 2) { 0f }
            } else {
                rf = floats.getOrElse(idx) { 0f }
                gf = floats.getOrElse(plane + idx) { 0f }
                bf = floats.getOrElse(plane * 2 + idx) { 0f }
            }
            val r = toByteChannel(rf, is255, isSigned)
            val g = toByteChannel(gf, is255, isSigned)
            val b = toByteChannel(bf, is255, isSigned)
            out[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    private fun toByteChannel(v: Float, is255: Boolean, isSigned: Boolean): Int {
        val scaled = when {
            is255 -> v
            isSigned -> (v * 0.5f + 0.5f) * 255f
            else -> v * 255f
        }
        return scaled.roundToInt().coerceIn(0, 255)
    }

    private fun featherBlendFaceBackToRaster(
        raster: PixelRaster,
        spec: FaceWarpSpec,
        restoredPatch: IntArray,
        blendStrength: Float
    ) {
        val corners = listOf(
            spec.patchToRaster(0f, 0f),
            spec.patchToRaster(PATCH_SIDE - 1f, 0f),
            spec.patchToRaster(0f, PATCH_SIDE - 1f),
            spec.patchToRaster(PATCH_SIDE - 1f, PATCH_SIDE - 1f)
        )
        val x0 = floor(corners.minOf { it.first }).toInt().coerceIn(0, raster.width - 1)
        val y0 = floor(corners.minOf { it.second }).toInt().coerceIn(0, raster.height - 1)
        val x1 = ceil(corners.maxOf { it.first }).toInt().coerceIn(x0, raster.width - 1)
        val y1 = ceil(corners.maxOf { it.second }).toInt().coerceIn(y0, raster.height - 1)

        val regW = x1 - x0 + 1
        val regH = y1 - y0 + 1
        val dstPixels = raster.readRegion(x0, y0, regW, regH)

        for (ry in 0 until regH) {
            val rasterY = (y0 + ry).toFloat()
            val rowOff = ry * regW
            for (rx in 0 until regW) {
                val rasterX = (x0 + rx).toFloat()
                val (px, py) = spec.rasterToPatch(rasterX, rasterY)
                if (px < 0f || px > PATCH_SIDE - 1f || py < 0f || py > PATCH_SIDE - 1f) continue

                val maskAlpha = computeEllipticalFeatherWeight(px, py) * blendStrength
                if (maskAlpha <= 0.002f) continue

                val facePx = bilinearSampleRegion(restoredPatch, PATCH_SIDE, PATCH_SIDE, px, py)
                val bgPx = dstPixels[rowOff + rx]
                val bgA = (bgPx ushr 24) and 0xFF
                val inv = 1f - maskAlpha

                val r = (((facePx ushr 16) and 0xFF) * maskAlpha + ((bgPx ushr 16) and 0xFF) * inv).roundToInt().coerceIn(0, 255)
                val g = (((facePx ushr 8) and 0xFF) * maskAlpha + ((bgPx ushr 8) and 0xFF) * inv).roundToInt().coerceIn(0, 255)
                val b = ((facePx and 0xFF) * maskAlpha + (bgPx and 0xFF) * inv).roundToInt().coerceIn(0, 255)
                dstPixels[rowOff + rx] = (bgA shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        raster.writeRegion(x0, y0, regW, regH, dstPixels)
    }

    private fun computeEllipticalFeatherWeight(px: Float, py: Float): Float {
        // Raised-cosine elliptical feather completely inside [0, 512)
        val normDx = (px - 256f) / 225f
        val normDy = (py - 245f) / 235f
        val r = hypot(normDx, normDy)
        val edgeWeight = when {
            r <= 0.68f -> 1f
            r >= 0.98f -> 0f
            else -> {
                val t = (r - 0.68f) / 0.30f
                (0.5f + 0.5f * cos(t * PI)).toFloat()
            }
        }
        return edgeWeight.coerceIn(0f, 1f)
    }

    private fun bilinearSampleRegion(
        pixels: IntArray,
        w: Int,
        h: Int,
        fx: Float,
        fy: Float
    ): Int {
        val cx = fx.coerceIn(0f, (w - 1).toFloat())
        val cy = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val dx = cx - x0
        val dy = cy - y0

        val p00 = pixels[y0 * w + x0]
        val p10 = pixels[y0 * w + x1]
        val p01 = pixels[y1 * w + x0]
        val p11 = pixels[y1 * w + x1]

        fun interp(shift: Int): Int {
            val v00 = (p00 ushr shift) and 0xFF
            val v10 = (p10 ushr shift) and 0xFF
            val v01 = (p01 ushr shift) and 0xFF
            val v11 = (p11 ushr shift) and 0xFF
            val top = v00 + (v10 - v00) * dx
            val bot = v01 + (v11 - v01) * dx
            return (top + (bot - top) * dy).roundToInt().coerceIn(0, 255)
        }

        val a = interp(24)
        val r = interp(16)
        val g = interp(8)
        val b = interp(0)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}
