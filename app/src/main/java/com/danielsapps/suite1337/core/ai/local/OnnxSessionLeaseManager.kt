package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.ComponentCallbacks2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Abstracted runtime backend allowing pure-JVM unit tests to exercise lease counting,
 * lazy initialization, queue-drain eviction, 45s idle TTL, and `onTrimMemory` without
 * requiring Android `libonnxruntime.so`.
 */
interface OnnxRuntimeBackend {
    val isEnvironmentInitialized: Boolean
    fun obtainEnvironment(): Any
    fun createSession(modelFile: File, tryHardwareEp: Boolean): Pair<AutoCloseable, String>
}

object AndroidOnnxRuntimeBackend : OnnxRuntimeBackend {
    @Volatile
    private var envInitialized = false

    override val isEnvironmentInitialized: Boolean
        get() = envInitialized

    override fun obtainEnvironment(): OrtEnvironment {
        val env = OrtEnvironment.getEnvironment()
        runCatching { env.setTelemetry(false) }
        envInitialized = true
        return env
    }

    override fun createSession(modelFile: File, tryHardwareEp: Boolean): Pair<AutoCloseable, String> {
        val env = obtainEnvironment()
        val modelPath = modelFile.absolutePath
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val availableProviders: Set<OrtProvider> = runCatching {
            OrtEnvironment.getAvailableProviders()
        }.getOrDefault(emptySet())

        if (tryHardwareEp) {
            if (OrtProvider.QNN in availableProviders) {
                val qnnSession = runCatching {
                    OrtSession.SessionOptions().use { opts ->
                        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        opts.setIntraOpNumThreads(threads)
                        opts.setMemoryPatternOptimization(true)
                        opts.addQnn(mapOf("backend_path" to "libQnnHtp.so"))
                        env.createSession(modelPath, opts)
                    }
                }.getOrNull()
                if (qnnSession != null) return qnnSession to "QNN NPU"
            }

            if (OrtProvider.NNAPI in availableProviders || availableProviders.isEmpty()) {
                val nnapiSession = runCatching {
                    OrtSession.SessionOptions().use { opts ->
                        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        opts.setIntraOpNumThreads(threads)
                        opts.setMemoryPatternOptimization(true)
                        opts.addNnapi()
                        env.createSession(modelPath, opts)
                    }
                }.getOrNull()
                if (nnapiSession != null) return nnapiSession to "NNAPI"
            }

            if (OrtProvider.WEBGPU in availableProviders) {
                val gpuSession = runCatching {
                    OrtSession.SessionOptions().use { opts ->
                        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        opts.setIntraOpNumThreads(threads)
                        opts.addWebGPU(emptyMap())
                        env.createSession(modelPath, opts)
                    }
                }.getOrNull()
                if (gpuSession != null) return gpuSession to "WebGPU"
            }
        }

        val xnnSession = runCatching {
            OrtSession.SessionOptions().use { opts ->
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                opts.setIntraOpNumThreads(threads)
                opts.setMemoryPatternOptimization(true)
                runCatching { opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }
                env.createSession(modelPath, opts)
            }
        }.getOrNull()
        if (xnnSession != null) return xnnSession to "XNNPACK"

        val cpuSession = OrtSession.SessionOptions().use { opts ->
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            opts.setIntraOpNumThreads(threads)
            env.createSession(modelPath, opts)
        }
        return cpuSession to "CPU"
    }
}

data class MobileClipVocabularyData(
    val labels: List<String>,
    val embeddingDim: Int,
    val embeddingTable: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MobileClipVocabularyData) return false
        return labels == other.labels &&
            embeddingDim == other.embeddingDim &&
            embeddingTable.contentEquals(other.embeddingTable)
    }

    override fun hashCode(): Int {
        var result = labels.hashCode()
        result = 31 * result + embeddingDim
        result = 31 * result + embeddingTable.contentHashCode()
        return result
    }
}

/**
 * Reference-counted ONNX Runtime session & tagger-vocabulary lease manager.
 *
 * Guarantees:
 * - Zero `OrtEnvironment.getEnvironment()` or `.onnx` loading during app startup.
 * - Strict file-path loading (`env.createSession(file.absolutePath, opts)`), never `ByteArray`.
 * - Up to 3 warm session slots (`primary`, `secondary`, `tertiary`) kept alive *only* while an
 *   active screen lease or queue lease is held.
 * - Deterministic `.close()` of all `OrtSession` handles, tagger vocabularies, and registered
 *   transient AI buffers (e.g. MobileSAM embedding) immediately when a background queue drains
 *   with no active screen lease, after a 45-second idle TTL when leaving an AI screen, or upon
 *   `ComponentCallbacks2.onTrimMemory` (`TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_BACKGROUND`).
 */
class OnnxSessionLeaseManager(
    private val runtimeBackend: OnnxRuntimeBackend = AndroidOnnxRuntimeBackend,
    private val timerScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val defaultIdleTtlMs: Long = DEFAULT_IDLE_TTL_MS
) {
    private data class CachedEntry(
        val filePath: String,
        val lastModified: Long,
        val tryHardwareEp: Boolean,
        val providerLabel: String,
        val session: AutoCloseable
    )

    inner class OnnxLease internal constructor(
        val owner: String,
        private val isScreenLease: Boolean,
        private val idleTtlMs: Long
    ) : Closeable {
        val leaseId: String = UUID.randomUUID().toString()
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            releaseLease(leaseId = leaseId, isScreenLease = isScreenLease, idleTtlMs = idleTtlMs)
        }
    }

    private val inferenceMutex = Mutex()
    private val sessionMutex = Mutex()
    private val stateLock = Any()

    private class HeldInferenceGate(val manager: OnnxSessionLeaseManager) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<HeldInferenceGate>
    }

    private class HeldSessionLock(val manager: OnnxSessionLeaseManager) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<HeldSessionLock>
    }

    private val _activeConcurrentInferenceCount = AtomicInteger(0)
    private val _maxConcurrentInferencesObserved = AtomicInteger(0)
    private val completedInferenceConsumers = CopyOnWriteArrayList<String>()

    val activeConcurrentInferenceCount: Int
        get() = _activeConcurrentInferenceCount.get()

    val maxConcurrentInferencesObserved: Int
        get() = _maxConcurrentInferencesObserved.get()

    fun completedInferenceConsumersSnapshot(): List<String> = completedInferenceConsumers.toList()

    fun resetInferenceTelemetryForTest() {
        _activeConcurrentInferenceCount.set(0)
        _maxConcurrentInferencesObserved.set(0)
        completedInferenceConsumers.clear()
    }

    private val sessions = LinkedHashMap<String, CachedEntry>()
    private val hardwareEpBlacklist = ConcurrentHashMap<String, Long>()
    private val activeScreenLeaseIds = LinkedHashSet<String>()
    private var activeQueueLeaseCount = 0
    private var activeInferenceCount = 0
    private var pendingTrimEviction = false
    private var idleEvictionJob: Job? = null

    private val mobileClipVocabCache = ConcurrentHashMap<String, MobileClipVocabularyData>()
    private val wdVitLabelsCache = ConcurrentHashMap<String, List<String>>()
    private val paddleCharsetCache = ConcurrentHashMap<String, List<String>>()
    private val evictionListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var totalEvictionCount: Int = 0
        private set

    @Volatile
    var lastEvictionReason: String? = null
        private set

    val isEnvironmentInitialized: Boolean
        get() = runtimeBackend.isEnvironmentInitialized

    val warmSessionCount: Int
        get() = synchronized(stateLock) { sessions.size }

    val activeLeaseCount: Int
        get() = synchronized(stateLock) { activeScreenLeaseIds.size + activeQueueLeaseCount }

    val cachedVocabularyCount: Int
        get() = mobileClipVocabCache.size + wdVitLabelsCache.size + paddleCharsetCache.size

    fun registerEvictionListener(listener: () -> Unit) {
        evictionListeners.addIfAbsent(listener)
    }

    fun acquireScreenLease(
        owner: String,
        idleTtlMs: Long = defaultIdleTtlMs
    ): OnnxLease {
        val lease = OnnxLease(owner = owner, isScreenLease = true, idleTtlMs = idleTtlMs)
        synchronized(stateLock) {
            idleEvictionJob?.cancel()
            idleEvictionJob = null
            pendingTrimEviction = false
            activeScreenLeaseIds.add(lease.leaseId)
        }
        return lease
    }

    suspend fun <T> withQueueLease(
        owner: String,
        evictOnDrain: Boolean = true,
        block: suspend (OnnxLease) -> T
    ): T {
        val lease = OnnxLease(owner = owner, isScreenLease = false, idleTtlMs = 0L)
        synchronized(stateLock) {
            idleEvictionJob?.cancel()
            idleEvictionJob = null
            pendingTrimEviction = false
            activeQueueLeaseCount++
        }
        return try {
            block(lease)
        } finally {
            var shouldEvictImmediately = false
            var scheduleDelayMs: Long? = null
            synchronized(stateLock) {
                activeQueueLeaseCount = (activeQueueLeaseCount - 1).coerceAtLeast(0)
                if (activeQueueLeaseCount == 0 &&
                    activeScreenLeaseIds.isEmpty() &&
                    activeInferenceCount == 0
                ) {
                    if (evictOnDrain || pendingTrimEviction) {
                        shouldEvictImmediately = true
                        pendingTrimEviction = false
                    } else if (defaultIdleTtlMs > 0L) {
                        scheduleDelayMs = defaultIdleTtlMs
                    }
                }
            }
            if (shouldEvictImmediately) {
                withContext(NonCancellable) {
                    evictAllNow(reason = "queue_drained")
                }
            } else if (scheduleDelayMs != null) {
                scheduleIdleEviction(scheduleDelayMs)
            }
        }
    }

    private fun releaseLease(leaseId: String, isScreenLease: Boolean, idleTtlMs: Long) {
        var shouldEvictNow = false
        var scheduleDelayMs: Long? = null
        synchronized(stateLock) {
            if (isScreenLease) {
                activeScreenLeaseIds.remove(leaseId)
            }
            if (activeScreenLeaseIds.isEmpty() && activeQueueLeaseCount == 0) {
                if (pendingTrimEviction && activeInferenceCount == 0) {
                    shouldEvictNow = true
                    pendingTrimEviction = false
                } else if (idleTtlMs <= 0L && activeInferenceCount == 0) {
                    shouldEvictNow = true
                } else if (idleTtlMs > 0L) {
                    scheduleDelayMs = idleTtlMs
                }
            }
        }
        if (shouldEvictNow) {
            timerScope.launch { evictAllNow(reason = "lease_closed") }
        } else if (scheduleDelayMs != null) {
            scheduleIdleEviction(scheduleDelayMs)
        }
    }

    private fun scheduleIdleEviction(delayMs: Long) {
        synchronized(stateLock) {
            idleEvictionJob?.cancel()
            idleEvictionJob = timerScope.launch {
                delay(delayMs)
                val idleAndEmpty = synchronized(stateLock) {
                    activeScreenLeaseIds.isEmpty() &&
                        activeQueueLeaseCount == 0 &&
                        activeInferenceCount == 0
                }
                if (idleAndEmpty) {
                    evictAllNow(reason = "idle_ttl")
                }
            }
        }
    }

    /**
     * Handles OS memory trim callbacks cleanly using non-deprecated Android thresholds
     * (`TRIM_MEMORY_UI_HIDDEN = 20`, `TRIM_MEMORY_BACKGROUND = 40`, etc.).
     *
     * Active background queue leases remain warm across `TRIM_MEMORY_UI_HIDDEN` so batch jobs
     * (like whole-library auto-tagging) do not churn session reloads when the user leaves the UI,
     * while `TRIM_MEMORY_BACKGROUND` (and UI-hidden with no active queue lease) evicts promptly.
     */
    fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        var evictNow = false
        synchronized(stateLock) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && activeQueueLeaseCount > 0) {
                return
            }
            idleEvictionJob?.cancel()
            idleEvictionJob = null
            if (activeInferenceCount == 0) {
                evictNow = true
            } else {
                pendingTrimEviction = true
            }
        }
        if (evictNow) {
            timerScope.launch { evictAllNow(reason = "trim_memory_$level") }
        }
    }

    /**
     * Arbitrates concurrent local ONNX consumers (Read-Along speech alignment, `PP-OCR`,
     * Neural TTS, etc.) strictly sequentially through a fair coroutine `Mutex` so simultaneous
     * peak native tensor allocations never collide. Nested calls in the same coroutine hierarchy
     * re-enter cleanly without self-deadlock.
     */
    suspend fun <T> withSequentialInference(
        consumer: String,
        block: suspend () -> T
    ): T {
        val held = coroutineContext[HeldInferenceGate]
        if (held != null && held.manager === this) {
            return block()
        }
        return inferenceMutex.withLock {
            val activeNow = _activeConcurrentInferenceCount.incrementAndGet()
            _maxConcurrentInferencesObserved.accumulateAndGet(activeNow) { prev, next ->
                if (next > prev) next else prev
            }
            try {
                withContext(HeldInferenceGate(this)) {
                    block()
                }
            } finally {
                _activeConcurrentInferenceCount.decrementAndGet()
                completedInferenceConsumers.add(consumer)
                while (completedInferenceConsumers.size > 256) {
                    runCatching { completedInferenceConsumers.removeAt(0) }
                }
            }
        }
    }

    suspend fun <T> withHandleSession(
        modelFile: File,
        slot: String = SLOT_PRIMARY,
        tryHardwareEp: Boolean = true,
        block: suspend (Any, AutoCloseable, String) -> T
    ): T = withContext(Dispatchers.Default) {
        withSequentialInference(consumer = "session:$slot:${modelFile.name}") {
            synchronized(stateLock) {
                idleEvictionJob?.cancel()
                idleEvictionJob = null
                activeInferenceCount++
            }
            try {
                val heldSession = coroutineContext[HeldSessionLock]
                val runner: suspend () -> T = {
                    val env = runtimeBackend.obtainEnvironment()
                    val entry = getOrCreateLocked(modelFile, slot, tryHardwareEp)
                    try {
                        block(env, entry.session, entry.providerLabel)
                    } catch (ortEx: OrtException) {
                        val isCpuProvider = entry.providerLabel.equals("CPU", ignoreCase = true) ||
                            entry.providerLabel.equals("XNNPACK", ignoreCase = true)
                        if (entry.tryHardwareEp && !isCpuProvider) {
                            hardwareEpBlacklist[modelFile.absolutePath] = modelFile.lastModified()
                            runCatching { entry.session.close() }
                            synchronized(stateLock) { sessions.remove(slot) }
                            val cpuEntry = getOrCreateLocked(modelFile, slot, useHardwareEp = false)
                            block(env, cpuEntry.session, cpuEntry.providerLabel)
                        } else {
                            throw ortEx
                        }
                    }
                }
                if (heldSession != null && heldSession.manager === this@OnnxSessionLeaseManager) {
                    runner()
                } else {
                    sessionMutex.withLock {
                        withContext(HeldSessionLock(this@OnnxSessionLeaseManager)) {
                            runner()
                        }
                    }
                }
            } finally {
                var evictAfterInference = false
                var scheduleDelayMs: Long? = null
                synchronized(stateLock) {
                    activeInferenceCount = (activeInferenceCount - 1).coerceAtLeast(0)
                    if (activeInferenceCount == 0) {
                        if (pendingTrimEviction) {
                            pendingTrimEviction = false
                            evictAfterInference = true
                        } else if (activeScreenLeaseIds.isEmpty() &&
                            activeQueueLeaseCount == 0 &&
                            defaultIdleTtlMs > 0L
                        ) {
                            scheduleDelayMs = defaultIdleTtlMs
                        }
                    }
                }
                if (evictAfterInference) {
                    withContext(NonCancellable) {
                        evictAllNow(reason = "trim_after_inference")
                    }
                } else if (scheduleDelayMs != null) {
                    scheduleIdleEviction(scheduleDelayMs)
                }
            }
        }
    }

    suspend fun <T> withDualHandleSessions(
        primaryModelFile: File,
        secondaryModelFile: File,
        primarySlot: String = SLOT_PRIMARY,
        secondarySlot: String = SLOT_SECONDARY,
        tryHardwareEp: Boolean = true,
        block: suspend (Any, AutoCloseable, String, AutoCloseable, String) -> T
    ): T = withSequentialInference(
        consumer = "dual:${primaryModelFile.name}+${secondaryModelFile.name}"
    ) {
        withHandleSession(primaryModelFile, slot = primarySlot, tryHardwareEp = tryHardwareEp) { env, s1, p1 ->
            withHandleSession(secondaryModelFile, slot = secondarySlot, tryHardwareEp = tryHardwareEp) { _, s2, p2 ->
                block(env, s1, p1, s2, p2)
            }
        }
    }

    suspend fun <T> withSession(
        modelFile: File,
        slot: String = SLOT_PRIMARY,
        useNnapi: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession) -> T
    ): T = withHandleSession(modelFile, slot, useNnapi) { env, session, _ ->
        block(env as OrtEnvironment, session as OrtSession)
    }

    suspend fun <T> withResilientSession(
        modelFile: File,
        slot: String = SLOT_PRIMARY,
        preferHardwareEp: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession, String) -> T
    ): T = withHandleSession(modelFile, slot, preferHardwareEp) { env, session, providerLabel ->
        block(env as OrtEnvironment, session as OrtSession, providerLabel)
    }

    suspend fun <T> withDualResilientSessions(
        primaryModelFile: File,
        secondaryModelFile: File,
        primarySlot: String = SLOT_PRIMARY,
        secondarySlot: String = SLOT_SECONDARY,
        preferHardwareEp: Boolean = true,
        block: suspend (OrtEnvironment, OrtSession, String, OrtSession, String) -> T
    ): T = withDualHandleSessions(
        primaryModelFile = primaryModelFile,
        secondaryModelFile = secondaryModelFile,
        primarySlot = primarySlot,
        secondarySlot = secondarySlot,
        tryHardwareEp = preferHardwareEp
    ) { env, s1, p1, s2, p2 ->
        block(env as OrtEnvironment, s1 as OrtSession, p1, s2 as OrtSession, p2)
    }

    suspend fun releaseSlot(slot: String) {
        sessionMutex.withLock {
            val removed = synchronized(stateLock) { sessions.remove(slot) }
            removed?.let { runCatching { it.session.close() } }
        }
    }

    suspend fun evictAllNow(reason: String = "manual") {
        sessionMutex.withLock {
            val toClose = synchronized(stateLock) {
                idleEvictionJob?.cancel()
                idleEvictionJob = null
                val list = sessions.values.toList()
                sessions.clear()
                list
            }
            toClose.forEach { entry ->
                runCatching { entry.session.close() }
            }
            mobileClipVocabCache.clear()
            wdVitLabelsCache.clear()
            paddleCharsetCache.clear()
            evictionListeners.forEach { listener -> runCatching { listener() } }
            totalEvictionCount++
            lastEvictionReason = reason
        }
    }

    fun getOrLoadMobileClipVocabulary(
        modelKey: String,
        labelsFile: File?,
        embeddingsFile: File?,
        embeddingDim: Int
    ): MobileClipVocabularyData {
        val cacheKey = "$modelKey:$embeddingDim:${embeddingsFile?.lastModified() ?: 0L}"
        mobileClipVocabCache[cacheKey]?.let { return it }

        val labels = labelsFile?.takeIf { it.exists() }
            ?.readLines(Charsets.UTF_8)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        val tableFloats = if (embeddingsFile != null && embeddingsFile.exists() && labels.isNotEmpty() && embeddingDim > 0) {
            EmbeddingTableReader.read(embeddingsFile, labels.size, embeddingDim)
        } else {
            FloatArray(0)
        }

        val loaded = MobileClipVocabularyData(
            labels = labels,
            embeddingDim = embeddingDim,
            embeddingTable = tableFloats
        )
        if (mobileClipVocabCache.size >= 4) {
            mobileClipVocabCache.clear()
        }
        mobileClipVocabCache[cacheKey] = loaded
        return loaded
    }

    fun getOrLoadWdVitLabels(modelKey: String, labelsFile: File?): List<String> {
        val cacheKey = "$modelKey:${labelsFile?.lastModified() ?: 0L}"
        wdVitLabelsCache[cacheKey]?.let { return it }
        val parsed = if (labelsFile != null && labelsFile.exists()) {
            labelsFile.readLines(Charsets.UTF_8)
                .drop(1)
                .mapNotNull { line ->
                    val parts = line.split(',')
                    if (parts.size >= 2) parts[1].trim().removeSurrounding("\"") else null
                }
        } else {
            emptyList()
        }
        if (wdVitLabelsCache.size >= 4) {
            wdVitLabelsCache.clear()
        }
        wdVitLabelsCache[cacheKey] = parsed
        return parsed
    }

    fun getOrLoadPaddleCharset(modelKey: String, charsetFile: File?, fallback: List<String>): List<String> {
        val cacheKey = "$modelKey:${charsetFile?.lastModified() ?: 0L}"
        paddleCharsetCache[cacheKey]?.let { return it }
        val parsed = if (charsetFile != null && charsetFile.exists()) {
            val lines = charsetFile.readLines(Charsets.UTF_8)
            if (lines.isNotEmpty()) lines + " " else fallback
        } else {
            fallback
        }
        if (paddleCharsetCache.size >= 4) {
            paddleCharsetCache.clear()
        }
        paddleCharsetCache[cacheKey] = parsed
        return parsed
    }

    suspend fun probeModelWithMicroInference(modelFile: File): ModelTensorProbe = withContext(Dispatchers.IO) {
        val env = runtimeBackend.obtainEnvironment() as OrtEnvironment
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setIntraOpNumThreads(2)
        }
        options.use { opts ->
            env.createSession(modelFile.absolutePath, opts).use { session ->
                val inputs = session.inputNames.toList()
                val outputs = session.outputNames.toList()
                val primaryInputName = inputs.firstOrNull()
                val primaryInputInfo = primaryInputName?.let { session.inputInfo[it]?.info as? TensorInfo }
                val primaryOutputName = outputs.firstOrNull()
                val primaryOutputInfo = primaryOutputName?.let { session.outputInfo[it]?.info as? TensorInfo }

                val inShape = primaryInputInfo?.shape
                val outShapeHint = primaryOutputInfo?.shape
                val inType = primaryInputInfo?.type ?: OnnxJavaType.FLOAT
                val outType = primaryOutputInfo?.type ?: OnnxJavaType.FLOAT

                val isNhwc = inShape != null && inShape.size == 4 &&
                    (inShape[3] in longArrayOf(1L, 3L, 4L)) &&
                    !(inShape[1] in longArrayOf(1L, 3L, 4L))

                val inChannels = if (inShape != null && inShape.size == 4) {
                    val ch = if (isNhwc) inShape[3] else inShape[1]
                    ch.toInt().takeIf { it in 1..4 } ?: 3
                } else 3

                val outChannelsHint = if (outShapeHint != null && outShapeHint.size == 4) {
                    val ch = if (isNhwc) outShapeHint[3] else outShapeHint[1]
                    ch.toInt().takeIf { it in 1..4 } ?: 3
                } else 3

                val dtypeLabel = when (inType) {
                    OnnxJavaType.FLOAT16 -> "FP16"
                    OnnxJavaType.UINT8 -> "UINT8"
                    else -> "FP32"
                }

                var detectedScale = 1
                var resolvedOutShape = outShapeHint
                var resolvedOutChannels = outChannelsHint

                if (primaryInputName != null && primaryInputInfo != null) {
                    val probeResult = runCatching {
                        val (probeH, probeW) = if (inShape != null && inShape.size == 4) {
                            val hRaw = if (isNhwc) inShape[1] else inShape[2]
                            val wRaw = if (isNhwc) inShape[2] else inShape[3]
                            val h = if (hRaw in 8L..1024L) hRaw.toInt() else 16
                            val w = if (wRaw in 8L..1024L) wRaw.toInt() else 16
                            h to w
                        } else {
                            16 to 16
                        }

                        val tensors = mutableListOf<OnnxTensor>()
                        val feeds = LinkedHashMap<String, OnnxTensor>()
                        try {
                            for (inName in inputs) {
                                val tInfo = session.inputInfo[inName]?.info as? TensorInfo ?: continue
                                val tShape = tInfo.shape
                                val tensor = if (inName == primaryInputName && tShape.size == 4) {
                                    val shape = if (isNhwc) {
                                        longArrayOf(1L, probeH.toLong(), probeW.toLong(), inChannels.toLong())
                                    } else {
                                        longArrayOf(1L, inChannels.toLong(), probeH.toLong(), probeW.toLong())
                                    }
                                    val elemCount = probeH * probeW * inChannels
                                    when (tInfo.type) {
                                        OnnxJavaType.FLOAT16 -> {
                                            val buf = ByteBuffer.allocateDirect(elemCount * 2)
                                                .order(ByteOrder.LITTLE_ENDIAN)
                                                .asShortBuffer()
                                            OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.FLOAT16)
                                        }
                                        OnnxJavaType.UINT8 -> {
                                            val buf = ByteBuffer.allocateDirect(elemCount)
                                            OnnxTensor.createTensor(env, buf, shape, OnnxJavaType.UINT8)
                                        }
                                        else -> {
                                            OnnxTensor.createTensor(
                                                env,
                                                FloatBuffer.allocate(elemCount),
                                                shape
                                            )
                                        }
                                    }
                                } else {
                                    createDefaultProbeScalarTensor(env, tInfo) ?: continue
                                }
                                tensors += tensor
                                feeds[inName] = tensor
                            }
                            if (feeds.isNotEmpty()) {
                                session.run(feeds).use { res ->
                                    val outTensor = res[0] as? OnnxTensor
                                    val oShape = outTensor?.info?.shape
                                    if (oShape != null) {
                                        resolvedOutShape = oShape
                                        if (oShape.size == 4) {
                                            val oNhwc = (oShape[3] in longArrayOf(1L, 3L, 4L)) &&
                                                !(oShape[1] in longArrayOf(1L, 3L, 4L))
                                            val oh = (if (oNhwc) oShape[1] else oShape[2]).toInt()
                                            val ow = (if (oNhwc) oShape[2] else oShape[3]).toInt()
                                            val oc = (if (oNhwc) oShape[3] else oShape[1]).toInt()
                                            if (oc in 1..4) resolvedOutChannels = oc
                                            if (ow > 0 && oh > 0 && probeW > 0 && probeH > 0) {
                                                val sx = ow / probeW
                                                val sy = oh / probeH
                                                if (sx >= 1 && sx == sy && ow % probeW == 0 && oh % probeH == 0) {
                                                    detectedScale = sx.coerceIn(1, 8)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            tensors.forEach { runCatching { it.close() } }
                        }
                    }
                    probeResult.exceptionOrNull()
                }

                if (detectedScale == 1 && inShape != null && outShapeHint != null &&
                    inShape.size == 4 && outShapeHint.size == 4
                ) {
                    val ih = (if (isNhwc) inShape[1] else inShape[2]).toInt()
                    val iw = (if (isNhwc) inShape[2] else inShape[3]).toInt()
                    val oh = (if (isNhwc) outShapeHint[1] else outShapeHint[2]).toInt()
                    val ow = (if (isNhwc) outShapeHint[2] else outShapeHint[3]).toInt()
                    if (ih > 0 && iw > 0 && oh >= ih && ow >= iw && oh % ih == 0) {
                        detectedScale = (oh / ih).coerceIn(1, 8)
                    }
                }

                ModelTensorProbe(
                    inputNames = inputs,
                    outputNames = outputs,
                    primaryInputShape = inShape,
                    primaryOutputShape = resolvedOutShape,
                    inputJavaType = inType,
                    outputJavaType = outType,
                    inputChannels = inChannels,
                    outputChannels = resolvedOutChannels,
                    isNhwc = isNhwc,
                    detectedScaleFactor = detectedScale,
                    dtypeLabel = dtypeLabel
                )
            }
        }
    }

    private fun createDefaultProbeScalarTensor(env: OrtEnvironment, info: TensorInfo): OnnxTensor? {
        val cleanShape = info.shape.map { if (it <= 0L) 1L else it }.toLongArray()
        val count = cleanShape.fold(1L) { acc, d -> acc * d }.toInt().coerceIn(1, 4096)
        return when (info.type) {
            OnnxJavaType.DOUBLE -> OnnxTensor.createTensor(
                env,
                java.nio.DoubleBuffer.wrap(DoubleArray(count) { 0.5 }),
                cleanShape
            )
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(FloatArray(count) { 0.5f }),
                cleanShape
            )
            OnnxJavaType.INT64 -> OnnxTensor.createTensor(
                env,
                java.nio.LongBuffer.wrap(LongArray(count)),
                cleanShape
            )
            OnnxJavaType.INT32 -> OnnxTensor.createTensor(
                env,
                java.nio.IntBuffer.wrap(IntArray(count)),
                cleanShape
            )
            else -> null
        }
    }

    private fun getOrCreateLocked(
        modelFile: File,
        slot: String,
        useHardwareEp: Boolean
    ): CachedEntry {
        require(modelFile.exists() && modelFile.length() > 0L) {
            "ONNX model file is missing or empty: ${modelFile.name}"
        }
        val keyPath = modelFile.absolutePath
        val lastMod = modelFile.lastModified()
        val effectiveUseHardwareEp = useHardwareEp && hardwareEpBlacklist[keyPath] != lastMod
        val existing = synchronized(stateLock) { sessions[slot] }
        if (existing != null &&
            existing.filePath == keyPath &&
            existing.lastModified == lastMod &&
            existing.tryHardwareEp == effectiveUseHardwareEp
        ) {
            return existing
        }
        existing?.let { runCatching { it.session.close() } }
        synchronized(stateLock) {
            sessions.remove(slot)
            while (sessions.size >= MAX_RESIDENT_SLOTS) {
                val oldestKey = sessions.keys.firstOrNull() ?: break
                sessions.remove(oldestKey)?.let { runCatching { it.session.close() } }
            }
        }

        val (session, providerLabel) = runtimeBackend.createSession(modelFile, effectiveUseHardwareEp)
        val created = CachedEntry(
            filePath = keyPath,
            lastModified = lastMod,
            tryHardwareEp = effectiveUseHardwareEp,
            providerLabel = providerLabel,
            session = session
        )
        synchronized(stateLock) {
            sessions[slot] = created
        }
        return created
    }

    companion object {
        const val SLOT_PRIMARY = "primary"
        const val SLOT_SECONDARY = "secondary"
        const val SLOT_TERTIARY = "tertiary"
        const val MAX_RESIDENT_SLOTS = 3
        const val DEFAULT_IDLE_TTL_MS = 45_000L
    }
}
