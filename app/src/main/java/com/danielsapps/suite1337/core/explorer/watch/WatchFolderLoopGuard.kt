package com.danielsapps.suite1337.core.explorer.watch

import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Prevents watch-folder self-trigger loops, partial-download races, and repeated re-processing:
 * - Self-write TTL suppression (`30_000 ms` default) keyed by canonical path
 * - Temp/hidden/suite metadata exclusions (`.1337part`, `.tmp`, `.part`, `.crdownload`, `.nomedia`,
 *   `thumbs.1337db`, `hashes.1337hash`, leading `.`)
 * - [ProcessedFileLedger] recording `canonicalPath + ruleId -> (sizeBytes, lastModifiedMs)`
 * - [WatchFolderDebouncer] verifying file size & mtime stability across `debounceSeconds`
 */
class WatchFolderLoopGuard(
    private val suppressionTtlMs: Long = DEFAULT_SUPPRESSION_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val suppressedUntilMs = ConcurrentHashMap<String, Long>()
    val ledger: ProcessedFileLedger = ProcessedFileLedger()
    val debouncer: WatchFolderDebouncer = WatchFolderDebouncer(clockMs)

    fun markSelfWrite(file: File, ttlMs: Long = suppressionTtlMs) {
        val key = canonicalKey(file)
        suppressedUntilMs[key] = clockMs() + ttlMs.coerceAtLeast(1_000L)
        pruneExpired()
    }

    fun isSelfWriteSuppressed(file: File): Boolean {
        val key = canonicalKey(file)
        val expiry = suppressedUntilMs[key] ?: return false
        return if (clockMs() < expiry) {
            true
        } else {
            suppressedUntilMs.remove(key, expiry)
            false
        }
    }

    suspend fun <T> withSelfWriteSuppressed(outputFile: File, block: suspend () -> T): T {
        markSelfWrite(outputFile)
        val partFile = File(outputFile.parentFile, ".${outputFile.name}.1337part")
        markSelfWrite(partFile)
        return try {
            block()
        } finally {
            markSelfWrite(outputFile)
            markSelfWrite(partFile)
        }
    }

    fun pruneExpired() {
        val now = clockMs()
        val it = suppressedUntilMs.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now >= e.value) it.remove()
        }
    }

    class ProcessedFileLedger {
        private data class Stamp(val sizeBytes: Long, val lastModifiedMs: Long)

        private val processed = ConcurrentHashMap<String, Stamp>()

        fun wasProcessedUnchanged(ruleId: String, file: File): Boolean {
            val stamp = processed[entryKey(ruleId, file)] ?: return false
            return stamp.sizeBytes == file.length() && stamp.lastModifiedMs == file.lastModified()
        }

        fun markProcessed(ruleId: String, file: File) {
            processed[entryKey(ruleId, file)] = Stamp(file.length(), file.lastModified())
            if (processed.size > MAX_LEDGER_ENTRIES) {
                val keys = processed.keys.take(MAX_LEDGER_ENTRIES / 4)
                keys.forEach { processed.remove(it) }
            }
        }

        fun clearRule(ruleId: String) {
            val prefix = "$ruleId|"
            processed.keys.removeIf { it.startsWith(prefix) }
        }

        private fun entryKey(ruleId: String, file: File): String = "$ruleId|${canonicalKey(file)}"
    }

    class WatchFolderDebouncer(
        private val clockMs: () -> Long = System::currentTimeMillis
    ) {
        private data class Snapshot(val sizeBytes: Long, val lastModifiedMs: Long, val stableSinceMs: Long)

        private val snapshots = ConcurrentHashMap<String, Snapshot>()

        fun isReady(file: File, debounceSeconds: Int): Boolean {
            val key = canonicalKey(file)
            val now = clockMs()
            val sz = file.length()
            val mtime = file.lastModified()
            val prev = snapshots[key]
            val waitMs = debounceSeconds.coerceIn(1, 300) * 1_000L
            return if (prev == null || prev.sizeBytes != sz || prev.lastModifiedMs != mtime) {
                snapshots[key] = Snapshot(sz, mtime, now)
                false
            } else {
                (now - prev.stableSinceMs) >= waitMs
            }
        }

        fun forget(file: File) {
            snapshots.remove(canonicalKey(file))
        }
    }

    companion object {
        const val DEFAULT_SUPPRESSION_TTL_MS: Long = 30_000L
        private const val MAX_LEDGER_ENTRIES: Int = 4_000

        private val IGNORED_EXACT_NAMES = setOf(
            ".nomedia",
            "thumbs.1337db",
            "hashes.1337hash",
            "thumbs.db",
            ".ds_store"
        )

        private val IGNORED_SUFFIXES = listOf(
            ".1337part",
            ".tmp",
            ".part",
            ".crdownload",
            ".download",
            ".partial"
        )

        fun isIgnoredFileName(rawName: String): Boolean {
            val name = rawName.trim()
            if (name.isEmpty()) return true
            if (name.startsWith(".")) return true
            val lower = name.lowercase(Locale.US)
            if (lower in IGNORED_EXACT_NAMES) return true
            return IGNORED_SUFFIXES.any { lower.endsWith(it) }
        }

        fun canonicalKey(file: File): String =
            runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
    }
}
