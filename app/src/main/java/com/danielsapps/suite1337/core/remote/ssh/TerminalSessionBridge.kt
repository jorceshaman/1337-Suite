package com.danielsapps.suite1337.core.remote.ssh

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.protocols.SftpAuthAndHostKeySupport
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session

enum class TerminalBackendKind {
    SSH_PROFILE,
    LOCAL_SANDBOX_SH,
    ROOT_SU_SHELL
}

interface InteractiveTerminalSession : Closeable {
    val label: String
    val isAlive: Boolean
    fun writeInput(bytes: ByteArray)
    fun resize(cols: Int, rows: Int)
    override fun close()
}

/**
 * Interactive `SSHJ` PTY shell session (`xterm-256color`) using hybrid PQC KEX,
 * `LanAwareNetworkSocketBinder`, host-key pinning, and deterministic teardown.
 */
class SshInteractiveTerminalSession(
    override val label: String,
    private val config: RemoteServiceConfig,
    private val serverConfigRepository: ServerConfigRepository,
    private val initialCols: Int,
    private val initialRows: Int,
    private val onBytesReceived: (ByteArray, Int) -> Unit,
    private val onClosed: (String?) -> Unit
) : InteractiveTerminalSession {

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var sshClient: SSHClient? = null
    @Volatile
    private var session: Session? = null
    @Volatile
    private var shell: Session.Shell? = null
    @Volatile
    private var outStream: OutputStream? = null
    private var readerJob: Job? = null

    override val isAlive: Boolean
        get() = !closed.get() && (sshClient?.isConnected == true)

    fun startAsync(onConnected: () -> Unit, onError: (Throwable) -> Unit) {
        scope.launch {
            try {
                val rawUrl = config.tier1LocalUrl.ifBlank { config.effectiveTier2Url }
                val spec = SftpAuthAndHostKeySupport.parseSpec(rawUrl, config, defaultPort = 22)
                val client = SftpAuthAndHostKeySupport.connectSshClient(
                    spec = spec,
                    config = config,
                    isLocalTier = config.tier1LocalUrl.isNotBlank(),
                    serverConfigRepository = serverConfigRepository
                )
                if (closed.get()) {
                    runCatching { client.disconnect() }
                    runCatching { client.close() }
                    return@launch
                }
                sshClient = client
                val sess = client.startSession()
                session = sess
                sess.allocatePTY("xterm-256color", initialCols, initialRows, 0, 0, emptyMap())
                val sh = sess.startShell()
                shell = sh
                outStream = sh.outputStream
                onConnected()

                val buf = ByteArray(4096)
                val input = sh.inputStream
                readerJob = launch {
                    var errMsg: String? = null
                    try {
                        while (!closed.get()) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            onBytesReceived(buf.copyOf(n), n)
                        }
                    } catch (t: Throwable) {
                        if (!closed.get()) errMsg = t.message
                    } finally {
                        close()
                        onClosed(errMsg)
                    }
                }
            } catch (t: Throwable) {
                close()
                onError(t)
            }
        }
    }

    override fun writeInput(bytes: ByteArray) {
        if (closed.get()) return
        scope.launch {
            runCatching {
                val os = outStream ?: return@launch
                os.write(bytes)
                os.flush()
            }
        }
    }

    override fun resize(cols: Int, rows: Int) {
        if (closed.get()) return
        scope.launch {
            runCatching {
                shell?.changeWindowDimensions(cols, rows, 0, 0)
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        readerJob?.cancel()
        runCatching { outStream?.close() }
        runCatching { shell?.close() }
        runCatching { session?.close() }
        runCatching { sshClient?.disconnect() }
        runCatching { sshClient?.close() }
        outStream = null
        shell = null
        session = null
        sshClient = null
        scope.cancel()
    }
}

/**
 * Sandboxed `/system/bin/sh` (or explicitly authorized `su`) local interactive shell session.
 */
class LocalProcessTerminalSession(
    override val label: String,
    private val executable: String,
    private val homeDir: File,
    private val onBytesReceived: (ByteArray, Int) -> Unit,
    private val onClosed: (String?) -> Unit
) : InteractiveTerminalSession {

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var process: Process? = null
    @Volatile
    private var stdin: OutputStream? = null

    override val isAlive: Boolean
        get() = !closed.get() && (process?.isAlive == true)

    fun startAsync(onConnected: () -> Unit, onError: (Throwable) -> Unit) {
        scope.launch {
            try {
                val pb = ProcessBuilder(executable)
                    .directory(homeDir.takeIf { it.isDirectory } ?: File("/"))
                    .redirectErrorStream(true)
                pb.environment()["TERM"] = "xterm-256color"
                pb.environment()["HOME"] = homeDir.absolutePath
                val proc = pb.start()
                if (closed.get()) {
                    runCatching { proc.destroyForcibly() }
                    return@launch
                }
                process = proc
                stdin = proc.outputStream
                onConnected()
                val welcome = "Connected to $label ($executable)\r\n".toByteArray(StandardCharsets.UTF_8)
                onBytesReceived(welcome, welcome.size)

                val buf = ByteArray(4096)
                var errMsg: String? = null
                try {
                    proc.inputStream.use { input ->
                        while (!closed.get()) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            onBytesReceived(buf.copyOf(n), n)
                        }
                    }
                } catch (t: Throwable) {
                    if (!closed.get()) errMsg = t.message
                } finally {
                    close()
                    onClosed(errMsg)
                }
            } catch (t: Throwable) {
                close()
                onError(t)
            }
        }
    }

    override fun writeInput(bytes: ByteArray) {
        if (closed.get()) return
        scope.launch {
            runCatching {
                val os = stdin ?: return@launch
                os.write(bytes)
                os.flush()
            }
        }
    }

    override fun resize(cols: Int, rows: Int) {
        // Pipe-backed local sh does not expose a native TIOCSWINSZ ioctl without a JNI PTY.
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { stdin?.close() }
        runCatching { process?.destroy() }
        if (runCatching { process?.isAlive == true }.getOrDefault(false)) {
            runCatching { process?.destroyForcibly() }
        }
        stdin = null
        process = null
        scope.cancel()
    }
}
