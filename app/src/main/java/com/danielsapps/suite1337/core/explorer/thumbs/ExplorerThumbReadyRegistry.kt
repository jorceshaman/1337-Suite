package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Lazy per-folder, per-entry-name thumbnail readiness registry.
 *
 * Never pre-populates maps on folder open or premade seeding: entries are inserted lazily ONLY as
 * individual thumbnails finish decoding (keyed on `entry.name` inside `folderKey`), while
 * folder-wide seeding/import events bump a single counter in [folderSeedVersions].
 */
class ExplorerThumbReadyRegistry(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    data class FolderReadyBatch(
        val folderKey: String,
        val entryNames: Set<String>,
        val folderWideInvalidate: Boolean = false
    )

    private val perFolderEntryVersions = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val folderSeedVersions = ConcurrentHashMap<String, Int>()
    private val pendingByFolder = ConcurrentHashMap<String, MutableSet<String>>()
    private val pendingFolderWide = ConcurrentHashMap.newKeySet<String>()
    private val flushScheduled = AtomicBoolean(false)

    private val _readyFolderBatches = MutableSharedFlow<FolderReadyBatch>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val readyFolderBatches: SharedFlow<FolderReadyBatch> = _readyFolderBatches.asSharedFlow()

    // Legacy compatibility stream for callers listening to canonical "$mountId::$path" keys.
    private val _readyBatches = MutableSharedFlow<Set<String>>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val readyBatches: SharedFlow<Set<String>> = _readyBatches.asSharedFlow()

    fun folderKey(mountId: String, folderPath: String): String =
        "$mountId::${SmbThumbnailPackCache.normalizeFolderPath(folderPath)}"

    fun canonicalKey(mountId: String, path: String): String =
        "$mountId::${ExplorerPathUtils.normalizePath(path)}"

    fun versionOf(mountId: String, folderPath: String, entryName: String): Int {
        val fKey = folderKey(mountId, folderPath)
        val seedVer = folderSeedVersions[fKey] ?: 0
        val itemVer = perFolderEntryVersions[fKey]?.get(entryName) ?: 0
        return seedVer + itemVer
    }

    fun versionOf(itemKey: String): Int {
        val sep = itemKey.indexOf("::")
        if (sep <= 0) return 0
        val mountId = itemKey.substring(0, sep)
        val normPath = ExplorerPathUtils.normalizePath(itemKey.substring(sep + 2))
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val name = normPath.substringAfterLast('/')
        return versionOf(mountId, parent, name)
    }

    fun markReadyEntry(mountId: String, folderPath: String, entryName: String) {
        if (entryName.isEmpty()) return
        val fKey = folderKey(mountId, folderPath)
        val folderMap = perFolderEntryVersions.computeIfAbsent(fKey) { ConcurrentHashMap() }
        folderMap.merge(entryName, 1) { old, _ -> old + 1 }
        pendingByFolder.computeIfAbsent(fKey) { ConcurrentHashMap.newKeySet() }.add(entryName)
        trimIfNeeded(fKey, folderMap)
        scheduleFlush()
    }

    fun markReady(mountId: String, path: String) {
        val normPath = ExplorerPathUtils.normalizePath(path)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val name = normPath.substringAfterLast('/')
        markReadyEntry(mountId, parent, name)
    }

    fun markReadyBatch(mountId: String, paths: Collection<String>) {
        if (paths.isEmpty()) return
        for (p in paths) {
            markReady(mountId, p)
        }
    }

    /** Bumps a single counter per folder instead of inserting 45,000 per-entry map keys. */
    fun markFolderSeeded(mountId: String, folderPath: String) {
        val fKey = folderKey(mountId, folderPath)
        folderSeedVersions.merge(fKey, 1) { old, _ -> old + 1 }
        pendingFolderWide.add(fKey)
        scheduleFlush()
    }

    fun clearFolder(mountId: String, folderPath: String) {
        val fKey = folderKey(mountId, folderPath)
        perFolderEntryVersions.remove(fKey)
        folderSeedVersions.remove(fKey)
        pendingByFolder.remove(fKey)
        pendingFolderWide.remove(fKey)
    }

    fun trackedEntryCount(): Int = perFolderEntryVersions.values.sumOf { it.size }

    fun clear() {
        perFolderEntryVersions.clear()
        folderSeedVersions.clear()
        pendingByFolder.clear()
        pendingFolderWide.clear()
    }

    private fun scheduleFlush() {
        if (!flushScheduled.compareAndSet(false, true)) return
        scope.launch {
            delay(COALESCE_MS)
            flushScheduled.set(false)
            val legacyBatch = HashSet<String>()

            val wideIter = pendingFolderWide.iterator()
            while (wideIter.hasNext()) {
                val fKey = wideIter.next()
                wideIter.remove()
                _readyFolderBatches.tryEmit(FolderReadyBatch(fKey, emptySet(), folderWideInvalidate = true))
            }

            val folderIter = pendingByFolder.entries.iterator()
            while (folderIter.hasNext()) {
                val (fKey, namesSet) = folderIter.next()
                if (namesSet.isEmpty()) continue
                val drained = HashSet<String>(namesSet.size)
                val nameIter = namesSet.iterator()
                while (nameIter.hasNext()) {
                    val name = nameIter.next()
                    nameIter.remove()
                    drained.add(name)
                    if (_readyBatches.subscriptionCount.value > 0) {
                        val sep = fKey.indexOf("::")
                        val folderPath = if (sep >= 0) fKey.substring(sep + 2) else "/"
                        val fullPath = if (folderPath == "/") "/$name" else "${folderPath.trimEnd('/')}/$name"
                        val mountId = if (sep >= 0) fKey.substring(0, sep) else fKey
                        legacyBatch.add("$mountId::$fullPath")
                    }
                }
                if (drained.isNotEmpty()) {
                    _readyFolderBatches.tryEmit(FolderReadyBatch(fKey, drained, folderWideInvalidate = false))
                }
            }
            if (legacyBatch.isNotEmpty()) {
                _readyBatches.tryEmit(legacyBatch)
            }
        }
    }

    private fun trimIfNeeded(fKey: String, folderMap: ConcurrentHashMap<String, Int>) {
        if (folderMap.size > MAX_TRACKED_KEYS_PER_FOLDER) {
            folderMap.clear()
            folderSeedVersions.merge(fKey, 1) { old, _ -> old + 1 }
        }
        if (perFolderEntryVersions.size > MAX_TRACKED_FOLDERS) {
            val iter = perFolderEntryVersions.keys.iterator()
            if (iter.hasNext()) {
                val dropKey = iter.next()
                if (dropKey != fKey) perFolderEntryVersions.remove(dropKey)
            }
        }
    }

    companion object {
        private const val COALESCE_MS = 90L
        private const val MAX_TRACKED_KEYS_PER_FOLDER = 30_000
        private const val MAX_TRACKED_FOLDERS = 16
    }
}
