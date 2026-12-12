package com.danielsapps.suite1337.testing

import com.danielsapps.suite1337.core.ai.local.OnnxRuntimeBackend
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Closeable stand-in for an `OrtSession`; records whether (and how often) it was closed. */
class FakeOnnxSession(val modelPath: String) : AutoCloseable {
    val closed = AtomicBoolean(false)
    val closeCalls = AtomicInteger(0)

    override fun close() {
        closeCalls.incrementAndGet()
        closed.set(true)
    }
}

/**
 * Thread-safe fake [OnnxRuntimeBackend] so lease-manager tests (including real multi-thread stress
 * tests) run without `libonnxruntime.so`. [createDelayMs] widens race windows on demand.
 */
class FakeOnnxRuntimeBackend(private val createDelayMs: Long = 0L) : OnnxRuntimeBackend {
    val envInitCount = AtomicInteger(0)
    val createdSessions = CopyOnWriteArrayList<FakeOnnxSession>()

    override val isEnvironmentInitialized: Boolean
        get() = envInitCount.get() > 0

    override fun obtainEnvironment(): Any {
        envInitCount.incrementAndGet()
        return "FakeOrtEnvironment"
    }

    override fun createSession(modelFile: File, tryHardwareEp: Boolean): Pair<AutoCloseable, String> {
        if (createDelayMs > 0L) Thread.sleep(createDelayMs)
        val session = FakeOnnxSession(modelFile.absolutePath)
        createdSessions += session
        return session to if (tryHardwareEp) "NNAPI" else "CPU"
    }

    /** Sessions that were created and never closed — must be empty after a full eviction. */
    fun openSessions(): List<FakeOnnxSession> = createdSessions.filterNot { it.closed.get() }
}
