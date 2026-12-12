package com.danielsapps.suite1337.core.remote.sync

import android.os.FileObserver
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Multi-root `FileObserver` watcher for active auto-sync profiles.
 * Registers observers across every included local root of a profile, ignores events inside any
 * excluded subfolder prefix or transient staging file, and debounces triggers before invoking [onProfileChanged].
 */
class LocalFolderObserver(
    private val scope: CoroutineScope,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val onProfileChanged: (profileId: String) -> Unit
) {
    private data class WatchedRootEntry(
        val observer: FileObserver,
        val rootPath: String
    )

    private val observersByProfile = ConcurrentHashMap<String, List<WatchedRootEntry>>()
    private val debounceJobs = ConcurrentHashMap<String, Job>()

    fun updateWatchedProfiles(profiles: List<SyncProfile>) {
        val activeIds = profiles.filter { it.isEnabled }.mapTo(HashSet()) { it.profileId }
        observersByProfile.keys.toList().forEach { id ->
            if (id !in activeIds) stopProfile(id)
        }
        for (profile in profiles) {
            if (!profile.isEnabled) continue
            stopProfile(profile.profileId)
            val roots = profile.effectiveSourceRoots.filter { it.startsWith("/") && File(it).isDirectory }
            if (roots.isEmpty()) continue
            val created = ArrayList<WatchedRootEntry>()
            for (root in roots) {
                val excludedPrefixes = SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
                    rootPath = root,
                    excludedSubfolders = profile.excludedSubfolders
                )
                val rootDirs = collectWatchableDirectories(File(root), excludedPrefixes)
                for (dir in rootDirs) {
                    val obs = createObserver(profile.profileId, root, dir.absolutePath, excludedPrefixes)
                    runCatching { obs.startWatching() }
                    created += WatchedRootEntry(obs, root)
                }
            }
            if (created.isNotEmpty()) {
                observersByProfile[profile.profileId] = created
            }
        }
    }

    fun stopProfile(profileId: String) {
        debounceJobs.remove(profileId)?.cancel()
        observersByProfile.remove(profileId)?.forEach { entry ->
            runCatching { entry.observer.stopWatching() }
        }
    }

    fun stopAll() {
        debounceJobs.keys.toList().forEach { debounceJobs.remove(it)?.cancel() }
        observersByProfile.keys.toList().forEach(::stopProfile)
    }

    private fun createObserver(
        profileId: String,
        rootPath: String,
        dirPath: String,
        excludedPrefixes: Set<String>
    ): FileObserver {
        val mask = FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or
            FileObserver.CREATE or
            FileObserver.DELETE
        return object : FileObserver(File(dirPath), mask) {
            override fun onEvent(event: Int, path: String?) {
                val childName = path?.takeIf { it.isNotBlank() } ?: return
                val fullPath = File(dirPath, childName).absolutePath
                if (shouldTriggerForPath(rootPath, excludedPrefixes, fullPath)) {
                    scheduleDebounced(profileId)
                }
            }
        }
    }

    private fun scheduleDebounced(profileId: String) {
        debounceJobs.remove(profileId)?.cancel()
        debounceJobs[profileId] = scope.launch {
            delay(debounceMs)
            onProfileChanged(profileId)
        }
    }

    private fun collectWatchableDirectories(
        rootDir: File,
        excludedPrefixes: Set<String>,
        maxDirs: Int = MAX_WATCHED_DIRS_PER_ROOT
    ): List<File> {
        val result = ArrayList<File>()
        val queue = ArrayDeque<File>()
        queue.addLast(rootDir)
        while (queue.isNotEmpty() && result.size < maxDirs) {
            val cur = queue.removeFirst()
            result += cur
            val children = runCatching { cur.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (!child.isDirectory) continue
                val rel = toRelative(rootDir.absolutePath, child.absolutePath)
                if (rel.isNotEmpty() && !SyncFolderSelectionAlgebra.isRelativePathExcluded(rel, excludedPrefixes)) {
                    queue.addLast(child)
                }
            }
        }
        return result
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 2_500L
        private const val MAX_WATCHED_DIRS_PER_ROOT = 256

        /**
         * Pure-JVM testable filter determining whether a filesystem event at [eventAbsolutePath]
         * under [rootPath] should trigger an auto-sync run.
         */
        fun shouldTriggerForPath(
            rootPath: String,
            excludedRelativePrefixes: Set<String>,
            eventAbsolutePath: String
        ): Boolean {
            val normRoot = SyncFolderSelectionAlgebra.normalizeFolderPath(rootPath)
            val normEvent = SyncFolderSelectionAlgebra.normalizeFolderPath(eventAbsolutePath)
            if (normRoot.isEmpty() || normEvent.isEmpty()) return false
            if (!SyncFolderSelectionAlgebra.isSameOrDescendant(normRoot, normEvent)) return false

            val prefix = if (normRoot.endsWith("/")) normRoot else "$normRoot/"
            val rel = normEvent.removePrefix(prefix).trim('/')
            if (rel.isEmpty()) return false

            val fileName = rel.substringAfterLast('/')
            if (SyncPathFilterEngine.isTransientFileName(fileName)) return false

            return !SyncFolderSelectionAlgebra.isRelativePathExcluded(rel, excludedRelativePrefixes)
        }

        private fun toRelative(rootPath: String, childPath: String): String {
            val normRoot = rootPath.replace('\\', '/').trimEnd('/')
            val normChild = childPath.replace('\\', '/')
            if (normChild == normRoot) return ""
            return normChild.removePrefix("$normRoot/").trim('/')
        }
    }
}
