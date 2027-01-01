package com.danielsapps.suite1337.core.gallery

import java.util.Base64
import java.util.Locale

enum class RollupKind {
    NONE,
    SYSTEM_TONES,
    USER_GROUP,
    TREE
}

/** A user-created "Group Under Parent Card" bucket group (long-press folder action). */
data class UserFolderGroup(
    val name: String,
    val bucketIds: Set<String>
)

data class FolderRollupOptions(
    val collapseSystemAudio: Boolean = true,
    val collapseNestedTrees: Boolean = false,
    val userGroups: List<UserFolderGroup> = emptyList()
) {
    val isActive: Boolean
        get() = collapseSystemAudio || collapseNestedTrees || userGroups.isNotEmpty()
}

/**
 * @property topLevel cards shown in the main Folders View.
 * @property childrenByParent immediate child cards revealed only when a parent card is opened.
 * @property parentByChild parent card id for every folder tucked under a parent (breadcrumb source).
 */
data class FolderRollupResult(
    val topLevel: List<GalleryFolder>,
    val childrenByParent: Map<String, List<GalleryFolder>>,
    val parentByChild: Map<String, String>
) {
    /** Finds a card (top-level or nested child) by bucket id. */
    fun findCard(bucketId: String): GalleryFolder? =
        topLevel.firstOrNull { it.bucketId == bucketId }
            ?: childrenByParent.values.asSequence().flatten().firstOrNull { it.bucketId == bucketId }

    /** Parent chain from outermost ancestor to the direct parent of [bucketId]. */
    fun ancestorsOf(bucketId: String): List<String> {
        val chain = ArrayDeque<String>()
        var cursor = parentByChild[bucketId]
        var guard = 0
        while (cursor != null && guard++ < MAX_DEPTH) {
            chain.addFirst(cursor)
            cursor = parentByChild[cursor]
        }
        return chain.toList()
    }

    private companion object {
        const val MAX_DEPTH = 64
    }
}

/**
 * Pure (JVM-testable) parent-folder rollup:
 *
 * 1. **User groups** ("Group Under Parent Card") always win.
 * 2. **System tones** — any `Ringtones`, `Notifications`, `Alarms` directory at any depth and any
 *    media/audio directory collapse into one **Ringtones & Notifications** card.
 * 3. **Nested trees** — folders sharing a top-level directory collapse under the top-level card
 *    (only when at least two folders share that root, so a lone `DCIM/Camera` stays flat).
 *
 * Pinned folders and the virtual Favorites album are never auto-collapsed (user groups excepted).
 */
object FolderRollup {
    const val VIRTUAL_PREFIX = "__ROLLUP_"
    const val SYSTEM_TONES_ID = "__ROLLUP_SYSTEM__"
    private const val GROUP_PREFIX = "__ROLLUP_GROUP__:"
    private const val TREE_PREFIX = "__ROLLUP_TREE__:"

    private val SYSTEM_TONE_SEGMENTS = setOf("ringtones", "notifications", "alarms")

    fun userGroupId(name: String): String = GROUP_PREFIX + name.trim()

    fun isRollupId(bucketId: String): Boolean =
        bucketId.startsWith(VIRTUAL_PREFIX) || bucketId.startsWith("hidden:$VIRTUAL_PREFIX")

    fun normalizedSegments(relativePath: String): List<String> =
        relativePath.replace('\\', '/')
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** `Ringtones`, `Notifications`, `Alarms` (any depth) or anything under `media/audio`. */
    fun isSystemToneFolder(relativePath: String): Boolean {
        val segs = normalizedSegments(relativePath).map { it.lowercase(Locale.US) }
        if (segs.isEmpty()) return false
        if (segs.any { it in SYSTEM_TONE_SEGMENTS }) return true
        for (i in 0 until segs.size - 1) {
            if (segs[i] == "media" && segs[i + 1] == "audio") return true
        }
        return false
    }

    fun apply(
        folders: List<GalleryFolder>,
        options: FolderRollupOptions,
        systemTonesLabel: String = SYSTEM_TONES_ID,
        systemTonesPath: String = "",
        userGroupPath: String = ""
    ): FolderRollupResult {
        if (!options.isActive || folders.isEmpty()) {
            return FolderRollupResult(folders, emptyMap(), emptyMap())
        }

        val groupKeyById = LinkedHashMap<String, GroupKey>()
        val userGroupByBucket = HashMap<String, String>()
        options.userGroups.forEach { g ->
            g.bucketIds.forEach { id -> userGroupByBucket.putIfAbsent(id, g.name.trim()) }
        }

        folders.forEach { folder ->
            if (folder.isVirtualFavorites || isRollupId(folder.bucketId)) return@forEach
            val userGroup = userGroupByBucket[folder.bucketId]
            val key = when {
                userGroup != null -> GroupKey(RollupKind.USER_GROUP, userGroup)
                folder.isPinned -> null
                options.collapseSystemAudio && isSystemToneFolder(folder.relativePath) ->
                    GroupKey(RollupKind.SYSTEM_TONES, "system")
                options.collapseNestedTrees ->
                    normalizedSegments(folder.relativePath).firstOrNull()
                        ?.let { GroupKey(RollupKind.TREE, it.lowercase(Locale.US)) }
                else -> null
            }
            if (key != null) groupKeyById[folder.bucketId] = key
        }

        val members = LinkedHashMap<GroupKey, MutableList<GalleryFolder>>()
        folders.forEach { folder ->
            val key = groupKeyById[folder.bucketId] ?: return@forEach
            members.getOrPut(key) { mutableListOf() }.add(folder)
        }
        // A lone nested folder is not a "tree": leave it flat.
        members.entries.removeAll { (key, list) -> key.kind == RollupKind.TREE && list.size < 2 }
        if (members.isEmpty()) return FolderRollupResult(folders, emptyMap(), emptyMap())

        val childrenByParent = LinkedHashMap<String, List<GalleryFolder>>()
        val parentByChild = LinkedHashMap<String, String>()
        val cardByKey = HashMap<GroupKey, GalleryFolder>()

        members.forEach { (key, list) ->
            val card = when (key.kind) {
                RollupKind.SYSTEM_TONES -> buildFlatCard(
                    id = SYSTEM_TONES_ID,
                    name = systemTonesLabel,
                    path = systemTonesPath,
                    kind = RollupKind.SYSTEM_TONES,
                    list = list,
                    childrenByParent = childrenByParent,
                    parentByChild = parentByChild
                )
                RollupKind.USER_GROUP -> buildFlatCard(
                    id = userGroupId(key.value),
                    name = key.value,
                    path = userGroupPath,
                    kind = RollupKind.USER_GROUP,
                    list = list,
                    childrenByParent = childrenByParent,
                    parentByChild = parentByChild
                )
                else -> buildTreeCard(key.value, list, childrenByParent, parentByChild)
            }
            cardByKey[key] = card
        }

        val emitted = HashSet<GroupKey>()
        val top = ArrayList<GalleryFolder>(folders.size)
        folders.forEach { folder ->
            val key = groupKeyById[folder.bucketId]
            if (key == null || key !in cardByKey) {
                top += folder
            } else if (emitted.add(key)) {
                top += cardByKey.getValue(key)
            }
        }
        return FolderRollupResult(top, childrenByParent, parentByChild)
    }

    private data class GroupKey(val kind: RollupKind, val value: String)

    private fun buildFlatCard(
        id: String,
        name: String,
        path: String,
        kind: RollupKind,
        list: List<GalleryFolder>,
        childrenByParent: MutableMap<String, List<GalleryFolder>>,
        parentByChild: MutableMap<String, String>
    ): GalleryFolder {
        childrenByParent[id] = list
        list.forEach { parentByChild[it.bucketId] = id }
        return aggregate(
            base = null,
            id = id,
            name = name,
            path = path,
            kind = kind,
            own = null,
            descendants = list,
            memberIds = list.flatMap { it.memberBucketIds + it.bucketId }
        )
    }

    /**
     * Builds the tree card for one top-level directory. Each member's parent is its nearest real
     * ancestor directory in the group, else the top-level card (real if a folder exists at exactly
     * the top-level path, otherwise a synthesized virtual card).
     */
    private fun buildTreeCard(
        topSegment: String,
        list: List<GalleryFolder>,
        childrenByParent: MutableMap<String, List<GalleryFolder>>,
        parentByChild: MutableMap<String, String>
    ): GalleryFolder {
        data class Node(val folder: GalleryFolder, val path: List<String>)

        val nodes = list.map { Node(it, normalizedSegments(it.relativePath).map { s -> s.lowercase(Locale.US) }) }
        val topNode = nodes.firstOrNull { it.path.size == 1 }
        val topId = topNode?.folder?.bucketId ?: (TREE_PREFIX + topSegment)

        fun nearestAncestorId(node: Node): String {
            var best: Node? = null
            nodes.forEach { candidate ->
                if (candidate === node) return@forEach
                if (candidate.path.size < node.path.size &&
                    node.path.subList(0, candidate.path.size) == candidate.path &&
                    (best == null || candidate.path.size > best!!.path.size)
                ) {
                    best = candidate
                }
            }
            return best?.folder?.bucketId ?: topId
        }

        val directChildren = LinkedHashMap<String, MutableList<Node>>()
        nodes.forEach { node ->
            if (node === topNode) return@forEach
            directChildren.getOrPut(nearestAncestorId(node)) { mutableListOf() }.add(node)
        }

        val cardCache = HashMap<String, GalleryFolder>()
        fun cardFor(node: Node): GalleryFolder {
            cardCache[node.folder.bucketId]?.let { return it }
            val kids = directChildren[node.folder.bucketId].orEmpty()
            val card = if (kids.isEmpty()) {
                node.folder
            } else {
                val kidCards = kids.map { cardFor(it) }
                childrenByParent[node.folder.bucketId] = kidCards
                kidCards.forEach { parentByChild[it.bucketId] = node.folder.bucketId }
                aggregate(
                    base = node.folder,
                    id = node.folder.bucketId,
                    name = node.folder.displayName,
                    path = node.folder.relativePath,
                    kind = RollupKind.TREE,
                    own = node.folder,
                    descendants = kidCards,
                    memberIds = kidCards.flatMap { it.memberBucketIds + it.bucketId }
                )
            }
            cardCache[node.folder.bucketId] = card
            return card
        }

        val topKids = directChildren[topId].orEmpty().map { cardFor(it) }
        childrenByParent[topId] = topKids
        topKids.forEach { parentByChild[it.bucketId] = topId }
        val displayTop = topNode?.folder?.displayName
            ?: list.first().relativePath.let { normalizedSegments(it).firstOrNull() }
            ?: topSegment
        return aggregate(
            base = topNode?.folder,
            id = topId,
            name = displayTop,
            path = displayTop + "/",
            kind = RollupKind.TREE,
            own = topNode?.folder,
            descendants = topKids,
            memberIds = topKids.flatMap { it.memberBucketIds + it.bucketId }
        )
    }

    private fun aggregate(
        base: GalleryFolder?,
        id: String,
        name: String,
        path: String,
        kind: RollupKind,
        own: GalleryFolder?,
        descendants: List<GalleryFolder>,
        memberIds: List<String>
    ): GalleryFolder {
        val everyone = buildList {
            if (own != null) add(own)
            addAll(descendants)
        }
        val newest = everyone.maxWithOrNull(
            compareBy<GalleryFolder> { it.effectiveLatestModifiedMs }
                .thenBy(GallerySortComparators::compareNaturalCaseInsensitive) { it.displayName }
        ) ?: descendants.first()
        val coverSource = everyone
            .filter { !(it.mediaTag == FolderMediaTag.MUSIC || it.mediaTag == FolderMediaTag.KEYGEN_TRACKERS || it.mediaTag == FolderMediaTag.AUDIOBOOKS) }
            .maxWithOrNull(
                compareBy<GalleryFolder> { it.effectiveLatestModifiedMs }
                    .thenBy(GallerySortComparators::compareNaturalCaseInsensitive) { it.displayName }
            )
            ?: newest
        val tags = everyone.flatMapTo(LinkedHashSet()) { it.effectiveTags }
        val allHidden = everyone.all { it.isHiddenFolder }
        val anyNomedia = everyone.any { it.hasNomedia || it.isHiddenFolder }
        val count = everyone.sumOf { it.itemCount }
        val totalSize = everyone.sumOf { it.totalSizeBytes.coerceAtLeast(0L) }
        val latestModMs = newest.effectiveLatestModifiedMs
        return GalleryFolder(
            bucketId = id,
            displayName = name,
            relativePath = path,
            coverUri = if (base != null && base.hasCustomCover) base.coverUri else coverSource.coverUri,
            coverIsVideo = if (base != null && base.hasCustomCover) base.coverIsVideo else coverSource.coverIsVideo,
            itemCount = count,
            latestModifiedSec = latestModMs / 1_000L,
            isHiddenFolder = allHidden,
            mediaTag = FolderMediaClassifier.resolvePrimaryTag(tags),
            isManualTag = false,
            mediaTags = tags,
            isPinned = everyone.any { it.isPinned },
            isProtected = base?.isProtected ?: false,
            isVirtualFavorites = false,
            hasCustomCover = base?.hasCustomCover ?: false,
            rollupKind = kind,
            memberBucketIds = memberIds.distinct(),
            hasNomedia = anyNomedia,
            totalSizeBytes = totalSize,
            latestModifiedMs = latestModMs
        )
    }

    /**
     * Expands rollup parent cards into their real underlying leaf bucket IDs, never returning
     * blank or virtual `__ROLLUP_*` identifiers.
     */
    fun expandLeafBucketIds(folders: Collection<GalleryFolder>): List<String> =
        folders.flatMap { folder ->
            if (folder.isRollupParent) {
                (if (folder.ownsDirectMedia) listOf(folder.bucketId) else emptyList()) + folder.memberBucketIds
            } else {
                listOf(folder.bucketId)
            }
        }
            .filter { it.isNotBlank() && !isRollupId(it) }
            .distinct()

    // ---- Persistence codec (`name` and bucket ids Base64-encoded so any character is safe) ----

    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun serializeUserGroups(groups: Collection<UserFolderGroup>): Set<String> =
        groups.filter { it.name.isNotBlank() && it.bucketIds.isNotEmpty() }
            .mapTo(LinkedHashSet()) { g ->
                enc.encodeToString(g.name.trim().toByteArray(Charsets.UTF_8)) + ":" +
                    g.bucketIds.joinToString(",") { enc.encodeToString(it.toByteArray(Charsets.UTF_8)) }
            }

    fun parseUserGroups(entries: Set<String>): List<UserFolderGroup> =
        entries.mapNotNull { raw ->
            val sep = raw.indexOf(':')
            if (sep <= 0 || sep >= raw.length - 1) return@mapNotNull null
            runCatching {
                val name = String(dec.decode(raw.substring(0, sep)), Charsets.UTF_8)
                val ids = raw.substring(sep + 1).split(',')
                    .filter { it.isNotEmpty() }
                    .mapTo(LinkedHashSet()) { String(dec.decode(it), Charsets.UTF_8) }
                if (name.isBlank() || ids.isEmpty()) null else UserFolderGroup(name, ids)
            }.getOrNull()
        }.sortedBy { it.name.lowercase(Locale.US) }
}
