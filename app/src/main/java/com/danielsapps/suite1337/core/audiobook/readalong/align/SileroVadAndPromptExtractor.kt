package com.danielsapps.suite1337.core.audiobook.readalong.align

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.speech.SilenceActivityDetector
import com.danielsapps.suite1337.core.ai.speech.SpeechAudioPreprocessor
import com.danielsapps.suite1337.core.ai.speech.SpeechSegmentWindow
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSegment
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM vocabulary primer extracting distinct proper nouns, chapter headings, and saved
 * [AudiobookCharacterNoteEntity] names capped strictly to `<= 200` estimated Whisper prompt tokens.
 */
object VocabularyPromptBuilder {

    const val MAX_PROMPT_TOKENS = 200

    private val COMMON_SENTENCE_INITIAL_WORDS = setOf(
        "the", "a", "an", "and", "or", "but", "so", "yet", "nor", "for", "if", "when", "while",
        "where", "though", "although", "because", "since", "unless", "until", "after", "before",
        "during", "through", "over", "under", "above", "below", "between", "among", "against",
        "about", "around", "into", "onto", "from", "with", "without", "within", "towards", "toward",
        "he", "she", "it", "they", "we", "you", "i", "his", "her", "its", "their", "our", "your",
        "my", "him", "them", "us", "me", "this", "that", "these", "those", "there", "here", "then",
        "now", "still", "just", "only", "also", "even", "never", "always", "often", "sometimes",
        "perhaps", "maybe", "suddenly", "slowly", "quickly", "finally", "however", "therefore",
        "meanwhile", "instead", "otherwise", "indeed", "yes", "no", "well", "oh", "ah", "please",
        "what", "who", "whom", "whose", "which", "why", "how", "all", "some", "any", "many", "much",
        "most", "more", "few", "each", "every", "either", "neither", "both", "one", "two", "three",
        "first", "second", "third", "last", "next", "once", "twice", "again", "back", "down", "up",
        "out", "off", "away", "chapter", "part", "book", "section", "prologue", "epilogue", "page",
        "not", "was", "were", "is", "are", "be", "been", "had", "has", "have", "did", "does", "do",
        "would", "could", "should", "might", "must", "will", "shall", "can", "may", "said", "asked",
        "in", "on", "at", "to", "by", "of", "as"
    )

    private val PROPER_NOUN_REGEX = Regex(
        """\b([A-Z][\p{L}'’\-]{1,24}(?:\s+[A-Z][\p{L}'’\-]{1,24}){0,2})\b"""
    )

    private val SENTENCE_START_PUNCT = setOf('.', '!', '?', '…', '\n', '\r', '"', '“', '\'', '‘', '(', '[', ':')

    fun estimatePromptTokenCount(text: String): Int {
        val clean = text.trim()
        if (clean.isEmpty()) return 0
        // Whisper BPE averages ~1.3 tokens per word plus ~1 token per punctuation separator.
        val words = clean.split(Regex("""\s+""")).count { it.isNotEmpty() }
        val punct = clean.count { it == ',' || it == ';' || it == ':' || it == '.' || it == '-' }
        val charBound = (clean.length + 3) / 4
        return max(words + (punct + 1) / 2, charBound)
    }

    fun buildInitialPrompt(
        chapterTitle: String,
        segments: List<ReadAlongSegment>,
        characterNotes: List<AudiobookCharacterNoteEntity> = emptyList(),
        maxTokens: Int = MAX_PROMPT_TOKENS
    ): String {
        if (maxTokens <= 0) return ""
        val seen = LinkedHashSet<String>()
        val terms = ArrayList<String>()

        fun addCandidate(raw: String): Boolean {
            val cleaned = raw.trim()
                .trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '\'', '‘', '’', '(', ')', '[', ']')
                .replace(Regex("""\s+"""), " ")
            if (cleaned.length < 2) return false
            val key = cleaned.lowercase(Locale.US)
            if (key in seen) return false
            if (key in COMMON_SENTENCE_INITIAL_WORDS && !cleaned.contains(' ')) return false
            seen += key
            terms += cleaned
            return true
        }

        // Priority 1: Saved character notes for this book.
        for (note in characterNotes) {
            addCandidate(note.characterName)
        }

        // Priority 2: Chapter heading words / full title.
        val cleanTitle = chapterTitle.trim()
        if (cleanTitle.length in 2..64) {
            addCandidate(cleanTitle)
        }

        // Priority 3: Distinct capitalized proper nouns & multi-word entities ranked by frequency.
        val freq = LinkedHashMap<String, Pair<String, Int>>()
        for (seg in segments) {
            val source = seg.rawText.ifBlank { seg.normalizedText }
            if (source.isBlank()) continue
            for (match in PROPER_NOUN_REGEX.findAll(source)) {
                val phrase = match.groupValues[1]
                    .trim('\'', '’', '-', ' ')
                    .replace(Regex("""'s$|’s$"""), "")
                if (phrase.length < 2) continue
                val startIdx = match.range.first
                val isMultiWord = phrase.contains(' ')
                val isSentenceStart = isLikelySentenceStart(source, startIdx)
                val lower = phrase.lowercase(Locale.US)
                if (!isMultiWord && isSentenceStart && lower in COMMON_SENTENCE_INITIAL_WORDS) continue
                if (!isMultiWord && phrase.all { it.isUpperCase() } && phrase.length <= 2) continue
                if (!isMultiWord && isSentenceStart && freq[lower] == null && source.indexOf(phrase, startIdx + 1) < 0) {
                    // Single capitalized word seen only at sentence start — wait for mid-sentence recurrence.
                    freq[lower] = phrase to 0
                    continue
                }
                val prev = freq[lower]
                val bump = if (!isSentenceStart || isMultiWord) 2 else 1
                freq[lower] = (prev?.first ?: phrase) to ((prev?.second ?: 0) + bump)
            }
        }

        freq.values
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenByDescending { it.first.contains(' ') })
            .forEach { (term, _) -> addCandidate(term) }

        if (terms.isEmpty()) return ""
        val sb = StringBuilder()
        for (term in terms) {
            val candidate = if (sb.isEmpty()) term else "$sb, $term"
            if (estimatePromptTokenCount(candidate) > maxTokens) break
            sb.setLength(0)
            sb.append(candidate)
        }
        return sb.toString()
    }

    private fun isLikelySentenceStart(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return true
        return text[i] in SENTENCE_START_PUNCT
    }
}

/**
 * Speech segment window discovered by Silero VAD v6 or RMS energy VAD, carrying both original
 * chapter audio offsets and (when compacted) speech-only buffer offsets.
 */
data class VadSpeechRegion(
    val originalStartSample: Int,
    val originalEndSample: Int,
    val compactStartSample: Int = 0,
    val compactEndSample: Int = 0,
    val sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ
) {
    val originalStartMs: Long get() = (originalStartSample.toLong() * 1000L) / sampleRateHz.toLong()
    val originalEndMs: Long get() = (originalEndSample.toLong() * 1000L) / sampleRateHz.toLong()
    val compactStartMs: Long get() = (compactStartSample.toLong() * 1000L) / sampleRateHz.toLong()
    val compactEndMs: Long get() = (compactEndSample.toLong() * 1000L) / sampleRateHz.toLong()
    val sampleCount: Int get() = (originalEndSample - originalStartSample).coerceAtLeast(0)

    fun toSpeechSegmentWindow(): SpeechSegmentWindow = SpeechSegmentWindow(
        startSample = originalStartSample,
        endSample = originalEndSample,
        startMs = originalStartMs,
        endMs = originalEndMs
    )
}

/**
 * Maps timestamps inside a VAD-compacted (silence-removed) audio stream back to exact original
 * chapter millisecond offsets so downstream anchors never drift across skipped music or pauses.
 */
class VadOffsetMapper(
    val regions: List<VadSpeechRegion>,
    val totalOriginalDurationMs: Long,
    val baseAudioOffsetMs: Long = 0L
) {
    val activeSpeechDurationMs: Long = regions.sumOf { (it.originalEndMs - it.originalStartMs).coerceAtLeast(0L) }
    val skippedSilenceDurationMs: Long = (totalOriginalDurationMs - activeSpeechDurationMs).coerceAtLeast(0L)

    fun compactMsToOriginalMs(compactMs: Long): Long {
        if (regions.isEmpty()) return baseAudioOffsetMs + compactMs.coerceAtLeast(0L)
        val clamped = compactMs.coerceAtLeast(0L)
        for (region in regions) {
            if (clamped <= region.compactEndMs) {
                val delta = (clamped - region.compactStartMs).coerceAtLeast(0L)
                return baseAudioOffsetMs + (region.originalStartMs + delta).coerceAtMost(region.originalEndMs)
            }
        }
        return baseAudioOffsetMs + regions.last().originalEndMs
    }

    fun originalMsToCompactMs(originalMs: Long): Long {
        if (regions.isEmpty()) return (originalMs - baseAudioOffsetMs).coerceAtLeast(0L)
        val relMs = (originalMs - baseAudioOffsetMs).coerceAtLeast(0L)
        for (region in regions) {
            if (relMs < region.originalStartMs) return region.compactStartMs
            if (relMs <= region.originalEndMs) {
                return region.compactStartMs + (relMs - region.originalStartMs)
            }
        }
        return regions.last().compactEndMs
    }

    companion object {
        fun fromRawRegions(
            rawRanges: List<Pair<Int, Int>>,
            totalSamples: Int,
            sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
            baseAudioOffsetMs: Long = 0L
        ): VadOffsetMapper {
            var compactCursor = 0
            val mapped = rawRanges.mapNotNull { (s0, s1) ->
                val start = s0.coerceIn(0, totalSamples)
                val end = s1.coerceIn(start, totalSamples)
                if (end <= start) return@mapNotNull null
                val len = end - start
                val region = VadSpeechRegion(
                    originalStartSample = start,
                    originalEndSample = end,
                    compactStartSample = compactCursor,
                    compactEndSample = compactCursor + len,
                    sampleRateHz = sampleRateHz
                )
                compactCursor += len
                region
            }
            val totalMs = (totalSamples.toLong() * 1000L) / sampleRateHz.toLong()
            return VadOffsetMapper(mapped, totalMs, baseAudioOffsetMs)
        }
    }
}

/**
 * Result of VAD speech gating over a 16 kHz mono PCM buffer or file.
 */
data class VadGateResult(
    val mapper: VadOffsetMapper,
    val windows: List<SpeechSegmentWindow>,
    val usedSileroVad: Boolean
)

/**
 * Speech-activity gater using `silero-vad-v6` from `models-v2` when installed (arbitrated
 * sequentially through [OnnxSessionPool.withSequentialInference] + `evictOnDrain = true`),
 * with pure-JVM RMS energy VAD fallback ([SilenceActivityDetector]).
 */
class SileroVadSpeechGater(
    private val modelRepository: LocalAiModelRepository? = null,
    private val sessionPool: OnnxSessionPool? = null
) {
    /**
     * Pure-JVM entry point usable directly in unit tests with any frame-probability scorer.
     */
    fun gateSamplesWithScorer(
        samples: FloatArray,
        sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
        frameSamples: Int = SILERO_FRAME_SAMPLES,
        threshold: Float = DEFAULT_SPEECH_THRESHOLD,
        minSilenceGapMs: Int = DEFAULT_MIN_SILENCE_GAP_MS,
        padMs: Int = DEFAULT_PAD_MS,
        maxWindowMs: Long = SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS,
        baseAudioOffsetMs: Long = 0L,
        scorer: (FloatArray) -> Float
    ): VadGateResult {
        if (samples.isEmpty()) {
            return VadGateResult(
                mapper = VadOffsetMapper(emptyList(), 0L, baseAudioOffsetMs),
                windows = emptyList(),
                usedSileroVad = true
            )
        }
        val numFrames = (samples.size + frameSamples - 1) / frameSamples
        val active = BooleanArray(numFrames)
        val frameBuf = FloatArray(frameSamples)
        for (f in 0 until numFrames) {
            val s0 = f * frameSamples
            val copyLen = min(frameSamples, samples.size - s0)
            frameBuf.fill(0f)
            System.arraycopy(samples, s0, frameBuf, 0, copyLen)
            active[f] = scorer(frameBuf) >= threshold
        }
        val frameMs = max(1, (frameSamples * 1000) / sampleRateHz)
        val rawRegions = bridgeAndPadActiveFrames(
            active = active,
            totalSamples = samples.size,
            frameSamples = frameSamples,
            bridgeFrames = max(1, minSilenceGapMs / frameMs),
            padFrames = max(0, padMs / frameMs)
        )
        val mapper = VadOffsetMapper.fromRawRegions(rawRegions, samples.size, sampleRateHz, baseAudioOffsetMs)
        val windows = splitRegionsToWindows(mapper.regions, maxWindowMs, sampleRateHz)
        return VadGateResult(mapper = mapper, windows = windows, usedSileroVad = true)
    }

    suspend fun detectSpeechWindows(
        pcmFile: File,
        sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
        maxWindowMs: Long = SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS,
        baseAudioOffsetMs: Long = 0L
    ): VadGateResult = withContext(Dispatchers.Default) {
        val totalSamples = (pcmFile.length() / 2L).toInt().coerceAtLeast(0)
        if (totalSamples == 0) {
            return@withContext VadGateResult(
                mapper = VadOffsetMapper(emptyList(), 0L, baseAudioOffsetMs),
                windows = emptyList(),
                usedSileroVad = false
            )
        }
        val sileroModel = runCatching {
            modelRepository?.resolveModelForCapability(
                capability = LocalAiCapability.VOICE_ACTIVITY_DETECTION,
                perJobOverrideModelId = SILERO_MODEL_ID,
                requiredPipelineKind = LocalAiPipelineKind.SILERO_VAD
            )
        }.getOrNull()

        if (sileroModel != null && sessionPool != null) {
            val sileroResult = runCatching {
                runSileroOnPcmFile(
                    modelFile = sileroModel.primaryFile,
                    pool = sessionPool,
                    pcmFile = pcmFile,
                    totalSamples = totalSamples,
                    sampleRateHz = sampleRateHz,
                    maxWindowMs = maxWindowMs,
                    baseAudioOffsetMs = baseAudioOffsetMs
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }.getOrNull()
            if (sileroResult != null) return@withContext sileroResult
        }

        // Fallback: energy-based RMS VAD preserving exact original millisecond offsets.
        val energyWindows = SilenceActivityDetector.detectSpeechWindowsFromPcmFile(
            pcmFile = pcmFile,
            sampleRateHz = sampleRateHz,
            skipSilentPauses = true,
            maxWindowMs = maxWindowMs
        )
        val rawRanges = mergeOverlappingRanges(energyWindows.map { it.startSample to it.endSample })
        val mapper = VadOffsetMapper.fromRawRegions(rawRanges, totalSamples, sampleRateHz, baseAudioOffsetMs)
        VadGateResult(
            mapper = mapper,
            windows = energyWindows.ifEmpty {
                splitRegionsToWindows(mapper.regions, maxWindowMs, sampleRateHz)
            },
            usedSileroVad = false
        )
    }

    private suspend fun runSileroOnPcmFile(
        modelFile: File,
        pool: OnnxSessionPool,
        pcmFile: File,
        totalSamples: Int,
        sampleRateHz: Int,
        maxWindowMs: Long,
        baseAudioOffsetMs: Long
    ): VadGateResult = pool.withSequentialInference(consumer = "read_along_vad") {
        pool.withQueueLease(owner = "read_along_vad", evictOnDrain = true) {
            pool.withResilientSession(
                modelFile = modelFile,
                slot = OnnxSessionPool.SLOT_TERTIARY,
                preferHardwareEp = false
            ) { env, session, _ ->
                val numFrames = (totalSamples + SILERO_FRAME_SAMPLES - 1) / SILERO_FRAME_SAMPLES
                val active = BooleanArray(numFrames)
                val inputs = session.inputInfo
                val hasUnifiedState = inputs.keys.any { it.equals("state", ignoreCase = true) }
                val srInputName = inputs.keys.firstOrNull { it.equals("sr", ignoreCase = true) }
                val audioInputName = inputs.keys.firstOrNull { it.equals("input", ignoreCase = true) }
                    ?: inputs.keys.first()
                val frameBuf = FloatArray(SILERO_FRAME_SAMPLES)
                val byteBuf = ByteArray(SILERO_FRAME_SAMPLES * 2)

                val srTensor = srInputName?.let {
                    OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(sampleRateHz.toLong())), longArrayOf(1L))
                }
                var stateData = FloatArray(2 * 1 * 128)
                var hData = FloatArray(2 * 1 * 64)
                var cData = FloatArray(2 * 1 * 64)

                try {
                    pcmFile.inputStream().use { ins ->
                        var frameIdx = 0
                        while (frameIdx < numFrames) {
                            currentCoroutineContext().ensureActive()
                            val nRead = readUpTo(ins, byteBuf)
                            if (nRead <= 0) break
                            val sampleCount = nRead / 2
                            frameBuf.fill(0f)
                            for (i in 0 until sampleCount) {
                                val lo = byteBuf[i * 2].toInt() and 0xFF
                                val hi = byteBuf[i * 2 + 1].toInt()
                                frameBuf[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
                            }
                            val prob = runSileroStep(
                                env = env,
                                session = session,
                                audioInputName = audioInputName,
                                srInputName = srInputName,
                                srTensor = srTensor,
                                hasUnifiedState = hasUnifiedState,
                                frameBuf = frameBuf,
                                stateData = stateData,
                                hData = hData,
                                cData = cData
                            )
                            active[frameIdx] = prob.probability >= DEFAULT_SPEECH_THRESHOLD
                            if (prob.nextState != null) stateData = prob.nextState
                            if (prob.nextH != null) hData = prob.nextH
                            if (prob.nextC != null) cData = prob.nextC
                            frameIdx++
                        }
                    }
                } finally {
                    srTensor?.close()
                }

                val frameMs = max(1, (SILERO_FRAME_SAMPLES * 1000) / sampleRateHz)
                val rawRegions = bridgeAndPadActiveFrames(
                    active = active,
                    totalSamples = totalSamples,
                    frameSamples = SILERO_FRAME_SAMPLES,
                    bridgeFrames = max(1, DEFAULT_MIN_SILENCE_GAP_MS / frameMs),
                    padFrames = max(0, DEFAULT_PAD_MS / frameMs)
                )
                val mapper = VadOffsetMapper.fromRawRegions(rawRegions, totalSamples, sampleRateHz, baseAudioOffsetMs)
                VadGateResult(
                    mapper = mapper,
                    windows = splitRegionsToWindows(mapper.regions, maxWindowMs, sampleRateHz),
                    usedSileroVad = true
                )
            }
        }
    }

    private data class SileroStepOutput(
        val probability: Float,
        val nextState: FloatArray? = null,
        val nextH: FloatArray? = null,
        val nextC: FloatArray? = null
    )

    private fun runSileroStep(
        env: OrtEnvironment,
        session: OrtSession,
        audioInputName: String,
        srInputName: String?,
        srTensor: OnnxTensor?,
        hasUnifiedState: Boolean,
        frameBuf: FloatArray,
        stateData: FloatArray,
        hData: FloatArray,
        cData: FloatArray
    ): SileroStepOutput {
        val owned = ArrayList<OnnxTensor>(4)
        return try {
            val feed = LinkedHashMap<String, OnnxTensor>(4)
            val audioTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(frameBuf),
                longArrayOf(1L, frameBuf.size.toLong())
            ).also { owned += it }
            feed[audioInputName] = audioTensor
            if (srInputName != null && srTensor != null) feed[srInputName] = srTensor
            if (hasUnifiedState) {
                val st = OnnxTensor.createTensor(env, FloatBuffer.wrap(stateData), longArrayOf(2L, 1L, 128L))
                    .also { owned += it }
                feed["state"] = st
            } else {
                val ht = OnnxTensor.createTensor(env, FloatBuffer.wrap(hData), longArrayOf(2L, 1L, 64L))
                    .also { owned += it }
                val ct = OnnxTensor.createTensor(env, FloatBuffer.wrap(cData), longArrayOf(2L, 1L, 64L))
                    .also { owned += it }
                feed["h"] = ht
                feed["c"] = ct
            }
            session.run(feed).use { out ->
                val pTensor = out[0] as? OnnxTensor
                val prob = pTensor?.floatBuffer?.duplicate()?.let { if (it.hasRemaining()) it.get() else 0f } ?: 0f
                if (hasUnifiedState && out.size() >= 2) {
                    val sOut = (out[1] as? OnnxTensor)?.let { copyFloats(it) }
                    SileroStepOutput(prob, nextState = sOut)
                } else if (!hasUnifiedState && out.size() >= 3) {
                    val hn = (out[1] as? OnnxTensor)?.let { copyFloats(it) }
                    val cn = (out[2] as? OnnxTensor)?.let { copyFloats(it) }
                    SileroStepOutput(prob, nextH = hn, nextC = cn)
                } else {
                    SileroStepOutput(prob)
                }
            }
        } finally {
            owned.forEach { runCatching { it.close() } }
        }
    }

    private fun copyFloats(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer.duplicate()
        val copy = FloatArray(fb.remaining())
        fb.get(copy)
        return copy
    }

    private fun readUpTo(ins: java.io.InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = ins.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun bridgeAndPadActiveFrames(
        active: BooleanArray,
        totalSamples: Int,
        frameSamples: Int,
        bridgeFrames: Int,
        padFrames: Int
    ): List<Pair<Int, Int>> {
        val regions = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < active.size) {
            if (!active[i]) {
                i++
                continue
            }
            val startF = i
            var lastActive = i
            var j = i + 1
            while (j < active.size) {
                if (active[j]) {
                    lastActive = j
                } else if (j - lastActive > bridgeFrames) {
                    break
                }
                j++
            }
            val s0 = max(0, startF - padFrames) * frameSamples
            val s1 = min(totalSamples, (lastActive + 1 + padFrames) * frameSamples)
            if (regions.isNotEmpty() && s0 <= regions.last().second) {
                val prev = regions.removeAt(regions.lastIndex)
                regions += prev.first to max(prev.second, s1)
            } else {
                regions += s0 to s1
            }
            i = j
        }
        return regions
    }

    private fun mergeOverlappingRanges(ranges: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
        if (ranges.isEmpty()) return emptyList()
        val sorted = ranges.sortedBy { it.first }
        val out = ArrayList<Pair<Int, Int>>()
        for ((s0, s1) in sorted) {
            if (out.isNotEmpty() && s0 <= out.last().second) {
                val prev = out.removeAt(out.lastIndex)
                out += prev.first to max(prev.second, s1)
            } else {
                out += s0 to s1
            }
        }
        return out
    }

    private fun splitRegionsToWindows(
        regions: List<VadSpeechRegion>,
        maxWindowMs: Long,
        sampleRateHz: Int
    ): List<SpeechSegmentWindow> {
        val maxWindowSamples = ((maxWindowMs * sampleRateHz) / 1000L).toInt().coerceAtLeast(sampleRateHz)
        val out = ArrayList<SpeechSegmentWindow>()
        for (region in regions) {
            var cursor = region.originalStartSample
            while (cursor < region.originalEndSample) {
                val stop = min(region.originalEndSample, cursor + maxWindowSamples)
                out += SpeechSegmentWindow(
                    startSample = cursor,
                    endSample = stop,
                    startMs = (cursor.toLong() * 1000L) / sampleRateHz.toLong(),
                    endMs = (stop.toLong() * 1000L) / sampleRateHz.toLong()
                )
                cursor = stop
            }
        }
        return out
    }

    companion object {
        const val SILERO_MODEL_ID = "silero-vad-v6"
        const val SILERO_FRAME_SAMPLES = 512
        const val DEFAULT_SPEECH_THRESHOLD = 0.48f
        const val DEFAULT_MIN_SILENCE_GAP_MS = 450
        const val DEFAULT_PAD_MS = 180
    }
}

/**
 * Extracts a bounded `[startMs, startMs + durationMs]` 16 kHz mono s16le PCM slice for
 * chapter-scoped alignment and instant `7.0s` cold-open lookahead decoding.
 */
interface RangeAudioPcmExtractor {
    suspend fun extractRangeMono16kPcm(
        sourceUriOrPath: String,
        mountId: String,
        startMs: Long,
        durationMs: Long,
        outputFile: File
    ): Long
}

class FfmpegRangeAudioPcmExtractor(
    private val context: Context,
    private val mountRegistry: MountRegistry? = null
) : RangeAudioPcmExtractor {

    override suspend fun extractRangeMono16kPcm(
        sourceUriOrPath: String,
        mountId: String,
        startMs: Long,
        durationMs: Long,
        outputFile: File
    ): Long = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        var tempStaged: File? = null
        try {
            val inputArg = resolveFfmpegInputArg(sourceUriOrPath, mountId) { staged -> tempStaged = staged }
            val startSec = String.format(Locale.US, "%.3f", startMs.coerceAtLeast(0L) / 1000.0)
            val cmd = ArrayList<String>(16).apply {
                add("-y")
                if (startMs > 0L) {
                    add("-ss"); add(startSec)
                }
                if (durationMs > 0L) {
                    add("-t"); add(String.format(Locale.US, "%.3f", durationMs / 1000.0))
                }
                add("-i"); add(inputArg)
                add("-vn")
                add("-ac"); add("1")
                add("-ar"); add(SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toString())
                add("-f"); add("s16le")
                add("-acodec"); add("pcm_s16le")
                add(outputFile.absolutePath)
            }
            val session = try {
                FfmpegCancelableRunner.executeArguments(cmd.toTypedArray())
            } catch (ce: CancellationException) {
                runCatching { outputFile.delete() }
                throw ce
            }
            val rc = session.returnCode
            if (!ReturnCode.isSuccess(rc)) {
                runCatching { outputFile.delete() }
                if (ReturnCode.isCancel(rc)) throw CancellationException("Range PCM extraction cancelled")
                throw IllegalStateException("Could not decode audiobook slice for alignment.")
            }
            val samples = outputFile.length() / 2L
            (samples * 1000L) / SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toLong()
        } finally {
            tempStaged?.let { runCatching { it.delete() } }
        }
    }

    private suspend fun resolveFfmpegInputArg(
        sourceUriOrPath: String,
        mountId: String,
        onStagedTemp: (File) -> Unit
    ): String {
        val clean = sourceUriOrPath.trim()
        if (clean.startsWith("content://", ignoreCase = true)) {
            val uri = Uri.parse(clean)
            return FFmpegKitConfig.getSafParameterForRead(context, uri)
                ?: throw IllegalStateException("Unable to open SAF audiobook stream for alignment.")
        }
        if (clean.startsWith("file://", ignoreCase = true)) {
            return Uri.parse(clean).path ?: clean.removePrefix("file://")
        }
        val localFile = File(clean)
        if (clean.startsWith("/") && localFile.exists() && localFile.canRead()) {
            return localFile.absolutePath
        }
        if (mountId.isNotBlank()) {
            val fs = mountRegistry?.getFileSystem(mountId)
            if (fs != null) {
                val ext = clean.substringAfterLast('.').takeIf { it.length in 1..6 } ?: "audio"
                val tmp = File.createTempFile("ra_src_", ".$ext", context.cacheDir)
                onStagedTemp(tmp)
                fs.openInputStream(clean).use { input ->
                    FileOutputStream(tmp).use { output -> input.copyTo(output, bufferSize = 65_536) }
                }
                return tmp.absolutePath
            }
        }
        return clean
    }
}
