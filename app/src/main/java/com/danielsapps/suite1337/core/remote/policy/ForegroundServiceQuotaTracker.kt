package com.danielsapps.suite1337.core.remote.policy

import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.FgsRuntimeSessionEntity
import com.danielsapps.suite1337.data.local.ServiceUsageDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

data class FgsRuntimeGauge(
    val fgsType: FgsQuotaType,
    val usedMs: Long,
    val budgetMs: Long = ForegroundServiceQuotaTracker.SIX_HOURS_BUDGET_MS
) {
    val remainingMs: Long
        get() = (budgetMs - usedMs).coerceAtLeast(0L)

    val usedFraction: Float
        get() = if (budgetMs <= 0L) 0f else (usedMs.toFloat() / budgetMs.toFloat()).coerceIn(0f, 1f)

    val isNearLimit: Boolean
        get() = usedFraction >= 0.8f

    val isExceeded: Boolean
        get() = usedMs >= budgetMs
}

data class FgsQuotaSummary(
    val dataSync: FgsRuntimeGauge = FgsRuntimeGauge(FgsQuotaType.DATA_SYNC, 0L),
    val mediaProcessing: FgsRuntimeGauge = FgsRuntimeGauge(FgsQuotaType.MEDIA_PROCESSING, 0L)
)

/**
 * Tracks Android 15/16 rolling 24h `dataSync` and `mediaProcessing` Foreground Service runtime
 * against the 6-hour OS budget (`used / 6h`), persisting sessions in Room and merging overlapping
 * windows so concurrent jobs never double-count wall-clock FGS quota.
 */
class ForegroundServiceQuotaTracker(
    private val usageDao: ServiceUsageDao,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    tickIntervalMs: Long = 15_000L,
    private val processStartMs: Long = clockMs()
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var cachedSessions: List<FgsRuntimeSessionEntity> = emptyList()

    private val tickFlow: Flow<Long> = flow {
        while (true) {
            emit(clockMs())
            delay(tickIntervalMs)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val sessionWindowFlow: Flow<List<FgsRuntimeSessionEntity>> = tickFlow
        .map { now -> now / 3_600_000L }
        .distinctUntilChanged()
        .flatMapLatest { hourBucket ->
            val cutoff = (hourBucket * 3_600_000L) - ROLLING_WINDOW_MS - 3_600_000L
            usageDao.observeFgsSessionsSince(cutoff)
        }

    val summaryFlow: StateFlow<FgsQuotaSummary> = combine(
        sessionWindowFlow,
        tickFlow
    ) { sessions, now ->
        cachedSessions = sessions
        buildSummary(sessions, now)
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = FgsQuotaSummary()
    )

    fun latestSummarySnapshot(nowMs: Long = clockMs()): FgsQuotaSummary =
        buildSummary(cachedSessions, nowMs)

    fun closeDanglingSessionsAsync() {
        scope.launch {
            closeDanglingSessions()
        }
    }

    internal suspend fun closeDanglingSessions(nowMs: Long = clockMs()) {
        runCatching {
            usageDao.closeDanglingFgsSessions(
                processStartMs = processStartMs,
                maxGraceMs = DANGLING_SESSION_CLOSE_GRACE_MS,
                nowMs = nowMs
            )
            usageDao.pruneFgsSessionsBefore(nowMs - (48L * 60L * 60L * 1000L))
            cachedSessions = usageDao.getFgsSessionsSince(nowMs - ROLLING_WINDOW_MS)
        }
    }

    suspend fun startSession(fgsType: FgsQuotaType, sourceTag: String): String {
        val sessionId = UUID.randomUUID().toString()
        val now = clockMs()
        usageDao.upsertFgsSession(
            FgsRuntimeSessionEntity(
                sessionId = sessionId,
                fgsType = fgsType.name,
                sourceTag = sourceTag,
                startedAtMs = now,
                endedAtMs = null
            )
        )
        runCatching { cachedSessions = usageDao.getFgsSessionsSince(now - ROLLING_WINDOW_MS) }
        return sessionId
    }

    suspend fun endSession(sessionId: String?) {
        if (sessionId.isNullOrBlank()) return
        val now = clockMs()
        usageDao.finishFgsSession(sessionId = sessionId, endedAtMs = now)
        runCatching { cachedSessions = usageDao.getFgsSessionsSince(now - ROLLING_WINDOW_MS) }
    }

    suspend fun currentSummary(nowMs: Long = clockMs()): FgsQuotaSummary {
        val sessions = usageDao.getFgsSessionsSince(nowMs - ROLLING_WINDOW_MS)
        cachedSessions = sessions
        return buildSummary(sessions, nowMs)
    }

    suspend fun canStartForeground(fgsType: FgsQuotaType, nowMs: Long = clockMs()): Boolean {
        val summary = currentSummary(nowMs)
        val gauge = when (fgsType) {
            FgsQuotaType.DATA_SYNC -> summary.dataSync
            FgsQuotaType.MEDIA_PROCESSING -> summary.mediaProcessing
        }
        return gauge.usedMs < SAFE_FGS_BUDGET_CEILING_MS
    }

    companion object {
        const val SIX_HOURS_BUDGET_MS = 6L * 60L * 60L * 1000L
        const val SAFE_FGS_BUDGET_CEILING_MS = (5L * 60L + 55L) * 60L * 1000L
        const val ROLLING_WINDOW_MS = 24L * 60L * 60L * 1000L
        const val DANGLING_SESSION_CLOSE_GRACE_MS = 60_000L

        fun buildSummary(sessions: List<FgsRuntimeSessionEntity>, nowMs: Long): FgsQuotaSummary {
            return FgsQuotaSummary(
                dataSync = FgsRuntimeGauge(
                    fgsType = FgsQuotaType.DATA_SYNC,
                    usedMs = computeRolling24hUsedMs(sessions, FgsQuotaType.DATA_SYNC, nowMs)
                ),
                mediaProcessing = FgsRuntimeGauge(
                    fgsType = FgsQuotaType.MEDIA_PROCESSING,
                    usedMs = computeRolling24hUsedMs(sessions, FgsQuotaType.MEDIA_PROCESSING, nowMs)
                )
            )
        }

        /**
         * Clips each session to `[nowMs - 24h, nowMs]` and merges overlapping intervals so wall-clock
         * runtime matches Android's shared per-type FGS budget accounting.
         */
        fun computeRolling24hUsedMs(
            sessions: List<FgsRuntimeSessionEntity>,
            fgsType: FgsQuotaType,
            nowMs: Long
        ): Long {
            val windowStart = nowMs - ROLLING_WINDOW_MS
            val intervals = sessions.asSequence()
                .filter { FgsQuotaType.fromName(it.fgsType) == fgsType }
                .mapNotNull { session ->
                    val rawStart = session.startedAtMs
                    val rawEnd = session.endedAtMs ?: nowMs
                    val clippedStart = max(rawStart, windowStart)
                    val clippedEnd = min(rawEnd, nowMs)
                    if (clippedEnd > clippedStart) clippedStart to clippedEnd else null
                }
                .sortedBy { it.first }
                .toList()

            if (intervals.isEmpty()) return 0L

            var mergedStart = intervals.first().first
            var mergedEnd = intervals.first().second
            var totalMs = 0L

            for (i in 1 until intervals.size) {
                val (s, e) = intervals[i]
                if (s <= mergedEnd) {
                    mergedEnd = max(mergedEnd, e)
                } else {
                    totalMs += (mergedEnd - mergedStart)
                    mergedStart = s
                    mergedEnd = e
                }
            }
            totalMs += (mergedEnd - mergedStart)
            return totalMs.coerceAtLeast(0L)
        }

        fun formatDurationCompact(durationMs: Long): String {
            val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return when {
                hours > 0 -> "${hours}h ${minutes}m"
                minutes > 0 -> "${minutes}m ${seconds}s"
                else -> "${seconds}s"
            }
        }
    }
}
