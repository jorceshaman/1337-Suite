package com.danielsapps.suite1337.core.ai.iopaint

import android.graphics.Bitmap
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer
import com.danielsapps.suite1337.core.ai.remote.PreparedAiPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiTierLimits
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Self-Hosted IOPaint REST client powered by the shared 2-tier [RemoteAiClient].
 *
 * - Queries `/api/v1/server-config` & `/api/v1/model` for models (`LaMa`, `MAT`, `CV2`,
 *   `PowerPaint`, `SD`, `SDXL`, `Flux`) and enabled server plugins (`RemoveBG`, `RealESRGAN`,
 *   `GFPGAN`, `RestoreFormer`, `InteractiveSeg`).
 * - Supports dynamic runtime model switching (`POST /api/v1/model`), `/api/v1/inpaint` (erase,
 *   prompt + negative prompt, seed, steps, CFG, HD strategy, extender outpainting),
 *   `/api/v1/run_plugin_gen_image`, and `/api/v1/run_plugin_gen_mask`.
 * - Automatically clamps image dimensions to Tier 1 (`4096px`) vs. Tier 2 (`2048px`) ceilings,
 *   honors the `1/1` GPU mutex in `ServiceTransferPolicy`, and publishes host status/VRAM metadata
 *   to [ServiceQuotaMonitor].
 */
class IOPaintApiClient(
    private val remoteAiClient: RemoteAiClient,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    suspend fun fetchServerCapabilities(
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintServerCapabilities = withContext(Dispatchers.IO) {
        val configResp = remoteAiClient.getJson(
            serviceId = RemoteServiceId.IOPAINT,
            path = "/api/v1/server-config",
            cancellationToken = cancellationToken
        )
        val configObj = ImmichJson.parseObjectOrNull(configResp.bodyText)

        val currentModelObj = try {
            val modelResp = remoteAiClient.getJson(
                serviceId = RemoteServiceId.IOPAINT,
                path = "/api/v1/model",
                cancellationToken = cancellationToken
            )
            ImmichJson.parseObjectOrNull(modelResp.bodyText)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        val capabilities = parseServerCapabilities(
            serverConfigObj = configObj,
            currentModelObj = currentModelObj,
            resolvedTier = configResp.resolvedTier,
            fetchedAtMs = clockMs()
        )

        publishCapabilitiesToQuotaMonitor(capabilities)
        capabilities
    }

    suspend fun switchModel(
        modelName: String,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintModelInfo = withContext(Dispatchers.IO) {
        val cleanName = modelName.trim()
        require(cleanName.isNotEmpty()) { "Model name cannot be blank" }

        val resp = try {
            remoteAiClient.postJson(
                serviceId = RemoteServiceId.IOPAINT,
                path = "/api/v1/model",
                jsonBody = ImmichJson.stringify(ImmichJson.obj("name" to cleanName)),
                allowTier2Failover = false,
                cancellationToken = cancellationToken
            )
        } catch (httpEx: RemoteAiHttpException) {
            if (httpEx.statusCode == 422 || httpEx.statusCode == 400) {
                remoteAiClient.postJson(
                    serviceId = RemoteServiceId.IOPAINT,
                    path = "/api/v1/model",
                    jsonBody = ImmichJson.stringify(ImmichJson.obj("model" to cleanName)),
                    allowTier2Failover = false,
                    cancellationToken = cancellationToken
                )
            } else {
                throw httpEx
            }
        }

        val parsed = ImmichJson.parseObjectOrNull(resp.bodyText)?.let(::parseModelInfo)
            ?: IOPaintModelInfo(
                name = cleanName,
                family = IOPaintModelFamily.classify(cleanName)
            )
        runCatching {
            quotaMonitor.updateRemoteQuotaCache(
                serviceId = RemoteServiceId.IOPAINT,
                usedBytes = null,
                totalBytes = null,
                availableBytes = null,
                note = "Model: ${parsed.name} • ${resp.resolvedTier.label}"
            )
        }
        parsed
    }

    suspend fun inpaintBitmap(
        sourceBitmap: Bitmap,
        maskHistory: UnifiedMaskHistoryState,
        dilationPx: Int = 0,
        featherPx: Int = 0,
        params: IOPaintInpaintParams = IOPaintInpaintParams(),
        outpaintPadding: OutpaintPadding? = null,
        activeModelSupportsExtender: Boolean = true,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatch: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintImageResponse {
        val resp = remoteAiClient.executeJsonOrBinary(
            serviceId = RemoteServiceId.IOPAINT,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatch,
            cancellationToken = cancellationToken
        ) { endpoint ->
            val effectivePadding = outpaintPadding?.takeIf { it.hasAnyExpansion }
            val maxEdgeCap = if (effectivePadding != null && !activeModelSupportsExtender) {
                (endpoint.maxImageEdgePx - maxOf(
                    effectivePadding.leftPx + effectivePadding.rightPx,
                    effectivePadding.topPx + effectivePadding.bottomPx
                )).coerceAtLeast(512)
            } else {
                endpoint.maxImageEdgePx
            }

            val clampedSrc = RemoteAiTierLimits.clampBitmapForTier(
                bitmap = sourceBitmap,
                tierState = endpoint.tierState,
                maxEdgeOverridePx = maxEdgeCap
            )
            var preExpandedBmp: Bitmap? = null
            try {
                val scaleRatio = clampedSrc.width.toFloat() / sourceBitmap.width.coerceAtLeast(1).toFloat()
                val scaledDilation = (dilationPx * scaleRatio).roundToInt()
                val scaledFeather = (featherPx * scaleRatio).roundToInt()

                val imagePng: ByteArray
                val maskPng: ByteArray
                val effectiveParams: IOPaintInpaintParams

                if (effectivePadding != null) {
                    val scaledPadding = effectivePadding.scaled(scaleRatio)
                    if (activeModelSupportsExtender) {
                        val ext = scaledPadding.toExtenderGeometry(clampedSrc.width, clampedSrc.height)
                        imagePng = IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(clampedSrc)
                        val maskAlpha = if (maskHistory.hasOperations) {
                            UnifiedMaskRasterizer.rasterize(
                                history = maskHistory,
                                targetWidth = clampedSrc.width,
                                targetHeight = clampedSrc.height,
                                dilationPx = scaledDilation,
                                featherPx = scaledFeather
                            )
                        } else {
                            FloatArray(clampedSrc.width * clampedSrc.height)
                        }
                        maskPng = IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(
                            alpha = maskAlpha,
                            width = clampedSrc.width,
                            height = clampedSrc.height
                        )
                        effectiveParams = params.copy(
                            sdStrength = 1.0f,
                            useExtender = true,
                            extenderX = ext.extenderX,
                            extenderY = ext.extenderY,
                            extenderWidth = ext.extenderWidth,
                            extenderHeight = ext.extenderHeight
                        )
                    } else {
                        val (expanded, expandedMask) = IOPaintExifAndBitmapCodec.buildPreExpandedOutpaintPair(
                            source = clampedSrc,
                            padding = scaledPadding
                        )
                        preExpandedBmp = expanded
                        imagePng = IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(expanded)
                        maskPng = IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(
                            alpha = expandedMask,
                            width = expanded.width,
                            height = expanded.height
                        )
                        effectiveParams = params.copy(
                            sdStrength = 1.0f,
                            useExtender = false
                        )
                    }
                } else {
                    val maskAlpha = UnifiedMaskRasterizer.rasterize(
                        history = maskHistory,
                        targetWidth = clampedSrc.width,
                        targetHeight = clampedSrc.height,
                        dilationPx = scaledDilation,
                        featherPx = scaledFeather
                    )
                    if (!UnifiedMaskRasterizer.hasNonEmptyMask(maskAlpha)) {
                        throw IllegalArgumentException("Mask is empty — draw or select a region before running IOPaint.")
                    }
                    imagePng = IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(clampedSrc)
                    maskPng = IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(
                        alpha = maskAlpha,
                        width = clampedSrc.width,
                        height = clampedSrc.height
                    )
                    effectiveParams = params
                }

                val jsonBody = buildInpaintJsonBody(
                    imageBase64 = Base64.getEncoder().encodeToString(imagePng),
                    maskBase64 = Base64.getEncoder().encodeToString(maskPng),
                    params = effectiveParams
                )
                PreparedAiPayload(
                    path = "/api/v1/inpaint",
                    method = "POST",
                    bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8),
                    contentType = "application/json; charset=utf-8"
                )
            } finally {
                if (preExpandedBmp != null && !preExpandedBmp.isRecycled) {
                    preExpandedBmp.recycle()
                }
                if (clampedSrc !== sourceBitmap && !clampedSrc.isRecycled) {
                    clampedSrc.recycle()
                }
            }
        }

        return decodeImageResponse(resp)
    }

    suspend fun inpaintRaw(
        imagePngBytes: ByteArray,
        maskPngBytes: ByteArray,
        params: IOPaintInpaintParams = IOPaintInpaintParams(),
        sourcePathOrUri: String? = null,
        isBatch: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintImageResponse {
        val jsonBody = buildInpaintJsonBody(
            imageBase64 = Base64.getEncoder().encodeToString(imagePngBytes),
            maskBase64 = Base64.getEncoder().encodeToString(maskPngBytes),
            params = params
        )
        val resp = remoteAiClient.postJson(
            serviceId = RemoteServiceId.IOPAINT,
            path = "/api/v1/inpaint",
            jsonBody = jsonBody,
            sourcePathOrUri = sourcePathOrUri,
            isBatchOrAutoUpload = isBatch,
            cancellationToken = cancellationToken
        )
        return decodeImageResponse(resp)
    }

    suspend fun runPluginGenImage(
        pluginName: String,
        sourceBitmap: Bitmap,
        scale: Float = 2.0f,
        modelName: String? = null,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatch: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintImageResponse {
        val kind = IOPaintPluginKind.fromServerName(pluginName)
        val safeScale = scale.coerceIn(1f, 4f)
        val resp = remoteAiClient.executeJsonOrBinary(
            serviceId = RemoteServiceId.IOPAINT,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatch,
            cancellationToken = cancellationToken
        ) { endpoint ->
            // Prevent upscaled output from exceeding mobile 4096px bitmap safety bounds
            val maxInputEdge = if (kind == IOPaintPluginKind.REALESRGAN && safeScale > 1.05f) {
                minOf(endpoint.maxImageEdgePx, (4096f / safeScale).roundToInt().coerceAtLeast(512))
            } else {
                endpoint.maxImageEdgePx
            }
            val clamped = RemoteAiTierLimits.clampBitmapForTier(
                bitmap = sourceBitmap,
                tierState = endpoint.tierState,
                maxEdgeOverridePx = maxInputEdge
            )
            try {
                val pngBytes = IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(clamped)
                val body = buildPluginImageJsonBody(
                    pluginName = pluginName,
                    imageBase64 = Base64.getEncoder().encodeToString(pngBytes),
                    scale = safeScale,
                    modelName = modelName
                )
                PreparedAiPayload(
                    path = "/api/v1/run_plugin_gen_image",
                    method = "POST",
                    bodyBytes = body.toByteArray(StandardCharsets.UTF_8),
                    contentType = "application/json; charset=utf-8"
                )
            } finally {
                if (clamped !== sourceBitmap && !clamped.isRecycled) {
                    clamped.recycle()
                }
            }
        }
        return decodeImageResponse(resp)
    }

    suspend fun runPluginGenImageRaw(
        pluginName: String,
        imagePngBytes: ByteArray,
        scale: Float = 2.0f,
        modelName: String? = null,
        sourcePathOrUri: String? = null,
        isBatch: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintImageResponse {
        val body = buildPluginImageJsonBody(
            pluginName = pluginName,
            imageBase64 = Base64.getEncoder().encodeToString(imagePngBytes),
            scale = scale,
            modelName = modelName
        )
        val resp = remoteAiClient.postJson(
            serviceId = RemoteServiceId.IOPAINT,
            path = "/api/v1/run_plugin_gen_image",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            isBatchOrAutoUpload = isBatch,
            cancellationToken = cancellationToken
        )
        return decodeImageResponse(resp)
    }

    suspend fun runInteractiveSegMask(
        pluginName: String = IOPaintPluginKind.INTERACTIVE_SEG.defaultApiName,
        sourceBitmap: Bitmap,
        clicksNormalized: List<Pair<NormalizedPoint, Boolean>>,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): Triple<Int, Int, FloatArray> {
        require(clicksNormalized.isNotEmpty()) { "At least one segmentation click is required." }
        val resp = remoteAiClient.executeJsonOrBinary(
            serviceId = RemoteServiceId.IOPAINT,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            cancellationToken = cancellationToken
        ) { endpoint ->
            val maxEdge = minOf(endpoint.maxImageEdgePx, 1536)
            val clamped = RemoteAiTierLimits.clampBitmapForTier(
                bitmap = sourceBitmap,
                tierState = endpoint.tierState,
                maxEdgeOverridePx = maxEdge
            )
            try {
                val pngBytes = IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(clamped)
                val clicks = clicksNormalized.map { (pt, positive) ->
                    IOPaintInteractiveClick(
                        xPx = (pt.x.coerceIn(0f, 1f) * (clamped.width - 1)).roundToInt(),
                        yPx = (pt.y.coerceIn(0f, 1f) * (clamped.height - 1)).roundToInt(),
                        isPositive = positive
                    )
                }
                val body = buildInteractiveSegJsonBody(
                    pluginName = pluginName,
                    imageBase64 = Base64.getEncoder().encodeToString(pngBytes),
                    clicks = clicks
                )
                PreparedAiPayload(
                    path = "/api/v1/run_plugin_gen_mask",
                    method = "POST",
                    bodyBytes = body.toByteArray(StandardCharsets.UTF_8),
                    contentType = "application/json; charset=utf-8"
                )
            } finally {
                if (clamped !== sourceBitmap && !clamped.isRecycled) {
                    clamped.recycle()
                }
            }
        }
        val imageResp = decodeImageResponse(resp)
        return IOPaintExifAndBitmapCodec.decodeMaskPngBytesToAlpha(imageResp.imageBytes)
            ?: throw IOException("IOPaint InteractiveSeg returned unreadable mask bytes.")
    }

    suspend fun runInteractiveSegMaskRaw(
        pluginName: String = IOPaintPluginKind.INTERACTIVE_SEG.defaultApiName,
        imagePngBytes: ByteArray,
        clicks: List<IOPaintInteractiveClick>,
        cancellationToken: RemoteAiCancellationToken? = null
    ): IOPaintImageResponse {
        val body = buildInteractiveSegJsonBody(
            pluginName = pluginName,
            imageBase64 = Base64.getEncoder().encodeToString(imagePngBytes),
            clicks = clicks
        )
        val resp = remoteAiClient.postJson(
            serviceId = RemoteServiceId.IOPAINT,
            path = "/api/v1/run_plugin_gen_mask",
            jsonBody = body,
            cancellationToken = cancellationToken
        )
        return decodeImageResponse(resp)
    }

    private suspend fun publishCapabilitiesToQuotaMonitor(caps: IOPaintServerCapabilities) {
        val activeName = caps.activeModel?.name ?: "Connected"
        val deviceTag = caps.device?.takeIf { it.isNotBlank() }?.uppercase(Locale.US)
        val pluginSummary = if (caps.plugins.isNotEmpty()) {
            "${caps.plugins.size} plugin(s)"
        } else {
            "No plugins"
        }
        val note = listOfNotNull(
            activeName,
            deviceTag,
            pluginSummary,
            caps.resolvedTier.label
        ).joinToString(" • ")

        val availableVram = if (caps.vramTotalBytes != null && caps.vramUsedBytes != null) {
            (caps.vramTotalBytes - caps.vramUsedBytes).coerceAtLeast(0L)
        } else {
            null
        }
        runCatching {
            quotaMonitor.updateRemoteQuotaCache(
                serviceId = RemoteServiceId.IOPAINT,
                usedBytes = caps.vramUsedBytes,
                totalBytes = caps.vramTotalBytes,
                availableBytes = availableVram,
                note = note
            )
        }
    }

    private fun decodeImageResponse(resp: com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpResponse): IOPaintImageResponse {
        val headerSeed = resp.headers["x-seed"]?.trim()?.toLongOrNull()
        val contentType = resp.contentType?.lowercase(Locale.US).orEmpty()
        var outBytes = resp.bodyBytes
        var outMime = contentType.substringBefore(';').ifBlank { "image/png" }
        var bodySeed: Long? = null

        if ("application/json" in contentType || (outBytes.isNotEmpty() && outBytes[0] == '{'.code.toByte())) {
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText)
            if (obj != null) {
                bodySeed = obj.long("seed") ?: obj.long("x_seed")
                val b64 = obj.nonBlankString("image") ?: obj.nonBlankString("data")
                if (b64 != null) {
                    val cleanB64 = b64.substringAfter("base64,", b64).trim()
                    outBytes = Base64.getDecoder().decode(cleanB64)
                    outMime = if (b64.startsWith("data:image/jpeg")) "image/jpeg" else "image/png"
                }
            }
        }

        if (outBytes.isEmpty()) {
            throw IOException("IOPaint returned an empty image payload.")
        }

        return IOPaintImageResponse(
            imageBytes = outBytes,
            mimeType = outMime,
            usedSeed = headerSeed ?: bodySeed,
            resolvedTier = resp.resolvedTier,
            elapsedMs = resp.elapsedMs
        )
    }

    companion object {

        fun parseServerCapabilities(
            serverConfigObj: ImmichJsonObject?,
            currentModelObj: ImmichJsonObject?,
            resolvedTier: com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState,
            fetchedAtMs: Long
        ): IOPaintServerCapabilities {
            val modelsFromConfig = serverConfigObj?.array("modelInfos")?.objects()?.mapNotNull(::parseModelInfo).orEmpty()
            val stringModelNames = serverConfigObj?.array("models")?.strings().orEmpty()
            val activeFromModelEndpoint = currentModelObj?.let(::parseModelInfo)

            val activeNameFromConfig = serverConfigObj?.nonBlankString("model")
                ?: serverConfigObj?.nonBlankString("name")
            val activeModel = activeFromModelEndpoint
                ?: modelsFromConfig.firstOrNull { it.name.equals(activeNameFromConfig, ignoreCase = true) }
                ?: activeNameFromConfig?.let { name ->
                    IOPaintModelInfo(
                        name = name,
                        family = IOPaintModelFamily.classify(name)
                    )
                }

            val modelMap = LinkedHashMap<String, IOPaintModelInfo>()
            modelsFromConfig.forEach { modelMap[it.name] = it }
            stringModelNames.forEach { name ->
                modelMap.putIfAbsent(
                    name,
                    IOPaintModelInfo(
                        name = name,
                        family = IOPaintModelFamily.classify(name)
                    )
                )
            }
            activeModel?.let { modelMap.putIfAbsent(it.name, it) }

            val plugins = parsePlugins(serverConfigObj?.array("plugins"))
            val samplers = serverConfigObj?.array("samplers")?.strings().orEmpty()

            val removeBgModel = serverConfigObj?.nonBlankString("removeBGModel")
                ?: serverConfigObj?.nonBlankString("remove_bg_model")
            val removeBgModels = serverConfigObj?.array("removeBGModels")?.strings()
                ?: serverConfigObj?.array("remove_bg_models")?.strings().orEmpty()

            val realesrganModel = serverConfigObj?.nonBlankString("realesrganModel")
                ?: serverConfigObj?.nonBlankString("realesrgan_model")
            val realesrganModels = serverConfigObj?.array("realesrganModels")?.strings()
                ?: serverConfigObj?.array("realesrgan_models")?.strings().orEmpty()

            val interactiveSegModel = serverConfigObj?.nonBlankString("interactiveSegModel")
                ?: serverConfigObj?.nonBlankString("interactive_seg_model")
            val interactiveSegModels = serverConfigObj?.array("interactiveSegModels")?.strings()
                ?: serverConfigObj?.array("interactive_seg_models")?.strings().orEmpty()

            val disableSwitch = serverConfigObj?.boolean("disableModelSwitch")
                ?: serverConfigObj?.boolean("disable_model_switch")
                ?: false
            val device = serverConfigObj?.nonBlankString("device")
            val vramUsed = serverConfigObj?.long("vram_used_bytes")
                ?: serverConfigObj?.long("vram_used")
                ?: serverConfigObj?.long("cuda_mem_allocated")
            val vramTotal = serverConfigObj?.long("vram_total_bytes")
                ?: serverConfigObj?.long("vram_total")
                ?: serverConfigObj?.long("cuda_mem_total")

            return IOPaintServerCapabilities(
                activeModel = activeModel,
                availableModels = modelMap.values.toList(),
                plugins = plugins,
                samplers = samplers,
                removeBgModel = removeBgModel,
                removeBgModels = removeBgModels,
                realesrganModel = realesrganModel,
                realesrganModels = realesrganModels,
                interactiveSegModel = interactiveSegModel,
                interactiveSegModels = interactiveSegModels,
                disableModelSwitch = disableSwitch,
                device = device,
                vramUsedBytes = vramUsed,
                vramTotalBytes = vramTotal,
                resolvedTier = resolvedTier,
                fetchedAtMs = fetchedAtMs
            )
        }

        fun parseModelInfo(obj: ImmichJsonObject): IOPaintModelInfo? {
            val name = obj.nonBlankString("name") ?: obj.nonBlankString("model") ?: return null
            val path = obj.nonBlankString("path") ?: name
            val modelType = obj.nonBlankString("model_type") ?: obj.nonBlankString("modelType").orEmpty()
            val needPrompt = obj.boolean("need_prompt") ?: obj.boolean("needPrompt")
            val isEraseExplicit = obj.boolean("is_erase_model") ?: obj.boolean("isEraseModel")
            val supportPowerpaintV2 = obj.boolean("support_powerpaint_v2")
                ?: obj.boolean("supportPowerpaintV2")
                ?: ("powerpaint" in name.lowercase(Locale.US))
            val family = IOPaintModelFamily.classify(
                name = name,
                modelType = modelType,
                needPrompt = needPrompt ?: false,
                supportPowerpaintV2 = supportPowerpaintV2
            )
            val isErase = isEraseExplicit ?: (family == IOPaintModelFamily.ERASE_INPAINT)
            return IOPaintModelInfo(
                name = name,
                path = path,
                modelType = modelType,
                family = family,
                isEraseModel = isErase,
                needPrompt = needPrompt ?: !isErase,
                supportStrength = obj.boolean("support_strength") ?: obj.boolean("supportStrength") ?: !isErase,
                supportOutpainting = obj.boolean("support_outpainting") ?: obj.boolean("supportOutpainting") ?: !isErase,
                supportControlnet = obj.boolean("support_controlnet") ?: obj.boolean("supportControlnet") ?: false,
                supportBrushnet = obj.boolean("support_brushnet") ?: obj.boolean("supportBrushnet") ?: false,
                supportPowerpaintV2 = supportPowerpaintV2,
                supportLcmLora = obj.boolean("support_lcm_lora") ?: obj.boolean("supportLcmLora") ?: false
            )
        }

        private fun parsePlugins(arr: ImmichJsonArray?): List<IOPaintPluginInfo> {
            if (arr == null) return emptyList()
            val result = ArrayList<IOPaintPluginInfo>(arr.size)
            for (el in arr.elements) {
                when (el) {
                    is ImmichJsonPrimitive -> {
                        val name = el.asString?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                        val kind = IOPaintPluginKind.fromServerName(name)
                        result += IOPaintPluginInfo(
                            name = name,
                            kind = kind,
                            supportGenImage = kind != IOPaintPluginKind.INTERACTIVE_SEG,
                            supportGenMask = kind == IOPaintPluginKind.INTERACTIVE_SEG || kind == IOPaintPluginKind.REMOVE_BG
                        )
                    }
                    is ImmichJsonObject -> {
                        val name = el.nonBlankString("name") ?: continue
                        val kind = IOPaintPluginKind.fromServerName(name)
                        result += IOPaintPluginInfo(
                            name = name,
                            kind = kind,
                            supportGenImage = el.boolean("support_gen_image")
                                ?: el.boolean("supportGenImage")
                                ?: (kind != IOPaintPluginKind.INTERACTIVE_SEG),
                            supportGenMask = el.boolean("support_gen_mask")
                                ?: el.boolean("supportGenMask")
                                ?: (kind == IOPaintPluginKind.INTERACTIVE_SEG || kind == IOPaintPluginKind.REMOVE_BG)
                        )
                    }
                    else -> Unit
                }
            }
            return result
        }

        fun buildInpaintJsonBody(
            imageBase64: String,
            maskBase64: String,
            params: IOPaintInpaintParams
        ): String {
            val fields = buildList<Pair<String, Any?>> {
                add("image" to imageBase64)
                add("mask" to maskBase64)
                add("prompt" to params.prompt)
                add("negative_prompt" to params.negativePrompt)
                add("sd_seed" to params.seed)
                add("sd_steps" to params.steps.coerceIn(1, 150))
                add("sd_guidance_scale" to params.guidanceScale.coerceIn(0f, 30f).toDouble())
                add("sd_strength" to params.sdStrength.coerceIn(0.05f, 1.0f).toDouble())
                add("sd_sampler" to params.sampler)
                add("sd_mask_blur" to params.maskBlurPx.coerceIn(0, 64))
                add("sd_keep_unmasked_area" to params.keepUnmaskedArea)
                add("sd_match_histograms" to params.matchHistograms)
                add("hd_strategy" to params.hdStrategy.apiValue)
                add("hd_strategy_resize_limit" to params.hdResizeLimit.coerceIn(256, 4096))
                add("hd_strategy_crop_margin" to params.hdCropMargin.coerceIn(16, 512))
                add("hd_strategy_crop_trigger_size" to params.hdCropTriggerSize.coerceIn(256, 4096))
                add("powerpaint_task" to params.powerPaintTask.apiValue)
                add("use_extender" to params.useExtender)
                if (params.useExtender && params.extenderWidth > 0 && params.extenderHeight > 0) {
                    add("extender_x" to params.extenderX)
                    add("extender_y" to params.extenderY)
                    add("extender_width" to params.extenderWidth)
                    add("extender_height" to params.extenderHeight)
                }
            }
            return ImmichJson.stringify(ImmichJson.obj(*fields.toTypedArray()))
        }

        fun buildPluginImageJsonBody(
            pluginName: String,
            imageBase64: String,
            scale: Float = 2.0f,
            modelName: String? = null
        ): String {
            return ImmichJson.stringify(
                ImmichJson.obj(
                    "name" to pluginName,
                    "image" to imageBase64,
                    "scale" to scale.coerceIn(1f, 4f).toDouble(),
                    "model" to modelName?.takeIf { it.isNotBlank() }
                )
            )
        }

        fun buildInteractiveSegJsonBody(
            pluginName: String,
            imageBase64: String,
            clicks: List<IOPaintInteractiveClick>
        ): String {
            val clickArrays = clicks.map { c ->
                listOf(c.xPx, c.yPx, if (c.isPositive) 1 else 0)
            }
            return ImmichJson.stringify(
                ImmichJson.obj(
                    "name" to pluginName,
                    "image" to imageBase64,
                    "clicks" to clickArrays
                )
            )
        }
    }
}
