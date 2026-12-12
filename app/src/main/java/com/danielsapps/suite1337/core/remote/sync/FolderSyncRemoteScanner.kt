package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.Locale

/** Walks a remote provider tree into [RemoteSyncFileEntry] rows, aborting on runaway folder counts. */
internal class FolderSyncRemoteScanner(private val maxRemoteDirs: Int) {

    suspend fun scanRemoteTree(
        provider: SyncStorageProvider,
        profile: SyncProfile,
        excludedRelativePrefixes: Set<String> = emptySet()
    ): RemoteScanSnapshot {
        val remoteRoot = profile.normalizedRemotePath
        val isImmich = provider.remoteServiceId == RemoteServiceId.IMMICH ||
            provider.providerId == ImmichSyncStorageProvider.PROVIDER_ID

        val existingDirs = LinkedHashSet<String>()
        val rootItems = try {
            collectProviderTree(provider, remoteRoot, isImmich, excludedRelativePrefixes, existingDirs)
        } catch (t: Throwable) {
            // If syncing a non-root remote subfolder that doesn't exist yet, check if provider root exists
            if (remoteRoot != "/" && isNotFoundError(t)) {
                val rootStat = runCatching { provider.statRemote("/") }.getOrNull()
                if (rootStat != null) {
                    return RemoteScanSnapshot(files = emptyList(), rootExists = false)
                }
            }
            throw t
        }
        existingDirs += remoteRoot

        val nomediaFolders = HashSet<String>()
        rootItems.forEach { item ->
            if (item.isFile && item.name.equals(".nomedia", ignoreCase = true)) {
                val parent = ExplorerPathUtils.normalizePath(
                    item.parentIdOrPath ?: ExplorerPathUtils.parentPath(item.path, "/") ?: "/"
                )
                nomediaFolders += parent
            }
        }

        val files = ArrayList<RemoteSyncFileEntry>(rootItems.size)
        for (item in rootItems) {
            if (!item.isFile || item.isTrashed) continue
            val relPath = toRemoteRelativePath(remoteRoot, item, isImmich) ?: continue
            val relParent = relPath.substringBeforeLast('/', "")
            if (relParent.isNotEmpty() && isRelativeExcluded(relParent, excludedRelativePrefixes)) continue
            val itemParent = ExplorerPathUtils.normalizePath(
                item.parentIdOrPath ?: ExplorerPathUtils.parentPath(item.path, "/") ?: "/"
            )
            existingDirs += itemParent
            val insideNomedia = item.name.equals(".nomedia", ignoreCase = true) ||
                isRemoteDirUnderNomedia(itemParent, nomediaFolders)
            val hidden = item.name.startsWith(".") ||
                relPath.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
            val targetKey = if (isImmich) {
                item.remoteId.ifBlank { item.path }
            } else {
                item.path
            }
            files += RemoteSyncFileEntry(
                relativePath = relPath,
                remotePath = item.path,
                remoteId = item.remoteId,
                remoteTargetKey = targetKey,
                sizeBytes = item.sizeBytes.coerceAtLeast(0L),
                lastModifiedMs = item.lastModifiedMs.coerceAtLeast(0L),
                mimeType = item.mimeType.ifBlank {
                    ExplorerPathUtils.guessMimeType(item.name, isDirectory = false)
                        .ifBlank { "application/octet-stream" }
                },
                sha1Hex = item.checksumSha1?.takeIf { it.isNotBlank() },
                checksumSha256 = item.checksumSha256?.takeIf { it.isNotBlank() },
                etagOrRevision = item.etagOrRevision?.takeIf { it.isNotBlank() },
                isHidden = hidden,
                insideNomediaFolder = insideNomedia
            )
        }

        return RemoteScanSnapshot(
            files = files.sortedBy { it.relativePath.lowercase(Locale.US) },
            rootExists = true,
            existingDirectories = existingDirs
        )
    }

    private suspend fun collectProviderTree(
        provider: SyncStorageProvider,
        remoteRoot: String,
        isImmich: Boolean,
        excludedRelativePrefixes: Set<String>,
        existingDirs: MutableSet<String>
    ): List<SyncRemoteItem> {
        val collected = ArrayList<SyncRemoteItem>()
        val seenKeys = HashSet<String>()
        val folderQueue = ArrayDeque<String>()
        val expandedFolders = HashSet<String>()
        val useNonRecursivePruneWalk = excludedRelativePrefixes.isNotEmpty()
        folderQueue.addLast(remoteRoot)

        while (folderQueue.isNotEmpty() && expandedFolders.size < maxRemoteDirs) {
            currentCoroutineContext().ensureActive()
            val dir = folderQueue.removeFirst()
            if (!expandedFolders.add(dir)) continue

            val dirRel = relativeDirFromRoot(remoteRoot, dir)
            if (dirRel.isNotEmpty() && isRelativeExcluded(dirRel, excludedRelativePrefixes)) {
                continue
            }
            existingDirs += ExplorerPathUtils.normalizePath(dir)

            var pageToken: String? = null
            do {
                currentCoroutineContext().ensureActive()
                val page = provider.listChangesOrChildren(
                    SyncListingRequest(
                        parentPathOrId = dir,
                        pageToken = pageToken,
                        pageSize = 500,
                        includeHidden = true,
                        recursive = !useNonRecursivePruneWalk
                    )
                )
                for (item in page.items) {
                    if (isImmich && remoteRoot == "/" && item.path.equals(ImmichSyncStorageProvider.ALBUMS_ROOT_PATH, ignoreCase = true)) {
                        continue
                    }
                    val itemRel = toRemoteRelativePath(remoteRoot, item, isImmich)
                    if (item.isFolder && !item.path.equals(dir, ignoreCase = true)) {
                        val isImmichAlbums = isImmich && item.path.startsWith(ImmichSyncStorageProvider.ALBUMS_ROOT_PATH, ignoreCase = true)
                        val folderExcluded = itemRel != null && isRelativeExcluded(itemRel, excludedRelativePrefixes)
                        if (!folderExcluded) {
                            existingDirs += ExplorerPathUtils.normalizePath(item.path)
                        }
                        if (!isImmichAlbums && !folderExcluded && item.path !in expandedFolders) {
                            val prefix = if (item.path.endsWith("/")) item.path else "${item.path}/"
                            if (useNonRecursivePruneWalk || page.items.none { it.path.startsWith(prefix) && it.path != item.path }) {
                                folderQueue.addLast(item.path)
                            }
                        }
                    } else if (item.isFile) {
                        val parentRel = itemRel?.substringBeforeLast('/', "").orEmpty()
                        if (parentRel.isNotEmpty() && isRelativeExcluded(parentRel, excludedRelativePrefixes)) {
                            continue
                        }
                        val key = "${item.kind}:${item.path}:${item.remoteId}"
                        if (seenKeys.add(key)) {
                            collected += item
                        }
                    }
                }
                pageToken = page.nextPageToken?.takeIf { it.isNotBlank() }
            } while (pageToken != null)
        }
        if (folderQueue.isNotEmpty()) {
            throw IOException("Remote folder tree exceeds $maxRemoteDirs directories; aborting sync to prevent false deletions.")
        }
        return collected
    }

    private fun relativeDirFromRoot(remoteRoot: String, dirPath: String): String {
        val normRoot = ExplorerPathUtils.normalizePath(remoteRoot)
        val normDir = ExplorerPathUtils.normalizePath(dirPath)
        if (normDir == normRoot) return ""
        val prefix = if (normRoot == "/") "/" else "$normRoot/"
        return normDir.removePrefix(prefix).trim('/')
    }

    private fun isRelativeExcluded(rel: String, prefixes: Set<String>): Boolean {
        if (prefixes.isEmpty()) return false
        val norm = rel.trim().replace('\\', '/').trim('/')
        return prefixes.any { raw ->
            val p = raw.trim().replace('\\', '/').trim('/')
            p.isNotEmpty() && (norm.equals(p, ignoreCase = true) || norm.startsWith("$p/", ignoreCase = true))
        }
    }
}
