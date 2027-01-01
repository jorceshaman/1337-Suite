package com.danielsapps.suite1337.core.ai.providers

import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.explorer.viewers.SqlValidationResult
import com.danielsapps.suite1337.core.explorer.viewers.SqliteReadOnlySqlValidator
import com.danielsapps.suite1337.core.explorer.viewers.SqliteSchemaObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class DocumentAiTaskMode {
    SUMMARIZE,
    ASK_QUESTION
}

data class SqliteAiDraftResult(
    val rawSql: String,
    val validation: SqlValidationResult,
    val modelUsed: String,
    val badge: AiProviderBadgeInfo
)

/**
 * Orchestrates privacy-guarded 2-tier Self-Hosted Ollama / LM Studio / vLLM and opt-in Cloud BYOK
 * text workflows:
 * - Reader / `.eml` / Markdown document summarization & grounded Q&A
 * - Timestamp-locked `.srt` batch translation preserving exact cue IDs and `startMs`/`endMs`
 * - Schema-only DDL -> AST-validated read-only `SELECT` SQL drafting for `SqliteViewerScreen`
 */
class AiTextAssistantEngine(
    private val coordinator: AiVisionAndCloudCoordinator
) {

    suspend fun getAvailableTextTargets(): List<AiExecutionTarget> =
        coordinator.getAvailableTargets().filter { it != AiExecutionTarget.ON_DEVICE }

    fun badgeForTarget(target: AiExecutionTarget): AiProviderBadgeInfo =
        coordinator.badgeForTarget(target)

    suspend fun summarizeOrAskDocument(
        target: AiExecutionTarget,
        documentTitle: String,
        excerptText: String,
        mode: DocumentAiTaskMode,
        question: String = "",
        isEmailDocument: Boolean = false,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiTextCompletionResult {
        val clippedExcerpt = excerptText.trim().take(MAX_DOCUMENT_EXCERPT_CHARS)
        require(clippedExcerpt.isNotEmpty()) { "Document excerpt is empty." }

        val systemInstruction = if (isEmailDocument) {
            "You are a concise, privacy-first email assistant. Ground every statement strictly in the provided message. Highlight action items, dates, senders, and key decisions when summarizing."
        } else {
            "You are a concise, privacy-first reading assistant. Answer strictly from the provided document excerpt and explicitly state when information is not present in the excerpt."
        }

        val userPrompt = when (mode) {
            DocumentAiTaskMode.SUMMARIZE -> buildString {
                appendLine("Document: ${documentTitle.take(120)}")
                appendLine("Provide a concise bulleted summary (4–8 bullets) covering key points, dates, and action items.")
                appendLine()
                appendLine("--- EXCERPT ---")
                appendLine(clippedExcerpt)
            }
            DocumentAiTaskMode.ASK_QUESTION -> buildString {
                appendLine("Document: ${documentTitle.take(120)}")
                appendLine("Question: ${question.trim()}")
                appendLine()
                appendLine("--- EXCERPT ---")
                appendLine(clippedExcerpt)
            }
        }

        return dispatchText(
            target = target,
            systemInstruction = systemInstruction,
            userPrompt = userPrompt,
            temperature = if (mode == DocumentAiTaskMode.SUMMARIZE) 0.25 else 0.15,
            expectJsonResponse = false,
            operationType = if (mode == DocumentAiTaskMode.SUMMARIZE) "DOC_SUMMARIZE" else "DOC_QA",
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            cancellationToken = cancellationToken
        )
    }

    /**
     * Translates subtitle cues in fixed batches of 25 while strictly preserving cue `id`,
     * `startMs`, and `endMs` timestamps.
     */
    suspend fun translateSubtitleCuesTimestampLocked(
        target: AiExecutionTarget,
        cues: List<TranscriptCue>,
        targetLanguage: String,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null,
        onBatchProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<TranscriptCue> {
        val cleanLang = targetLanguage.trim()
        require(cleanLang.isNotEmpty()) { "Target language is required." }
        if (cues.isEmpty()) return emptyList()

        val result = ArrayList<TranscriptCue>(cues.size)
        val batches = cues.chunked(SUBTITLE_BATCH_SIZE)
        var done = 0
        for (batch in batches) {
            currentCoroutineContext().ensureActive()
            val payloadJson = ImmichJson.stringify(
                ImmichJson.arr(
                    batch.map { cue ->
                        ImmichJson.obj(
                            "id" to cue.id,
                            "text" to cue.text
                        )
                    }
                )
            )
            val completion = dispatchText(
                target = target,
                systemInstruction = "You translate video subtitles into $cleanLang accurately and concisely. Preserve exact JSON array shape and every id unchanged. Do NOT add, drop, split, or merge entries. Respond ONLY with JSON.",
                userPrompt = "Translate each cue's text into $cleanLang:\n$payloadJson",
                temperature = 0.1,
                expectJsonResponse = true,
                operationType = "SRT_TRANSLATE",
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                cancellationToken = cancellationToken
            )
            val translatedMap = parseTranslatedCueMap(completion.text)
            batch.forEach { original ->
                val translated = translatedMap[original.id]?.takeIf { it.isNotBlank() } ?: original.text
                result += original.copy(text = translated)
            }
            done += batch.size
            onBatchProgress(done, cues.size)
        }
        return result
    }

    /**
     * Sends **schema-only DDL** (`CREATE TABLE`/`CREATE VIEW`, zero row data) and validates the
     * drafted SQL through [SqliteReadOnlySqlValidator] so mutating or multi-statement SQL is blocked.
     */
    suspend fun draftReadOnlySqliteQuery(
        target: AiExecutionTarget,
        schemaObjects: List<SqliteSchemaObject>,
        naturalLanguageGoal: String,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): SqliteAiDraftResult {
        val ddl = SqliteReadOnlySqlValidator.buildSchemaOnlyDdlPrompt(schemaObjects)
        require(ddl.isNotBlank()) { "Database schema contains no table or view DDL." }
        val goal = naturalLanguageGoal.trim()
        require(goal.isNotEmpty()) { "Enter a question for the SQL assistant." }

        val completion = dispatchText(
            target = target,
            systemInstruction = "You are a SQLite query writer. Return ONLY a single read-only SELECT or WITH ... SELECT statement for SQLite. Never use DROP, UPDATE, DELETE, INSERT, REPLACE, ALTER, ATTACH, PRAGMA, CREATE, VACUUM, or multiple statements separated by semicolons. No explanation, just the SQL query.",
            userPrompt = "Schema DDL (no row data):\n$ddl\n\nWrite one read-only SQLite query for:\n$goal",
            temperature = 0.05,
            expectJsonResponse = false,
            operationType = "SQLITE_DRAFT_SQL",
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            cancellationToken = cancellationToken
        )
        val extracted = SqliteReadOnlySqlValidator.extractSqlFromLlmResponse(completion.text)
        val validation = SqliteReadOnlySqlValidator.validate(extracted)
        return SqliteAiDraftResult(
            rawSql = extracted,
            validation = validation,
            modelUsed = completion.modelUsed,
            badge = completion.badge
        )
    }

    private suspend fun dispatchText(
        target: AiExecutionTarget,
        systemInstruction: String,
        userPrompt: String,
        temperature: Double,
        expectJsonResponse: Boolean,
        operationType: String,
        sourcePathOrUri: String?,
        bucketId: String?,
        cancellationToken: RemoteAiCancellationToken?
    ): AiTextCompletionResult {
        val protected = coordinator.protectedBucketIds()
        return when (target) {
            AiExecutionTarget.SELF_HOSTED_LLM -> coordinator.selfHostedAdapter.completeTextPrompt(
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                temperature = temperature,
                operationType = operationType,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protected,
                cancellationToken = cancellationToken
            )
            AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD -> coordinator.openAiByokAdapter.completeTextPrompt(
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                temperature = temperature,
                operationType = operationType,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protected,
                cancellationToken = cancellationToken
            )
            AiExecutionTarget.GEMINI_CLOUD -> coordinator.geminiAdapter.completeTextPrompt(
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                temperature = temperature,
                expectJsonResponse = expectJsonResponse,
                operationType = operationType,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protected,
                cancellationToken = cancellationToken
            )
            AiExecutionTarget.ON_DEVICE ->
                throw IllegalArgumentException("Text assistant requires a configured Self-Hosted LLM or Cloud BYOK provider.")
        }
    }

    companion object {
        const val SUBTITLE_BATCH_SIZE = 25
        const val MAX_DOCUMENT_EXCERPT_CHARS = 18_000

        fun parseTranslatedCueMap(rawJson: String): Map<String, String> {
            val block = LlmStructuredOutputParser.extractJsonBlockOrNull(rawJson) ?: return emptyMap()
            val parsed = runCatching { ImmichJson.parse(block) }.getOrNull() ?: return emptyMap()
            val arr = when (parsed) {
                is ImmichJsonArray -> parsed.objects()
                is ImmichJsonObject -> parsed.array("cues")?.objects()
                    ?: parsed.array("items")?.objects()
                    ?: parsed.array("translations")?.objects()
                    ?: emptyList()
                else -> emptyList()
            }
            val map = LinkedHashMap<String, String>(arr.size)
            arr.forEach { obj ->
                val id = obj.nonBlankString("id") ?: return@forEach
                val text = obj.nonBlankString("text")?.trim() ?: return@forEach
                map[id] = text
            }
            return map
        }
    }
}
