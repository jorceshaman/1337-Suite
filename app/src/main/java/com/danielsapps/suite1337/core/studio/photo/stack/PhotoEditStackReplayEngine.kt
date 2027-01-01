package com.danielsapps.suite1337.core.studio.photo.stack

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PixelFrame(
    val pixels: IntArray,
    val width: Int,
    val height: Int
)

/**
 * Pure-JVM deterministic replay engine for [PhotoEditStack].
 * Supports incremental step-prefix caching so editing step `k` only replays steps `k..n-1`.
 */
object PhotoEditStackReplayEngine {

    class PrefixCache(private val maxEntries: Int = 8) {
        private val cache = object : LinkedHashMap<Int, Pair<Int, PixelFrame>>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<Int, PixelFrame>>?): Boolean =
                size > maxEntries
        }

        fun get(stepIndex: Int, prefixHash: Int): PixelFrame? {
            val entry = cache[stepIndex] ?: return null
            return if (entry.first == prefixHash) entry.second else null
        }

        fun put(stepIndex: Int, prefixHash: Int, frame: PixelFrame) {
            cache[stepIndex] = prefixHash to frame
        }

        fun clear() = cache.clear()
    }

    fun replayPixels(
        base: PixelFrame,
        stack: PhotoEditStack,
        overlayProvider: (String) -> PixelFrame? = { null },
        aiInpaintProvider: ((PixelFrame, BooleanArray) -> PixelFrame?)? = null,
        prefixCache: PrefixCache? = null,
        stopAfterStepIndex: Int = stack.steps.lastIndex
    ): PixelFrame {
        if (stack.steps.isEmpty() || stopAfterStepIndex < 0) return base
        val endIndex = stopAfterStepIndex.coerceAtMost(stack.steps.lastIndex)
        val rollingHashes = IntArray(endIndex + 1)
        var h = 17
        for (i in 0..endIndex) {
            h = 31 * h + stack.steps[i].hashCode()
            rollingHashes[i] = h
        }

        var startIndex = 0
        var current = base
        if (prefixCache != null) {
            for (i in endIndex downTo 0) {
                val cached = prefixCache.get(i, rollingHashes[i])
                if (cached != null) {
                    current = cached
                    startIndex = i + 1
                    break
                }
            }
        }

        for (i in startIndex..endIndex) {
            val step = stack.steps[i]
            if (step.enabled && step.opacity > 0.001f) {
                current = applyStep(current, step, overlayProvider, aiInpaintProvider)
            }
            prefixCache?.put(i, rollingHashes[i], current)
        }
        return current
    }

    fun applyStep(
        input: PixelFrame,
        step: PhotoEditStep,
        overlayProvider: (String) -> PixelFrame? = { null },
        aiInpaintProvider: ((PixelFrame, BooleanArray) -> PixelFrame?)? = null
    ): PixelFrame {
        val processed = when (val p = step.toolPayload) {
            is PhotoToolPayload.TuneImage -> PixelFrame(
                PhotoColorAndUPointEngine.applyTuneImage(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.Details -> PixelFrame(
                PhotoColorAndUPointEngine.applyDetails(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.WhiteBalance -> PixelFrame(
                PhotoColorAndUPointEngine.applyWhiteBalance(input.pixels, p),
                input.width, input.height
            )
            is PhotoToolPayload.SelectiveUPoint -> PixelFrame(
                PhotoColorAndUPointEngine.applySelectiveUPoint(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.Healing -> {
                val mask = PatchMatchAndBlurEngine.rasterizeHealStrokesToMask(input.width, input.height, p.strokes)
                val anyMasked = mask.any { it }
                if (!anyMasked) return input
                val aiOut = if (p.useOnnxAiInpaint && aiInpaintProvider != null) {
                    runCatching { aiInpaintProvider(input, mask) }.getOrNull()
                } else null
                aiOut ?: PixelFrame(
                    PatchMatchAndBlurEngine.inpaintPatchMatch(input.pixels, input.width, input.height, mask),
                    input.width, input.height
                )
            }
            is PhotoToolPayload.Perspective -> PixelFrame(
                PerspectiveAndExpandEngine.applyPerspective(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.ExpandCanvas -> {
                val (px, nw, nh) = PerspectiveAndExpandEngine.applyExpandCanvas(input.pixels, input.width, input.height, p)
                PixelFrame(px, nw, nh)
            }
            is PhotoToolPayload.Vignette -> PixelFrame(
                PhotoColorAndUPointEngine.applyVignette(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.LensBlur -> PixelFrame(
                PatchMatchAndBlurEngine.applyLensBlur(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.MotionBlur -> PixelFrame(
                PatchMatchAndBlurEngine.applyMotionBlur(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.HdrScape -> PixelFrame(
                PhotoColorAndUPointEngine.applyHdrScape(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.TonalContrast -> PixelFrame(
                PhotoColorAndUPointEngine.applyTonalContrast(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.CreativeLook -> PixelFrame(
                PhotoColorAndUPointEngine.applyCreativeLook(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.FrameBorder -> PixelFrame(
                PerspectiveAndExpandEngine.applyFrameBorder(input.pixels, input.width, input.height, p),
                input.width, input.height
            )
            is PhotoToolPayload.DoubleExposure -> {
                val over = if (p.overlayUri.isNotBlank()) overlayProvider(p.overlayUri) else null
                PixelFrame(
                    PatchMatchAndBlurEngine.applyDoubleExposure(
                        input.pixels, input.width, input.height, over?.pixels, over?.width ?: 0, over?.height ?: 0, p
                    ),
                    input.width, input.height
                )
            }
            is PhotoToolPayload.HslMixer -> PixelFrame(
                PhotoStackLightroomBridge.applyHslMixer(input.pixels, p.mixer),
                input.width, input.height
            )
            is PhotoToolPayload.ColorWheels -> PixelFrame(
                PhotoStackLightroomBridge.applyColorWheels(input.pixels, p.wheels),
                input.width, input.height
            )
            is PhotoToolPayload.RgbCurves -> PixelFrame(
                PhotoStackLightroomBridge.applyRgbCurves(input.pixels, p.curves),
                input.width, input.height
            )
            is PhotoToolPayload.DehazeOptics -> PixelFrame(
                PhotoStackLightroomBridge.applyDehazeOptics(input.pixels, input.width, input.height, p.optics),
                input.width, input.height
            )
            is PhotoToolPayload.LocalMasks -> PixelFrame(
                PhotoStackLightroomBridge.applyLocalMasks(input.pixels, input.width, input.height, p.masks),
                input.width, input.height
            )
        }

        val mask = step.stepBrushMask
        val stepOpacity = step.opacity.coerceIn(0f, 1f)
        if (mask == null && stepOpacity >= 0.999f) return processed
        if (processed.width != input.width || processed.height != input.height) {
            return processed // Canvas-expanding ops cannot pixel-blend against smaller input dimensions
        }

        val alphaBytes = mask?.decodeAlphaBytes()
        val hasValidMask = mask != null && alphaBytes != null && alphaBytes.isNotEmpty()
        val blended = IntArray(input.pixels.size)
        val w = input.width
        val h = input.height
        val denomX = (w - 1).coerceAtLeast(1).toFloat()
        val denomY = (h - 1).coerceAtLeast(1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            val ny = y / denomY
            for (x in 0 until w) {
                val i = row + x
                val mW = if (hasValidMask) mask.sampleNormalized(alphaBytes, x / denomX, ny) else 1f
                val t = (stepOpacity * mW).coerceIn(0f, 1f)
                if (t <= 0.001f) {
                    blended[i] = input.pixels[i]
                } else if (t >= 0.999f) {
                    blended[i] = processed.pixels[i]
                } else {
                    blended[i] = blendArgbLinear(input.pixels[i], processed.pixels[i], t)
                }
            }
        }
        return PixelFrame(blended, w, h)
    }

    private fun blendArgbLinear(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val c0 = (a ushr shift) and 0xFF
            val c1 = (b ushr shift) and 0xFF
            return (c0 + (c1 - c0) * t).roundToInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/**
 * Android Bitmap wrapper around [PhotoEditStackReplayEngine] preserving Ultra HDR `Bitmap.gainmap`
 * and seamlessly invoking optional `LaMa-Dilated` / `MI-GAN` ONNX inpainting via `OnnxSessionLeaseManager`.
 */
object PhotoEditStackBitmapRenderer {

    fun bitmapToFrame(bitmap: Bitmap): PixelFrame {
        val sw = UniversalPhotoStreamResolver.ensureSoftwareArgb8888(bitmap)
        val pixels = IntArray(sw.width * sw.height)
        sw.getPixels(pixels, 0, sw.width, 0, 0, sw.width, sw.height)
        return PixelFrame(pixels, sw.width, sw.height)
    }

    fun frameToBitmap(frame: PixelFrame, sourceForGainmap: Bitmap? = null): Bitmap {
        val out = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        out.setPixels(frame.pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        if (sourceForGainmap != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            sourceForGainmap.hasGainmap()
        ) {
            runCatching {
                sourceForGainmap.gainmap?.let { gm ->
                    val gmBmp = gm.gainmapContents
                    val scaledGm = if (gmBmp.width > 0 && gmBmp.height > 0 &&
                        (sourceForGainmap.width != frame.width || sourceForGainmap.height != frame.height)
                    ) {
                        val nw = (gmBmp.width.toFloat() * frame.width / sourceForGainmap.width.coerceAtLeast(1))
                            .roundToInt().coerceAtLeast(1)
                        val nh = (gmBmp.height.toFloat() * frame.height / sourceForGainmap.height.coerceAtLeast(1))
                            .roundToInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(gmBmp, nw, nh, true)
                    } else {
                        gmBmp.copy(gmBmp.config ?: Bitmap.Config.ALPHA_8, false)
                    }
                    out.gainmap = ImageFormatTranscoder.cloneGainmapWithContents(gm, scaledGm)
                }
            }
        }
        return out
    }

    suspend fun renderBitmap(
        context: Context,
        baseBitmap: Bitmap,
        stack: PhotoEditStack,
        mountRegistry: MountRegistry? = null,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null,
        transcoder: ImageFormatTranscoder? = null,
        localAiImageEngine: LocalAiImageEngine? = null,
        localAiModelRepository: LocalAiModelRepository? = null,
        prefixCache: PhotoEditStackReplayEngine.PrefixCache? = null,
        overlayFrameCache: MutableMap<String, PixelFrame>? = null
    ): Bitmap = withContext(Dispatchers.Default) {
        if (stack.steps.isEmpty()) return@withContext baseBitmap
        val baseFrame = bitmapToFrame(baseBitmap)

        // Pre-decode referenced Double Exposure overlays via UniversalPhotoStreamResolver
        val overlayUris = stack.steps
            .filter { it.enabled }
            .mapNotNull { (it.toolPayload as? PhotoToolPayload.DoubleExposure)?.overlayUri?.takeIf { u -> u.isNotBlank() } }
            .distinct()
        val overlays = HashMap<String, PixelFrame>(overlayUris.size)
        for (rawUri in overlayUris) {
            val cached = overlayFrameCache?.get(rawUri)
            if (cached != null) {
                overlays[rawUri] = cached
                continue
            }
            val resolved = UniversalPhotoStreamResolver.resolveSource(
                uriString = rawUri,
                contentUri = runCatching { Uri.parse(rawUri) }.getOrNull(),
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator
            )
            val decoded = UniversalPhotoStreamResolver.decodePhoto(
                context = context,
                source = resolved,
                maxSidePx = maxOf(baseFrame.width, baseFrame.height).coerceIn(512, 2048),
                fullRes = false,
                mountRegistry = mountRegistry,
                transcoder = transcoder
            )?.bitmap
            if (decoded != null) {
                val frame = bitmapToFrame(decoded)
                decoded.recycle()
                overlays[rawUri] = frame
                overlayFrameCache?.put(rawUri, frame)
            }
        }

        // Optional ONNX inpainting via LaMa-Dilated / MI-GAN when downloaded
        val aiEngine = localAiImageEngine
        val hasAiInpaint = aiEngine != null &&
            localAiModelRepository?.resolveModelForCapability(LocalAiCapability.OBJECT_ERASE_INPAINT) != null
        val aiInpaintProvider: ((PixelFrame, BooleanArray) -> PixelFrame?)? = if (hasAiInpaint) {
            { frame, mask ->
                val bmp = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
                bmp.setPixels(frame.pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                val maskFloats = FloatArray(mask.size) { if (mask[it]) 1f else 0f }
                val res = kotlinx.coroutines.runBlocking {
                    aiEngine.eraseMaskedRegion(bmp, maskFloats, frame.width, frame.height)
                }.getOrNull()
                bmp.recycle()
                res?.outputBitmap?.let { outBmp ->
                    try { bitmapToFrame(outBmp) } finally { if (!outBmp.isRecycled) outBmp.recycle() }
                }
            }
        } else null

        val resultFrame = PhotoEditStackReplayEngine.replayPixels(
            base = baseFrame,
            stack = stack,
            overlayProvider = { overlays[it] },
            aiInpaintProvider = aiInpaintProvider,
            prefixCache = prefixCache
        )
        frameToBitmap(resultFrame, sourceForGainmap = baseBitmap)
    }
}
