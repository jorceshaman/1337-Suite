package com.danielsapps.suite1337.core.remote.ssh

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.protocols.SftpAuthAndHostKeySupport
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SshCommandMacro(
    val macroId: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val name: String,
    val command: String,
    val targetProfileKey: String = "primary",
    val workingDir: String = "",
    val requireBiometricConfirm: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunAtMs: Long = 0L
)

data class SshMacroExecutionResult(
    val exitCode: Int,
    val durationMs: Long,
    val cancelled: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Saved SSH command macro store (included in `.1337backup` v2) and streaming
 * `SSHClient.startSession().exec(...)` runner with concurrent `stdout`/`stderr` capture.
 */
class SshCommandMacroRepository(
    private val macrosFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val _macrosFlow = MutableStateFlow<List<SshCommandMacro>>(emptyList())
    val macrosFlow: StateFlow<List<SshCommandMacro>> = _macrosFlow.asStateFlow()

    suspend fun loadMacros(): List<SshCommandMacro> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val loaded = readLocked()
            _macrosFlow.value = loaded
            loaded
        }
    }

    suspend fun upsertMacro(macro: SshCommandMacro): SshCommandMacro = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = readLocked().toMutableList()
            val idx = list.indexOfFirst { it.macroId == macro.macroId }
            val clean = macro.copy(
                name = macro.name.trim().ifBlank { "Macro" },
                command = macro.command.trim(),
                workingDir = macro.workingDir.trim()
            )
            if (idx >= 0) list[idx] = clean else list.add(0, clean)
            writeLocked(list)
            _macrosFlow.value = list
            clean
        }
    }

    suspend fun deleteMacro(macroId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = readLocked().filterNot { it.macroId == macroId }
            writeLocked(list)
            _macrosFlow.value = list
        }
    }

    suspend fun markLastRun(macroId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = clockMs()
            val list = readLocked().map { m -> if (m.macroId == macroId) m.copy(lastRunAtMs = now) else m }
            writeLocked(list)
            _macrosFlow.value = list
        }
    }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        mutex.withLock { encodeList(readLocked()) }
    }

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int = withContext(Dispatchers.IO) {
        if (rawJson.isBlank()) return@withContext 0
        val incoming = decodeList(rawJson)
        if (incoming.isEmpty()) return@withContext 0
        mutex.withLock {
            val next = if (merge) {
                val map = LinkedHashMap<String, SshCommandMacro>()
                readLocked().forEach { map[it.macroId] = it }
                incoming.forEach { map[it.macroId] = it }
                map.values.toList()
            } else {
                incoming
            }
            writeLocked(next)
            _macrosFlow.value = next
        }
        incoming.size
    }

    suspend fun executeMacroStreaming(
        macro: SshCommandMacro,
        config: RemoteServiceConfig,
        serverConfigRepository: ServerConfigRepository,
        onStdoutChunk: (String) -> Unit,
        onStderrChunk: (String) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): SshMacroExecutionResult = withContext(Dispatchers.IO) {
        val startMs = clockMs()
        val rawUrl = config.tier1LocalUrl.ifBlank { config.effectiveTier2Url }
        val spec = runCatching {
            SftpAuthAndHostKeySupport.parseSpec(rawUrl, config, defaultPort = 22)
        }.getOrElse { err ->
            return@withContext SshMacroExecutionResult(-1, 0L, errorMessage = err.message)
        }
        val ssh = try {
            SftpAuthAndHostKeySupport.connectSshClient(
                spec = spec,
                config = config,
                isLocalTier = config.tier1LocalUrl.isNotBlank(),
                serverConfigRepository = serverConfigRepository
            )
        } catch (t: Throwable) {
            return@withContext SshMacroExecutionResult(
                exitCode = -1,
                durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                errorMessage = t.message ?: "SSH connection failed"
            )
        }

        try {
            val fullCommand = if (macro.workingDir.isNotBlank()) {
                val escapedDir = "'" + macro.workingDir.replace("'", "'\"'\"'") + "'"
                "cd $escapedDir && ${macro.command}"
            } else {
                macro.command
            }
            ssh.startSession().use { session ->
                val cmd = session.exec(fullCommand)
                val outBuf = ByteArray(4096)
                val errBuf = ByteArray(4096)
                coroutineScope {
                    val stdoutJob = async(Dispatchers.IO) {
                        cmd.inputStream.use { input ->
                            while (!isCancelled()) {
                                val n = input.read(outBuf)
                                if (n <= 0) break
                                onStdoutChunk(String(outBuf, 0, n, StandardCharsets.UTF_8))
                            }
                        }
                    }
                    val stderrJob = async(Dispatchers.IO) {
                        cmd.errorStream.use { input ->
                            while (!isCancelled()) {
                                val n = input.read(errBuf)
                                if (n <= 0) break
                                onStderrChunk(String(errBuf, 0, n, StandardCharsets.UTF_8))
                            }
                        }
                    }
                    while (cmd.isOpen && !isCancelled()) {
                        Thread.sleep(50L)
                    }
                    if (isCancelled()) {
                        runCatching { cmd.close() }
                    } else {
                        runCatching { cmd.join(5, TimeUnit.SECONDS) }
                    }
                    stdoutJob.await()
                    stderrJob.await()
                }
                val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
                markLastRun(macro.macroId)
                SshMacroExecutionResult(
                    exitCode = cmd.exitStatus ?: if (isCancelled()) -1 else 0,
                    durationMs = elapsed,
                    cancelled = isCancelled()
                )
            }
        } catch (t: Throwable) {
            SshMacroExecutionResult(
                exitCode = -1,
                durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                cancelled = isCancelled(),
                errorMessage = t.message
            )
        } finally {
            runCatching { ssh.disconnect() }
            runCatching { ssh.close() }
        }
    }

    private fun readLocked(): List<SshCommandMacro> {
        if (!macrosFile.isFile) return emptyList()
        val raw = runCatching { macrosFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyList()
        return decodeList(raw)
    }

    private fun writeLocked(list: List<SshCommandMacro>) {
        macrosFile.parentFile?.mkdirs()
        val tmp = File(macrosFile.parentFile, "${macrosFile.name}.1337part")
        tmp.writeText(encodeList(list), StandardCharsets.UTF_8)
        Files.move(tmp.toPath(), macrosFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        fun encodeList(list: List<SshCommandMacro>): String = ImmichJson.stringify(
            ImmichJson.obj(
                "macros" to ImmichJson.arr(list.map { m ->
                    ImmichJson.obj(
                        "macroId" to m.macroId,
                        "name" to m.name,
                        "command" to m.command,
                        "targetProfileKey" to m.targetProfileKey,
                        "workingDir" to m.workingDir,
                        "requireBiometricConfirm" to m.requireBiometricConfirm,
                        "createdAtMs" to m.createdAtMs,
                        "lastRunAtMs" to m.lastRunAtMs
                    )
                })
            )
        )

        fun decodeList(raw: String): List<SshCommandMacro> {
            val arr = ImmichJson.parseObjectOrNull(raw)?.array("macros") ?: return emptyList()
            return arr.objects().mapNotNull { o ->
                val id = o.nonBlankString("macroId") ?: return@mapNotNull null
                val cmd = o.nonBlankString("command") ?: return@mapNotNull null
                SshCommandMacro(
                    macroId = id,
                    name = o.nonBlankString("name") ?: cmd.take(24),
                    command = cmd,
                    targetProfileKey = o.nonBlankString("targetProfileKey") ?: "primary",
                    workingDir = o.string("workingDir").orEmpty(),
                    requireBiometricConfirm = o.boolean("requireBiometricConfirm") ?: false,
                    createdAtMs = o.long("createdAtMs") ?: 0L,
                    lastRunAtMs = o.long("lastRunAtMs") ?: 0L
                )
            }
        }
    }
}
