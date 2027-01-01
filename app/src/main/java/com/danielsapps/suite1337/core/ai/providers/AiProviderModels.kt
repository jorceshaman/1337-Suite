package com.danielsapps.suite1337.core.ai.providers

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.roundToInt

enum class AiExecutionTarget(
    val id: String,
    val label: String,
    val serviceId: RemoteServiceId?,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ON_DEVICE("on_device", "On-Device ONNX", null, R.string.ai_target_on_device),
    SELF_HOSTED_LLM("self_hosted_llm", "Self-Hosted Ollama / LLM", RemoteServiceId.SELF_HOSTED_LLM, R.string.ai_target_self_hosted_llm),
    OPENAI_COMPATIBLE_CLOUD("openai_compatible", "OpenAI-Compatible BYOK", RemoteServiceId.OPENAI_COMPATIBLE, R.string.ai_target_openai_byok),
    GEMINI_CLOUD("gemini_cloud", "Gemini Cloud BYOK", RemoteServiceId.GEMINI_CLOUD, R.string.ai_target_gemini_byok);

    val isExternalCloud: Boolean
        get() = this == OPENAI_COMPATIBLE_CLOUD || this == GEMINI_CLOUD

    companion object {
        fun fromId(raw: String?): AiExecutionTarget? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class AiVisionTaskKind(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AUTO_TAGS("Auto-Tags", R.string.ai_vision_task_auto_tags),
    SEARCH_CAPTION("Search Description", R.string.ai_vision_task_caption),
    OCR_EXTRACT("OCR Text Extraction", R.string.ai_vision_task_ocr),
    FULL_ENRICHMENT("Tags + Caption + OCR", R.string.ai_vision_task_full),
    BATCH_RENAME("Smart Batch Rename", R.string.ai_vision_task_rename),
    PROMPT_REFINE("Diffusion Prompt Refine", R.string.ai_vision_task_prompt),
    IMAGE_GENERATE("Generate Image", R.string.ai_vision_task_gen),
    IMAGE_EDIT("Masked / Prompt Edit", R.string.ai_vision_task_edit)
}

data class AiTokenUsage(
    val promptTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val totalTokens: Long = promptTokens + outputTokens,
    val imageCalls: Int = 0
)

data class AiRemoteModelOption(
    val id: String,
    val displayName: String,
    val supportsVision: Boolean = true,
    val supportsImageGen: Boolean = false
)

data class AiVisionAnalysisResult(
    val tags: List<String>,
    val description: String,
    val ocrText: String,
    val suggestedFilenameStem: String?,
    val refinedPrompt: String?,
    val modelUsed: String,
    val badge: AiProviderBadgeInfo,
    val tokenUsage: AiTokenUsage,
    val resolvedTier: TwoTierConnectionState
)

data class AiTextCompletionResult(
    val text: String,
    val modelUsed: String,
    val badge: AiProviderBadgeInfo,
    val tokenUsage: AiTokenUsage,
    val resolvedTier: TwoTierConnectionState
)

data class AiImageGenerationResult(
    val imageBytes: ByteArray,
    val mimeType: String,
    val textNote: String?,
    val modelUsed: String,
    val badge: AiProviderBadgeInfo,
    val tokenUsage: AiTokenUsage,
    val resolvedTier: TwoTierConnectionState
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AiImageGenerationResult) return false
        return imageBytes.contentEquals(other.imageBytes) &&
            mimeType == other.mimeType &&
            textNote == other.textNote &&
            modelUsed == other.modelUsed &&
            badge == other.badge &&
            tokenUsage == other.tokenUsage &&
            resolvedTier == other.resolvedTier
    }

    override fun hashCode(): Int {
        var result = imageBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (textNote?.hashCode() ?: 0)
        result = 31 * result + modelUsed.hashCode()
        result = 31 * result + badge.hashCode()
        result = 31 * result + tokenUsage.hashCode()
        result = 31 * result + resolvedTier.hashCode()
        return result
    }
}

data class AiBatchRenameInput(
    val id: String,
    val currentFileName: String,
    val existingTags: List<String> = emptyList(),
    val captionOrOcrHint: String? = null,
    val exifCamera: String? = null,
    val exifDateIso: String? = null
)

data class AiBatchRenameSuggestion(
    val id: String,
    val originalName: String,
    val suggestedStem: String,
    val reason: String
)

data class AiPromptRefinementResult(
    val positivePrompt: String,
    val negativePrompt: String,
    val notes: String,
    val modelUsed: String,
    val badge: AiProviderBadgeInfo,
    val tokenUsage: AiTokenUsage
)

/**
 * Pure-Kotlin Base64 wrapper so provider adapters run in JVM unit tests without `android.util.Base64`.
 */
object Base64Codec {
    fun encode(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    fun decode(rawBase64: String): ByteArray {
        val cleaned = rawBase64
            .substringAfter("base64,", rawBase64)
            .trim()
        return Base64.getMimeDecoder().decode(cleaned)
    }
}

/**
 * Pure-Kotlin PNG encoder supporting RGBA masks without requiring Android `Bitmap` inside unit tests.
 * OpenAI `/v1/images/edits` treats `alpha == 0` pixels as masked areas to regenerate.
 */
object OpenAiMaskPngEncoder {

    fun encodeOpenAiInpaintMaskPng(
        maskAlpha: FloatArray,
        width: Int,
        height: Int
    ): ByteArray {
        require(width > 0 && height > 0 && maskAlpha.size == width * height) {
            "Mask dimensions ($width×$height) do not match alpha array (${maskAlpha.size})."
        }
        val rgba = ByteArray(width * height * 4)
        for (i in maskAlpha.indices) {
            val m = maskAlpha[i].coerceIn(0f, 1f)
            // Masked area (m -> 1f) becomes transparent (alpha = 0) per OpenAI /images/edits spec
            val outAlpha = ((1f - m) * 255f).roundToInt().coerceIn(0, 255)
            val offset = i * 4
            rgba[offset] = 0
            rgba[offset + 1] = 0
            rgba[offset + 2] = 0
            rgba[offset + 3] = outAlpha.toByte()
        }
        return encodeRgbaPng(rgba, width, height)
    }

    fun encodeOpaqueMaskPng(
        maskAlpha: FloatArray,
        width: Int,
        height: Int
    ): ByteArray {
        require(width > 0 && height > 0 && maskAlpha.size == width * height) {
            "Mask dimensions ($width×$height) do not match alpha array (${maskAlpha.size})."
        }
        val rgba = ByteArray(width * height * 4)
        for (i in maskAlpha.indices) {
            val v = (maskAlpha[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
            val offset = i * 4
            rgba[offset] = v
            rgba[offset + 1] = v
            rgba[offset + 2] = v
            rgba[offset + 3] = 0xFF.toByte()
        }
        return encodeRgbaPng(rgba, width, height)
    }

    fun encodeRgbaPng(rgba: ByteArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0 && rgba.size == width * height * 4) {
            "Invalid RGBA buffer for ${width}x${height}"
        }
        val scanlines = ByteArray(height * (1 + width * 4))
        val rowBytes = width * 4
        for (y in 0 until height) {
            val dstRowStart = y * (1 + rowBytes)
            scanlines[dstRowStart] = 0 // Filter type 0 (None)
            System.arraycopy(rgba, y * rowBytes, scanlines, dstRowStart + 1, rowBytes)
        }

        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(scanlines)
        deflater.finish()
        val idatOut = ByteArrayOutputStream(scanlines.size / 2 + 64)
        val tmp = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(tmp)
            if (count <= 0) break
            idatOut.write(tmp, 0, count)
        }
        deflater.end()

        val ihdr = ByteArrayOutputStream(13)
        writeIntBe(ihdr, width)
        writeIntBe(ihdr, height)
        ihdr.write(8) // bit depth 8
        ihdr.write(6) // color type 6 = RGBA
        ihdr.write(0) // compression 0
        ihdr.write(0) // filter 0
        ihdr.write(0) // interlace 0

        val png = ByteArrayOutputStream(idatOut.size() + 64)
        png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        writeChunk(png, "IHDR", ihdr.toByteArray())
        writeChunk(png, "IDAT", idatOut.toByteArray())
        writeChunk(png, "IEND", ByteArray(0))
        return png.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        writeIntBe(out, data.size)
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        writeIntBe(out, crc.value.toInt())
    }

    private fun writeIntBe(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}

/**
 * Tolerant pure-Kotlin parser converting structured LLM/VLM text (JSON or fenced markdown JSON)
 * into tags, natural-language search descriptions, OCR text, prompt refinements, and rename stems.
 */
object LlmStructuredOutputParser {

    data class ParsedVisionOutput(
        val tags: List<String>,
        val description: String,
        val ocrText: String,
        val suggestedStem: String?
    )

    fun extractJsonBlockOrNull(rawText: String): String? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        val fenceRegex = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE)
        val fenced = fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
        val candidate = fenced ?: trimmed
        val firstObj = candidate.indexOf('{')
        val lastObj = candidate.lastIndexOf('}')
        val firstArr = candidate.indexOf('[')
        val lastArr = candidate.lastIndexOf(']')
        return when {
            firstArr >= 0 && lastArr > firstArr && (firstObj < 0 || firstArr < firstObj) ->
                candidate.substring(firstArr, lastArr + 1)
            firstObj >= 0 && lastObj > firstObj ->
                candidate.substring(firstObj, lastObj + 1)
            else -> null
        }
    }

    fun parseVisionOutput(rawText: String, taskKind: AiVisionTaskKind): ParsedVisionOutput {
        val jsonBlock = extractJsonBlockOrNull(rawText)
        val obj = jsonBlock?.let { ImmichJson.parseObjectOrNull(it) }
        if (obj != null) {
            val tagsArray = obj.array("tags")?.strings().orEmpty()
                .map { it.trim() }
                .ifEmpty {
                    obj.nonBlankString("tags")
                        ?.split(',', ';', '\n')
                        ?.map { it.trim() }
                        .orEmpty()
                }
            val normalizedTags = tagsArray
                .map { it.trim().trimStart('#').lowercase(Locale.US) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(18)

            val desc = obj.nonBlankString("description")
                ?: obj.nonBlankString("caption")
                ?: obj.nonBlankString("summary")
                ?: ""
            val ocr = obj.nonBlankString("ocr_text")
                ?: obj.nonBlankString("ocr")
                ?: obj.nonBlankString("text")
                ?: ""
            val stem = obj.nonBlankString("suggested_filename")
                ?: obj.nonBlankString("suggested_name")
                ?: obj.nonBlankString("filename_stem")
            return ParsedVisionOutput(
                tags = normalizedTags,
                description = desc.trim(),
                ocrText = ocr.trim(),
                suggestedStem = stem?.let(::sanitizeFileStem)?.takeIf { it.isNotBlank() }
            )
        }

        // Plain-text fallback for small local models
        val cleaned = rawText.trim()
        return when (taskKind) {
            AiVisionTaskKind.AUTO_TAGS -> {
                val tags = cleaned.split(',', '\n', ';')
                    .map { it.trim().trimStart('#', '-', '*', '•').lowercase(Locale.US) }
                    .filter { it.length in 2..40 && !it.startsWith("here") }
                    .distinct()
                    .take(15)
                ParsedVisionOutput(tags = tags, description = "", ocrText = "", suggestedStem = null)
            }
            AiVisionTaskKind.OCR_EXTRACT ->
                ParsedVisionOutput(tags = emptyList(), description = "", ocrText = cleaned, suggestedStem = null)
            else ->
                ParsedVisionOutput(tags = emptyList(), description = cleaned, ocrText = "", suggestedStem = null)
        }
    }

    fun parseBatchRenameSuggestions(
        rawText: String,
        inputs: List<AiBatchRenameInput>
    ): List<AiBatchRenameSuggestion> {
        val jsonBlock = extractJsonBlockOrNull(rawText)
        val parsed = jsonBlock?.let { runCatching { ImmichJson.parse(it) }.getOrNull() }
        val itemsArray: List<ImmichJsonObject> = when (parsed) {
            is ImmichJsonArray -> parsed.objects()
            is ImmichJsonObject -> parsed.array("suggestions")?.objects().orEmpty()
                .ifEmpty { parsed.array("items")?.objects().orEmpty() }
                .ifEmpty { parsed.array("renames")?.objects().orEmpty() }
            else -> emptyList()
        }

        val byId = LinkedHashMap<String, Pair<String, String>>()
        val byOriginal = LinkedHashMap<String, Pair<String, String>>()
        itemsArray.forEach { obj ->
            val id = obj.nonBlankString("id")
            val original = obj.nonBlankString("original_name") ?: obj.nonBlankString("original")
            val stemRaw = obj.nonBlankString("suggested_stem")
                ?: obj.nonBlankString("new_name")
                ?: obj.nonBlankString("suggested_name")
                ?: obj.nonBlankString("stem")
            val reason = obj.nonBlankString("reason") ?: "AI suggestion"
            val stem = stemRaw?.let(::sanitizeFileStem)?.takeIf { it.isNotBlank() } ?: return@forEach
            if (id != null) byId[id] = stem to reason
            if (original != null) byOriginal[original] = stem to reason
        }

        return inputs.mapIndexed { idx, item ->
            val match = byId[item.id]
                ?: byOriginal[item.currentFileName]
                ?: itemsArray.getOrNull(idx)?.let { obj ->
                    val stem = (obj.nonBlankString("suggested_stem")
                        ?: obj.nonBlankString("new_name")
                        ?: obj.nonBlankString("stem"))
                        ?.let(::sanitizeFileStem)
                    if (!stem.isNullOrBlank()) {
                        stem to (obj.nonBlankString("reason") ?: "AI suggestion")
                    } else null
                }
            val fallbackStem = sanitizeFileStem(item.currentFileName.substringBeforeLast('.'))
                .ifBlank { "media_${idx + 1}" }
            AiBatchRenameSuggestion(
                id = item.id,
                originalName = item.currentFileName,
                suggestedStem = match?.first ?: fallbackStem,
                reason = match?.second ?: "Kept original stem"
            )
        }
    }

    fun parsePromptRefinement(rawText: String, fallbackPrompt: String): Triple<String, String, String> {
        val obj = extractJsonBlockOrNull(rawText)?.let { ImmichJson.parseObjectOrNull(it) }
        if (obj != null) {
            val pos = obj.nonBlankString("refined_prompt")
                ?: obj.nonBlankString("positive_prompt")
                ?: obj.nonBlankString("prompt")
                ?: fallbackPrompt
            val neg = obj.nonBlankString("negative_prompt").orEmpty()
            val notes = obj.nonBlankString("notes").orEmpty()
            return Triple(pos.trim(), neg.trim(), notes.trim())
        }
        val cleaned = rawText.trim().removeSurrounding("\"")
        return Triple(cleaned.ifBlank { fallbackPrompt }, "", "")
    }

    fun sanitizeFileStem(raw: String): String {
        val noExt = raw.trim().substringBeforeLast('.')
        return noExt
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_', '.', ' ')
            .take(80)
    }
}
