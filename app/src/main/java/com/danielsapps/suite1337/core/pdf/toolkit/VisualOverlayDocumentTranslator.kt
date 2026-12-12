package com.danielsapps.suite1337.core.pdf.toolkit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.providers.SelfHostedVisionLlmAdapter
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normHeight
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normWidth
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class OverlayTextSpan(
    val sourceText: String,
    val translatedText: String,
    val boundsNorm: RectF
)

data class OverlayTranslationLanguage(val code: String, val displayLabel: String) {
    companion object {
        val PRESETS = listOf(
            OverlayTranslationLanguage("en", "English"),
            OverlayTranslationLanguage("es", "Spanish"),
            OverlayTranslationLanguage("fr", "French"),
            OverlayTranslationLanguage("de", "German"),
            OverlayTranslationLanguage("ja", "Japanese"),
            OverlayTranslationLanguage("zh", "Chinese (Simplified)"),
            OverlayTranslationLanguage("ko", "Korean"),
            OverlayTranslationLanguage("ar", "Arabic"),
            OverlayTranslationLanguage("pt", "Portuguese"),
            OverlayTranslationLanguage("ru", "Russian"),
            OverlayTranslationLanguage("hi", "Hindi")
        )
    }
}

/**
 * Pure-JVM perimeter paper color sampler & ink contrast selector so translated bounding-box
 * patches blend naturally into scanned or tinted paper backgrounds.
 */
object OverlayPaperColorSampler {

    fun sampleLocalPaperBackgroundArgb(
        pixels: IntArray,
        imgWidth: Int,
        imgHeight: Int,
        boundsNorm: RectF
    ): Int {
        if (imgWidth <= 0 || imgHeight <= 0 || pixels.size < imgWidth * imgHeight) {
            return 0xFFFFFFFF.toInt()
        }
        val l = (boundsNorm.left.coerceIn(0f, 1f) * (imgWidth - 1)).roundToInt()
        val t = (boundsNorm.top.coerceIn(0f, 1f) * (imgHeight - 1)).roundToInt()
        val r = (boundsNorm.right.coerceIn(0f, 1f) * (imgWidth - 1)).roundToInt().coerceAtLeast(l)
        val b = (boundsNorm.bottom.coerceIn(0f, 1f) * (imgHeight - 1)).roundToInt().coerceAtLeast(t)

        val pad = 3
        val xs = (max(0, l - pad)..min(imgWidth - 1, r + pad)).step(2)
        val ys = (max(0, t - pad)..min(imgHeight - 1, b + pad)).step(2)

        val samples = ArrayList<Int>(64)
        val topY = max(0, t - pad)
        val botY = min(imgHeight - 1, b + pad)
        for (x in xs) {
            samples += pixels[topY * imgWidth + x]
            samples += pixels[botY * imgWidth + x]
        }
        val leftX = max(0, l - pad)
        val rightX = min(imgWidth - 1, r + pad)
        for (y in ys) {
            samples += pixels[y * imgWidth + leftX]
            samples += pixels[y * imgWidth + rightX]
        }
        if (samples.isEmpty()) return 0xFFFFFFFF.toInt()

        // Sort by luma and average the bright half (75th-percentile band) to ignore dark ink strokes crossing the border.
        val sorted = samples.sortedBy { luma(it) }
        val startIdx = (sorted.size * 0.50).toInt().coerceIn(0, sorted.lastIndex)
        val endIdx = (sorted.size * 0.90).toInt().coerceIn(startIdx + 1, sorted.size)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        val count = (endIdx - startIdx).coerceAtLeast(1)
        for (i in startIdx until endIdx) {
            val px = sorted[i]
            rSum += (px ushr 16) and 0xFF
            gSum += (px ushr 8) and 0xFF
            bSum += px and 0xFF
        }
        val rr = (rSum / count).toInt().coerceIn(0, 255)
        val gg = (gSum / count).toInt().coerceIn(0, 255)
        val bb = (bSum / count).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
    }

    fun computeContrastingInkArgb(paperArgb: Int): Int {
        val lum = luma(paperArgb)
        return if (lum >= 128) 0xFF1A1A1A.toInt() else 0xFFF5F5F5.toInt()
    }

    private fun luma(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (r * 77 + g * 150 + b * 29) ushr 8
    }
}

/**
 * Translates positioned text spans via the configured 2-tier Self-Hosted `Ollama`/vLLM or opt-in
 * Cloud BYOK provider (strictly enforcing [CloudAiPrivacyGuard] & [CloudAiQuotaManager]), then
 * paints in-place translated overlays over the source page bitmap or exports PDF/image.
 */
class DocumentTranslationCoordinator(
    private val aiCoordinator: AiVisionAndCloudCoordinator,
    private val remoteAiClient: RemoteAiClient,
    private val serverConfigRepository: ServerConfigRepository,
    private val privacyGuard: CloudAiPrivacyGuard,
    private val quotaManager: CloudAiQuotaManager
) {
    suspend fun translateLinesInPlace(
        target: AiExecutionTarget,
        lines: List<Pair<String, RectF>>,
        targetLanguage: String,
        sourcePathOrUri: String? = null,
        bucketId: String? = null
    ): List<OverlayTextSpan> = withContext(Dispatchers.IO) {
        val serviceId = target.serviceId
            ?: throw IOException("Configure a Self-Hosted LLM (Ollama) or Opt-In Cloud BYOK provider in Settings -> AI.")
        val decision = privacyGuard.evaluateTarget(
            serviceId = serviceId,
            activeConnectionState = if (serviceId.isCloudByok) TwoTierConnectionState.ACTIVE_TIER_2_HOSTED else null,
            localPathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = aiCoordinator.protectedBucketIds()
        )
        if (decision is CloudPrivacyDecision.Blocked) {
            throw IOException(decision.reason)
        }
        val nonBlank = lines.filter { it.first.isNotBlank() }
        if (nonBlank.isEmpty()) return@withContext emptyList()

        val cfg = serverConfigRepository.getConfig(serviceId)
        val model = cfg.modelName.trim().ifBlank {
            when (serviceId) {
                RemoteServiceId.SELF_HOSTED_LLM -> SelfHostedVisionLlmAdapter.DEFAULT_SELF_HOSTED_TEXT_MODEL
                RemoteServiceId.GEMINI_CLOUD -> "gemini-2.5-flash"
                else -> "gpt-4o-mini"
            }
        }
        if (serviceId.isCloudByok) {
            quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        }

        val inputJson = ImmichJson.stringify(
            ImmichJson.arr(
                nonBlank.mapIndexed { idx, (text, _) ->
                    ImmichJson.obj("id" to idx, "text" to text)
                }
            )
        )
        val rawPrompt = """Translate every item's "text" into $targetLanguage. Preserve meaning, numbers, and line brevity. Return ONLY a JSON array matching the exact schema [{"id":0,"text":"..."}] with no extra prose. Input: $inputJson"""
        val safePrompt = if (serviceId.isCloudByok) {
            privacyGuard.sanitizePromptTextForCloud(
                rawText = rawPrompt,
                serviceId = serviceId,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
            )
        } else rawPrompt

        val responseText = when (serviceId) {
            RemoteServiceId.GEMINI_CLOUD -> {
                val body = ImmichJson.stringify(
                    ImmichJson.obj(
                        "contents" to ImmichJson.arr(
                            listOf(
                                ImmichJson.obj(
                                    "parts" to ImmichJson.arr(listOf(ImmichJson.obj("text" to safePrompt)))
                                )
                            )
                        )
                    )
                )
                val resp = remoteAiClient.postJson(serviceId, "/v1beta/models/$model:generateContent", body)
                val root = ImmichJson.parseObjectOrNull(resp.bodyText)
                root?.array("candidates")?.objects()?.firstOrNull()
                    ?.obj("content")?.array("parts")?.objects()?.firstOrNull()
                    ?.nonBlankString("text").orEmpty()
            }
            else -> {
                val body = ImmichJson.stringify(
                    ImmichJson.obj(
                        "model" to model,
                        "temperature" to 0.1,
                        "messages" to ImmichJson.arr(
                            listOf(ImmichJson.obj("role" to "user", "content" to safePrompt))
                        )
                    )
                )
                val resp = try {
                    remoteAiClient.postJson(serviceId, "/v1/chat/completions", body)
                } catch (httpEx: RemoteAiHttpException) {
                    if (httpEx.statusCode == 404 && serviceId == RemoteServiceId.SELF_HOSTED_LLM) {
                        val ollamaBody = ImmichJson.stringify(
                            ImmichJson.obj(
                                "model" to model,
                                "stream" to false,
                                "messages" to ImmichJson.arr(
                                    listOf(ImmichJson.obj("role" to "user", "content" to safePrompt))
                                )
                            )
                        )
                        remoteAiClient.postJson(serviceId, "/api/chat", ollamaBody)
                    } else throw httpEx
                }
                SelfHostedVisionLlmAdapter.extractChatContentAndUsage(resp.bodyText).first
            }
        }

        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = (safePrompt.length / 4).toLong(),
            outputTokens = (responseText.length / 4).toLong(),
            totalTokensOverride = null,
            requestCount = 1,
            imageCallCount = 0,
            modelName = model,
            operationType = "DOC_OVERLAY_TRANSLATE"
        )

        val translatedById = parseTranslatedArray(responseText)
        nonBlank.mapIndexed { idx, (orig, rect) ->
            OverlayTextSpan(
                sourceText = orig,
                translatedText = translatedById[idx]?.takeIf { it.isNotBlank() } ?: orig,
                boundsNorm = normRectF(rect.left, rect.top, rect.right, rect.bottom)
            )
        }
    }

    private fun parseTranslatedArray(raw: String): Map<Int, String> {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val arrStart = cleaned.indexOf('[')
        val arrEnd = cleaned.lastIndexOf(']')
        if (arrStart < 0 || arrEnd <= arrStart) return emptyMap()
        val arr = ImmichJson.parseArrayOrNull(cleaned.substring(arrStart, arrEnd + 1)) ?: return emptyMap()
        val out = HashMap<Int, String>(arr.size)
        arr.objects().forEach { obj ->
            val id = obj.int("id") ?: return@forEach
            val text = obj.string("text")?.trim().orEmpty()
            if (text.isNotEmpty()) out[id] = text
        }
        return out
    }

    companion object {
        /**
         * Renders an immutable translated overlay preview/export bitmap filling each source text
         * box with its matched local background paper color and drawing auto-sized wrapped text.
         */
        fun renderTranslatedOverlayBitmap(
            sourceBitmap: Bitmap,
            spans: List<OverlayTextSpan>
        ): Bitmap {
            val out = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
            val w = out.width
            val h = out.height
            val pixels = IntArray(w * h)
            out.getPixels(pixels, 0, w, 0, 0, w, h)
            val canvas = Canvas(out)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

            for (span in spans) {
                if (span.translatedText.isBlank()) continue
                val r = span.boundsNorm
                val boxL = (r.left.coerceIn(0f, 1f) * w)
                val boxT = (r.top.coerceIn(0f, 1f) * h)
                val boxR = (r.right.coerceIn(0f, 1f) * w).coerceAtLeast(boxL + 12f)
                val boxB = (r.bottom.coerceIn(0f, 1f) * h).coerceAtLeast(boxT + 12f)
                val boxW = (boxR - boxL).roundToInt().coerceAtLeast(16)
                val boxH = (boxB - boxT).roundToInt().coerceAtLeast(12)

                val paperArgb = OverlayPaperColorSampler.sampleLocalPaperBackgroundArgb(pixels, w, h, r)
                bgPaint.color = paperArgb
                canvas.drawRoundRect(
                    RectF(
                        (boxL - 2f).coerceAtLeast(0f),
                        (boxT - 2f).coerceAtLeast(0f),
                        (boxR + 2f).coerceAtMost(w.toFloat()),
                        (boxB + 2f).coerceAtMost(h.toFloat())
                    ),
                    3f,
                    3f,
                    bgPaint
                )

                textPaint.color = OverlayPaperColorSampler.computeContrastingInkArgb(paperArgb)
                // Fit font size down iteratively until StaticLayout fits within the source bounding box height.
                var fontSizePx = (boxH * 0.78f).coerceIn(9f, 54f)
                var layout: StaticLayout
                while (true) {
                    textPaint.textSize = fontSizePx
                    layout = StaticLayout.Builder
                        .obtain(span.translatedText, 0, span.translatedText.length, textPaint, boxW)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setIncludePad(false)
                        .build()
                    if (layout.height <= boxH + 4 || fontSizePx <= 8f) break
                    fontSizePx = (fontSizePx * 0.86f).coerceAtLeast(8f)
                }
                canvas.save()
                val dy = boxT + ((boxH - layout.height) * 0.5f).coerceAtLeast(0f)
                canvas.translate(boxL, dy)
                layout.draw(canvas)
                canvas.restore()
            }
            return out
        }

        suspend fun exportOverlayBitmap(
            context: Context,
            bitmap: Bitmap,
            asPdf: Boolean,
            outputBaseName: String,
            exportDestinationManager: ExportDestinationManager
        ): Uri = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "explorer_staging/overlay_translate").apply { mkdirs() }
            val safe = outputBaseName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "translated" }
            val ext = if (asPdf) "pdf" else "png"
            val mime = if (asPdf) "application/pdf" else "image/png"
            val tmp = File(dir, "${safe}_${System.currentTimeMillis()}.$ext")
            try {
                if (asPdf) {
                    val pdf = PdfDocument()
                    try {
                        val info = PdfDocument.PageInfo.Builder(bitmap.width.coerceAtLeast(72), bitmap.height.coerceAtLeast(72), 1).create()
                        val page = pdf.startPage(info)
                        page.canvas.drawColor(Color.WHITE)
                        page.canvas.drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                        pdf.finishPage(page)
                        FileOutputStream(tmp).use { pdf.writeTo(it) }
                    } finally {
                        pdf.close()
                    }
                } else {
                    FileOutputStream(tmp).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        out.flush()
                    }
                }
                exportDestinationManager.exportFile(
                    sourceFile = tmp,
                    extension = ext,
                    mimeType = mime,
                    filenameContext = ExportFilenameContext(originalName = safe, tool = "overlay_translate"),
                    useDirectDisplayName = "$safe.$ext"
                )
            } finally {
                runCatching { tmp.delete() }
            }
        }
    }
}
