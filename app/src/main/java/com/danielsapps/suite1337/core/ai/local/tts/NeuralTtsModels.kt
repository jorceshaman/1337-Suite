package com.danielsapps.suite1337.core.ai.local.tts

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R

enum class NeuralTtsEngineKind {
    KOKORO_82M,
    PIPER_VITS
}

enum class NeuralTtsVoice(
    val id: String,
    val modelId: String,
    val engineKind: NeuralTtsEngineKind,
    val voiceSliceIndex: Int,
    val sampleRateHz: Int,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AF_HEART("af_heart", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 0, 24_000, R.string.neural_tts_voice_af_heart),
    AF_BELLA("af_bella", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 1, 24_000, R.string.neural_tts_voice_af_bella),
    AM_MICHAEL("am_michael", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 2, 24_000, R.string.neural_tts_voice_am_michael),
    AM_ADAM("am_adam", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 3, 24_000, R.string.neural_tts_voice_am_adam),
    BF_EMMA("bf_emma", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 4, 24_000, R.string.neural_tts_voice_bf_emma),
    BM_GEORGE("bm_george", "kokoro-82m-v1", NeuralTtsEngineKind.KOKORO_82M, 5, 24_000, R.string.neural_tts_voice_bm_george),
    PIPER_LESSAC("piper_en_us_lessac", "piper-en-us-lessac", NeuralTtsEngineKind.PIPER_VITS, 0, 22_050, R.string.neural_tts_voice_piper_lessac);

    companion object {
        val DEFAULT: NeuralTtsVoice = AF_HEART
        val SPEED_PRESETS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.15f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f)

        fun fromId(id: String?): NeuralTtsVoice =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) || it.name.equals(id?.trim(), ignoreCase = true) }
                ?: DEFAULT
    }
}

enum class NeuralAudiobookCodec(
    val ffmpegCodec: String,
    val bitrateArg: String,
    val tempExt: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AAC("aac", "96k", "m4a", R.string.neural_tts_m4b_codec_aac),
    OPUS("libopus", "64k", "ogg", R.string.neural_tts_m4b_codec_opus);

    companion object {
        fun fromStored(raw: String?): NeuralAudiobookCodec =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: AAC
    }
}

data class TtsSentenceChunk(
    val sentenceIndex: Int,
    val blockIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val text: String,
    val ipaPhonemes: String
)

data class TtsChapterInput(
    val index: Int,
    val title: String,
    val paragraphs: List<String>
)

data class SynthesizedSentencePcm(
    val chunk: TtsSentenceChunk,
    val pcm16: ShortArray,
    val sampleRateHz: Int
) {
    val durationMs: Long
        get() = if (sampleRateHz <= 0) 0L else (pcm16.size.toLong() * 1000L) / sampleRateHz.toLong()
}

data class TimedCaptionSpan(
    val index: Int,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val audioFileRef: String = ""
)

data class TimedChapterSpan(
    val index: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long
)

data class NeuralM4bExportOptions(
    val outputTitle: String,
    val voice: NeuralTtsVoice = NeuralTtsVoice.DEFAULT,
    val speed: Float = 1.0f,
    val codec: NeuralAudiobookCodec = NeuralAudiobookCodec.AAC,
    val exportSrtSidecar: Boolean = false,
    val exportSmilSidecar: Boolean = false
)
