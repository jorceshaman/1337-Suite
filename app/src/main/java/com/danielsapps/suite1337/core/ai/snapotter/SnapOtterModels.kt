package com.danielsapps.suite1337.core.ai.snapotter

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.ui.UiText
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class SnapOtterPipelineCategory(
    val id: String,
    val displayName: String,
    @param:StringRes @get:StringRes val displayNameRes: Int,
) {
    RESTORATION("restoration", "Restoration", R.string.snapotter_cat_restoration),
    CLEANUP("cleanup", "Cleanup", R.string.snapotter_cat_cleanup),
    UPSCALING("upscaling", "Upscaling", R.string.snapotter_cat_upscaling),
    GENERATIVE("generative", "Generative", R.string.snapotter_cat_generative),
    CUSTOM("custom", "Custom", R.string.snapotter_cat_custom);

    companion object {
        fun fromRaw(raw: String?): SnapOtterPipelineCategory {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                clean.contains("restor") || clean.contains("face") || clean.contains("color") ||
                    clean.contains("deblur") || clean.contains("denoise") -> RESTORATION

                clean.contains("clean") || clean.contains("inpaint") || clean.contains("eras") ||
                    clean.contains("rembg") || clean.contains("remove") || clean.contains("ocr") -> CLEANUP

                clean.contains("upscal") || clean.contains("super") || clean.contains("esrgan") ||
                    clean.contains("4k") || clean.contains("8k") -> UPSCALING

                clean.contains("gen") || clean.contains("edit") || clean.contains("img2img") ||
                    clean.contains("instruct") || clean.contains("prompt") -> GENERATIVE

                else -> CUSTOM
            }
        }
    }
}

enum class SnapOtterParamType {
    FLOAT,
    INT,
    BOOLEAN,
    ENUM,
    STRING,
}

enum class SnapOtterTransportKind {
    MULTIPART,
    JSON_BASE64;

    companion object {
        fun fromRaw(raw: String?): SnapOtterTransportKind {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                clean.contains("json") || clean.contains("base64") -> JSON_BASE64
                else -> MULTIPART
            }
        }
    }
}

data class SnapOtterParamSpec(
    val key: String,
    val label: String,
    val description: String = "",
    val type: SnapOtterParamType,
    val defaultValue: String = "",
    val minValue: Float? = null,
    val maxValue: Float? = null,
    val step: Float? = null,
    val options: List<String> = emptyList(),
    val required: Boolean = false,
    @param:StringRes @get:StringRes val labelRes: Int? = null,
) {
    val labelUiText: UiText
        get() = labelRes?.takeIf { it != 0 }?.let { UiText.StringResource(it) } ?: UiText.DynamicString(label)
}

data class SnapOtterPipelineSpec(
    val id: String,
    val name: String,
    val description: String = "",
    val category: SnapOtterPipelineCategory,
    val endpointPath: String,
    val httpMethod: String = "POST",
    val transport: SnapOtterTransportKind = SnapOtterTransportKind.MULTIPART,
    val imageFieldName: String = "image",
    val maskFieldName: String = "mask",
    val requiresMask: Boolean = false,
    val supportsMask: Boolean = true,
    val supportsAsync: Boolean = true,
    val statusPathTemplate: String = "/api/v1/jobs/{jobId}",
    val cancelPathTemplate: String = "/api/v1/jobs/{jobId}/cancel",
    val defaultMaxDimensionPx: Int? = null,
    val parameters: List<SnapOtterParamSpec> = emptyList(),
    @param:StringRes @get:StringRes val nameRes: Int? = null,
    @param:StringRes @get:StringRes val descriptionRes: Int? = null,
) {
    val nameUiText: UiText
        get() = nameRes?.takeIf { it != 0 }?.let { UiText.StringResource(it) } ?: UiText.DynamicString(name)

    val descriptionUiText: UiText
        get() = descriptionRes?.takeIf { it != 0 }?.let { UiText.StringResource(it) } ?: UiText.DynamicString(description)
}

data class SnapOtterServerCapabilities(
    val serverVersion: String? = null,
    val activeDevice: String? = null,
    val vramUsedMb: Long? = null,
    val vramTotalMb: Long? = null,
    val loadedModelName: String? = null,
    val discoverySource: String = "fallback",
    val pipelines: List<SnapOtterPipelineSpec> = emptyList(),
    val fetchedAtEpochMs: Long = 0L,
    val resolvedEndpointUrl: String? = null,
    val tierLabel: String? = null,
)

enum class SnapOtterJobPhase {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == CANCELLED

    companion object {
        fun fromRaw(raw: String?): SnapOtterJobPhase {
            val clean = raw?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                clean in setOf("queued", "pending", "submitted", "waiting") -> QUEUED
                clean in setOf("running", "processing", "in_progress", "active", "started") -> RUNNING
                clean in setOf("succeeded", "success", "completed", "done", "finished") -> SUCCEEDED
                clean in setOf("cancelled", "canceled", "aborted") -> CANCELLED
                clean in setOf("failed", "error", "errored", "timeout") -> FAILED
                else -> RUNNING
            }
        }
    }
}

data class SnapOtterJobStatus(
    val jobId: String,
    val phase: SnapOtterJobPhase,
    val progressFraction: Float? = null,
    val statusMessage: String = "",
    val resultUrl: String? = null,
    val resultBase64: String? = null,
    val errorMessage: String? = null,
)

class SnapOtterExecutionResult(
    val pipelineId: String,
    val pipelineName: String,
    val outputBytes: ByteArray,
    val outputMimeType: String = "image/png",
    val jobId: String? = null,
    val tierUsedLabel: String = "",
    val endpointUrl: String = "",
    val durationMs: Long = 0L,
)

object SnapOtterJsonCodec {

    fun parseCapabilitiesAndPipelines(
        capabilitiesRaw: String?,
        pipelinesRaw: String?,
        openApiRaw: String?,
        fetchedAtEpochMs: Long = System.currentTimeMillis(),
    ): SnapOtterServerCapabilities {
        val capObj = capabilitiesRaw?.takeIf { it.isNotBlank() }
            ?.let(ImmichJson::parseObjectOrNull)

        val directPipelines = pipelinesRaw?.takeIf { it.isNotBlank() }
            ?.let(::parsePipelinesPayload)
            .orEmpty()
        val capEmbeddedPipelines = capObj?.let(::extractPipelinesFromObject).orEmpty()
        val openApiPipelines = if (directPipelines.isEmpty() && capEmbeddedPipelines.isEmpty()) {
            openApiRaw?.takeIf { it.isNotBlank() }?.let(::parseOpenApiSpecPayload).orEmpty()
        } else {
            emptyList()
        }

        val discoverySource: String
        val resolvedPipelines: List<SnapOtterPipelineSpec>
        when {
            directPipelines.isNotEmpty() -> {
                discoverySource = "pipelines"
                resolvedPipelines = directPipelines
            }
            capEmbeddedPipelines.isNotEmpty() -> {
                discoverySource = "capabilities"
                resolvedPipelines = capEmbeddedPipelines
            }
            openApiPipelines.isNotEmpty() -> {
                discoverySource = "openapi"
                resolvedPipelines = openApiPipelines
            }
            else -> {
                discoverySource = "fallback"
                resolvedPipelines = builtInDefaultPipelines()
            }
        }

        val vramObj = capObj?.obj("vram") ?: capObj?.obj("gpu") ?: capObj
        val vramUsedMb = vramObj?.let {
            parseMemoryValueToMb(
                obj = it,
                mbKeys = listOf("vram_used_mb", "used_mb", "memory_used_mb", "allocated_mb"),
                bytesKeys = listOf("vram_used_bytes", "used_bytes", "memory_used_bytes"),
                gbKeys = listOf("vram_used_gb", "used_gb"),
            )
        }
        val vramTotalMb = vramObj?.let {
            parseMemoryValueToMb(
                obj = it,
                mbKeys = listOf("vram_total_mb", "total_mb", "memory_total_mb"),
                bytesKeys = listOf("vram_total_bytes", "total_bytes", "memory_total_bytes"),
                gbKeys = listOf("vram_total_gb", "total_gb"),
            )
        }

        return SnapOtterServerCapabilities(
            serverVersion = capObj?.nonBlankString("version")
                ?: capObj?.nonBlankString("server_version"),
            activeDevice = capObj?.nonBlankString("device")
                ?: capObj?.nonBlankString("accelerator")
                ?: vramObj?.nonBlankString("device_name"),
            vramUsedMb = vramUsedMb,
            vramTotalMb = vramTotalMb,
            loadedModelName = capObj?.nonBlankString("model")
                ?: capObj?.nonBlankString("active_model"),
            discoverySource = discoverySource,
            pipelines = resolvedPipelines,
            fetchedAtEpochMs = fetchedAtEpochMs,
        )
    }

    fun parsePipelinesPayload(rawJson: String): List<SnapOtterPipelineSpec> {
        val parsed = runCatching { ImmichJson.parse(rawJson) }.getOrNull() ?: return emptyList()
        return when (parsed) {
            is ImmichJsonArray -> parsed.objects().mapNotNull(::decodePipelineObject)
            is ImmichJsonObject -> extractPipelinesFromObject(parsed)
            else -> emptyList()
        }
    }

    private fun extractPipelinesFromObject(obj: ImmichJsonObject): List<SnapOtterPipelineSpec> {
        val arr = obj.array("pipelines")
            ?: obj.array("endpoints")
            ?: obj.array("workflows")
            ?: obj.array("models")
            ?: obj.array("items")
        if (arr != null) {
            return arr.objects().mapNotNull(::decodePipelineObject)
        }
        val mapObj = obj.obj("pipelines") ?: obj.obj("endpoints") ?: return emptyList()
        return mapObj.fields.entries.mapNotNull { (key, value) ->
            val entryObj = value as? ImmichJsonObject ?: return@mapNotNull null
            decodePipelineObject(entryObj, fallbackId = key)
        }
    }

    private fun decodePipelineObject(
        obj: ImmichJsonObject,
        fallbackId: String? = null,
    ): SnapOtterPipelineSpec? {
        val id = obj.nonBlankString("id")
            ?: obj.nonBlankString("pipeline_id")
            ?: obj.nonBlankString("slug")
            ?: fallbackId
            ?: return null
        val name = obj.nonBlankString("name")
            ?: obj.nonBlankString("title")
            ?: id.replace('_', ' ').replace('-', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        val description = obj.string("description").orEmpty()
        val categoryHint = obj.nonBlankString("category")
            ?: obj.nonBlankString("kind")
            ?: "$id $name $description"
        val endpointPath = (obj.nonBlankString("endpoint")
            ?: obj.nonBlankString("endpoint_path")
            ?: obj.nonBlankString("path")
            ?: "/api/v1/pipelines/$id/run").let { path ->
            if (path.startsWith('/')) path else "/$path"
        }

        val params = decodeParamSpecs(obj)
        return SnapOtterPipelineSpec(
            id = id,
            name = name,
            description = description,
            category = SnapOtterPipelineCategory.fromRaw(categoryHint),
            endpointPath = endpointPath,
            httpMethod = (obj.nonBlankString("method") ?: "POST").uppercase(Locale.US),
            transport = SnapOtterTransportKind.fromRaw(
                obj.nonBlankString("transport") ?: obj.nonBlankString("content_type"),
            ),
            imageFieldName = obj.nonBlankString("image_field") ?: "image",
            maskFieldName = obj.nonBlankString("mask_field") ?: "mask",
            requiresMask = obj.boolean("requires_mask") ?: false,
            supportsMask = obj.boolean("supports_mask") ?: true,
            supportsAsync = obj.boolean("supports_async") ?: true,
            statusPathTemplate = obj.nonBlankString("status_path")
                ?: obj.nonBlankString("status_path_template")
                ?: "/api/v1/jobs/{jobId}",
            cancelPathTemplate = obj.nonBlankString("cancel_path")
                ?: obj.nonBlankString("cancel_path_template")
                ?: "/api/v1/jobs/{jobId}/cancel",
            defaultMaxDimensionPx = obj.int("max_dimension") ?: obj.int("max_dimension_px"),
            parameters = params,
        )
    }

    private fun decodeParamSpecs(pipelineObj: ImmichJsonObject): List<SnapOtterParamSpec> {
        val rawParams = pipelineObj.array("parameters")
            ?: pipelineObj.array("params")
            ?: pipelineObj.array("inputs")
        if (rawParams != null) {
            return rawParams.objects().mapNotNull(::decodeSingleParamSpec)
        }
        val paramsMap = pipelineObj.obj("parameters") ?: pipelineObj.obj("schema") ?: return emptyList()
        return paramsMap.fields.entries.mapNotNull { (key, el) ->
            val pObj = el as? ImmichJsonObject ?: return@mapNotNull null
            decodeSingleParamSpec(pObj, fallbackKey = key)
        }
    }

    private fun decodeSingleParamSpec(
        obj: ImmichJsonObject,
        fallbackKey: String? = null,
    ): SnapOtterParamSpec? {
        val key = obj.nonBlankString("key")
            ?: obj.nonBlankString("name")
            ?: fallbackKey
            ?: return null
        val label = obj.nonBlankString("label")
            ?: obj.nonBlankString("title")
            ?: key.replace('_', ' ').replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
            }
        val enumOptions = (obj.array("options") ?: obj.array("enum"))
            ?.elements
            ?.mapNotNull { (it as? ImmichJsonPrimitive)?.asString }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val rawType = (obj.nonBlankString("type") ?: "string").lowercase(Locale.US)
        val paramType = when {
            enumOptions.isNotEmpty() || rawType in setOf("enum", "select", "choice") -> SnapOtterParamType.ENUM
            rawType in setOf("bool", "boolean") -> SnapOtterParamType.BOOLEAN
            rawType in setOf("int", "integer", "long") -> SnapOtterParamType.INT
            rawType in setOf("float", "number", "double", "slider") -> SnapOtterParamType.FLOAT
            else -> SnapOtterParamType.STRING
        }
        val defaultRaw = obj["default"]?.let { el ->
            (el as? ImmichJsonPrimitive)?.asString
        } ?: obj["default_value"]?.let { el ->
            (el as? ImmichJsonPrimitive)?.asString
        } ?: when (paramType) {
            SnapOtterParamType.BOOLEAN -> "false"
            SnapOtterParamType.ENUM -> enumOptions.firstOrNull().orEmpty()
            SnapOtterParamType.INT -> (obj.double("min")?.roundToInt() ?: 0).toString()
            SnapOtterParamType.FLOAT -> (obj.double("min")?.toFloat() ?: 0.5f).toString()
            SnapOtterParamType.STRING -> ""
        }
        return SnapOtterParamSpec(
            key = key,
            label = label,
            description = obj.string("description").orEmpty(),
            type = paramType,
            defaultValue = defaultRaw,
            minValue = (obj.double("min") ?: obj.double("minimum"))?.toFloat(),
            maxValue = (obj.double("max") ?: obj.double("maximum"))?.toFloat(),
            step = obj.double("step")?.toFloat(),
            options = enumOptions,
            required = obj.boolean("required") ?: false,
        )
    }

    /**
     * Fallback discovery parser for OpenAPI 3.0 `/openapi.json` schemas when a SnapOtter server
     * does not expose `/api/v1/pipelines`. Inspects `paths` for POST image endpoints and translates
     * schema properties into dynamic parameter controls.
     */
    fun parseOpenApiSpecPayload(rawJson: String): List<SnapOtterPipelineSpec> {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyList()
        val paths = root.obj("paths") ?: return emptyList()
        val schemas = root.obj("components")?.obj("schemas")

        val discovered = ArrayList<SnapOtterPipelineSpec>()
        for ((rawPath, pathEl) in paths.fields) {
            val pathObj = pathEl as? ImmichJsonObject ?: continue
            val postOp = pathObj.obj("post") ?: continue
            val lowerPath = rawPath.lowercase(Locale.US)
            if (lowerPath.contains("/cancel") || lowerPath.contains("/health")) continue

            val summary = postOp.nonBlankString("summary")
                ?: postOp.nonBlankString("operationId")
                ?: rawPath.trim('/').substringAfterLast('/')
            val description = postOp.string("description").orEmpty()
            val id = (postOp.nonBlankString("operationId")
                ?: rawPath.trim('/').replace('/', '_'))
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
            if (id.isBlank()) continue

            val contentObj = postOp.obj("requestBody")?.obj("content")
            val isMultipart = contentObj?.obj("multipart/form-data") != null
            val mediaObj = contentObj?.obj("multipart/form-data") ?: contentObj?.obj("application/json")
            val rawSchemaObj = mediaObj?.obj("schema")
            val schemaObj = resolveOpenApiSchemaRef(rawSchemaObj, schemas)
            val propsObj = schemaObj?.obj("properties")
            val requiredSet = schemaObj?.array("required")?.strings()?.toSet().orEmpty()

            val paramSpecs = ArrayList<SnapOtterParamSpec>()
            var hasImageField = isMultipart
            var requiresMask = false
            var supportsMask = false
            if (propsObj != null) {
                for ((propKey, propEl) in propsObj.fields) {
                    val propObj = propEl as? ImmichJsonObject ?: continue
                    val lowerKey = propKey.lowercase(Locale.US)
                    if (lowerKey == "image" || lowerKey == "file" || lowerKey == "input_image") {
                        hasImageField = true
                        continue
                    }
                    if (lowerKey == "mask" || lowerKey == "mask_image") {
                        supportsMask = true
                        requiresMask = propKey in requiredSet
                        continue
                    }
                    decodeSingleParamSpec(propObj, fallbackKey = propKey)?.let { spec ->
                        paramSpecs += if (propKey in requiredSet) spec.copy(required = true) else spec
                    }
                }
            }

            if (!hasImageField && !lowerPath.contains("pipeline") && !lowerPath.contains("run") &&
                !lowerPath.contains("upscale") && !lowerPath.contains("restore") &&
                !lowerPath.contains("clean") && !lowerPath.contains("edit")
            ) {
                continue
            }

            val tagsText = postOp.array("tags")?.strings()?.joinToString(" ").orEmpty()
            val category = SnapOtterPipelineCategory.fromRaw("$tagsText $rawPath $summary $description")
            discovered += SnapOtterPipelineSpec(
                id = id,
                name = summary,
                description = description,
                category = category,
                endpointPath = rawPath,
                httpMethod = "POST",
                transport = if (isMultipart) SnapOtterTransportKind.MULTIPART else SnapOtterTransportKind.JSON_BASE64,
                requiresMask = requiresMask,
                supportsMask = supportsMask || category == SnapOtterPipelineCategory.CLEANUP || category == SnapOtterPipelineCategory.GENERATIVE,
                parameters = paramSpecs,
            )
        }
        return discovered
    }

    private fun resolveOpenApiSchemaRef(
        schemaObj: ImmichJsonObject?,
        schemas: ImmichJsonObject?,
    ): ImmichJsonObject? {
        if (schemaObj == null) return null
        val ref = schemaObj.nonBlankString("\$ref") ?: return schemaObj
        val schemaName = ref.substringAfterLast('/')
        return schemas?.obj(schemaName) ?: schemaObj
    }

    fun parseJobStatusPayload(rawJson: String, fallbackJobId: String): SnapOtterJobStatus {
        val obj = ImmichJson.parseObjectOrNull(rawJson)
            ?: return SnapOtterJobStatus(
                jobId = fallbackJobId,
                phase = SnapOtterJobPhase.FAILED,
                errorMessage = "Unparseable SnapOtter job status payload.",
            )
        val jobId = obj.nonBlankString("job_id")
            ?: obj.nonBlankString("id")
            ?: fallbackJobId
        val rawStatus = obj.nonBlankString("status")
            ?: obj.nonBlankString("state")
            ?: obj.nonBlankString("phase")
        val rawProgress = obj.double("progress")
            ?: obj.double("progress_percent")
            ?: obj.double("percent")
        val normalizedProgress = rawProgress?.let { p ->
            val scaled = if (p > 1.0) p / 100.0 else p
            scaled.toFloat().coerceIn(0f, 1f)
        }
        val resultObj = obj.obj("result")
        val resultUrl = obj.nonBlankString("result_url")
            ?: obj.nonBlankString("output_url")
            ?: obj.nonBlankString("download_url")
            ?: resultObj?.nonBlankString("url")
        val resultBase64 = obj.nonBlankString("result_base64")
            ?: obj.nonBlankString("image_base64")
            ?: obj.nonBlankString("image")
            ?: resultObj?.nonBlankString("image_base64")
            ?: resultObj?.nonBlankString("image")

        val phase = when {
            rawStatus != null -> SnapOtterJobPhase.fromRaw(rawStatus)
            resultUrl != null || resultBase64 != null -> SnapOtterJobPhase.SUCCEEDED
            else -> SnapOtterJobPhase.RUNNING
        }
        return SnapOtterJobStatus(
            jobId = jobId,
            phase = phase,
            progressFraction = normalizedProgress,
            statusMessage = obj.string("message") ?: obj.string("detail").orEmpty(),
            resultUrl = resultUrl,
            resultBase64 = resultBase64,
            errorMessage = obj.nonBlankString("error") ?: obj.nonBlankString("error_message"),
        )
    }

    fun extractJobIdIfSubmitted(rawJson: String): String? {
        val obj = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        return obj.nonBlankString("job_id") ?: obj.nonBlankString("id")
    }

    fun decodeBase64ImageOrNull(rawBase64: String?): ByteArray? {
        if (rawBase64.isNullOrBlank()) return null
        val cleaned = rawBase64.substringAfter("base64,", rawBase64).trim()
        return runCatching { Base64.getDecoder().decode(cleaned) }.getOrNull()
    }

    fun encodeBase64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    fun buildJsonExecuteBody(
        pipeline: SnapOtterPipelineSpec,
        imageBase64: String,
        maskBase64: String?,
        paramValues: Map<String, String>,
    ): String {
        val pairs = ArrayList<Pair<String, Any?>>()
        pairs += pipeline.imageFieldName to imageBase64
        if (!maskBase64.isNullOrBlank() && pipeline.supportsMask) {
            pairs += pipeline.maskFieldName to maskBase64
        }
        pairs += "pipeline_id" to pipeline.id
        val coerced = coerceParamValues(pipeline.parameters, paramValues)
        for ((k, v) in coerced) {
            pairs += k to v
        }
        return ImmichJson.stringify(ImmichJson.obj(*pairs.toTypedArray()))
    }

    fun coerceParamValues(
        specs: List<SnapOtterParamSpec>,
        rawValues: Map<String, String>,
    ): Map<String, Any> {
        val byKey = specs.associateBy { it.key }
        val result = LinkedHashMap<String, Any>()
        for (spec in specs) {
            val raw = rawValues[spec.key] ?: spec.defaultValue
            result[spec.key] = coerceSingle(spec, raw)
        }
        for ((k, v) in rawValues) {
            if (k !in byKey && v.isNotBlank()) {
                result[k] = v
            }
        }
        return result
    }

    private fun coerceSingle(spec: SnapOtterParamSpec, raw: String): Any {
        return when (spec.type) {
            SnapOtterParamType.BOOLEAN -> raw.equals("true", ignoreCase = true) || raw == "1"
            SnapOtterParamType.INT -> {
                val parsed = raw.toIntOrNull() ?: raw.toFloatOrNull()?.roundToInt() ?: spec.defaultValue.toIntOrNull() ?: 0
                val min = spec.minValue?.roundToInt()
                val max = spec.maxValue?.roundToInt()
                parsed.let { v -> if (min != null) maxOf(v, min) else v }
                    .let { v -> if (max != null) minOf(v, max) else v }
            }

            SnapOtterParamType.FLOAT -> {
                val parsed = raw.toDoubleOrNull() ?: spec.defaultValue.toDoubleOrNull() ?: 0.0
                val min = spec.minValue?.toDouble()
                val max = spec.maxValue?.toDouble()
                parsed.let { v -> if (min != null) maxOf(v, min) else v }
                    .let { v -> if (max != null) minOf(v, max) else v }
            }

            SnapOtterParamType.ENUM,
            SnapOtterParamType.STRING,
            -> raw
        }
    }

    private fun parseMemoryValueToMb(
        obj: ImmichJsonObject,
        mbKeys: List<String>,
        bytesKeys: List<String>,
        gbKeys: List<String>,
    ): Long? {
        for (key in mbKeys) {
            obj.double(key)?.let { return it.roundToLong() }
        }
        for (key in bytesKeys) {
            obj.double(key)?.let { return (it / (1024.0 * 1024.0)).roundToLong() }
        }
        for (key in gbKeys) {
            obj.double(key)?.let { return (it * 1024.0).roundToLong() }
        }
        return null
    }

    fun builtInDefaultPipelines(): List<SnapOtterPipelineSpec> = listOf(
        SnapOtterPipelineSpec(
            id = "restore_photo",
            name = "Photo & Face Restore",
            description = "Server-side restoration for compression artifacts, blur, and worn portraits",
            nameRes = R.string.snapotter_pipe_restore_name,
            descriptionRes = R.string.snapotter_pipe_restore_desc,
            category = SnapOtterPipelineCategory.RESTORATION,
            endpointPath = "/api/v1/pipelines/restore_photo/run",
            requiresMask = false,
            supportsMask = false,
            parameters = listOf(
                SnapOtterParamSpec(
                    key = "face_enhance",
                    label = "Face Enhancement",
                    labelRes = R.string.snapotter_param_face_enhance,
                    type = SnapOtterParamType.BOOLEAN,
                    defaultValue = "true",
                ),
                SnapOtterParamSpec(
                    key = "denoise_strength",
                    label = "Denoise Strength",
                    labelRes = R.string.snapotter_param_denoise_strength,
                    type = SnapOtterParamType.FLOAT,
                    defaultValue = "0.45",
                    minValue = 0f,
                    maxValue = 1f,
                    step = 0.05f,
                ),
            ),
        ),
        SnapOtterPipelineSpec(
            id = "cleanup_inpaint",
            name = "Masked Cleanup & Inpaint",
            description = "Remove masked UI overlays, text, reflections, or unwanted objects",
            nameRes = R.string.snapotter_pipe_cleanup_name,
            descriptionRes = R.string.snapotter_pipe_cleanup_desc,
            category = SnapOtterPipelineCategory.CLEANUP,
            endpointPath = "/api/v1/pipelines/cleanup_inpaint/run",
            requiresMask = true,
            supportsMask = true,
            parameters = listOf(
                SnapOtterParamSpec(
                    key = "prompt",
                    label = "Cleanup Guidance (Optional)",
                    labelRes = R.string.snapotter_param_cleanup_prompt,
                    type = SnapOtterParamType.STRING,
                    defaultValue = "",
                ),
                SnapOtterParamSpec(
                    key = "steps",
                    label = "Refinement Steps",
                    labelRes = R.string.snapotter_param_steps,
                    type = SnapOtterParamType.INT,
                    defaultValue = "20",
                    minValue = 5f,
                    maxValue = 50f,
                    step = 1f,
                ),
            ),
        ),
        SnapOtterPipelineSpec(
            id = "upscale_detail",
            name = "Super-Resolution Upscale",
            description = "Self-hosted high-detail 2x–4x neural upscaling",
            nameRes = R.string.snapotter_pipe_upscale_name,
            descriptionRes = R.string.snapotter_pipe_upscale_desc,
            category = SnapOtterPipelineCategory.UPSCALING,
            endpointPath = "/api/v1/pipelines/upscale_detail/run",
            requiresMask = false,
            supportsMask = false,
            parameters = listOf(
                SnapOtterParamSpec(
                    key = "scale",
                    label = "Scale Factor",
                    labelRes = R.string.snapotter_param_scale,
                    type = SnapOtterParamType.ENUM,
                    defaultValue = "2",
                    options = listOf("2", "3", "4"),
                ),
                SnapOtterParamSpec(
                    key = "sharpen",
                    label = "Micro-Contrast",
                    labelRes = R.string.snapotter_param_sharpen,
                    type = SnapOtterParamType.FLOAT,
                    defaultValue = "0.25",
                    minValue = 0f,
                    maxValue = 1f,
                    step = 0.05f,
                ),
            ),
        ),
        SnapOtterPipelineSpec(
            id = "generative_edit",
            name = "Generative Masked Edit",
            description = "Prompt-guided generative editing inside or outside a painted mask",
            nameRes = R.string.snapotter_pipe_gen_name,
            descriptionRes = R.string.snapotter_pipe_gen_desc,
            category = SnapOtterPipelineCategory.GENERATIVE,
            endpointPath = "/api/v1/pipelines/generative_edit/run",
            requiresMask = false,
            supportsMask = true,
            parameters = listOf(
                SnapOtterParamSpec(
                    key = "prompt",
                    label = "Edit Prompt",
                    labelRes = R.string.snapotter_param_edit_prompt,
                    type = SnapOtterParamType.STRING,
                    defaultValue = "",
                    required = true,
                ),
                SnapOtterParamSpec(
                    key = "guidance_scale",
                    label = "Prompt Guidance (CFG)",
                    labelRes = R.string.snapotter_param_cfg,
                    type = SnapOtterParamType.FLOAT,
                    defaultValue = "7.5",
                    minValue = 1f,
                    maxValue = 15f,
                    step = 0.5f,
                ),
                SnapOtterParamSpec(
                    key = "strength",
                    label = "Denoising Strength",
                    labelRes = R.string.snapotter_param_strength,
                    type = SnapOtterParamType.FLOAT,
                    defaultValue = "0.75",
                    minValue = 0.1f,
                    maxValue = 1f,
                    step = 0.05f,
                ),
            ),
        ),
    )
}
