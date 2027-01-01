package com.danielsapps.suite1337.core.ai.stems

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.speech.SpeechExecutionBackend
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import java.util.UUID

enum class AudioStemKind(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    VOCALS("vocals", R.string.ai_stems_label_vocals),
    INSTRUMENTAL("instrumental", R.string.ai_stems_label_instrumental),
    DRUMS("drums", R.string.ai_stems_label_drums),
    BASS("bass", R.string.ai_stems_label_bass),
    OTHER("other", R.string.ai_stems_label_other);

    companion object {
        fun fromId(raw: String?): AudioStemKind? =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
    }
}

enum class StemWorkflowPreset(
    val id: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    KARAOKE_INSTRUMENTAL("karaoke", R.string.ai_stems_preset_karaoke),
    FOUR_STEM_SPLIT("four_stem", R.string.ai_stems_preset_four_stem),
    DIALOGUE_CLARITY_VIDEO_REMIX("dialogue_remix", R.string.ai_stems_preset_dialogue);

    companion object {
        fun fromId(raw: String?): StemWorkflowPreset =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: KARAOKE_INSTRUMENTAL
    }
}

data class StemChunkWindow(
    val chunkIndex: Int,
    val startSample: Int,
    val validSamples: Int,
    val paddedSamples: Int,
    val fadeInSamples: Int,
    val fadeOutSamples: Int
)

data class StemSeparationRequest(
    val sourceUriString: String,
    val displayName: String,
    val preset: StemWorkflowPreset = StemWorkflowPreset.KARAOKE_INSTRUMENTAL,
    val vocalGainDb: Float = 0f,
    val backgroundGainDb: Float = -6f,
    val preferRemoteGpu: Boolean = false,
    val preferredModelId: String? = null
)

data class StemSeparationResult(
    val exportedUriStrings: List<String>,
    val stemLabels: List<String>,
    val engineLabel: String,
    val durationMs: Long,
    val previewStemWavPaths: Map<AudioStemKind, String> = emptyMap()
)

sealed interface StemSeparationProgress {
    data object DecodingAudio : StemSeparationProgress
    data class SeparatingChunk(val chunkIndex: Int, val totalChunks: Int) : StemSeparationProgress
    data object RemixingVideo : StemSeparationProgress
    data object WritingExports : StemSeparationProgress
    data class Completed(val result: StemSeparationResult) : StemSeparationProgress
}

enum class StemOrSubtitleTaskKind {
    STEM_SEPARATION,
    SPEECH_SUBTITLES
}

data class StemAndSubtitleBatchItem(
    val uriString: String,
    val displayName: String,
    val isHiddenNomedia: Boolean = false
)

/**
 * Pure-Kotlin JSON specification persisted inside `batch_jobs` for background stem separation
 * and subtitle generation batches managed in `ActivityHubScreen`.
 */
data class StemAndSubtitleBatchJobSpec(
    val batchId: String = UUID.randomUUID().toString(),
    val taskKind: StemOrSubtitleTaskKind = StemOrSubtitleTaskKind.STEM_SEPARATION,
    val items: List<StemAndSubtitleBatchItem>,
    val stemPreset: StemWorkflowPreset = StemWorkflowPreset.KARAOKE_INSTRUMENTAL,
    val vocalGainDb: Float = 0f,
    val backgroundGainDb: Float = -6f,
    val preferRemoteGpu: Boolean = false,
    val preferredModelId: String? = null,
    val speechBackend: SpeechExecutionBackend = SpeechExecutionBackend.ON_DEVICE_ONNX,
    val skipSilentPauses: Boolean = true,
    val languageCode: String? = null
) {
    fun toJsonString(): String = ImmichJson.stringify(
        ImmichJson.obj(
            "batchId" to batchId,
            "taskKind" to taskKind.name,
            "stemPreset" to stemPreset.id,
            "vocalGainDb" to vocalGainDb.toDouble(),
            "backgroundGainDb" to backgroundGainDb.toDouble(),
            "preferRemoteGpu" to preferRemoteGpu,
            "preferredModelId" to preferredModelId,
            "speechBackend" to speechBackend.id,
            "skipSilentPauses" to skipSilentPauses,
            "languageCode" to languageCode,
            "items" to ImmichJson.arr(
                items.map { item ->
                    ImmichJson.obj(
                        "uri" to item.uriString,
                        "name" to item.displayName,
                        "hidden" to item.isHiddenNomedia
                    )
                }
            )
        )
    )

    companion object {
        fun fromJsonString(raw: String): StemAndSubtitleBatchJobSpec? {
            val obj = ImmichJson.parseObjectOrNull(raw) ?: return null
            val items = obj.array("items")?.objects()?.mapNotNull { entry ->
                val uri = entry.nonBlankString("uri") ?: return@mapNotNull null
                StemAndSubtitleBatchItem(
                    uriString = uri,
                    displayName = entry.nonBlankString("name") ?: "audio",
                    isHiddenNomedia = entry.boolean("hidden") ?: false
                )
            }.orEmpty()
            if (items.isEmpty()) return null
            val taskName = obj.nonBlankString("taskKind") ?: StemOrSubtitleTaskKind.STEM_SEPARATION.name
            val task = runCatching { StemOrSubtitleTaskKind.valueOf(taskName) }
                .getOrDefault(StemOrSubtitleTaskKind.STEM_SEPARATION)
            return StemAndSubtitleBatchJobSpec(
                batchId = obj.nonBlankString("batchId") ?: UUID.randomUUID().toString(),
                taskKind = task,
                items = items,
                stemPreset = StemWorkflowPreset.fromId(obj.nonBlankString("stemPreset")),
                vocalGainDb = (obj.double("vocalGainDb") ?: 0.0).toFloat(),
                backgroundGainDb = (obj.double("backgroundGainDb") ?: -6.0).toFloat(),
                preferRemoteGpu = obj.boolean("preferRemoteGpu") ?: false,
                preferredModelId = obj.nonBlankString("preferredModelId"),
                speechBackend = SpeechExecutionBackend.fromId(obj.nonBlankString("speechBackend")),
                skipSilentPauses = obj.boolean("skipSilentPauses") ?: true,
                languageCode = obj.nonBlankString("languageCode")
            )
        }
    }
}
