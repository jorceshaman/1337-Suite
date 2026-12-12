package com.danielsapps.suite1337.core.ai.local.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class LiveReaderAloudState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isSynthesizing: Boolean = false,
    val documentUri: String? = null,
    val documentTitle: String = "",
    val chapterOrPageIndex: Int = 0,
    val sentences: List<TtsSentenceChunk> = emptyList(),
    val activeSentenceIndex: Int = 0,
    val selectedVoice: NeuralTtsVoice = NeuralTtsVoice.DEFAULT,
    val speed: Float = 1.0f,
    val isModelMissing: Boolean = false,
    val errorMessage: String? = null
) {
    val activeChunk: TtsSentenceChunk?
        get() = sentences.getOrNull(activeSentenceIndex)
}

/**
 * Live Read-Aloud neural narration controller powering `EpubReaderScreen` and `PdfViewerScreen`.
 * Uses a bounded rolling 2-sentence PCM lookahead queue (`Channel(2)`) fed by [OnnxNeuralTtsEngine]
 * into `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_SPEECH`), with deterministic teardown on
 * pause, stop, cancel, or `ON_STOP` and full `MediaLibraryService` transport bridging.
 */
class LiveReaderAloudController(
    private val context: Context,
    private val ttsEngine: OnnxNeuralTtsEngine,
    private val pauseOtherAudio: () -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trackMutex = Mutex()

    private val _state = MutableStateFlow(LiveReaderAloudState())
    val state: StateFlow<LiveReaderAloudState> = _state.asStateFlow()

    @Volatile
    private var pipelineJob: Job? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var currentSampleRate: Int = 0

    @Volatile
    private var onChapterFinished: ((completedIndex: Int) -> Unit)? = null

    suspend fun refreshModelAvailability(): Boolean {
        val available = ttsEngine.isAnyTtsModelInstalled()
        _state.update { it.copy(isModelMissing = !available) }
        return available
    }

    fun startNarration(
        documentUri: String,
        documentTitle: String,
        chapterOrPageIndex: Int,
        paragraphs: List<String>,
        startBlockIndex: Int = 0,
        voice: NeuralTtsVoice = _state.value.selectedVoice,
        speed: Float = _state.value.speed,
        onSectionFinished: ((completedIndex: Int) -> Unit)? = null
    ) {
        val chunks = NeuralTtsTextChunkerAndPhonemizer.chunkParagraphs(paragraphs)
        if (chunks.isEmpty()) {
            _state.update { it.copy(errorMessage = "No readable text found on this section.") }
            return
        }
        val startIdx = chunks.indexOfFirst { it.blockIndex >= startBlockIndex }.coerceAtLeast(0)
        onChapterFinished = onSectionFinished
        pauseOtherAudio()
        _state.update {
            it.copy(
                isActive = true,
                isPlaying = true,
                isSynthesizing = true,
                documentUri = documentUri,
                documentTitle = documentTitle,
                chapterOrPageIndex = chapterOrPageIndex,
                sentences = chunks,
                activeSentenceIndex = startIdx,
                selectedVoice = voice,
                speed = speed.coerceIn(0.5f, 2.5f),
                errorMessage = null,
                isModelMissing = false
            )
        }
        launchPipeline(startIndex = startIdx)
    }

    fun selectVoice(voice: NeuralTtsVoice) {
        val cur = _state.value
        _state.update { it.copy(selectedVoice = voice, errorMessage = null) }
        if (cur.isActive && cur.isPlaying) {
            launchPipeline(startIndex = cur.activeSentenceIndex)
        }
    }

    fun selectSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        val cur = _state.value
        _state.update { it.copy(speed = clamped) }
        if (cur.isActive && cur.isPlaying) {
            launchPipeline(startIndex = cur.activeSentenceIndex)
        }
    }

    fun togglePlayPause() {
        val cur = _state.value
        if (!cur.isActive) return
        if (cur.isPlaying) pause() else resume()
    }

    fun pause() {
        pipelineJob?.cancel()
        pipelineJob = null
        releaseTrackAsync()
        _state.update { it.copy(isPlaying = false, isSynthesizing = false) }
    }

    fun resume() {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        pauseOtherAudio()
        _state.update { it.copy(isPlaying = true, errorMessage = null) }
        launchPipeline(startIndex = cur.activeSentenceIndex.coerceIn(0, cur.sentences.lastIndex))
    }

    fun skipNextSentence() {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        val next = cur.activeSentenceIndex + 1
        if (next >= cur.sentences.size) {
            val cb = onChapterFinished
            val completed = cur.chapterOrPageIndex
            pause()
            cb?.invoke(completed)
            return
        }
        _state.update { it.copy(activeSentenceIndex = next) }
        if (cur.isPlaying) launchPipeline(startIndex = next)
    }

    fun skipPreviousSentence() {
        val cur = _state.value
        if (!cur.isActive || cur.sentences.isEmpty()) return
        val prev = (cur.activeSentenceIndex - 1).coerceAtLeast(0)
        _state.update { it.copy(activeSentenceIndex = prev) }
        if (cur.isPlaying) launchPipeline(startIndex = prev)
    }

    fun stop() {
        pipelineJob?.cancel()
        pipelineJob = null
        onChapterFinished = null
        releaseTrackAsync()
        _state.update {
            LiveReaderAloudState(
                selectedVoice = it.selectedVoice,
                speed = it.speed
            )
        }
    }

    private fun launchPipeline(startIndex: Int) {
        pipelineJob?.cancel()
        val snapshot = _state.value
        val chunks = snapshot.sentences
        if (chunks.isEmpty() || startIndex !in chunks.indices) return
        val voice = snapshot.selectedVoice
        val speed = snapshot.speed
        BackgroundAudioPlaybackService.ensureRunning(context)

        pipelineJob = scope.launch {
            val lookahead = Channel<SynthesizedSentencePcm>(capacity = 2)
            val producer = launch {
                try {
                    for (idx in startIndex until chunks.size) {
                        if (!isActive) break
                        val synthesized = ttsEngine.synthesizeChunk(chunks[idx], voice, speed)
                        lookahead.send(synthesized)
                    }
                } catch (_: CancellationException) {
                    // Normal cancellation on pause/seek/stop
                } catch (mr: ModelRequiredException) {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isSynthesizing = false,
                            isModelMissing = true,
                            errorMessage = mr.message
                        )
                    }
                } catch (t: Throwable) {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isSynthesizing = false,
                            errorMessage = t.message ?: t.javaClass.simpleName
                        )
                    }
                } finally {
                    lookahead.close()
                }
            }

            try {
                for (item in lookahead) {
                    if (!isActive) break
                    _state.update {
                        it.copy(
                            activeSentenceIndex = item.chunk.sentenceIndex,
                            isSynthesizing = false,
                            isPlaying = true
                        )
                    }
                    if (item.pcm16.isNotEmpty()) {
                        writePcmBlocking(item.pcm16, item.sampleRateHz)
                    }
                }
                if (isActive && _state.value.isPlaying) {
                    val completedIdx = snapshot.chapterOrPageIndex
                    val cb = onChapterFinished
                    _state.update { it.copy(isPlaying = false, isSynthesizing = false) }
                    cb?.invoke(completedIdx)
                }
            } catch (_: CancellationException) {
                // Normal pause/seek/stop
            } finally {
                producer.cancel()
                lookahead.close()
                releaseTrackSuspended()
            }
        }
    }

    private suspend fun writePcmBlocking(pcm: ShortArray, sampleRateHz: Int) {
        val track = ensureAudioTrack(sampleRateHz)
        var offset = 0
        val step = 2048
        while (offset < pcm.size) {
            val remaining = pcm.size - offset
            val toWrite = minOf(step, remaining)
            val written = track.write(pcm, offset, toWrite, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) break
            offset += written
        }
    }

    private suspend fun ensureAudioTrack(sampleRateHz: Int): AudioTrack = trackMutex.withLock {
        val existing = activeTrack
        if (existing != null && currentSampleRate == sampleRateHz && existing.state == AudioTrack.STATE_INITIALIZED) {
            if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { existing.play() }
            }
            return@withLock existing
        }
        releaseTrackLocked()
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRateHz)
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        built.play()
        activeTrack = built
        currentSampleRate = sampleRateHz
        built
    }

    private fun releaseTrackAsync() {
        scope.launch { releaseTrackSuspended() }
    }

    private suspend fun releaseTrackSuspended() = trackMutex.withLock {
        releaseTrackLocked()
    }

    private fun releaseTrackLocked() {
        val t = activeTrack
        activeTrack = null
        currentSampleRate = 0
        if (t != null) {
            runCatching {
                t.pause()
                t.flush()
            }
            runCatching { t.release() }
        }
    }
}
