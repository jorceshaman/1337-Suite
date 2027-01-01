package com.danielsapps.suite1337.core.explorer.privileged

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

data class RootShellResult(
    val exitCode: Int,
    val stdoutLines: List<String>,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
    val stdoutText: String get() = stdoutLines.joinToString("\n")
}

interface RootShellBridge {
    suspend fun isRootAvailable(): Boolean
    suspend fun execute(command: String): RootShellResult
    suspend fun openReadStream(path: String): InputStream
    suspend fun openWriteStream(path: String, append: Boolean): OutputStream
    suspend fun readBytesAt(path: String, offset: Long, length: Int): ByteArray
    fun close()
}

/**
 * Isolated persistent `su` daemon + dedicated binary stream process bridge.
 *
 * Strictly passive on construction: `su` is never spawned until [isRootAvailable],
 * [execute], or a stream operation is explicitly called after the user opts in.
 */
class SuShellDaemon : RootShellBridge {

    private val commandMutex = Mutex()
    private val processLock = Any()

    private var controlProcess: Process? = null
    private var controlStdin: OutputStream? = null
    private var controlStdout: java.io.BufferedReader? = null
    private val stderrBuffer = StringBuilder()
    private var stderrThread: Thread? = null
    private var mountMasterSupported: Boolean = true
    private val activeOps = AtomicInteger(0)
    @Volatile
    private var lastUsedAtMs: Long = 0L

    override suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val res = execute("id -u")
            res.isSuccess && res.stdoutLines.any { it.trim() == "0" }
        }.getOrDefault(false)
    }

    override suspend fun execute(command: String): RootShellResult = withContext(Dispatchers.IO) {
        activeOps.incrementAndGet()
        lastUsedAtMs = System.currentTimeMillis()
        try {
            commandMutex.withLock {
                runCommandLocked(command)
            }
        } finally {
            lastUsedAtMs = System.currentTimeMillis()
            activeOps.decrementAndGet().coerceAtLeast(0)
        }
    }

    private fun runCommandLocked(command: String): RootShellResult {
        ensureControlShellLocked()
        val stdin = controlStdin ?: throw IOException("Root shell input stream unavailable.")
        val stdout = controlStdout ?: throw IOException("Root shell output stream unavailable.")

        synchronized(stderrBuffer) {
            stderrBuffer.setLength(0)
        }

        val marker = "__SUITE1337_END_${UUID.randomUUID().toString().replace("-", "")}"
        val framed = buildString {
            append(command)
            append('\n')
            append("printf '\\n")
            append(marker)
            append(":%d\\n' \"$?\"\n")
        }

        try {
            stdin.write(framed.toByteArray(StandardCharsets.UTF_8))
            stdin.flush()
        } catch (t: Throwable) {
            closeControlShellLocked()
            throw IOException("Failed writing to root shell: ${t.message}", t)
        }

        val lines = mutableListOf<String>()
        var exitCode = -1
        while (true) {
            val line = stdout.readLine()
                ?: run {
                    closeControlShellLocked()
                    throw IOException("Root shell terminated unexpectedly.")
                }
            if (line.startsWith("$marker:")) {
                exitCode = line.substringAfter(':').trim().toIntOrNull() ?: 1
                break
            }
            lines += line
        }
        // Trim any trailing empty line introduced before the marker printf newline
        if (lines.isNotEmpty() && lines.last().isEmpty()) {
            lines.removeAt(lines.lastIndex)
        }
        val errText = synchronized(stderrBuffer) { stderrBuffer.toString().trim() }
        return RootShellResult(exitCode = exitCode, stdoutLines = lines, stderr = errText)
    }

    override suspend fun openReadStream(path: String): InputStream = withContext(Dispatchers.IO) {
        activeOps.incrementAndGet()
        lastUsedAtMs = System.currentTimeMillis()
        val quoted = PosixShellEscape.quote(path)
        val proc = try {
            spawnSuProcess()
        } catch (t: Throwable) {
            activeOps.decrementAndGet().coerceAtLeast(0)
            throw t
        }
        try {
            proc.outputStream.use { stdin ->
                stdin.write("exec cat -- $quoted\n".toByteArray(StandardCharsets.UTF_8))
                stdin.flush()
            }
        } catch (t: Throwable) {
            runCatching { proc.destroyForcibly() }
            activeOps.decrementAndGet().coerceAtLeast(0)
            throw IOException("Failed to open root read stream for $path: ${t.message}", t)
        }

        // Drain stderr asynchronously so cat never blocks on pipe buffers
        val errOut = ByteArrayOutputStream()
        val errReader = thread(name = "RootReadStderr", isDaemon = true) {
            runCatching {
                proc.errorStream.use { it.copyTo(errOut) }
            }
        }

        val rawStream = proc.inputStream
        object : FilterInputStream(rawStream) {
            @Volatile
            private var closed = false

            override fun close() {
                if (closed) return
                closed = true
                runCatching { super.close() }
                runCatching { errReader.join(250) }
                runCatching { proc.destroy() }
                if (runCatching { proc.isAlive }.getOrDefault(false)) {
                    runCatching { proc.destroyForcibly() }
                }
                lastUsedAtMs = System.currentTimeMillis()
                activeOps.decrementAndGet().coerceAtLeast(0)
            }
        }
    }

    override suspend fun openWriteStream(path: String, append: Boolean): OutputStream =
        withContext(Dispatchers.IO) {
            activeOps.incrementAndGet()
            lastUsedAtMs = System.currentTimeMillis()
            val quoted = PosixShellEscape.quote(path)
            val op = if (append) ">>" else ">"
            val proc = try {
                spawnSuProcess()
            } catch (t: Throwable) {
                activeOps.decrementAndGet().coerceAtLeast(0)
                throw t
            }
            val stdin = proc.outputStream
            val errOut = ByteArrayOutputStream()
            val errReader = thread(name = "RootWriteStderr", isDaemon = true) {
                runCatching { proc.errorStream.use { it.copyTo(errOut) } }
            }
            val stdoutDrain = thread(name = "RootWriteStdout", isDaemon = true) {
                val drainBuf = ByteArray(4096)
                runCatching {
                    proc.inputStream.use { input ->
                        while (input.read(drainBuf) >= 0) {
                            // Drain residual stdout before streaming `cat` bytes
                        }
                    }
                }
            }

            try {
                // Hand over stdin directly to `cat` so raw binary writes stream without escaping
                val cmd = "cat $op $quoted\n"
                stdin.write(cmd.toByteArray(StandardCharsets.UTF_8))
                stdin.flush()
            } catch (t: Throwable) {
                runCatching { proc.destroyForcibly() }
                activeOps.decrementAndGet().coerceAtLeast(0)
                throw IOException("Failed to open root write stream for $path: ${t.message}", t)
            }

            object : FilterOutputStream(stdin) {
                @Volatile
                private var closed = false

                override fun write(b: Int) = out.write(b)

                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

                override fun close() {
                    if (closed) return
                    closed = true
                    var closeErr: Throwable? = null
                    try {
                        out.flush()
                    } catch (t: Throwable) {
                        closeErr = t
                    } finally {
                        runCatching { out.close() }
                        val finished = runCatching { proc.waitFor(10, TimeUnit.SECONDS) }.getOrDefault(false)
                        runCatching { errReader.join(300) }
                        runCatching { stdoutDrain.join(300) }
                        val code = if (finished) runCatching { proc.exitValue() }.getOrDefault(-1) else -1
                        if (!finished) {
                            runCatching { proc.destroyForcibly() }
                        }
                        lastUsedAtMs = System.currentTimeMillis()
                        activeOps.decrementAndGet().coerceAtLeast(0)
                        if (closeErr != null) throw closeErr
                        if (code != 0) {
                            val errMsg = errOut.toString(StandardCharsets.UTF_8.name()).trim()
                            throw IOException(errMsg.ifBlank { "Root write failed (exit code $code) for $path" })
                        }
                    }
                }
            }
        }

    suspend fun openStreamingCommand(command: String): InputStream = withContext(Dispatchers.IO) {
        activeOps.incrementAndGet()
        lastUsedAtMs = System.currentTimeMillis()
        val proc = try {
            spawnSuProcess()
        } catch (t: Throwable) {
            activeOps.decrementAndGet().coerceAtLeast(0)
            throw t
        }
        try {
            proc.outputStream.use { stdin ->
                stdin.write("$command\n".toByteArray(StandardCharsets.UTF_8))
                stdin.flush()
            }
        } catch (t: Throwable) {
            runCatching { proc.destroyForcibly() }
            activeOps.decrementAndGet().coerceAtLeast(0)
            throw IOException("Failed to open root stream: ${t.message}", t)
        }
        val errReader = thread(name = "RootStreamStderr", isDaemon = true) {
            val drain = ByteArray(4096)
            runCatching { proc.errorStream.use { inp -> while (inp.read(drain) >= 0) Unit } }
        }
        val rawStream = proc.inputStream
        object : FilterInputStream(rawStream) {
            @Volatile
            private var closed = false

            override fun close() {
                if (closed) return
                closed = true
                runCatching { super.close() }
                runCatching { proc.destroy() }
                if (runCatching { proc.isAlive }.getOrDefault(false)) {
                    runCatching { proc.destroyForcibly() }
                }
                runCatching { errReader.join(200) }
                lastUsedAtMs = System.currentTimeMillis()
                activeOps.decrementAndGet().coerceAtLeast(0)
            }
        }
    }

    override suspend fun readBytesAt(path: String, offset: Long, length: Int): ByteArray =
        withContext(Dispatchers.IO) {
            if (offset < 0L || length <= 0) return@withContext ByteArray(0)
            activeOps.incrementAndGet()
            lastUsedAtMs = System.currentTimeMillis()
            val blockSize = 4096L
            val blockIndex = offset / blockSize
            val offsetInBlock = (offset % blockSize).toInt()
            val blocksNeeded = ((offsetInBlock.toLong() + length.toLong() + blockSize - 1L) / blockSize)
                .coerceAtLeast(1L)
            val quoted = PosixShellEscape.quote(path)

            val proc = spawnSuProcess()
            try {
                proc.outputStream.use { stdin ->
                    val cmd = "exec dd if=$quoted bs=4096 skip=$blockIndex count=$blocksNeeded 2>/dev/null\n"
                    stdin.write(cmd.toByteArray(StandardCharsets.UTF_8))
                    stdin.flush()
                }
                val raw = proc.inputStream.use { it.readBytes() }
                proc.waitFor(5, TimeUnit.SECONDS)
                if (raw.size <= offsetInBlock) return@withContext ByteArray(0)
                val end = minOf(raw.size, offsetInBlock + length)
                raw.copyOfRange(offsetInBlock, end)
            } finally {
                if (runCatching { proc.isAlive }.getOrDefault(false)) {
                    runCatching { proc.destroyForcibly() }
                }
                lastUsedAtMs = System.currentTimeMillis()
                activeOps.decrementAndGet().coerceAtLeast(0)
            }
        }

    fun closeIfIdle(
        idleTtlMs: Long = 300_000L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        synchronized(processLock) {
            val proc = controlProcess ?: return false
            if (activeOps.get() > 0) return false
            if (idleTtlMs > 0L && (nowMs - lastUsedAtMs) < idleTtlMs) return false
            if (!runCatching { proc.isAlive }.getOrDefault(false)) {
                closeControlShellLocked()
                return true
            }
            closeControlShellLocked()
            return true
        }
    }

    override fun close() {
        synchronized(processLock) {
            closeControlShellLocked()
        }
    }

    private fun ensureControlShellLocked() {
        synchronized(processLock) {
            val existing = controlProcess
            if (existing != null && runCatching { existing.isAlive }.getOrDefault(false)) {
                return
            }
            closeControlShellLocked()
            val proc = spawnSuProcess()
            controlProcess = proc
            controlStdin = proc.outputStream
            controlStdout = proc.inputStream.bufferedReader(StandardCharsets.UTF_8)
            stderrThread = thread(name = "RootShellStderr", isDaemon = true) {
                runCatching {
                    proc.errorStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            synchronized(stderrBuffer) {
                                if (stderrBuffer.length < 16 * 1024) {
                                    if (stderrBuffer.isNotEmpty()) stderrBuffer.append('\n')
                                    stderrBuffer.append(line)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun closeControlShellLocked() {
        runCatching { controlStdin?.write("exit\n".toByteArray(StandardCharsets.UTF_8)) }
        runCatching { controlStdin?.flush() }
        runCatching { controlStdin?.close() }
        runCatching { controlStdout?.close() }
        runCatching { controlProcess?.destroy() }
        if (runCatching { controlProcess?.isAlive == true }.getOrDefault(false)) {
            runCatching { controlProcess?.destroyForcibly() }
        }
        controlProcess = null
        controlStdin = null
        controlStdout = null
        stderrThread = null
    }

    private fun spawnSuProcess(): Process {
        if (mountMasterSupported) {
            val mmProc = runCatching {
                ProcessBuilder("su", "--mount-master").start()
            }.getOrNull()
            if (mmProc != null) {
                // Verify it did not immediately reject --mount-master
                if (runCatching { mmProc.isAlive }.getOrDefault(false)) {
                    return mmProc
                }
                val code = runCatching { mmProc.exitValue() }.getOrDefault(-1)
                if (code == 0) return mmProc
                mountMasterSupported = false
            } else {
                mountMasterSupported = false
            }
        }
        return runCatching {
            ProcessBuilder("su").start()
        }.getOrElse { err ->
            throw IOException("Unable to start 'su' binary: ${err.message}", err)
        }
    }
}
