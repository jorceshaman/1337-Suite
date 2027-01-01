package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * In-memory lockstep session bridge passing a Gallery screen's **exact already-sorted,
 * already-filtered media-only list** (excluding leading subfolder tiles) into
 * `MediaViewerScreen` / `MediaViewerViewModel` so `HorizontalPager` swipe order matches the grid
 * 1:1 without being overwritten by default-sorted or unsorted MediaStore queries.
 */
object GalleryViewerSessionBridge {
    const val CUSTOM_SESSION_PREFIX = "gallery_session:"
    private const val MAX_ACTIVE_SESSIONS = 6

    fun isSessionScope(bucketId: String?): Boolean =
        bucketId != null && bucketId.startsWith(CUSTOM_SESSION_PREFIX)

    data class GalleryViewerSession(
        val sessionKey: String,
        val sessionToken: String = UUID.randomUUID().toString(),
        val sourceScopeKey: String,
        val items: List<GalleryMediaItem>,
        val initialIndex: Int,
        val initialUri: String,
        val initialItemId: String,
        val sortOption: GallerySortOption,
        val mediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        val searchQuery: String = "",
        val isCustomCollection: Boolean = false,
        val containsHiddenItems: Boolean = false,
        val lanBucketIds: Set<String> = emptySet(),
        val hasRemoteStreamItems: Boolean = false
    )

    private val sessions = ConcurrentHashMap<String, GalleryViewerSession>()
    private val pendingSeekByUri = ConcurrentHashMap<String, Long>()
    private val insertionOrder = ArrayDeque<String>()

    fun postPendingSeekTimestampMs(uriString: String, timestampMs: Long) {
        if (uriString.isNotBlank() && timestampMs > 0L) {
            pendingSeekByUri[uriString] = timestampMs
        }
    }

    fun consumePendingSeekTimestampMs(uriString: String): Long? =
        if (uriString.isBlank()) null else pendingSeekByUri.remove(uriString)
    private val lock = Any()
    private val _revisions = MutableStateFlow(0L)

    fun publishSession(
        sessionKey: String,
        sourceScopeKey: String,
        items: List<GalleryMediaItem>,
        tappedItemUri: String,
        tappedItemId: String,
        sortOption: GallerySortOption,
        mediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = "",
        isCustomCollection: Boolean = false
    ): GalleryViewerSession {
        val snapshot = items.toList()
        val resolvedIdx = resolveIndex(snapshot, tappedItemUri, tappedItemId)
        val anchor = snapshot.getOrNull(resolvedIdx)
        val containsHidden = snapshot.any {
            it.isHiddenFile || it.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)
        }
        val lanBuckets = snapshot.asSequence()
            .filter { it.isLanItem }
            .map { it.bucketId }
            .toCollection(LinkedHashSet())
        val hasRemoteStreams = snapshot.any {
            ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(safeUri(it))
        }
        val session = GalleryViewerSession(
            sessionKey = sessionKey,
            sourceScopeKey = sourceScopeKey,
            items = snapshot,
            initialIndex = resolvedIdx,
            initialUri = anchor?.let(::safeUri) ?: tappedItemUri,
            initialItemId = anchor?.id ?: tappedItemId,
            sortOption = sortOption,
            mediaFilter = mediaFilter,
            searchQuery = searchQuery,
            isCustomCollection = isCustomCollection,
            containsHiddenItems = containsHidden,
            lanBucketIds = lanBuckets,
            hasRemoteStreamItems = hasRemoteStreams
        )
        synchronized(lock) {
            sessions[sessionKey] = session
            insertionOrder.remove(sessionKey)
            insertionOrder.addLast(sessionKey)
            while (insertionOrder.size > MAX_ACTIVE_SESSIONS) {
                val evicted = insertionOrder.removeFirst()
                sessions.remove(evicted)
            }
            _revisions.value = _revisions.value + 1L
        }
        return session
    }

    fun createCustomCollectionSession(
        sourceScopeKey: String,
        items: List<GalleryMediaItem>,
        tappedItemUri: String,
        tappedItemId: String,
        sortOption: GallerySortOption,
        searchQuery: String = ""
    ): GalleryViewerSession = publishSession(
        sessionKey = "$CUSTOM_SESSION_PREFIX${UUID.randomUUID()}",
        sourceScopeKey = sourceScopeKey,
        items = items,
        tappedItemUri = tappedItemUri,
        tappedItemId = tappedItemId,
        sortOption = sortOption,
        mediaFilter = GalleryMediaFilter.ALL,
        searchQuery = searchQuery,
        isCustomCollection = true
    )

    fun getSession(sessionKey: String?): GalleryViewerSession? {
        if (sessionKey.isNullOrBlank()) return null
        val found = sessions[sessionKey] ?: return null
        synchronized(lock) {
            if (insertionOrder.remove(sessionKey)) {
                insertionOrder.addLast(sessionKey)
            }
        }
        return found
    }

    fun observeSessionItems(
        sessionKey: String,
        expectedToken: String
    ): Flow<List<GalleryMediaItem>?> = _revisions.map {
        val current = sessions[sessionKey]
        if (current != null && current.sessionToken == expectedToken) current.items else null
    }

    fun updateSessionItems(
        sessionKey: String,
        expectedToken: String,
        updatedItems: List<GalleryMediaItem>,
        sortOption: GallerySortOption? = null
    ) {
        synchronized(lock) {
            val current = sessions[sessionKey] ?: return
            if (current.sessionToken != expectedToken) return
            val nextSort = sortOption ?: current.sortOption
            val sorted = if (sortOption != null) {
                GallerySortComparators.sortMediaItems(updatedItems, sortOption)
            } else {
                updatedItems.toList()
            }
            sessions[sessionKey] = current.copy(
                items = sorted,
                sortOption = nextSort,
                containsHiddenItems = sorted.any {
                    it.isHiddenFile || it.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)
                },
                lanBucketIds = sorted.asSequence()
                    .filter { it.isLanItem }
                    .map { it.bucketId }
                    .toCollection(LinkedHashSet()),
                hasRemoteStreamItems = sorted.any {
                    ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(safeUri(it))
                }
            )
            _revisions.value = _revisions.value + 1L
        }
    }

    fun removeItem(
        sessionKey: String,
        itemId: String,
        itemUri: String? = null
    ) {
        synchronized(lock) {
            val current = sessions[sessionKey] ?: return
            val next = current.items.filterNot { item ->
                item.id == itemId || (!itemUri.isNullOrBlank() && safeUri(item) == itemUri)
            }
            if (next.size == current.items.size) return
            sessions[sessionKey] = current.copy(
                items = next,
                initialIndex = current.initialIndex.coerceIn(0, (next.size - 1).coerceAtLeast(0))
            )
            _revisions.value = _revisions.value + 1L
        }
    }

    fun releaseSession(sessionKey: String?, expectedToken: String?) {
        if (sessionKey.isNullOrBlank() || expectedToken.isNullOrBlank()) return
        synchronized(lock) {
            val current = sessions[sessionKey] ?: return
            if (current.sessionToken != expectedToken) return
            sessions.remove(sessionKey)
            insertionOrder.remove(sessionKey)
            _revisions.value = _revisions.value + 1L
        }
    }

    fun clearAllForTest() {
        synchronized(lock) {
            sessions.clear()
            pendingSeekByUri.clear()
            insertionOrder.clear()
            _revisions.value = _revisions.value + 1L
        }
    }

    private fun resolveIndex(
        items: List<GalleryMediaItem>,
        tappedItemUri: String,
        tappedItemId: String
    ): Int {
        if (items.isEmpty()) return 0
        if (tappedItemUri.isNotBlank()) {
            val byUri = items.indexOfFirst { safeUri(it) == tappedItemUri }
            if (byUri >= 0) return byUri
        }
        if (tappedItemId.isNotBlank()) {
            val byId = items.indexOfFirst { it.id == tappedItemId }
            if (byId >= 0) return byId
        }
        return 0
    }

    private fun safeUri(item: GalleryMediaItem): String =
        runCatching { item.uri.toString() }.getOrNull().orEmpty()
}
