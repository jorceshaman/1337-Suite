package com.danielsapps.suite1337.core.worker

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Pure-JVM sink mirror for `(tag = null, notificationId)` edit/conversion notifications. */
interface EditConversionNotificationSink {
    fun notify(
        tag: String?,
        notificationId: Int,
        sessionId: String,
        title: String,
        percent: Int,
        detail: String,
        isForeground: Boolean
    )

    fun cancel(tag: String?, notificationId: Int)
}

/**
 * Coordinates single-`(tag = null, notificationId)` edit, media, archive, and format-conversion
 * progress notifications across `WorkManager` `ForegroundInfo` (`0%`), `500 ms` progress updates,
 * and delegated engines (`FormatConversionRegistry` -> `MediaJobRouter` / `ArchiveManager`).
 */
class EditConversionNotificationController(
    private val context: Context? = null,
    private val elapsedClockMs: () -> Long = defaultElapsedClockMs,
    private val throttleIntervalMs: Long = DEFAULT_THROTTLE_MS,
    private val notificationSink: EditConversionNotificationSink? = null
) {
    private class ActiveConversionSession(
        @Volatile var sessionId: String,
        val notificationId: Int,
        @Volatile var title: String,
        val normBatchId: String?,
        val normSource: String?,
        val normTarget: String?,
        @Volatile var onCancel: () -> Unit,
        val closed: AtomicBoolean = AtomicBoolean(false),
        @Volatile var hasEmitted: Boolean = false,
        @Volatile var lastPercent: Int = 0,
        @Volatile var lastEmittedAtMs: Long = 0L
    )

    private val lock = Any()
    private val idGen = AtomicInteger(BASE_NOTIFICATION_ID)
    private val sessions = ConcurrentHashMap<String, ActiveConversionSession>()
    private val aliases = ConcurrentHashMap<String, String>()

    fun startOrAdoptSession(
        sessionId: String,
        title: String,
        preferredNotificationId: Int? = null,
        batchId: String? = sessionId,
        sourceUri: String? = null,
        targetId: String? = null,
        onCancel: () -> Unit = {}
    ): Int {
        val normBatch = normalizeKey(batchId)
        val normSrc = normalizeKey(sourceUri)
        val normTarget = normalizeKey(targetId)
        var duplicateIdToCancel: Int? = null
        val adoptedId = synchronized(lock) {
            val canonical = resolveCanonicalId(sessionId)
            val existing = sessions[canonical]?.takeIf { !it.closed.get() }
                ?: findMatchingActiveLocked(normBatch, normSrc, normTarget)
            if (existing != null) {
                if (preferredNotificationId != null && preferredNotificationId != existing.notificationId) {
                    duplicateIdToCancel = preferredNotificationId
                }
                if (existing.sessionId != sessionId) {
                    aliases[sessionId] = existing.sessionId
                }
                if (title.isNotBlank()) existing.title = title
                val prevCancel = existing.onCancel
                existing.onCancel = {
                    runCatching { prevCancel() }
                    runCatching { onCancel() }
                }
                existing.notificationId
            } else {
                val allocatedId = preferredNotificationId ?: idGen.incrementAndGet()
                sessions[sessionId] = ActiveConversionSession(
                    sessionId = sessionId,
                    notificationId = allocatedId,
                    title = title,
                    normBatchId = normBatch,
                    normSource = normSrc,
                    normTarget = normTarget,
                    onCancel = onCancel
                )
                allocatedId
            }
        }
        duplicateIdToCancel?.let(::cancelNotificationById)
        return adoptedId
    }

    fun resolveNotificationId(sessionId: String): Int? =
        sessions[resolveCanonicalId(sessionId)]?.takeIf { !it.closed.get() }?.notificationId

    fun findActiveSessionId(batchId: String?, sourceUri: String?, targetId: String?): String? =
        synchronized(lock) {
            findMatchingActiveLocked(
                normalizeKey(batchId),
                normalizeKey(sourceUri),
                normalizeKey(targetId)
            )?.sessionId
        }

    fun activeNotificationIds(): Set<Int> =
        sessions.values.filter { !it.closed.get() }.map { it.notificationId }.toSet()

    fun shouldEmitUpdate(
        sessionId: String,
        percent: Int,
        forceFlush: Boolean = false
    ): Boolean {
        val session = sessions[resolveCanonicalId(sessionId)] ?: return false
        if (session.closed.get()) return false
        val safePct = percent.coerceIn(0, 100)
        val nowMs = elapsedClockMs()
        return synchronized(lock) {
            val shouldEmit = !session.hasEmitted ||
                forceFlush ||
                safePct <= 0 ||
                safePct >= 100 ||
                (nowMs - session.lastEmittedAtMs >= throttleIntervalMs)
            if (!shouldEmit) return@synchronized false
            session.hasEmitted = true
            session.lastPercent = safePct
            session.lastEmittedAtMs = nowMs
            true
        }
    }

    fun recordAndNotify(
        sessionId: String,
        percent: Int,
        detail: String,
        isForeground: Boolean,
        forceFlush: Boolean = false,
        titleOverride: String? = null,
        dispatchNotification: ((notificationId: Int, title: String, percent: Int, detail: String) -> Unit)? = null
    ): Boolean {
        val session = sessions[resolveCanonicalId(sessionId)] ?: return false
        if (session.closed.get()) return false
        val safePct = percent.coerceIn(0, 100)
        val nowMs = elapsedClockMs()
        val effectiveTitle = synchronized(lock) {
            if (!titleOverride.isNullOrBlank()) session.title = titleOverride
            val shouldEmit = !session.hasEmitted ||
                forceFlush ||
                safePct <= 0 ||
                safePct >= 100 ||
                (nowMs - session.lastEmittedAtMs >= throttleIntervalMs)
            if (!shouldEmit) return@synchronized null
            session.hasEmitted = true
            session.lastPercent = safePct
            session.lastEmittedAtMs = nowMs
            session.title
        } ?: return false
        if (dispatchNotification != null) {
            dispatchNotification.invoke(session.notificationId, effectiveTitle, safePct, detail)
        } else if (!isForeground && context != null) {
            MediaNotificationHelper(context, this).notifyStandardProgress(
                workId = null,
                notificationId = session.notificationId,
                title = effectiveTitle,
                progressPercent = safePct,
                detailText = detail,
                deepLinkJobId = session.sessionId
            )
        }
        notificationSink?.notify(
            tag = null,
            notificationId = session.notificationId,
            sessionId = session.sessionId,
            title = effectiveTitle,
            percent = safePct,
            detail = detail,
            isForeground = isForeground
        )
        return true
    }

    fun notifyAndroid(notificationId: Int, notification: Notification) {
        val ctx = context ?: return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(null, notificationId, notification) }
    }

    fun cancelSession(sessionId: String) {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions[canonical]
        session?.onCancel?.let { runCatching { it() } }
        endSession(canonical)
    }

    fun endSession(sessionId: String) {
        val canonical = resolveCanonicalId(sessionId)
        val session = synchronized(lock) {
            clearAliasesFor(canonical)
            sessions.remove(canonical)
        } ?: return
        if (!session.closed.compareAndSet(false, true)) return
        cancelNotificationById(session.notificationId)
    }

    fun cancelNotificationById(notificationId: Int) {
        notificationSink?.cancel(tag = null, notificationId = notificationId)
        val ctx = context ?: return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(null, notificationId) }
    }

    private fun resolveCanonicalId(sessionId: String): String {
        var cur = sessionId
        repeat(4) {
            val next = aliases[cur] ?: return cur
            if (next == cur) return cur
            cur = next
        }
        return cur
    }

    private fun clearAliasesFor(canonical: String) {
        aliases.entries.removeIf { it.value == canonical || it.key == canonical }
    }

    private fun findMatchingActiveLocked(
        normBatch: String?,
        normSrc: String?,
        normTarget: String?
    ): ActiveConversionSession? = sessions.values.firstOrNull { existing ->
        if (existing.closed.get()) return@firstOrNull false
        val sameBatch = normBatch != null && existing.normBatchId == normBatch
        val sameItem = normSrc != null && normTarget != null &&
            existing.normSource == normSrc && existing.normTarget == normTarget
        sameBatch || sameItem
    }

    private fun normalizeKey(raw: String?): String? =
        raw?.trim()?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() }

    companion object {
        const val DEFAULT_THROTTLE_MS = 500L
        const val APP_BACKUP_NOTIFICATION_ID = 0x15499
        const val SYSTEM_MAID_NOTIFICATION_ID = 0x1549A
        const val TELEPHONY_BACKUP_NOTIFICATION_ID = 0x1549B
        private const val BASE_NOTIFICATION_ID = 0x15400

        val defaultElapsedClockMs: () -> Long = {
            val rt = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
            if (rt > 0L) rt else (System.nanoTime() / 1_000_000L)
        }
    }
}
