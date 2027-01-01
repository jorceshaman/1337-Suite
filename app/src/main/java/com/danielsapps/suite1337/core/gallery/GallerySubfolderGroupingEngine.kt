package com.danielsapps.suite1337.core.gallery

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryFolderMeta
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryIds
import java.util.Locale

/**
 * Pure index translation helper for `FolderDetailScreen` when direct child subfolders are
 * rendered as the leading `0 until S` single-column grid cells inside the same `LazyVerticalGrid`
 * or `LazyVerticalStaggeredGrid` as media items.
 */
object FolderDetailGridIndexMapper {
    const val SUBFOLDER_KEY_PREFIX = "subfolder_tile:"

    fun leadingSubfolderTileCount(
        childFoldersCount: Int,
        layout: FolderDetailSubfolderLayout
    ): Int = if (layout == FolderDetailSubfolderLayout.TOP_GRID_TILES) {
        childFoldersCount.coerceAtLeast(0)
    } else {
        0
    }

    /** Maps a combined grid index to a `0`-based media index, or `null` for subfolder tiles. */
    fun gridIndexToMediaIndex(
        gridIndex: Int,
        leadingSubfolderCount: Int,
        mediaCount: Int
    ): Int? {
        val safeLeading = leadingSubfolderCount.coerceAtLeast(0)
        if (gridIndex < safeLeading) return null
        val mediaIdx = gridIndex - safeLeading
        return if (mediaIdx in 0 until mediaCount.coerceAtLeast(0)) mediaIdx else null
    }

    fun mediaIndexToGridIndex(
        mediaIndex: Int,
        leadingSubfolderCount: Int
    ): Int = leadingSubfolderCount.coerceAtLeast(0) + mediaIndex.coerceAtLeast(0)

    fun totalGridSlotCount(
        mediaCount: Int,
        leadingSubfolderCount: Int
    ): Int = leadingSubfolderCount.coerceAtLeast(0) + mediaCount.coerceAtLeast(0)

    fun subfolderGridKey(bucketId: String): String = "$SUBFOLDER_KEY_PREFIX$bucketId"

    fun isSubfolderGridKey(key: Any?): Boolean =
        key is String && key.startsWith(SUBFOLDER_KEY_PREFIX)
}

/**
 * Unified pure-JVM subfolder depth grouping engine across `Main`, `Hidden` (`.nomedia`), and
 * `LAN` gallery folders.
 *
 * - Measures `relativeDepth` relative to each registered `LAN` `canonicalRootUri`
 *   (`includeSubfolders == false` clamps that root to `depth 0`) and relative to top-level
 *   storage root segments for `Main` and `Hidden`.
 * - At `maxDepth = D` (`0..3`):
 *   - Nodes at `relativeDepth < D` appear on `GalleryScreen` strictly with `directMediaCount`
 *     only when `directMediaCount > 0` (or when a `depth == 0` root has `0` child folders).
 *   - Nodes at `relativeDepth == D` are emitted as rolled-up cards (even when `directMediaCount == 0`
 *     if they hold `depth > D` media descendants), accumulating `itemCount = direct + sum(descendants)`,
 *     `groupedSubfolderCount`, and inheriting fallback cover media from the first folded descendant.
 *   - Nodes at `relativeDepth > D` are folded into their depth-`D` ancestor and exposed via
 *     `childrenByParent` / `parentByChild` for unlimited drill-down inside `FolderDetailScreen`.
 * - When `collapseNestedSubfolders == false`, returns all folders flat across all sections.
 */
object GallerySubfolderGroupingEngine {
    const val TREE_MAIN_PREFIX = "${FolderRollup.VIRTUAL_PREFIX}TREE__:main:"
    const val TREE_HIDDEN_PREFIX = "hidden:${FolderRollup.VIRTUAL_PREFIX}TREE__:"

    /**
     * Applies depth-aware tree grouping to local folders after `USER_GROUP` and `SYSTEM_TONES`
     * rollups have run, preserving those groups' `childrenByParent` and `parentByChild` maps.
     */
    fun applyLocalRollupWithDepth(
        baseRollup: FolderRollupResult,
        collapseNestedSubfolders: Boolean,
        maxDepth: Int,
        uriParser: (String) -> Uri = { Uri.EMPTY }
    ): FolderRollupResult {
        if (!collapseNestedSubfolders) return baseRollup
        val depthGrouped = group(
            folders = baseRollup.topLevel,
            collapseNestedSubfolders = true,
            maxDepth = maxDepth,
            uriParser = uriParser
        )
        val mergedChildren = LinkedHashMap<String, List<GalleryFolder>>(
            baseRollup.childrenByParent.size + depthGrouped.childrenByParent.size
        )
        mergedChildren.putAll(baseRollup.childrenByParent)
        depthGrouped.childrenByParent.forEach { (parentId, kids) ->
            mergedChildren[parentId] = kids
        }
        val mergedParents = LinkedHashMap<String, String>(
            baseRollup.parentByChild.size + depthGrouped.parentByChild.size
        )
        mergedParents.putAll(baseRollup.parentByChild)
        mergedParents.putAll(depthGrouped.parentByChild)
        return FolderRollupResult(
            topLevel = depthGrouped.topLevel,
            childrenByParent = mergedChildren,
            parentByChild = mergedParents
        )
    }

    fun group(
        folders: List<GalleryFolder>,
        collapseNestedSubfolders: Boolean,
        maxDepth: Int = 1,
        uriParser: (String) -> Uri = { Uri.EMPTY }
    ): FolderRollupResult {
        if (!collapseNestedSubfolders || folders.isEmpty()) {
            return FolderRollupResult(folders, emptyMap(), emptyMap())
        }
        val safeMaxDepth = maxDepth.coerceIn(0, 3)

        val passthrough = ArrayList<GalleryFolder>()
        val trees = LinkedHashMap<String, TreeBucket>()

        for (folder in folders) {
            if (isPassthroughFolder(folder)) {
                passthrough.add(folder)
                continue
            }
            val meta = folder.lanMeta
            if (meta != null && folder.isLanFolder) {
                val treeKey = "lan:${meta.registrationFolderId}"
                val bucket = trees.getOrPut(treeKey) {
                    TreeBucket(kind = TreeKind.LAN, rootKey = treeKey, lanTemplateMeta = meta)
                }
                val subSegs = if (!meta.includeSubfolders) {
                    emptyList()
                } else {
                    FolderRollup.normalizedSegments(LanGalleryIds.parseSubPath(folder.bucketId))
                }
                if (!meta.includeSubfolders) {
                    // Clamped root keeps its card untouched at depth 0.
                    passthrough.add(folder)
                } else {
                    bucket.insert(subSegs, folder)
                }
            } else {
                val isHidden = folder.isHiddenFolder || folder.hasNomedia || folder.bucketId.startsWith("hidden:")
                val segs = FolderRollup.normalizedSegments(folder.relativePath)
                    .ifEmpty { listOf(folder.displayName.ifBlank { folder.bucketId }) }
                val rootLower = segs.first().lowercase(Locale.US)
                val kind = if (isHidden) TreeKind.HIDDEN else TreeKind.MAIN
                val treeKey = "${if (isHidden) "hidden" else "main"}:$rootLower"
                val bucket = trees.getOrPut(treeKey) { TreeBucket(kind = kind, rootKey = treeKey) }
                // For Main/Hidden, root segment is depth 0 so its subfolders are depth 1, 2, 3...
                bucket.insert(segs.drop(1), folder, rootDisplaySegment = segs.first())
            }
        }

        val topLevel = ArrayList<GalleryFolder>(folders.size)
        topLevel.addAll(passthrough)
        val childrenByParent = LinkedHashMap<String, List<GalleryFolder>>()
        val parentByChild = LinkedHashMap<String, String>()

        for (bucket in trees.values) {
            processTree(
                bucket = bucket,
                maxDepth = safeMaxDepth,
                uriParser = uriParser,
                outTopLevel = topLevel,
                outChildrenByParent = childrenByParent,
                outParentByChild = parentByChild
            )
        }

        return FolderRollupResult(
            topLevel = topLevel,
            childrenByParent = childrenByParent,
            parentByChild = parentByChild
        )
    }

    private fun isPassthroughFolder(folder: GalleryFolder): Boolean =
        folder.isVirtualFavorites ||
            folder.rollupKind == RollupKind.SYSTEM_TONES ||
            folder.rollupKind == RollupKind.USER_GROUP ||
            folder.isPinned

    private enum class TreeKind { MAIN, HIDDEN, LAN }

    private class TrieNode(
        val segment: String,
        val depth: Int,
        val pathSegments: List<String>
    ) {
        var ownFolder: GalleryFolder? = null
        val children = LinkedHashMap<String, TrieNode>()
        val subPath: String get() = pathSegments.joinToString("/")
        val lowerPathKey: String get() = pathSegments.joinToString("/") { it.lowercase(Locale.US) }
    }

    private class TreeBucket(
        val kind: TreeKind,
        val rootKey: String,
        val lanTemplateMeta: LanGalleryFolderMeta? = null
    ) {
        var rootDisplaySegment: String = lanTemplateMeta?.let {
            ExplorerPathUtils.normalizePath(it.rootUri).trimEnd('/').substringAfterLast('/')
        }.orEmpty()
        var rootNode: TrieNode = TrieNode(
            segment = rootDisplaySegment,
            depth = 0,
            pathSegments = emptyList()
        )
        private var rootInitialized = false

        fun insert(
            relativeSegments: List<String>,
            folder: GalleryFolder,
            rootDisplaySegment: String? = null
        ) {
            if (!rootInitialized && !rootDisplaySegment.isNullOrBlank()) {
                this.rootDisplaySegment = rootDisplaySegment
                rootNode = TrieNode(
                    segment = rootDisplaySegment,
                    depth = 0,
                    pathSegments = listOf(rootDisplaySegment)
                )
                rootInitialized = true
            } else if (!rootInitialized) {
                if (relativeSegments.isEmpty()) {
                    this.rootDisplaySegment = folder.displayName
                }
                rootInitialized = true
            }

            var cursor = rootNode
            for ((idx, seg) in relativeSegments.withIndex()) {
                val lower = seg.lowercase(Locale.US)
                val existing = cursor.children[lower]
                cursor = if (existing != null) {
                    existing
                } else {
                    val nextPath = if (kind == TreeKind.LAN) {
                        cursor.pathSegments + seg
                    } else {
                        cursor.pathSegments + seg
                    }
                    TrieNode(segment = seg, depth = idx + 1, pathSegments = nextPath).also {
                        cursor.children[lower] = it
                    }
                }
            }
            cursor.ownFolder = folder
        }
    }

    private fun processTree(
        bucket: TreeBucket,
        maxDepth: Int,
        uriParser: (String) -> Uri,
        outTopLevel: MutableList<GalleryFolder>,
        outChildrenByParent: MutableMap<String, List<GalleryFolder>>,
        outParentByChild: MutableMap<String, String>
    ) {
        val foldedCardCache = HashMap<TrieNode, GalleryFolder>()
        val descendantsCache = HashMap<TrieNode, List<GalleryFolder>>()

        fun mediaDescendantsOf(node: TrieNode): List<GalleryFolder> {
            descendantsCache[node]?.let { return it }
            val result = ArrayList<GalleryFolder>()
            for (child in node.children.values) {
                child.ownFolder?.takeIf { it.itemCount > 0 || it.isLanFolder }?.let { result.add(it) }
                result.addAll(mediaDescendantsOf(child))
            }
            descendantsCache[node] = result
            return result
        }

        fun resolveBucketId(node: TrieNode): String {
            node.ownFolder?.let { return it.bucketId }
            return when (bucket.kind) {
                TreeKind.LAN -> {
                    val regId = bucket.lanTemplateMeta!!.registrationFolderId
                    LanGalleryIds.albumBucketId(regId, node.subPath)
                }
                TreeKind.HIDDEN -> {
                    val derivedAbs = deriveHiddenAncestorAbsPath(node)
                    if (derivedAbs != null) {
                        "hidden:$derivedAbs"
                    } else {
                        "$TREE_HIDDEN_PREFIX${node.lowerPathKey}"
                    }
                }
                TreeKind.MAIN -> "$TREE_MAIN_PREFIX${node.lowerPathKey}"
            }
        }

        fun buildRolledCard(node: TrieNode): GalleryFolder {
            foldedCardCache[node]?.let { return it }
            val own = node.ownFolder
            val descendants = mediaDescendantsOf(node)
            val totalCount = (own?.itemCount ?: 0) + descendants.sumOf { it.itemCount }
            val allContributing = buildList(descendants.size + 1) {
                if (own != null && own.itemCount > 0) add(own)
                addAll(descendants)
            }
            val fallbackCover = firstVisualCover(allContributing) ?: own ?: descendants.firstOrNull()
            val latestModMs = allContributing.maxOfOrNull { it.effectiveLatestModifiedMs }
                ?: own?.effectiveLatestModifiedMs
                ?: 0L
            val totalSize = (own?.totalSizeBytes ?: 0L).coerceAtLeast(0L) +
                descendants.sumOf { it.totalSizeBytes.coerceAtLeast(0L) }
            val tags = allContributing.flatMapTo(LinkedHashSet()) { it.effectiveTags }.ifEmpty {
                own?.effectiveTags ?: setOf(FolderMediaTag.MIXED)
            }
            val bucketId = resolveBucketId(node)
            val displayName = own?.displayName?.takeIf { it.isNotBlank() }
                ?: node.segment.ifBlank {
                    bucket.lanTemplateMeta?.serverDisplayName?.takeIf { it.isNotBlank() } ?: bucket.rootKey
                }
            val relPath = own?.relativePath?.takeIf { it.isNotBlank() } ?: when (bucket.kind) {
                TreeKind.LAN -> {
                    val meta = bucket.lanTemplateMeta!!
                    val parentRel = node.pathSegments.dropLast(1).joinToString("/")
                    if (parentRel.isBlank()) meta.serverBadgeText else "$parentRel • ${meta.serverBadgeText}"
                }
                else -> node.pathSegments.joinToString("/") + "/"
            }
            val lanMeta = own?.lanMeta ?: bucket.lanTemplateMeta?.let { tpl ->
                val baseRootPath = deriveLanRootRemotePath(tpl, descendants)
                val albumRemotePath = if (node.subPath.isBlank()) {
                    baseRootPath
                } else {
                    ExplorerPathUtils.normalizePath("${baseRootPath.trimEnd('/')}/${node.subPath}")
                }
                tpl.copy(
                    albumRemotePath = albumRemotePath,
                    childSubfolderCount = node.children.size,
                    isOfflineCached = descendants.any { it.lanMeta?.isOfflineCached == true }
                )
            }
            val useOwnCover = own != null && (own.hasCustomCover || own.itemCount > 0)
            val coverUri = if (useOwnCover) own.coverUri else (fallbackCover?.coverUri ?: uriParser(""))
            val coverIsVideo = if (useOwnCover) own.coverIsVideo else (fallbackCover?.coverIsVideo ?: false)
            val coverThumbReq = if (useOwnCover) own.explorerThumbRequest else fallbackCover?.explorerThumbRequest
            val allHidden = when (bucket.kind) {
                TreeKind.HIDDEN -> true
                TreeKind.LAN -> false
                TreeKind.MAIN -> allContributing.isNotEmpty() && allContributing.all { it.isHiddenFolder }
            }
            val anyNomedia = bucket.kind == TreeKind.HIDDEN || allContributing.any { it.hasNomedia || it.isHiddenFolder }
            val card = GalleryFolder(
                bucketId = bucketId,
                displayName = displayName,
                relativePath = relPath,
                coverUri = coverUri,
                coverIsVideo = coverIsVideo,
                itemCount = totalCount,
                latestModifiedSec = latestModMs / 1_000L,
                isHiddenFolder = allHidden,
                mediaTag = if (own?.isManualTag == true) own.mediaTag else FolderMediaClassifier.resolvePrimaryTag(tags),
                isManualTag = own?.isManualTag ?: false,
                mediaTags = if (own?.isManualTag == true) own.mediaTags else tags,
                isPinned = own?.isPinned ?: false,
                isProtected = own?.isProtected ?: false,
                isVirtualFavorites = false,
                hasCustomCover = own?.hasCustomCover ?: false,
                rollupKind = if (descendants.isNotEmpty()) RollupKind.TREE else (own?.rollupKind ?: RollupKind.NONE),
                memberBucketIds = descendants.map { it.bucketId }.distinct(),
                hasNomedia = anyNomedia,
                categoryType = own?.categoryType ?: FolderMediaClassifier.categoryFromTag(FolderMediaClassifier.resolvePrimaryTag(tags)),
                isManualCategory = own?.isManualCategory ?: false,
                lanMeta = lanMeta,
                explorerThumbRequest = coverThumbReq,
                groupedSubfolderCount = descendants.size,
                totalSizeBytes = totalSize,
                latestModifiedMs = latestModMs
            )
            foldedCardCache[node] = card
            return card
        }

        // Populate direct childrenByParent & parentByChild links for every level inside FolderDetailScreen.
        fun populateHierarchy(node: TrieNode) {
            if (node.children.isEmpty()) return
            val parentId = resolveBucketId(node)
            val childCards = node.children.values.map { child ->
                populateHierarchy(child)
                val childCard = buildRolledCard(child)
                outParentByChild[childCard.bucketId] = parentId
                childCard
            }
            outChildrenByParent[parentId] = childCards
        }

        fun collectTopLevel(node: TrieNode) {
            val own = node.ownFolder
            val directCount = own?.itemCount ?: 0
            val descendants = mediaDescendantsOf(node)
            when {
                node.depth < maxDepth -> {
                    val hasAnyChild = node.children.isNotEmpty()
                    if (directCount > 0 || (node.depth == 0 && !hasAnyChild && own != null)) {
                        // Emit direct card strictly with its own direct media count (children appear separately).
                        outTopLevel.add(own!!.copy(groupedSubfolderCount = 0))
                    }
                    node.children.values.forEach(::collectTopLevel)
                }
                node.depth == maxDepth -> {
                    if (directCount > 0 || descendants.isNotEmpty()) {
                        outTopLevel.add(buildRolledCard(node))
                    } else if (own != null && node.depth == 0) {
                        outTopLevel.add(own)
                    }
                }
                else -> Unit
            }
        }

        populateHierarchy(bucket.rootNode)
        collectTopLevel(bucket.rootNode)
    }

    private fun firstVisualCover(folders: List<GalleryFolder>): GalleryFolder? {
        val nonAudio = folders.filter {
            it.mediaTag != FolderMediaTag.MUSIC &&
                it.mediaTag != FolderMediaTag.KEYGEN_TRACKERS &&
                it.mediaTag != FolderMediaTag.AUDIOBOOKS
        }
        return nonAudio.firstOrNull { it.explorerThumbRequest != null || it.coverUri != Uri.EMPTY }
            ?: nonAudio.firstOrNull()
            ?: folders.firstOrNull()
    }

    private fun deriveLanRootRemotePath(
        template: LanGalleryFolderMeta,
        descendants: List<GalleryFolder>
    ): String {
        val firstDesc = descendants.firstOrNull { it.lanMeta != null }
        val descMeta = firstDesc?.lanMeta
        if (firstDesc != null && descMeta != null) {
            val sub = LanGalleryIds.parseSubPath(firstDesc.bucketId).trim('/')
            val fullPath = ExplorerPathUtils.normalizePath(descMeta.albumRemotePath).trimEnd('/')
            if (sub.isNotEmpty() && fullPath.endsWith("/$sub", ignoreCase = true)) {
                return fullPath.dropLast(sub.length + 1).ifEmpty { "/" }
            }
        }
        return ExplorerPathUtils.normalizePath(template.albumRemotePath)
    }

    private fun deriveHiddenAncestorAbsPath(node: TrieNode): String? {
        fun findDescendantOwn(cur: TrieNode): Pair<GalleryFolder, Int>? {
            cur.children.values.forEach { child ->
                val f = child.ownFolder
                if (f != null && f.bucketId.startsWith("hidden:") && !f.bucketId.startsWith(TREE_HIDDEN_PREFIX)) {
                    val raw = f.bucketId.removePrefix("hidden:")
                    if (raw.startsWith("/")) return f to (child.depth - node.depth)
                }
                findDescendantOwn(child)?.let { return it }
            }
            return null
        }
        val (desc, hops) = findDescendantOwn(node) ?: return null
        var path = desc.bucketId.removePrefix("hidden:").trimEnd('/')
        repeat(hops) {
            val slash = path.lastIndexOf('/')
            if (slash <= 0) return null
            path = path.substring(0, slash)
        }
        return path.takeIf { it.startsWith("/") }
    }
}
