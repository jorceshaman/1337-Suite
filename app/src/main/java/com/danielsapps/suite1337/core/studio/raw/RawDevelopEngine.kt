package com.danielsapps.suite1337.core.studio.raw

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.size.Scale
import coil3.toBitmap
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.t8rin.raw_coder.RawDecodeMode
import com.t8rin.raw_coder.RawDecodeOptions
import com.t8rin.raw_coder.RawDemosaicQuality
import com.t8rin.raw_coder.RawDevelopSettings
import com.t8rin.raw_coder.RawHighlightRecovery
import com.t8rin.raw_coder.RawOutputColorSpace
import com.t8rin.raw_coder.RawWhiteBalance
import com.t8rin.raw_coder.coil.RawDecoder
import com.t8rin.raw_coder.coil.rawDecodeOptions
import com.t8rin.raw_coder.readRawInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.Deflater
import kotlin.math.min
import kotlin.math.roundToInt

data class RawSourceMetadata(
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val is16BitRaw: Boolean,
    val exifBadge: String?,
    val extension: String
)

/**
 * 16-bit tiled Camera RAW develop engine backed by `LibRawBridge` (`raw-coder`) with clean
 * [ImageFormatTranscoder] fallback for standard photos and streaming RFC-2083 16-bit PNG export.
 */
class RawDevelopEngine(
    private val context: Context,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val lutRepository: LutRepository,
    private val mountRegistryProvider: (() -> com.danielsapps.suite1337.core.explorer.fs.MountRegistry?)? = null,
    private val remoteStorageCoordinatorProvider: (() -> com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator?)? = null
) {
    private val cacheLock = Any()
    private var cachedUriString: String? = null
    private var cachedMeta: RawSourceMetadata? = null
    private var cachedPreviewRgb: FloatArray? = null
    private var cachedIsLinearSensor: Boolean = false

    private val rawCoilLoader: ImageLoader by lazy {
        ImageLoader.Builder(context)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .components { add(RawDecoder.Factory()) }
            .build()
    }

    /**
     * Loads and caches a bounded (`<= maxPreviewDimPx`) float32 RGB preview buffer for interactive
     * slider scrubbing. Evicted automatically via [onTrimMemory] or [clearCache].
     */
    suspend fun loadPreviewSource(
        uri: Uri,
        maxPreviewDimPx: Int = DEFAULT_PREVIEW_MAX_PX
    ): RawSourceMetadata = withContext(Dispatchers.IO) {
        val uriKey = uri.toString()
        synchronized(cacheLock) {
            if (cachedUriString == uriKey && cachedMeta != null && cachedPreviewRgb != null) {
                return@withContext cachedMeta!!
            }
        }

        storage.tryTakePersistableReadPermission(uri)
        val displayName = storage.resolveDisplayName(uri)
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val isRawExt = ext in MediaFormatRegistry.RAW_EXTENSIONS

        val decoded = decodeToFloatSource(
            uri = uri,
            displayName = displayName,
            ext = ext,
            isRawExt = isRawExt,
            isPreview = true,
            maxDimensionPx = maxPreviewDimPx
        )

        synchronized(cacheLock) {
            cachedUriString = uriKey
            cachedMeta = decoded.meta
            cachedPreviewRgb = decoded.rgbFloat
            cachedIsLinearSensor = decoded.isLinearSensor
        }
        decoded.meta
    }

    /**
     * Renders the cached preview buffer with [params] applied via [RawGradingPipelineCoordinator],
     * returning an `ARGB_8888` [Bitmap] for on-screen display. Pass `bypassAdjustments = true` for
     * Hold-to-Compare.
     */
    suspend fun renderPreviewBitmap(
        params: RawDevelopParams,
        bypassAdjustments: Boolean = false
    ): Bitmap? = withContext(Dispatchers.Default) {
        val (meta, baseRgb, isLinearSensor) = synchronized(cacheLock) {
            val m = cachedMeta ?: return@withContext null
            val rgb = cachedPreviewRgb ?: return@withContext null
            Triple(m, rgb, cachedIsLinearSensor)
        }
        val w = meta.width
        val h = meta.height
        val lutTable: Lut3dTable? = if (!bypassAdjustments && params.hasActiveLut) {
            lutRepository.loadTable(params.lutFilePath)
        } else null
        val workRgb = baseRgb.copyOf()
        val effectiveParams = if (bypassAdjustments) RawDevelopParams() else params
        val toneLut = if (!bypassAdjustments && params.hasNonDefaultCurve) {
            RawTileMathProcessor.buildMonotoneCubicToneCurveLut(params.toneCurveAnchors)
        } else FloatArray(0)
        RawGradingPipelineCoordinator.applyFullFloatPipeline(
            rgbFloat = workRgb, width = w, height = h, params = effectiveParams,
            toneLut = toneLut, lutTable = lutTable, isLinearSensorInput = isLinearSensor, tileRows = TILE_ROWS
        )
        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowArgb = IntArray(w)
        var src = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val ri = (workRgb[src].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val gi = (workRgb[src + 1].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val bi = (workRgb[src + 2].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                rowArgb[x] = Color.rgb(ri, gi, bi)
                src += 3
            }
            outBitmap.setPixels(rowArgb, 0, w, 0, y, w, 1)
        }
        outBitmap
    }

    /** Returns a copy of the cached preview buffer dimensions & float RGB for Point Color sampling. */
    fun samplePreviewRgbAt(normX: Float, normY: Float): Triple<Float, Float, Float>? = synchronized(cacheLock) {
        val m = cachedMeta ?: return null
        val rgb = cachedPreviewRgb ?: return null
        val x = (normX.coerceIn(0f, 1f) * (m.width - 1)).roundToInt().coerceIn(0, m.width - 1)
        val y = (normY.coerceIn(0f, 1f) * (m.height - 1)).roundToInt().coerceIn(0, m.height - 1)
        val idx = (y * m.width + x) * 3
        Triple(rgb[idx].coerceIn(0f, 1f), rgb[idx + 1].coerceIn(0f, 1f), rgb[idx + 2].coerceIn(0f, 1f))
    }

    /**
     * Develops the image into a temporary `FileProvider` URI for handing off directly to
     * Layer Photo Editor or Unified Masking Canvas without cluttering the user's Gallery.
     */
    suspend fun renderHandoffUri(
        inputUri: Uri,
        params: RawDevelopParams,
        maxDimensionPx: Int = 2560
    ): Uri = withContext(Dispatchers.IO) {
        val displayName = storage.resolveDisplayName(inputUri)
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val isRawExt = ext in MediaFormatRegistry.RAW_EXTENSIONS
        val decoded = decodeToFloatSource(
            uri = inputUri,
            displayName = displayName,
            ext = ext,
            isRawExt = isRawExt,
            isPreview = false,
            maxDimensionPx = maxDimensionPx
        )
        val lutTable = if (params.hasActiveLut) lutRepository.loadTable(params.lutFilePath) else null
        val outBmp = renderFullFloatToArgbBitmap(
            rgbFloat = decoded.rgbFloat,
            width = decoded.meta.width,
            height = decoded.meta.height,
            params = params,
            lutTable = lutTable,
            isLinearSensorInput = decoded.isLinearSensor
        )
        val scratch = storage.createSmartShareFile("raw_handoff", "png")
        try {
            transcoder.encodeBitmapToFile(outBmp, ImageOutputFormat.PNG, 100, scratch)
            storage.fileProviderUriFor(scratch)
        } finally {
            if (!outBmp.isRecycled) outBmp.recycle()
        }
    }

    /**
     * Executes a [MediaJob.DevelopRaw] export cleanly, preserving camera EXIF tags when enabled.
     */
    suspend fun executeDevelopRaw(
        job: MediaJob.DevelopRaw,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val params = RawDevelopParams.fromJson(job.paramsJson)
        val format = RawExportFormat.fromName(job.exportFormatName)
        val displayName = storage.resolveDisplayName(job.inputUri)
        val baseName = displayName.substringBeforeLast('.').ifBlank { "raw_photo" }
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val isRawExt = ext in MediaFormatRegistry.RAW_EXTENSIONS

        emitProgress(
            MediaProgress.Running(
                percent = 12,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = context.getString(R.string.raw_status_decoding)
            )
        )

        val localOrTempExif = resolveLocalFileOrStage(job.inputUri, ext)
        val scratch = storage.createScratchFile("raw_dev", format.extension)
        try {
            val boundPx = (job.maxDimensionPx ?: MAX_EXPORT_DIM_PX).coerceIn(512, MAX_EXPORT_DIM_PX)
            val lutTable = if (params.hasActiveLut) lutRepository.loadTable(params.lutFilePath) else null
            val toneLut = if (params.hasNonDefaultCurve) {
                RawTileMathProcessor.buildMonotoneCubicToneCurveLut(params.toneCurveAnchors)
            } else FloatArray(0)

            val outW: Int
            val outH: Int
            val nativeRawPair = if (isRawExt && localOrTempExif.file != null) {
                val wbMode = mapWbMode(params.wbMode)
                val highlightMode = when {
                    format == RawExportFormat.ULTRA_HDR_JPEG -> LibRawSensorDecoder.HIGHLIGHT_UNCLIP
                    params.highlightRecovery > 0.01f -> LibRawSensorDecoder.HIGHLIGHT_BLEND
                    else -> LibRawSensorDecoder.HIGHLIGHT_CLIP
                }
                LibRawSensorDecoder.decodeLinear16(
                    rawFile = localOrTempExif.file,
                    isPreview = false,
                    maxDimensionPx = boundPx,
                    wbMode = wbMode,
                    highlightMode = highlightMode
                )
            } else null

            val rawBitmap = if (nativeRawPair == null && isRawExt && localOrTempExif.file != null) {
                decodeLibRawBitmap(localOrTempExif.file, isPreview = false, maxDimensionPx = boundPx)
            } else null

            if (nativeRawPair != null) {
                val (_, nativeDecoded) = nativeRawPair
                outW = nativeDecoded.width
                outH = nativeDecoded.height
                emitProgress(
                    MediaProgress.Running(
                        percent = 65,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.raw_status_encoding, format.extension.uppercase(Locale.US))
                    )
                )
                exportFromBuffer(
                    width = outW,
                    height = outH,
                    format = format,
                    quality = job.quality,
                    scratch = scratch,
                    params = params,
                    toneLut = toneLut,
                    lutTable = lutTable,
                    isLinearSensorInput = true,
                    ultraHdrSource = if (format == RawExportFormat.ULTRA_HDR_JPEG) nativeDecoded else null
                ) { y, outRowRgb ->
                    LibRawSensorDecoder.copyLinear16RowToFloat(nativeDecoded, y, outRowRgb)
                }
            } else if (rawBitmap != null) {
                outW = rawBitmap.width
                outH = rawBitmap.height
                emitProgress(
                    MediaProgress.Running(
                        percent = 45,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.raw_status_developing)
                    )
                )
                val isF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    rawBitmap.config == Bitmap.Config.RGBA_F16
                val byteCount = rawBitmap.rowBytes * rawBitmap.height
                val rowBytes = rawBitmap.rowBytes
                val directBuf = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
                try {
                    rawBitmap.copyPixelsToBuffer(directBuf)
                } finally {
                    if (!rawBitmap.isRecycled) rawBitmap.recycle()
                }
                directBuf.rewind()
                val shortBuf = directBuf.asShortBuffer()
                val halfRowStride = rowBytes / 2

                emitProgress(
                    MediaProgress.Running(
                        percent = 68,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.raw_status_encoding, format.extension.uppercase(Locale.US))
                    )
                )
                exportFromBuffer(
                    width = outW,
                    height = outH,
                    format = format,
                    quality = job.quality,
                    scratch = scratch,
                    params = params,
                    toneLut = toneLut,
                    lutTable = lutTable
                ) { y, outRowRgb ->
                    if (isF16) {
                        var pos = y * halfRowStride
                        var dst = 0
                        for (x in 0 until outW) {
                            outRowRgb[dst++] = RawTileMathProcessor.halfBitsToFloat(shortBuf.get(pos))
                            outRowRgb[dst++] = RawTileMathProcessor.halfBitsToFloat(shortBuf.get(pos + 1))
                            outRowRgb[dst++] = RawTileMathProcessor.halfBitsToFloat(shortBuf.get(pos + 2))
                            pos += 4
                        }
                    } else {
                        var bytePos = y * rowBytes
                        var dst = 0
                        for (x in 0 until outW) {
                            outRowRgb[dst++] = (directBuf.get(bytePos).toInt() and 0xFF) / 255f
                            outRowRgb[dst++] = (directBuf.get(bytePos + 1).toInt() and 0xFF) / 255f
                            outRowRgb[dst++] = (directBuf.get(bytePos + 2).toInt() and 0xFF) / 255f
                            bytePos += 4
                        }
                    }
                }
            } else {
                val decoded = decodeToFloatSource(
                    uri = job.inputUri,
                    displayName = displayName,
                    ext = ext,
                    isRawExt = isRawExt,
                    isPreview = false,
                    maxDimensionPx = boundPx
                )
                outW = decoded.meta.width
                outH = decoded.meta.height
                emitProgress(
                    MediaProgress.Running(
                        percent = 62,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.raw_status_encoding, format.extension.uppercase(Locale.US))
                    )
                )
                exportFromBuffer(
                    width = outW,
                    height = outH,
                    format = format,
                    quality = job.quality,
                    scratch = scratch,
                    params = params,
                    toneLut = toneLut,
                    lutTable = lutTable,
                    isLinearSensorInput = decoded.isLinearSensor
                ) { y, outRowRgb ->
                    System.arraycopy(decoded.rgbFloat, y * outW * 3, outRowRgb, 0, outW * 3)
                }
            }

            if (params.preserveExif && localOrTempExif.file != null) {
                emitProgress(
                    MediaProgress.Running(
                        percent = 90,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.raw_status_encoding, format.extension.uppercase(Locale.US))
                    )
                )
                RawExifPreserver.copyCameraExif(
                    sourceFile = localOrTempExif.file,
                    targetFile = scratch,
                    outputWidth = outW,
                    outputHeight = outH,
                    includeGps = true
                )
            }

            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_developed",
                extension = format.extension,
                mimeType = format.mimeType,
                resolutionLabel = "${outW}x${outH}",
                codecLabel = if (format.is16Bit) "png16" else format.extension,
                toolLabel = "raw_develop"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.NATIVE_IMAGE))
        } finally {
            scratch.delete()
            if (localOrTempExif.deleteOnFinish) {
                localOrTempExif.file?.delete()
            }
        }
    }

    private suspend fun exportFromBuffer(
        width: Int,
        height: Int,
        format: RawExportFormat,
        quality: Int,
        scratch: File,
        params: RawDevelopParams,
        toneLut: FloatArray,
        lutTable: Lut3dTable?,
        isLinearSensorInput: Boolean = false,
        ultraHdrSource: DecodedLinear16Raw? = null,
        fillRow: (y: Int, rowRgb: FloatArray) -> Unit
    ) {
        val needsFullFrame = params.grading.optics.hasSpatialPresence ||
            params.grading.optics.hasOptics ||
            params.grading.localMasks.isNotEmpty()
        if (needsFullFrame) {
            RawGradingPipelineCoordinator.exportFullFrameWithGrading(
                width, height, format, quality, scratch, params, toneLut, lutTable, transcoder, isLinearSensorInput, fillRow, ultraHdrSource
            )
            return
        }
        val curveLuts = if (params.grading.rgbCurves.isIdentity) null else RawLightroomGradingEngine.RgbCurvesLutSet.fromParams(params.grading.rgbCurves)
        val wbMul = FloatArray(3)
        val tmpLut = FloatArray(3)
        if (format == RawExportFormat.PNG_16BIT) {
            scratch.outputStream().use { out ->
                Png16BitEncoder.encodeStreaming(
                    width = width,
                    height = height,
                    output = out,
                    compressionLevel = Deflater.BEST_SPEED
                ) { y, rowRgb ->
                    fillRow(y, rowRgb)
                    if (isLinearSensorInput || !params.isIdentity) {
                        RawTileMathProcessor.processFloatRgbTile(
                            rgbTile = rowRgb,
                            pixelCount = width,
                            params = params,
                            toneLut = toneLut,
                            lut3d = lutTable,
                            wbMul = wbMul,
                            tmpLutRgb = tmpLut,
                            isLinearSensorInput = isLinearSensorInput,
                            grading = params.grading,
                            rgbCurveLuts = curveLuts
                        )
                    }
                }
            }
            return
        }

        val outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rowRgb = FloatArray(width * 3)
        val rowArgb = IntArray(width)
        try {
            for (y in 0 until height) {
                fillRow(y, rowRgb)
                if (isLinearSensorInput || !params.isIdentity) {
                    RawTileMathProcessor.processFloatRgbTile(
                        rgbTile = rowRgb,
                        pixelCount = width,
                        params = params,
                        toneLut = toneLut,
                        lut3d = lutTable,
                        wbMul = wbMul,
                        tmpLutRgb = tmpLut,
                        isLinearSensorInput = isLinearSensorInput,
                        grading = params.grading,
                        rgbCurveLuts = curveLuts
                    )
                }
                var src = 0
                for (x in 0 until width) {
                    val ri = (rowRgb[src].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    val gi = (rowRgb[src + 1].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    val bi = (rowRgb[src + 2].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    rowArgb[x] = Color.rgb(ri, gi, bi)
                    src += 3
                }
                outBitmap.setPixels(rowArgb, 0, width, 0, y, width, 1)
            }
            if (format == RawExportFormat.ULTRA_HDR_JPEG &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ultraHdrSource != null
            ) {
                val hdrBmp = UltraHdrGainmapSynthesizer.synthesizeUltraHdrBitmap(
                    decoded = ultraHdrSource,
                    sdrBitmap = outBitmap,
                    exposureBoostEv = params.exposureEv
                )
                try {
                    scratch.outputStream().use { out ->
                        hdrBmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), out)
                    }
                } finally {
                    if (hdrBmp !== outBitmap && !hdrBmp.isRecycled) hdrBmp.recycle()
                }
            } else {
                val imageFmt = when (format) {
                    RawExportFormat.WEBP_LOSSLESS -> ImageOutputFormat.WEBP_LOSSLESS
                    RawExportFormat.WEBP_LOSSY -> ImageOutputFormat.WEBP
                    RawExportFormat.JPEG, RawExportFormat.ULTRA_HDR_JPEG -> ImageOutputFormat.JPEG
                    RawExportFormat.PNG_16BIT -> ImageOutputFormat.PNG
                }
                transcoder.encodeBitmapToFile(outBitmap, imageFmt, quality.coerceIn(10, 100), scratch)
            }
        } finally {
            if (!outBitmap.isRecycled) outBitmap.recycle()
        }
    }

    private fun renderFullFloatToArgbBitmap(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        params: RawDevelopParams,
        lutTable: Lut3dTable?,
        isLinearSensorInput: Boolean = false
    ): Bitmap {
        val outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val workRgb = rgbFloat.copyOf()
        val toneLut = if (params.hasNonDefaultCurve) {
            RawTileMathProcessor.buildMonotoneCubicToneCurveLut(params.toneCurveAnchors)
        } else FloatArray(0)
        if (isLinearSensorInput || !params.isIdentity) {
            RawGradingPipelineCoordinator.applyFullFloatPipeline(
                rgbFloat = workRgb, width = width, height = height, params = params,
                toneLut = toneLut, lutTable = lutTable, isLinearSensorInput = isLinearSensorInput, tileRows = TILE_ROWS
            )
        }
        val rowArgb = IntArray(width)
        var src = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ri = (workRgb[src].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val gi = (workRgb[src + 1].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val bi = (workRgb[src + 2].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                rowArgb[x] = Color.rgb(ri, gi, bi)
                src += 3
            }
            outBitmap.setPixels(rowArgb, 0, width, 0, y, width, 1)
        }
        return outBitmap
    }

    private data class DecodedFloatSource(
        val meta: RawSourceMetadata,
        val rgbFloat: FloatArray,
        val isLinearSensor: Boolean = false
    )

    private suspend fun decodeToFloatSource(
        uri: Uri,
        displayName: String,
        ext: String,
        isRawExt: Boolean,
        isPreview: Boolean,
        maxDimensionPx: Int
    ): DecodedFloatSource {
        val staged = resolveLocalFileOrStage(uri, ext)
        try {
            val exifBadge = staged.file?.let { RawExifPreserver.readBadgeSummary(it) }

            // Primary: 16 KB-aligned native LibRaw 0.21.4 true linear 14/16-bit sensor decoder
            val nativePair = if (isRawExt && staged.file != null) {
                LibRawSensorDecoder.decodeLinear16(
                    rawFile = staged.file,
                    isPreview = isPreview,
                    maxDimensionPx = maxDimensionPx,
                    wbMode = LibRawSensorDecoder.WB_AS_SHOT,
                    highlightMode = LibRawSensorDecoder.HIGHLIGHT_BLEND
                )
            } else null
            if (nativePair != null) {
                val (sensorMeta, decodedRaw) = nativePair
                return DecodedFloatSource(
                    meta = RawSourceMetadata(
                        uri = uri,
                        displayName = displayName,
                        width = decodedRaw.width,
                        height = decodedRaw.height,
                        is16BitRaw = true,
                        exifBadge = sensorMeta.formatBadgeSummary() ?: exifBadge,
                        extension = ext
                    ),
                    rgbFloat = decodedRaw.toNormalizedLinearFloatRgb(),
                    isLinearSensor = true
                )
            }

            val libRawBitmap = if (isRawExt && staged.file != null) {
                decodeLibRawBitmap(staged.file, isPreview = isPreview, maxDimensionPx = maxDimensionPx)
            } else null

            if (libRawBitmap != null) {
                try {
                    val isF16 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        libRawBitmap.config == Bitmap.Config.RGBA_F16
                    val rgb = bitmapToFloatRgb(libRawBitmap, isF16)
                    return DecodedFloatSource(
                        meta = RawSourceMetadata(
                            uri = uri,
                            displayName = displayName,
                            width = libRawBitmap.width,
                            height = libRawBitmap.height,
                            is16BitRaw = isF16,
                            exifBadge = exifBadge,
                            extension = ext
                        ),
                        rgbFloat = rgb
                    )
                } finally {
                    if (!libRawBitmap.isRecycled) libRawBitmap.recycle()
                }
            }

            // Fallback cleanly to ImageFormatTranscoder for non-RAW images or exotic cameras
            val bmp = transcoder.decodeBitmap(uri, maxDimensionPx = maxDimensionPx)
            try {
                val rgb = bitmapToFloatRgb(bmp, isF16 = false)
                return DecodedFloatSource(
                    meta = RawSourceMetadata(
                        uri = uri,
                        displayName = displayName,
                        width = bmp.width,
                        height = bmp.height,
                        is16BitRaw = false,
                        exifBadge = exifBadge,
                        extension = ext
                    ),
                    rgbFloat = rgb
                )
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        } finally {
            if (staged.deleteOnFinish) {
                staged.file?.delete()
            }
        }
    }

    private suspend fun decodeLibRawBitmap(
        rawFile: File,
        isPreview: Boolean,
        maxDimensionPx: Int
    ): Bitmap? = runCatching {
        val info = rawFile.readRawInfo() ?: return@runCatching null
        val srcMax = maxOf(info.orientedWidth, info.orientedHeight).coerceAtLeast(1)
        val scale = (maxDimensionPx.toFloat() / srcMax.toFloat()).coerceAtMost(1f)
        val targetW = (info.orientedWidth * scale).roundToInt().coerceAtLeast(1)
        val targetH = (info.orientedHeight * scale).roundToInt().coerceAtLeast(1)
        val targetConfig = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Bitmap.Config.RGBA_F16
        } else {
            Bitmap.Config.ARGB_8888
        }
        val settings = RawDevelopSettings(
            whiteBalance = RawWhiteBalance.Camera,
            outputColorSpace = RawOutputColorSpace.SRgb,
            highlightRecovery = RawHighlightRecovery.Blend,
            exposureCompensationEv = 0f,
            highlightPreservation = 0.5f,
            autoBrightness = false,
            brightness = 1f,
            quality = if (isPreview) RawDemosaicQuality.Linear else RawDemosaicQuality.Ahd,
            halfSize = isPreview,
            applyOrientation = true
        )
        val decodeOptions = RawDecodeOptions(
            mode = RawDecodeMode.Developed,
            developSettings = settings
        )
        val request = ImageRequest.Builder(context)
            .data(rawFile)
            .size(targetW, targetH)
            .scale(Scale.FIT)
            .allowHardware(false)
            .bitmapConfig(targetConfig)
            .rawDecodeOptions(decodeOptions)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
        val result = rawCoilLoader.execute(request)
        val image = (result as? SuccessResult)?.image ?: return@runCatching null
        (image as? BitmapImage)?.bitmap ?: image.toBitmap()
    }.getOrNull()

    private fun bitmapToFloatRgb(bitmap: Bitmap, isF16: Boolean): FloatArray =
        RawGradingPipelineCoordinator.bitmapToFloatRgb(bitmap, isF16)

    private data class StagedFile(val file: File?, val deleteOnFinish: Boolean)

    private suspend fun resolveLocalFileOrStage(uri: Uri, ext: String): StagedFile {
        val local = storage.resolveLocalFileOrNull(uri)
        if (local != null && local.isFile) {
            return StagedFile(local, deleteOnFinish = false)
        }
        val uriStr = uri.toString()
        if (com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver.isRemoteExplorerUri(uriStr)) {
            val remote = com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver.resolveRemoteLocation(
                uriString = uriStr,
                mountRegistry = mountRegistryProvider?.invoke(),
                remoteStorageCoordinator = remoteStorageCoordinatorProvider?.invoke()
            )
            if (remote != null) {
                val scratch = storage.createScratchFile("raw_remote", ext.ifBlank { "dng" })
                val ok = runCatching {
                    remote.fileSystem.openInputStream(remote.normalizedPath).use { input ->
                        scratch.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                    }
                    scratch.length() > 0L
                }.getOrDefault(false)
                if (ok) return StagedFile(scratch, deleteOnFinish = true)
                scratch.delete()
            }
        }
        val scratch = runCatching {
            storage.copyUriToScratchFile(uri, "raw_src", ext.ifBlank { "dng" })
        }.getOrNull()
        return StagedFile(scratch, deleteOnFinish = scratch != null)
    }

    private fun mapWbMode(mode: RawWhiteBalanceMode): Int = when (mode) {
        RawWhiteBalanceMode.AS_SHOT -> LibRawSensorDecoder.WB_AS_SHOT
        RawWhiteBalanceMode.AUTO -> LibRawSensorDecoder.WB_AUTO
        RawWhiteBalanceMode.DAYLIGHT -> LibRawSensorDecoder.WB_DAYLIGHT
        RawWhiteBalanceMode.CLOUDY,
        RawWhiteBalanceMode.TUNGSTEN,
        RawWhiteBalanceMode.CUSTOM -> LibRawSensorDecoder.WB_AS_SHOT
    }

    fun clearCache() {
        synchronized(cacheLock) {
            cachedUriString = null
            cachedMeta = null
            cachedPreviewRgb = null
            cachedIsLinearSensor = false
        }
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearCache()
        }
    }

    companion object {
        const val TILE_ROWS = 128
        const val DEFAULT_PREVIEW_MAX_PX = 1280
        const val MAX_EXPORT_DIM_PX = 4096
    }
}
