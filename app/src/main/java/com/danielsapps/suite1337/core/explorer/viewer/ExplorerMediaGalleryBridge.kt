package com.danielsapps.suite1337.core.explorer.viewer

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * `O(1)` in-memory session bridge connecting `ExplorerScreen` directly to Gallery's
 * `MediaViewerScreen` for 45,000–100,000+ item folders.
 *
 * Retains ONLY the active folder's `List<ExplorerNode>` reference + a compact primitive
 * [IntArray] of visual-media indices (`~180 KB` for 45,000 photos) instead of copying 45,000
 * `ExplorerNode`s, `GalleryMediaItem`s, or URI strings on launch.
 */
object ExplorerMediaGalleryBridge {
    const val SESSION_SCHEME_PREFIX = "explorer_session:"
    private const val MAX_ACTIVE_SESSIONS = 4

    private val RAW_EXTENSIONS = setOf(
        "dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "pef", "srw", "rwl", "nrw"
    )
    private val ANIMATED_OR_MODERN_IMAGE_EXTENSIONS = setOf(
        "gif", "webp", "apng", "avif", "heic", "heif", "jpg", "jpeg", "png", "bmp", "jxl", "tif", "tiff", "psd", "qoi", "ico", "svg"
    )
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "3g2", "ts", "m2ts", "mts", "flv", "wmv", "mpg", "mpeg", "ogv", "asf", "vob"
    )

    data class ExplorerViewerReturnOutcome(
        val sourceTabId: String,
        val mountId: String,
        val normalizedFolderPath: String,
        val lastViewedEntryName: String?,
        val removedEntryNames: Set<String>,
        val folderMutated: Boolean = false,
        val mutatedEntries: Map<String, ExplorerNode> = emptyMap()
    )

    class ExplorerViewerSession(
        val sessionId: String,
        val sourceTabId: String,
        val mountId: String,
        val folderPath: String,
        val folderEntries: List<ExplorerNode>,
        val visualIndices: IntArray,
        initialIndex: Int,
        val hasNomediaSentinel: Boolean,
        val createdAtMs: Long = System.currentTimeMillis(),
        @Volatile var activeSortComparator: Comparator<ExplorerNode>? = null
    ) {
        @Volatile
        var initialIndex: Int = initialIndex

        @Volatile
        var lastViewedEntryName: String? = if (visualIndices.isNotEmpty()) {
            folderEntries[visualIndices[initialIndex.coerceIn(0, visualIndices.lastIndex)]].name
        } else null

        @Volatile
        var folderMutated: Boolean = false

        private val mutationLock = Any()
        @Volatile
        private var currentEntries: List<ExplorerNode> = folderEntries
        @Volatile
        private var currentVisualIndices: IntArray = visualIndices

        val mutatedEntries: MutableMap<String, ExplorerNode> =
            java.util.Collections.synchronizedMap(LinkedHashMap())

        val removedEntryNames: MutableSet<String> =
            java.util.Collections.synchronizedSet(LinkedHashSet())

        val nodes: List<ExplorerNode> = IndexedExplorerNodeList({ currentEntries }, { currentVisualIndices })
        val lazyMediaItems: List<GalleryMediaItem> = LazyExplorerGalleryItemList(
            { currentEntries }, { currentVisualIndices }, mountId, folderPath, hasNomediaSentinel
        )
        val initialItemId: String
            get() {
                val idxs = currentVisualIndices
                if (idxs.isEmpty()) return ""
                val entryIdx = idxs[initialIndex.coerceIn(0, idxs.lastIndex)]
                return nodeItemId(currentEntries[entryIdx])
            }

        internal fun reindexVisualIndices(
            newComparator: Comparator<ExplorerNode>,
            anchorEntryName: String? = null
        ) {
            synchronized(mutationLock) {
                activeSortComparator = newComparator
                val anchor = anchorEntryName ?: lastViewedEntryName
                val entries = currentEntries
                val copy = currentVisualIndices.copyOf()
                sortIntArrayByComparator(copy, entries, newComparator)
                currentVisualIndices = copy
                if (!anchor.isNullOrBlank() && copy.isNotEmpty()) {
                    val found = copy.indexOfFirst { entries[it].name == anchor }
                    if (found >= 0) initialIndex = found
                } else {
                    initialIndex = initialIndex.coerceIn(0, (copy.size - 1).coerceAtLeast(0))
                }
            }
        }

        internal fun applyEntryRemoval(entryName: String): Boolean {
            synchronized(mutationLock) {
                val entries = currentEntries
                val idxs = currentVisualIndices
                var keepCount = 0
                for (i in idxs.indices) {
                    if (entries[idxs[i]].name != entryName) keepCount++
                }
                if (keepCount == idxs.size) return false
                val next = IntArray(keepCount)
                var out = 0
                for (i in idxs.indices) {
                    val entryIdx = idxs[i]
                    if (entries[entryIdx].name != entryName) next[out++] = entryIdx
                }
                currentVisualIndices = next
                initialIndex = initialIndex.coerceIn(0, (next.size - 1).coerceAtLeast(0))
                return true
            }
        }

        internal fun applyEntryMutation(replacedName: String?, updatedNode: ExplorerNode) {
            synchronized(mutationLock) {
                val mutable = ArrayList(currentEntries)
                var idxs = currentVisualIndices
                val replaceIdx = if (!replacedName.isNullOrBlank()) {
                    mutable.indexOfFirst { it.name == replacedName }
                } else {
                    mutable.indexOfFirst { it.name == updatedNode.name }
                }
                if (replaceIdx >= 0) {
                    mutable[replaceIdx] = updatedNode
                } else {
                    val newEntryIdx = mutable.size
                    mutable.add(updatedNode)
                    if (isVisualMedia(updatedNode)) {
                        val copy = idxs.copyOf(idxs.size + 1)
                        copy[idxs.size] = newEntryIdx
                        idxs = copy
                    }
                }
                val comparator = activeSortComparator
                if (comparator != null && idxs.size > 1) {
                    val sortedCopy = idxs.copyOf()
                    sortIntArrayByComparator(sortedCopy, mutable, comparator)
                    idxs = sortedCopy
                }
                currentEntries = mutable
                currentVisualIndices = idxs
                mutatedEntries[updatedNode.name] = updatedNode
                folderMutated = true
            }
        }
    }

    private class IndexedExplorerNodeList(
        private val entriesProvider: () -> List<ExplorerNode>,
        private val indicesProvider: () -> IntArray
    ) : AbstractList<ExplorerNode>() {
        override val size: Int get() = indicesProvider().size
        override fun get(index: Int): ExplorerNode = entriesProvider()[indicesProvider()[index]]
    }

    private class LazyExplorerGalleryItemList(
        private val entriesProvider: () -> List<ExplorerNode>,
        private val indicesProvider: () -> IntArray,
        private val mountId: String,
        private val folderPath: String,
        private val hasNomedia: Boolean
    ) : AbstractList<GalleryMediaItem>() {
        override val size: Int get() = indicesProvider().size

        fun pageKey(page: Int): String? {
            val idxs = indicesProvider()
            return if (page in idxs.indices) entriesProvider()[idxs[page]].name else null
        }

        override fun get(index: Int): GalleryMediaItem {
            val node = entriesProvider()[indicesProvider()[index]]
            val uriStr = canonicalStreamUriFor(node)
            val parsedUri = uriParserOverrideForTest?.invoke(uriStr)
                ?: runCatching { Uri.parse(uriStr) }.getOrNull()
                ?: Uri.fromFile(File(node.path))
            val ext = node.extension
            val isVid = isVisualVideo(node)
            val family = node.mediaFamily ?: if (isVid) MediaFamily.VIDEO else MediaFamily.IMAGE
            val modMs = GallerySortComparators.normalizeEpochMs(node.modifiedMs)
            return GalleryMediaItem(
                id = nodeItemId(node),
                mediaStoreId = null,
                uri = parsedUri,
                displayName = node.name,
                mimeType = node.mimeType,
                extension = ext,
                sizeBytes = node.sizeBytes.coerceAtLeast(0L),
                width = 0,
                height = 0,
                durationMs = 0L,
                dateModifiedSec = modMs / 1_000L,
                dateTakenMs = modMs,
                bucketId = mountId,
                bucketName = folderPath.trimEnd('/').substringAfterLast('/').ifBlank { mountId },
                relativePath = folderPath,
                isVideo = isVid,
                isHiddenFile = node.isHidden || hasNomedia,
                mediaFamily = family,
                dateModifiedMs = modMs
            )
        }
    }

    private val sessions = ConcurrentHashMap<String, ExplorerViewerSession>()
    private val returnOutcomes = ConcurrentHashMap<String, ExplorerViewerReturnOutcome>()
    private val _sessionRevisions = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val sessionRevisions: kotlinx.coroutines.flow.StateFlow<Long> = _sessionRevisions
    private val insertionOrder = ArrayDeque<String>()
    private val orderLock = Any()

    private fun outcomeKey(sourceTabId: String, mountId: String, folderPath: String): String =
        "$sourceTabId|$mountId|${ExplorerPathUtils.normalizePath(folderPath)}"

    private fun syncOutcome(session: ExplorerViewerSession) {
        if (session.sourceTabId.isBlank()) return
        val normFolder = ExplorerPathUtils.normalizePath(session.folderPath)
        val removedSnapshot = synchronized(session.removedEntryNames) {
            if (session.removedEntryNames.isEmpty()) emptySet() else LinkedHashSet(session.removedEntryNames)
        }
        val mutatedSnapshot = synchronized(session.mutatedEntries) {
            if (session.mutatedEntries.isEmpty()) emptyMap() else LinkedHashMap(session.mutatedEntries)
        }
        returnOutcomes[outcomeKey(session.sourceTabId, session.mountId, normFolder)] =
            ExplorerViewerReturnOutcome(
                sourceTabId = session.sourceTabId,
                mountId = session.mountId,
                normalizedFolderPath = normFolder,
                lastViewedEntryName = session.lastViewedEntryName,
                removedEntryNames = removedSnapshot,
                folderMutated = session.folderMutated || mutatedSnapshot.isNotEmpty(),
                mutatedEntries = mutatedSnapshot
            )
    }

    fun recordEntryMutated(sessionId: String?, replacedName: String?, updatedNode: ExplorerNode) {
        val session = getSession(sessionId) ?: return
        session.applyEntryMutation(replacedName, updatedNode)
        syncOutcome(session)
        _sessionRevisions.value = _sessionRevisions.value + 1L
    }

    fun recordPageSettled(sessionId: String?, item: GalleryMediaItem?) {
        val session = getSession(sessionId) ?: return
        val name = item?.displayName?.takeIf { it.isNotBlank() } ?: return
        session.lastViewedEntryName = name
        syncOutcome(session)
    }

    fun recordViewerClosing(sessionId: String?, currentItem: GalleryMediaItem?) {
        val session = getSession(sessionId) ?: return
        currentItem?.displayName?.takeIf { it.isNotBlank() }?.let {
            session.lastViewedEntryName = it
        }
        syncOutcome(session)
    }

    fun recordEntryRemoved(sessionId: String?, entryName: String?) {
        if (entryName.isNullOrBlank()) return
        val session = getSession(sessionId) ?: return
        session.removedEntryNames.add(entryName)
        session.applyEntryRemoval(entryName)
        syncOutcome(session)
        _sessionRevisions.value = _sessionRevisions.value + 1L
    }

    fun reindexSession(
        sessionId: String?,
        newComparator: Comparator<ExplorerNode>,
        anchorEntryName: String? = null
    ) {
        val session = getSession(sessionId) ?: return
        session.reindexVisualIndices(newComparator, anchorEntryName)
        syncOutcome(session)
        _sessionRevisions.value = _sessionRevisions.value + 1L
    }

    fun consumeReturnOutcome(
        sourceTabId: String,
        mountId: String,
        folderPath: String
    ): ExplorerViewerReturnOutcome? {
        if (sourceTabId.isBlank()) return null
        return returnOutcomes.remove(outcomeKey(sourceTabId, mountId, folderPath))
    }

    /** Returns `entry.name` directly for `HorizontalPager` keys without materializing [GalleryMediaItem] / `Uri`. */
    fun pageKeyOrNull(items: List<GalleryMediaItem>, page: Int): String? =
        (items as? LazyExplorerGalleryItemList)?.pageKey(page)

    fun classifyVisualMedia(
        fileName: String,
        extension: String? = null,
        mimeType: String? = null,
        isDirectory: Boolean = false
    ): MediaFamily? {
        if (isDirectory) return null
        val ext = extension?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.US)
            ?: fileName.substringAfterLast('.', "").trim().lowercase(Locale.US)
        if (ext.isNotEmpty()) {
            val spec = MediaFormatRegistry.fromExtension(ext)
            if (spec?.isImage == true || ext in RAW_EXTENSIONS || ext in ANIMATED_OR_MODERN_IMAGE_EXTENSIONS) {
                return MediaFamily.IMAGE
            }
            if (spec?.isVideo == true || ext in VIDEO_EXTENSIONS) {
                return MediaFamily.VIDEO
            }
        }
        val cleanMime = mimeType?.trim().orEmpty()
        return when {
            cleanMime.startsWith("image/", ignoreCase = true) -> MediaFamily.IMAGE
            cleanMime.startsWith("video/", ignoreCase = true) -> MediaFamily.VIDEO
            else -> null
        }
    }

    fun isVisualMedia(node: ExplorerNode): Boolean =
        !node.isDirectory && node.isVisualMedia && !node.name.endsWith(".1337layers", ignoreCase = true)

    fun isVisualImage(node: ExplorerNode): Boolean = !node.isDirectory && node.isVisualMedia && !node.isVideo

    fun isVisualVideo(node: ExplorerNode): Boolean = !node.isDirectory && node.isVideo

    fun isSessionScope(bucketId: String?): Boolean =
        bucketId != null && bucketId.startsWith(SESSION_SCHEME_PREFIX)

    /**
     * Converts an [ExplorerNode] into a safe playback [Uri], using `Uri.fromFile` for direct local
     * paths so filenames containing `#`, `?`, `%`, or spaces are percent-encoded instead of truncated.
     */
    fun toSafeMediaUri(node: ExplorerNode): Uri {
        if (node.providerType == ExplorerProviderType.LOCAL_DIRECT && node.path.startsWith("/")) {
            return Uri.fromFile(java.io.File(node.path))
        }
        return runCatching { Uri.parse(node.uriString) }.getOrElse { Uri.fromFile(java.io.File(node.path)) }
    }

    fun nodeItemId(node: ExplorerNode): String = "exp:${node.mountId}:${ExplorerPathUtils.normalizePath(node.path)}"

    fun canonicalStreamUriFor(node: ExplorerNode): String {
        val normPath = ExplorerPathUtils.normalizePath(node.path)
        val encPath = encodePathSegments(normPath)
        val encMount = SmbUriAndHostResolver.encodeSingleUriSegment(node.mountId)
        return when (node.providerType) {
            ExplorerProviderType.CRYPTOMATOR -> "cryptomator://$encMount$encPath"
            ExplorerProviderType.SHIZUKU -> "shizuku://$encMount$encPath"
            ExplorerProviderType.ROOT -> "root://$encMount$encPath"
            ExplorerProviderType.ARCHIVE -> "archive://$encMount$encPath"
            ExplorerProviderType.LOCAL_DIRECT -> if (node.path.isNotBlank()) "file://$encPath" else node.uriString
            else -> {
                val scheme = RemoteStreamUri.schemeFor(node.providerType)
                    ?: node.providerType.name.lowercase(Locale.US)
                "$scheme://$encMount$encPath"
            }
        }
    }

    private fun encodePathSegments(normPath: String): String =
        if (normPath == "/") "/" else normPath.split('/').joinToString("/") { seg ->
            if (seg.isEmpty()) seg else SmbUriAndHostResolver.encodeSingleUriSegment(seg)
        }

    fun isExplorerCustomStreamUri(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        val lower = uriString.lowercase(Locale.US)
        return lower.startsWith("smb://") ||
            lower.startsWith("sftp://") ||
            lower.startsWith("ftps://") ||
            lower.startsWith("webdav://") ||
            lower.startsWith("nextcloud://") ||
            lower.startsWith("cloud://") ||
            lower.startsWith("s3://") ||
            lower.startsWith("gdrive://") ||
            lower.startsWith("dropbox://") ||
            lower.startsWith("onedrive://") ||
            lower.startsWith("box://") ||
            lower.startsWith("cryptomator://") ||
            lower.startsWith("shizuku://") ||
            lower.startsWith("root://") ||
            lower.startsWith("archive://")
    }

    fun parseCustomStreamUri(uriString: String): Pair<String, String>? {
        val schemeSep = uriString.indexOf("://")
        if (schemeSep <= 0) return null
        val rest = uriString.substring(schemeSep + 3)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val mountId = SmbUriAndHostResolver.decodeSingleUriSegment(rest.substring(0, slash))
        val decodedSegments = rest.substring(slash).split('/').map { SmbUriAndHostResolver.decodeSingleUriSegment(it) }
        val path = ExplorerPathUtils.normalizePath(decodedSegments.joinToString("/"))
        return mountId to path
    }

    /**
     * Registers a viewer session referencing [folderNodes] directly plus a compact primitive
     * [IntArray] of visual-media indices (`0` copied `ExplorerNode`s, `0` eager `Uri` strings).
     */
    fun createSession(
        sourceTabId: String,
        mountId: String,
        folderPath: String,
        folderNodes: List<ExplorerNode>,
        tappedNode: ExplorerNode,
        hasNomediaSentinel: Boolean,
        sortComparator: Comparator<ExplorerNode>? = null,
        alreadySorted: Boolean = true
    ): ExplorerViewerSession? {
        if (!isVisualMedia(tappedNode)) return null
        var count = 0
        for (i in folderNodes.indices) {
            if (isVisualMedia(folderNodes[i])) count++
        }
        if (count == 0) return null
        val indices = IntArray(count)
        var out = 0
        for (i in folderNodes.indices) {
            if (isVisualMedia(folderNodes[i])) {
                indices[out++] = i
            }
        }
        if (sortComparator != null && !alreadySorted && indices.size > 1) {
            sortIntArrayByComparator(indices, folderNodes, sortComparator)
        }
        var initialIdx = 0
        val tappedName = tappedNode.name
        val tappedMount = tappedNode.mountId
        val tappedParent = tappedNode.parentPath
        val tappedStreamUri = canonicalStreamUriFor(tappedNode)
        for (i in indices.indices) {
            val n = folderNodes[indices[i]]
            if (n === tappedNode ||
                (n.name == tappedName && n.mountId == tappedMount && n.parentPath == tappedParent) ||
                canonicalStreamUriFor(n) == tappedStreamUri
            ) {
                initialIdx = i
                break
            }
        }
        val sessionId = "$SESSION_SCHEME_PREFIX${UUID.randomUUID()}"
        val session = ExplorerViewerSession(
            sessionId = sessionId,
            sourceTabId = sourceTabId,
            mountId = mountId,
            folderPath = folderPath,
            folderEntries = folderNodes,
            visualIndices = indices,
            initialIndex = initialIdx,
            hasNomediaSentinel = hasNomediaSentinel,
            activeSortComparator = sortComparator
        )
        synchronized(orderLock) {
            sessions[sessionId] = session
            syncOutcome(session)
            insertionOrder.addLast(sessionId)
            while (insertionOrder.size > MAX_ACTIVE_SESSIONS) {
                val evicted = insertionOrder.removeFirst()
                sessions.remove(evicted)
            }
        }
        return session
    }

    /** Zero-boxing stable bottom-up merge sort over primitive [IntArray] indices. */
    private fun sortIntArrayByComparator(
        indices: IntArray,
        entries: List<ExplorerNode>,
        comparator: Comparator<ExplorerNode>
    ) {
        val n = indices.size
        if (n <= 1) return
        val aux = IntArray(n)
        var width = 1
        while (width < n) {
            var left = 0
            while (left < n) {
                val mid = minOf(left + width, n)
                val right = minOf(left + 2 * width, n)
                if (mid < right) {
                    var i = left
                    var j = mid
                    var k = left
                    while (i < mid && j < right) {
                        if (comparator.compare(entries[indices[i]], entries[indices[j]]) <= 0) {
                            aux[k++] = indices[i++]
                        } else {
                            aux[k++] = indices[j++]
                        }
                    }
                    while (i < mid) aux[k++] = indices[i++]
                    while (j < right) aux[k++] = indices[j++]
                    System.arraycopy(aux, left, indices, left, right - left)
                }
                left += 2 * width
            }
            width *= 2
        }
    }

    fun getSession(sessionId: String?): ExplorerViewerSession? {
        if (sessionId.isNullOrBlank()) return null
        val found = sessions[sessionId] ?: return null
        synchronized(orderLock) {
            if (insertionOrder.remove(sessionId)) insertionOrder.addLast(sessionId)
        }
        return found
    }

    fun releaseSession(sessionId: String?) {
        if (sessionId.isNullOrBlank()) return
        synchronized(orderLock) {
            sessions.remove(sessionId)?.let(::syncOutcome)
            insertionOrder.remove(sessionId)
        }
    }

    fun evictSessionsMatchingPrefix(sourceTabIdPrefix: String) {
        if (sourceTabIdPrefix.isBlank()) return
        synchronized(orderLock) {
            val matching = sessions.entries
                .filter { it.value.sourceTabId.startsWith(sourceTabIdPrefix) }
                .map { it.key }
            for (sessionId in matching) {
                sessions.remove(sessionId)
                insertionOrder.remove(sessionId)
            }
            returnOutcomes.keys
                .filter { it.startsWith("$sourceTabIdPrefix|") || it.startsWith(sourceTabIdPrefix) }
                .forEach { returnOutcomes.remove(it) }
        }
    }

    internal var uriParserOverrideForTest: ((String) -> Uri)? = null

    fun clearAllForTest() {
        uriParserOverrideForTest = null
        synchronized(orderLock) {
            sessions.clear()
            returnOutcomes.clear()
            insertionOrder.clear()
        }
    }
}
