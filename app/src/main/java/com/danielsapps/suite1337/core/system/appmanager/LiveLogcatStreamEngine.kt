package com.danielsapps.suite1337.core.system.appmanager

import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class LogcatLevel(val code: Char, val severity: Int) {
    VERBOSE('V', 0),
    DEBUG('D', 1),
    INFO('I', 2),
    WARN('W', 3),
    ERROR('E', 4),
    FATAL('F', 5);

    companion object {
        fun fromCode(ch: Char): LogcatLevel = when (ch.uppercaseChar()) {
            'D' -> DEBUG
            'I' -> INFO
            'W' -> WARN
            'E' -> ERROR
            'F', 'A' -> FATAL
            else -> VERBOSE
        }
    }
}

enum class LogcatCaptureMode {
    OWN_PROCESS,
    SHIZUKU_DEVICE,
    ROOT_DEVICE
}

data class LogcatLine(
    val id: Long,
    val timestamp: String,
    val pid: Int,
    val tid: Int,
    val level: LogcatLevel,
    val tag: String,
    val message: String,
    val raw: String
)

data class LogcatFilterState(
    val minLevel: LogcatLevel = LogcatLevel.VERBOSE,
    val tagQuery: String = "",
    val packageQuery: String = "",
    val textQuery: String = ""
)

data class LogcatUiState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val captureMode: LogcatCaptureMode = LogcatCaptureMode.OWN_PROCESS,
    val filter: LogcatFilterState = LogcatFilterState(),
    val lines: List<LogcatLine> = emptyList(),
    val filteredCount: Int = 0,
    val errorMessage: String? = null
)

/**
 * Pure-JVM `logcat -v threadtime` line parser and filter predicate.
 */
object LiveLogcatParser {
    // Example: "01-01 16:40:02.123  1234  5678 I MyTag   : message body"
    private val THREADTIME_REGEX =
        Regex("^(\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.*?):\\s?(.*)$")

    fun parseLine(id: Long, raw: String): LogcatLine {
        val trimmed = raw.trimEnd('\r', '\n')
        val m = THREADTIME_REGEX.matchEntire(trimmed)
        return if (m != null) {
            LogcatLine(
                id = id,
                timestamp = m.groupValues[1],
                pid = m.groupValues[2].toIntOrNull() ?: -1,
                tid = m.groupValues[3].toIntOrNull() ?: -1,
                level = LogcatLevel.fromCode(m.groupValues[4].first()),
                tag = m.groupValues[5].trim(),
                message = m.groupValues[6],
                raw = trimmed
            )
        } else {
            LogcatLine(
                id = id,
                timestamp = "",
                pid = -1,
                tid = -1,
                level = LogcatLevel.INFO,
                tag = "",
                message = trimmed,
                raw = trimmed
            )
        }
    }

    fun matches(line: LogcatLine, filter: LogcatFilterState): Boolean {
        if (line.level.severity < filter.minLevel.severity) return false
        val tagQ = filter.tagQuery.trim().lowercase(Locale.US)
        if (tagQ.isNotEmpty() && !line.tag.lowercase(Locale.US).contains(tagQ)) return false
        val pkgQ = filter.packageQuery.trim().lowercase(Locale.US)
        if (pkgQ.isNotEmpty()) {
            val hayTag = line.tag.lowercase(Locale.US)
            val hayMsg = line.message.lowercase(Locale.US)
            if (!hayTag.contains(pkgQ) && !hayMsg.contains(pkgQ)) return false
        }
        val textQ = filter.textQuery.trim().lowercase(Locale.US)
        if (textQ.isNotEmpty()) {
            val hay = "${line.tag} ${line.message}".lowercase(Locale.US)
            if (!hay.contains(textQ)) return false
        }
        return true
    }

    fun filterLines(lines: List<LogcatLine>, filter: LogcatFilterState): List<LogcatLine> =
        lines.filter { matches(it, filter) }
}

/**
 * Capability-gated live `logcat` streaming engine hosted inside `TextCodeEditorScreen`.
 * Uses Root (`su`) -> Shizuku (`openLogcatPipe`) -> Own-process fallback (`logcat --pid=<myPid>`).
 * Always destroys the child process and closes streams deterministically in [stop] / `ON_STOP`.
 */
class LiveLogcatStreamEngine(
    private val shizukuProvider: () -> ShizukuPrivilegeManager? = { null },
    private val isShizukuInitialized: () -> Boolean = { false },
    private val rootProvider: () -> RootPrivilegeManager? = { null },
    private val isRootInitialized: () -> Boolean = { false }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextLineId = AtomicLong(1L)
    private val ringBuffer = ArrayDeque<LogcatLine>(MAX_BUFFER_LINES + 16)
    private val bufferLock = Any()

    private val _state = MutableStateFlow(LogcatUiState())
    val state: StateFlow<LogcatUiState> = _state.asStateFlow()

    @Volatile
    private var readerJob: Job? = null
    @Volatile
    private var activeProcess: Process? = null
    @Volatile
    private var activeStream: InputStream? = null

    fun detectCaptureMode(): LogcatCaptureMode = when {
        isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED -> LogcatCaptureMode.ROOT_DEVICE
        isShizukuInitialized() && shizukuProvider()?.isActivelyAuthorized == true -> LogcatCaptureMode.SHIZUKU_DEVICE
        else -> LogcatCaptureMode.OWN_PROCESS
    }

    fun start(initialPackageFilter: String? = null) {
        stop()
        if (!initialPackageFilter.isNullOrBlank()) {
            _state.update { it.copy(filter = it.filter.copy(packageQuery = initialPackageFilter.trim())) }
        }
        val mode = detectCaptureMode()
        _state.update { it.copy(isRunning = true, isPaused = false, captureMode = mode, errorMessage = null) }
        readerJob = scope.launch {
            var stream: InputStream? = null
            var proc: Process? = null
            try {
                val filterSnap = _state.value.filter
                when (mode) {
                    LogcatCaptureMode.ROOT_DEVICE -> {
                        val root = rootProvider() ?: error("Root unavailable")
                        val cmd = buildRootLogcatCommand(filterSnap)
                        stream = root.daemon.openStreamingCommand(cmd)
                    }
                    LogcatCaptureMode.SHIZUKU_DEVICE -> {
                        val shizuku = shizukuProvider() ?: error("Shizuku unavailable")
                        stream = shizuku.openLogcatStream(
                            minPriority = filterSnap.minLevel.code.toString(),
                            tagFilter = filterSnap.tagQuery
                        )
                    }
                    LogcatCaptureMode.OWN_PROCESS -> {
                        val myPid = android.os.Process.myPid()
                        proc = ProcessBuilder("logcat", "-v", "threadtime", "--pid=$myPid")
                            .redirectErrorStream(true)
                            .start()
                        activeProcess = proc
                        stream = proc.inputStream
                    }
                }
                activeStream = stream
                val batch = ArrayList<LogcatLine>(64)
                var lastPublishMs = System.currentTimeMillis()
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), 16 * 1024).use { reader ->
                    while (isActive) {
                        val raw = reader.readLine() ?: break
                        if (raw.isBlank() || raw.startsWith("--------- beginning of")) continue
                        if (_state.value.isPaused) continue
                        batch += LiveLogcatParser.parseLine(nextLineId.getAndIncrement(), raw)
                        val now = System.currentTimeMillis()
                        if (batch.size >= 40 || now - lastPublishMs >= PUBLISH_INTERVAL_MS) {
                            appendBatch(batch)
                            batch.clear()
                            lastPublishMs = now
                        }
                    }
                    if (batch.isNotEmpty()) appendBatch(batch)
                }
            } catch (_: CancellationException) {
                // Expected on ON_STOP / stop()
            } catch (t: Throwable) {
                _state.update { it.copy(isRunning = false, errorMessage = t.message ?: t.javaClass.simpleName) }
            } finally {
                runCatching { stream?.close() }
                proc?.let { p ->
                    runCatching { p.destroy() }
                    if (runCatching { p.isAlive }.getOrDefault(false)) {
                        runCatching { p.destroyForcibly() }
                    }
                }
                if (activeStream === stream) activeStream = null
                if (activeProcess === proc) activeProcess = null
                _state.update { it.copy(isRunning = false) }
            }
        }
    }

    fun stop() {
        val job = readerJob
        readerJob = null
        job?.cancel()
        val s = activeStream
        activeStream = null
        runCatching { s?.close() }
        val p = activeProcess
        activeProcess = null
        p?.let {
            runCatching { it.destroy() }
            if (runCatching { it.isAlive }.getOrDefault(false)) {
                runCatching { it.destroyForcibly() }
            }
        }
        _state.update { it.copy(isRunning = false) }
    }

    fun togglePaused() {
        _state.update { it.copy(isPaused = !it.isPaused) }
    }

    fun updateFilter(transform: (LogcatFilterState) -> LogcatFilterState) {
        _state.update { current ->
            val nextFilter = transform(current.filter)
            val snapshot = synchronized(bufferLock) { ringBuffer.toList() }
            val filtered = LiveLogcatParser.filterLines(snapshot, nextFilter)
            current.copy(filter = nextFilter, lines = filtered, filteredCount = filtered.size)
        }
    }

    fun clear() {
        synchronized(bufferLock) { ringBuffer.clear() }
        _state.update { it.copy(lines = emptyList(), filteredCount = 0) }
    }

    fun exportFilteredText(): String {
        val snap = _state.value
        val all = synchronized(bufferLock) { ringBuffer.toList() }
        return LiveLogcatParser.filterLines(all, snap.filter).joinToString("\n") { it.raw }
    }

    private fun appendBatch(batch: List<LogcatLine>) {
        val snapshot = synchronized(bufferLock) {
            for (line in batch) {
                if (ringBuffer.size >= MAX_BUFFER_LINES) ringBuffer.removeFirst()
                ringBuffer.addLast(line)
            }
            ringBuffer.toList()
        }
        _state.update { current ->
            val filtered = LiveLogcatParser.filterLines(snapshot, current.filter)
            current.copy(lines = filtered, filteredCount = filtered.size)
        }
    }

    private fun buildRootLogcatCommand(filter: LogcatFilterState): String {
        val cleanTag = filter.tagQuery.trim().replace(Regex("[^A-Za-z0-9_.:/-]"), "")
        val prio = filter.minLevel.code
        return if (cleanTag.isNotEmpty()) {
            "exec logcat -v threadtime $cleanTag:$prio *:S"
        } else {
            "exec logcat -v threadtime *:$prio"
        }
    }

    companion object {
        const val LOGCAT_MOUNT_ID = "live_logcat"
        const val MAX_BUFFER_LINES = 5_000
        private const val PUBLISH_INTERVAL_MS = 180L
    }
}
