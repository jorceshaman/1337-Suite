package com.danielsapps.suite1337.core.studio.portrait

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.TensorInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.media.FaceDetector
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM decoder for OpenCV Zoo YuNet (`face_detection_yunet.onnx`) multi-scale outputs
 * (`cls_8/16/32`, `obj_8/16/32`, `bbox_8/16/32`, `kps_8/16/32`) and flat `[N, 15]` tensors.
 */
object YuNetOutputDecoder {

    private val STRIDES = intArrayOf(8, 16, 32)

    fun decodeMultiScaleOutputs(
        outputsByName: Map<String, FloatArray>,
        inputWidth: Int,
        inputHeight: Int,
        scoreThreshold: Float = 0.60f,
        iouThreshold: Float = 0.30f,
        maxFaces: Int = 16
    ): List<DetectedFace5> {
        val candidates = ArrayList<DetectedFace5>()
        var decodedMultiScale = false

        for (stride in STRIDES) {
            val cls = findTensor(outputsByName, "cls_$stride") ?: continue
            val obj = findTensor(outputsByName, "obj_$stride") ?: continue
            val bbox = findTensor(outputsByName, "bbox_$stride") ?: continue
            val kps = findTensor(outputsByName, "kps_$stride") ?: continue
            decodedMultiScale = true

            val cols = (inputWidth / stride).coerceAtLeast(1)
            val rows = (inputHeight / stride).coerceAtLeast(1)
            val numAnchors = minOf(cols * rows, cls.size, obj.size, bbox.size / 4, kps.size / 10)
            for (idx in 0 until numAnchors) {
                val score = sqrt(cls[idx].coerceIn(0f, 1f) * obj[idx].coerceIn(0f, 1f))
                if (score < scoreThreshold) continue

                val r = idx / cols
                val c = idx % cols
                val bOff = idx * 4
                val cx = (c + bbox[bOff]) * stride
                val cy = (r + bbox[bOff + 1]) * stride
                val bw = exp(bbox[bOff + 2].coerceIn(-4f, 6f)) * stride
                val bh = exp(bbox[bOff + 3].coerceIn(-4f, 6f)) * stride
                val x = (cx - bw * 0.5f).coerceIn(0f, inputWidth.toFloat())
                val y = (cy - bh * 0.5f).coerceIn(0f, inputHeight.toFloat())
                val clampedW = bw.coerceIn(1f, inputWidth - x)
                val clampedH = bh.coerceIn(1f, inputHeight - y)

                val kOff = idx * 10
                val lm = FaceLandmarks5(
                    rightEyeX = (c + kps[kOff]) * stride,
                    rightEyeY = (r + kps[kOff + 1]) * stride,
                    leftEyeX = (c + kps[kOff + 2]) * stride,
                    leftEyeY = (r + kps[kOff + 3]) * stride,
                    noseX = (c + kps[kOff + 4]) * stride,
                    noseY = (r + kps[kOff + 5]) * stride,
                    rightMouthX = (c + kps[kOff + 6]) * stride,
                    rightMouthY = (r + kps[kOff + 7]) * stride,
                    leftMouthX = (c + kps[kOff + 8]) * stride,
                    leftMouthY = (r + kps[kOff + 9]) * stride
                )
                candidates += DetectedFace5(x, y, clampedW, clampedH, score, lm)
            }
        }

        if (!decodedMultiScale) {
            val flat = outputsByName.values.firstOrNull { it.size >= 15 && it.size % 15 == 0 }
            if (flat != null) {
                val count = flat.size / 15
                for (i in 0 until count) {
                    val o = i * 15
                    val score = flat[o + 14]
                    if (score < scoreThreshold) continue
                    val x = flat[o].coerceIn(0f, inputWidth.toFloat())
                    val y = flat[o + 1].coerceIn(0f, inputHeight.toFloat())
                    val bw = flat[o + 2].coerceIn(1f, inputWidth - x)
                    val bh = flat[o + 3].coerceIn(1f, inputHeight - y)
                    val lm = FaceLandmarks5(
                        rightEyeX = flat[o + 4], rightEyeY = flat[o + 5],
                        leftEyeX = flat[o + 6], leftEyeY = flat[o + 7],
                        noseX = flat[o + 8], noseY = flat[o + 9],
                        rightMouthX = flat[o + 10], rightMouthY = flat[o + 11],
                        leftMouthX = flat[o + 12], leftMouthY = flat[o + 13]
                    )
                    candidates += DetectedFace5(x, y, bw, bh, score, lm)
                }
            }
        }
        return nonMaxSuppression(candidates, iouThreshold).take(maxFaces)
    }

    fun nonMaxSuppression(candidates: List<DetectedFace5>, iouThreshold: Float): List<DetectedFace5> {
        if (candidates.size <= 1) return candidates
        val sorted = candidates.sortedByDescending { it.confidence }
        val kept = ArrayList<DetectedFace5>(sorted.size)
        for (cand in sorted) {
            if (kept.none { computeIoU(it, cand) > iouThreshold }) {
                kept += cand
            }
        }
        return kept
    }

    fun computeIoU(a: DetectedFace5, b: DetectedFace5): Float {
        val ix0 = max(a.x, b.x)
        val iy0 = max(a.y, b.y)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        val iw = (ix1 - ix0).coerceAtLeast(0f)
        val ih = (iy1 - iy0).coerceAtLeast(0f)
        val inter = iw * ih
        val union = a.width * a.height + b.width * b.height - inter
        return if (union > 1e-5f) inter / union else 0f
    }

    fun synthesize5PointFromEyePose(
        eyeMidX: Float,
        eyeMidY: Float,
        eyeDist: Float,
        rollRadians: Float,
        confidence: Float
    ): DetectedFace5 {
        val c = cos(rollRadians)
        val s = sin(rollRadians)
        fun rot(dx: Float, dy: Float): Pair<Float, Float> =
            (eyeMidX + dx * c - dy * s) to (eyeMidY + dx * s + dy * c)
        val halfEye = eyeDist * 0.5f
        val (reX, reY) = rot(-halfEye, 0f)
        val (leX, leY) = rot(halfEye, 0f)
        val (nX, nY) = rot(0f, eyeDist * 0.44f)
        val (rmX, rmY) = rot(-eyeDist * 0.36f, eyeDist * 0.86f)
        val (lmX, lmY) = rot(eyeDist * 0.36f, eyeDist * 0.86f)
        val boxW = eyeDist * 2.1f
        val boxH = eyeDist * 2.55f
        val boxX = (eyeMidX - boxW * 0.5f).coerceAtLeast(0f)
        val boxY = (eyeMidY - eyeDist * 0.88f).coerceAtLeast(0f)
        return DetectedFace5(
            x = boxX, y = boxY, width = boxW, height = boxH, confidence = confidence,
            landmarks = FaceLandmarks5(reX, reY, leX, leY, nX, nY, rmX, rmY, lmX, lmY)
        )
    }

    private fun findTensor(map: Map<String, FloatArray>, key: String): FloatArray? =
        map[key] ?: map.entries.firstOrNull { it.key.contains(key, ignoreCase = true) }?.value
}

/**
 * Offline face & 5-point landmark detector backed by `yunet-face-landmarks` via
 * [OnnxSessionPool] (`OnnxSessionLeaseManager`), with a zero-Play-Services fallback to
 * Android's built-in `android.media.FaceDetector`.
 */
class YuNetFaceLandmarkDetector(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool
) {
    data class DetectionResult(
        val faces: List<DetectedFace5>,
        val modelId: String,
        val usedYuNetOnnx: Boolean
    )

    suspend fun detectFaces(
        bitmap: Bitmap,
        scoreThreshold: Float = 0.60f,
        maxFaces: Int = 16
    ): DetectionResult = withContext(Dispatchers.Default) {
        val resolved = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.FACE_LANDMARKS,
                perJobOverrideModelId = "yunet-face-landmarks"
            )
        }.getOrNull()?.takeIf { it.spec.id == "yunet-face-landmarks" && it.primaryFile.isFile }

        if (resolved != null) {
            val yunetFaces = runCatching {
                runYuNetOnnx(resolved.primaryFile, bitmap, scoreThreshold, maxFaces)
            }.getOrNull()
            if (yunetFaces != null) {
                return@withContext DetectionResult(
                    faces = yunetFaces,
                    modelId = resolved.spec.id,
                    usedYuNetOnnx = true
                )
            }
        }

        val fallback = detectWithPlatformFaceDetector(bitmap, maxFaces)
        DetectionResult(
            faces = fallback,
            modelId = "android_face_detector",
            usedYuNetOnnx = false
        )
    }

    suspend fun isYuNetInstalled(): Boolean = runCatching {
        modelRepository.resolveModelForCapability(
            capability = LocalAiCapability.FACE_LANDMARKS,
            perJobOverrideModelId = "yunet-face-landmarks"
        )?.spec?.id == "yunet-face-landmarks"
    }.getOrDefault(false)

    private suspend fun runYuNetOnnx(
        modelFile: java.io.File,
        source: Bitmap,
        scoreThreshold: Float,
        maxFaces: Int
    ): List<DetectedFace5> = sessionPool.withQueueLease("yunet_landmarks") {
        sessionPool.withSequentialInference("yunet_detect") {
            sessionPool.withResilientSession(modelFile, slot = OnnxSessionPool.SLOT_SECONDARY) { env, session, _ ->
                val inputName = session.inputNames.firstOrNull() ?: "input"
                val info = session.inputInfo[inputName]?.info as? TensorInfo
                val shape = info?.shape
                val inH = shape?.getOrNull(2)?.toInt()?.takeIf { it > 0 } ?: 640
                val inW = shape?.getOrNull(3)?.toInt()?.takeIf { it > 0 } ?: 640

                val scale = min(inW.toFloat() / max(1, source.width), inH.toFloat() / max(1, source.height))
                val drawW = (source.width * scale).roundToInt().coerceIn(1, inW)
                val drawH = (source.height * scale).roundToInt().coerceIn(1, inH)

                val canvasBmp = Bitmap.createBitmap(inW, inH, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(canvasBmp)
                    canvas.drawColor(Color.BLACK)
                    val scaled = Bitmap.createScaledBitmap(source, drawW, drawH, true)
                    try {
                        canvas.drawBitmap(scaled, 0f, 0f, null)
                    } finally {
                        if (scaled !== source && !scaled.isRecycled) scaled.recycle()
                    }
                    // OpenCV YuNet expects NCHW float32 BGR in [0..255]
                    val pixels = IntArray(inW * inH)
                    canvasBmp.getPixels(pixels, 0, inW, 0, 0, inW, inH)
                    val plane = inW * inH
                    val inputFloats = FloatArray(plane * 3)
                    for (i in 0 until plane) {
                        val c = pixels[i]
                        inputFloats[i] = (c and 0xFF).toFloat()
                        inputFloats[plane + i] = ((c ushr 8) and 0xFF).toFloat()
                        inputFloats[plane * 2 + i] = ((c ushr 16) and 0xFF).toFloat()
                    }
                    OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(inputFloats),
                        longArrayOf(1L, 3L, inH.toLong(), inW.toLong())
                    ).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { results ->
                            val outMap = LinkedHashMap<String, FloatArray>()
                            for (entry in results) {
                                val t = entry.value as? OnnxTensor ?: continue
                                val fb = t.floatBuffer ?: continue
                                fb.rewind()
                                val arr = FloatArray(fb.remaining())
                                fb.get(arr)
                                outMap[entry.key] = arr
                            }
                            val rawFaces = YuNetOutputDecoder.decodeMultiScaleOutputs(
                                outputsByName = outMap,
                                inputWidth = inW,
                                inputHeight = inH,
                                scoreThreshold = scoreThreshold,
                                maxFaces = maxFaces
                            )
                            val invScale = 1f / scale.coerceAtLeast(1e-4f)
                            rawFaces.map { f ->
                                DetectedFace5(
                                    x = (f.x * invScale).coerceIn(0f, source.width.toFloat()),
                                    y = (f.y * invScale).coerceIn(0f, source.height.toFloat()),
                                    width = (f.width * invScale).coerceIn(1f, source.width.toFloat()),
                                    height = (f.height * invScale).coerceIn(1f, source.height.toFloat()),
                                    confidence = f.confidence,
                                    landmarks = f.landmarks.scaled(invScale, invScale)
                                )
                            }
                        }
                    }
                } finally {
                    if (!canvasBmp.isRecycled) canvasBmp.recycle()
                }
            }
        }
    }

    private fun detectWithPlatformFaceDetector(source: Bitmap, maxFaces: Int): List<DetectedFace5> {
        val longest = max(source.width, source.height)
        val scale = min(1f, 1024f / max(1, longest))
        val detW = ((source.width * scale).roundToInt() / 2 * 2).coerceAtLeast(64)
        val detH = (source.height * (detW.toFloat() / max(1, source.width))).roundToInt().coerceAtLeast(64)
        val rgb565 = Bitmap.createBitmap(detW, detH, Bitmap.Config.RGB_565)
        return try {
            val scaled = Bitmap.createScaledBitmap(source, detW, detH, true)
            try {
                Canvas(rgb565).drawBitmap(scaled, 0f, 0f, null)
            } finally {
                if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            }
            val detector = FaceDetector(detW, detH, maxFaces.coerceIn(1, 20))
            val raw = arrayOfNulls<FaceDetector.Face>(maxFaces.coerceIn(1, 20))
            val foundCount = detector.findFaces(rgb565, raw)
            val mapX = source.width.toFloat() / detW.toFloat()
            val mapY = source.height.toFloat() / detH.toFloat()
            buildList {
                for (i in 0 until foundCount) {
                    val f = raw[i] ?: continue
                    if (f.confidence() < FaceDetector.Face.CONFIDENCE_THRESHOLD) continue
                    val mid = PointF()
                    f.getMidPoint(mid)
                    val eyeDist = f.eyesDistance()
                    if (eyeDist < 4f) continue
                    val rollDeg = runCatching { f.pose(FaceDetector.Face.EULER_Z) }.getOrDefault(0f)
                    add(
                        YuNetOutputDecoder.synthesize5PointFromEyePose(
                            eyeMidX = mid.x * mapX,
                            eyeMidY = mid.y * mapY,
                            eyeDist = eyeDist * ((mapX + mapY) * 0.5f),
                            rollRadians = Math.toRadians(rollDeg.toDouble()).toFloat(),
                            confidence = f.confidence()
                        )
                    )
                }
            }
        } finally {
            if (!rgb565.isRecycled) rgb565.recycle()
        }
    }
}
