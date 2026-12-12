package com.danielsapps.suite1337.core.studio.merge

import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import org.json.JSONObject
import java.util.UUID

enum class MergeTransitionType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val xfadeName: String?
) {
    CUT(R.string.merge_transition_cut, null),
    CROSSFADE(R.string.merge_transition_crossfade, "fade"),
    DIP_TO_BLACK(R.string.merge_transition_dip_black, "fadeblack"),
    WIPE(R.string.merge_transition_wipe, "wipeleft");

    val usesXfade: Boolean get() = xfadeName != null
}

enum class MergeAspectNormalization(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    LETTERBOX(R.string.merge_aspect_letterbox),
    BLURRED_PAD(R.string.merge_aspect_blurred_pad)
}

/**
 * Per-clip trim and gain specification inside a [MediaJob.Merge] operation.
 */
data class MergeClipSpec(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long? = null,
    val gainDb: Float = 0f
) {
    fun effectiveRangeMs(sourceDurationMs: Long): Pair<Long, Long> {
        val safeTotal = sourceDurationMs.coerceAtLeast(1L)
        val start = trimStartMs.coerceIn(0L, (safeTotal - 100L).coerceAtLeast(0L))
        val end = (trimEndMs ?: safeTotal).coerceIn((start + 100L).coerceAtMost(safeTotal), safeTotal)
        return start to end
    }

    fun isTrimmed(sourceDurationMs: Long): Boolean {
        val (s, e) = effectiveRangeMs(sourceDurationMs)
        return s > 50L || (sourceDurationMs > 0L && e < sourceDurationMs - 50L)
    }

    val hasGainChange: Boolean
        get() = kotlin.math.abs(gainDb) >= 0.05f

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("uri", uri.toString())
        put("trimStartMs", trimStartMs)
        trimEndMs?.let { put("trimEndMs", it) }
        put("gainDb", gainDb.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject): MergeClipSpec = MergeClipSpec(
            id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
            uri = Uri.parse(obj.getString("uri")),
            trimStartMs = obj.optLong("trimStartMs", 0L).coerceAtLeast(0L),
            trimEndMs = if (obj.has("trimEndMs")) obj.getLong("trimEndMs").coerceAtLeast(0L) else null,
            gainDb = obj.optDouble("gainDb", 0.0).toFloat().coerceIn(-12f, 12f)
        )
    }
}

enum class LosslessConcatMismatchReason(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    TOO_FEW_CLIPS(R.string.merge_normalize_reason_stream_presence),
    TRANSITION_REQUIRES_ENCODE(R.string.merge_normalize_reason_transition),
    AUDIO_FILTER_OR_GAIN_ACTIVE(R.string.merge_normalize_reason_audio_filter),
    CODEC_OR_SCALE_OVERRIDE(R.string.merge_normalize_reason_override),
    STREAM_PRESENCE_MISMATCH(R.string.merge_normalize_reason_stream_presence),
    VIDEO_CODEC_MISMATCH(R.string.merge_normalize_reason_video_codec),
    VIDEO_PROFILE_MISMATCH(R.string.merge_normalize_reason_video_profile),
    VIDEO_RESOLUTION_MISMATCH(R.string.merge_normalize_reason_video_res),
    VIDEO_PIXEL_FORMAT_MISMATCH(R.string.merge_normalize_reason_video_pix_fmt),
    AUDIO_CODEC_MISMATCH(R.string.merge_normalize_reason_audio_codec),
    AUDIO_LAYOUT_MISMATCH(R.string.merge_normalize_reason_audio_layout)
}

data class LosslessConcatReport(
    val canLosslessConcat: Boolean,
    val reasons: List<LosslessConcatMismatchReason>
)
