package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.util.Locale

/**
 * Dynamic ONNX graph input/output tensor name resolver so self-hosted ONNX exports never fail
 * on hardcoded tensor names across vision, inpaint, upscale, face restore, colorize, OCR,
 * and CLIP/ViT tagging graphs.
 */
object OnnxTensorNameResolver {

    private val preferredSingleImageInputNames = listOf(
        "input_image",
        "pixel_values",
        "image",
        "img",
        "input",
        "x",
        "src",
        "rgb"
    )

    private val preferredSpatialOutputNames = listOf(
        "output_image",
        "upscaled_image",
        "upscaled",
        "result",
        "masks",
        "output",
        "out",
        "pred"
    )

    private val preferredEmbeddingOutputNames = listOf(
        "image_embeds",
        "embeds",
        "embed",
        "pooler_output",
        "pool",
        "logits"
    )

    fun resolveSingleImageInputName(
        inputNames: Collection<String>,
        inputShapesByName: Map<String, LongArray?> = emptyMap(),
        preferredHint: String? = null
    ): String {
        require(inputNames.isNotEmpty()) { "ONNX graph exposes zero input tensors." }
        if (!preferredHint.isNullOrBlank()) {
            inputNames.firstOrNull { it == preferredHint }?.let { return it }
            inputNames.firstOrNull { it.equals(preferredHint, ignoreCase = true) }?.let { return it }
        }
        if (inputNames.size == 1) return inputNames.first()

        val candidates = inputNames.filterNot { name ->
            val l = name.lowercase(Locale.US)
            l == "w" || l.contains("weight") || l.contains("mask")
        }.ifEmpty { inputNames.toList() }

        val spatialCandidates = candidates.filter { name ->
            inputShapesByName[name]?.size == 4
        }.ifEmpty { candidates }

        for (preferred in preferredSingleImageInputNames) {
            spatialCandidates.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
        }
        for (preferred in preferredSingleImageInputNames) {
            spatialCandidates.firstOrNull { it.lowercase(Locale.US).contains(preferred) }?.let { return it }
        }
        return spatialCandidates.first()
    }

    fun resolveInpaintInputNames(
        inputNames: Collection<String>,
        inputShapesByName: Map<String, LongArray?> = emptyMap()
    ): Pair<String, String?> {
        require(inputNames.isNotEmpty()) { "Inpaint ONNX graph exposes zero input tensors." }
        if (inputNames.size == 1) return inputNames.first() to null

        val maskByName = inputNames.firstOrNull { name ->
            val l = name.lowercase(Locale.US)
            l.contains("mask") || l.contains("hole")
        }
        val maskByShape = if (maskByName == null) {
            inputNames.firstOrNull { name ->
                val shape = inputShapesByName[name]
                shape != null && shape.size == 4 && isChannelCount(shape, expectedChannels = 1L)
            }
        } else null

        val maskName = maskByName ?: maskByShape ?: inputNames.elementAtOrNull(1)
        val remaining = inputNames.filter { it != maskName }
        val imageByName = remaining.firstOrNull { name ->
            val l = name.lowercase(Locale.US)
            l.contains("image") || l.contains("img") || l.contains("rgb") ||
                l == "input" || l == "src" || l == "x"
        }
        val imageByShape = if (imageByName == null) {
            remaining.firstOrNull { name ->
                val shape = inputShapesByName[name]
                shape != null && shape.size == 4 && isChannelCount(shape, expectedChannels = 3L)
            }
        } else null

        val imageName = imageByName ?: imageByShape ?: remaining.firstOrNull() ?: inputNames.first()
        return imageName to maskName
    }

    fun resolvePrimaryOutputName(
        outputNames: Collection<String>,
        outputShapesByName: Map<String, LongArray?> = emptyMap(),
        roleHint: String? = null
    ): String {
        require(outputNames.isNotEmpty()) { "ONNX graph exposes zero output tensors." }
        if (outputNames.size == 1) return outputNames.first()

        val cleanRole = roleHint?.trim()?.lowercase(Locale.US)
        if (cleanRole == "embedding") {
            for (preferred in preferredEmbeddingOutputNames) {
                outputNames.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
            }
            for (preferred in preferredEmbeddingOutputNames) {
                outputNames.firstOrNull { it.lowercase(Locale.US).contains(preferred) }?.let { return it }
            }
            outputNames.firstOrNull { name ->
                val s = outputShapesByName[name]
                s != null && s.size == 2
            }?.let { return it }
        }

        if (cleanRole == "spatial") {
            val nonAux = outputNames.filterNot { name ->
                val l = name.lowercase(Locale.US)
                l.contains("iou") || l.contains("low_res")
            }.ifEmpty { outputNames.toList() }

            val spatial = nonAux.filter { name ->
                outputShapesByName[name]?.size == 4
            }.ifEmpty { nonAux }

            for (preferred in preferredSpatialOutputNames) {
                spatial.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
            }
            for (preferred in preferredSpatialOutputNames) {
                spatial.firstOrNull { it.lowercase(Locale.US).contains(preferred) }?.let { return it }
            }
            return spatial.first()
        }

        return outputNames.first()
    }

    fun resolveSingleImageInputName(session: OrtSession, preferredHint: String? = null): String {
        val shapes = session.inputNames.associateWith { name ->
            (session.inputInfo[name]?.info as? TensorInfo)?.shape
        }
        return resolveSingleImageInputName(session.inputNames, shapes, preferredHint)
    }

    fun resolveInpaintInputNames(session: OrtSession): Pair<String, String?> {
        val shapes = session.inputNames.associateWith { name ->
            (session.inputInfo[name]?.info as? TensorInfo)?.shape
        }
        return resolveInpaintInputNames(session.inputNames, shapes)
    }

    fun resolvePrimaryOutputName(session: OrtSession, roleHint: String? = null): String {
        val shapes = session.outputNames.associateWith { name ->
            (session.outputInfo[name]?.info as? TensorInfo)?.shape
        }
        return resolvePrimaryOutputName(session.outputNames, shapes, roleHint)
    }

    fun extractOutputTensor(result: OrtSession.Result, outputName: String): OnnxTensor {
        val byName = result.get(outputName).orElse(null) as? OnnxTensor
        return byName ?: (result[0] as OnnxTensor)
    }

    private fun isChannelCount(shape: LongArray, expectedChannels: Long): Boolean {
        if (shape.size != 4) return false
        val chNchw = shape[1]
        val chNhwc = shape[3]
        return chNchw == expectedChannels || (chNhwc == expectedChannels && chNchw !in 1L..4L)
    }
}
