package com.danielsapps.suite1337.core.gallery.lan

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Locale

/**
 * Self-healing startup repair for persisted LAN gallery registrations & unlocked snapshots, plus
 * child subfolder card synthesis for `FolderDetailScreen` drill-down.
 */
internal object LanGalleryRepairAndSubfolders {

    suspend fun repairPersistedRegistrationsAndSnapshot(
        dao: IncludedNetworkGalleryFolderDao,
        snapshotCache: LanGallerySnapshotCache,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>,
        canonicalServerLabelProvider: ((mountId: String) -> String)?
    ): List<IncludedNetworkGalleryFolderEntity> {
        val all = dao.getAll()
        if (all.isEmpty()) {
            val snap = snapshotCache.readUnlockedSnapshot()
            if (snap.isNotEmpty()) {
                val repairedSnap = snap.map { s ->
                    repairSummary(s, primaryConfigs, extraProfiles, canonicalServerLabelProvider)
                }.distinctBy { "${it.registrationFolderId}:${it.bucketId}" }
                if (repairedSnap != snap) {
                    snapshotCache.writeUnlockedSnapshot(repairedSnap)
                }
            }
            return emptyList()
        }

        val canonicalGroups = LinkedHashMap<String, MutableList<IncludedNetworkGalleryFolderEntity>>()
        for (entity in all) {
            val repaired = repairEntity(entity, primaryConfigs, extraProfiles, canonicalServerLabelProvider)
            canonicalGroups.getOrPut(repaired.rootUri.lowercase(Locale.US)) { ArrayList() }.add(repaired)
        }

        var changed = false
        val survivors = ArrayList<IncludedNetworkGalleryFolderEntity>(canonicalGroups.size)
        val idsToDelete = LinkedHashSet<String>()

        for ((_, group) in canonicalGroups) {
            val winner = if (group.size == 1) {
                group.first()
            } else {
                changed = true
                val best = group.maxWithOrNull(
                    compareBy<IncludedNetworkGalleryFolderEntity> { it.cachedItemCount }
                        .thenBy { it.lastSyncedAtMs }
                        .thenBy { it.addedAtMs }
                ) ?: group.first()
                group.filter { it.folderId != best.folderId }.forEach { idsToDelete.add(it.folderId) }
                best.copy(
                    includeSubfolders = group.any { it.includeSubfolders },
                    tieToHiddenToggle = best.tieToHiddenToggle
                )
            }
            survivors.add(winner)
        }

        val survivingIds = survivors.mapTo(HashSet()) { it.folderId }
        for (entity in all) {
            if (entity.folderId !in survivingIds) {
                idsToDelete.add(entity.folderId)
            }
        }

        val originalById = all.associateBy { it.folderId }
        for (survivor in survivors) {
            if (originalById[survivor.folderId] != survivor) changed = true
        }
        if (idsToDelete.isNotEmpty()) changed = true

        if (changed) {
            for (delId in idsToDelete) {
                dao.deleteById(delId)
            }
            dao.upsertAll(survivors)
        }

        // Always keep unlocked snapshot clean of badge prefixes and duplicate entries.
        val unlockedAlbums = ArrayList<LanGalleryAlbumSummary>()
        for (reg in survivors) {
            if (reg.tieToHiddenToggle) continue
            val decoded = LanGalleryAlbumsJsonCodec.decode(reg.cachedAlbumsJson)
                .filterNot { it.tieToHiddenToggle }
            unlockedAlbums.addAll(decoded)
        }
        if (changed || unlockedAlbums.isNotEmpty()) {
            snapshotCache.writeUnlockedSnapshot(unlockedAlbums)
        }
        return survivors
    }

    private fun repairEntity(
        entity: IncludedNetworkGalleryFolderEntity,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>,
        canonicalServerLabelProvider: ((mountId: String) -> String)?
    ): IncludedNetworkGalleryFolderEntity {
        val provider = LanGalleryMappers.providerFromLabel(entity.protocolLabel)
        val rawUri = entity.rootUri.ifBlank {
            RemoteStreamUri.build(provider, entity.mountId, entity.remotePath)
        }
        val canonUri = RemoteCanonicalIdentity.canonicalizeRemoteUri(
            rawUri = rawUri,
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles,
            preferredService = RemoteCanonicalIdentity.providerToServiceId(provider)
        )
        val cleanMount = canonUri?.canonicalMountId ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(entity.mountId).ifBlank { entity.mountId }
        val cleanPath = ExplorerPathUtils.normalizePath(
            canonUri?.normalizedVirtualPath?.takeIf { it.isNotBlank() } ?: entity.remotePath
        ).let { if (it.length > 1) it.trimEnd('/') else it }
        val cleanServerDisplay = canonicalServerLabelProvider?.invoke(cleanMount)?.takeIf { it.isNotBlank() }
            ?: canonUri?.canonicalServerSegment?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(entity.serverDisplayName)
        val cleanServerId = canonUri?.canonicalMountId
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(entity.serverId).ifBlank { cleanMount }
        val cleanRootUri = canonUri?.canonicalUri
            ?: RemoteStreamUri.build(provider, cleanMount, cleanPath)
        val cleanFolderId = LanGalleryIds.deterministicFolderId(cleanRootUri)

        val decodedAlbums = LanGalleryAlbumsJsonCodec.decode(entity.cachedAlbumsJson)
        val repairedAlbums = decodedAlbums.map { album ->
            val sub = LanGalleryIds.parseSubPath(album.bucketId)
            repairSummary(
                summary = album.copy(
                    registrationFolderId = cleanFolderId,
                    bucketId = LanGalleryIds.albumBucketId(cleanFolderId, sub),
                    rootUri = cleanRootUri,
                    mountId = cleanMount,
                    serverId = cleanServerId,
                    serverDisplayName = cleanServerDisplay
                ),
                primaryConfigs = primaryConfigs,
                extraProfiles = extraProfiles,
                canonicalServerLabelProvider = canonicalServerLabelProvider
            )
        }
        return entity.copy(
            folderId = cleanFolderId,
            rootUri = cleanRootUri,
            mountId = cleanMount,
            remotePath = cleanPath,
            serverId = cleanServerId,
            serverDisplayName = cleanServerDisplay,
            cachedAlbumsJson = if (repairedAlbums.isEmpty()) entity.cachedAlbumsJson else LanGalleryAlbumsJsonCodec.encode(repairedAlbums)
        )
    }

    private fun repairSummary(
        summary: LanGalleryAlbumSummary,
        primaryConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
        extraProfiles: List<SavedRemoteServerProfile>,
        canonicalServerLabelProvider: ((mountId: String) -> String)?
    ): LanGalleryAlbumSummary {
        val provider = LanGalleryMappers.providerFromLabel(summary.protocolLabel)
        val canonUri = RemoteCanonicalIdentity.canonicalizeRemoteUri(
            rawUri = summary.rootUri.ifBlank { RemoteStreamUri.build(provider, summary.mountId, summary.albumRemotePath) },
            primaryConfigs = primaryConfigs,
            extraProfiles = extraProfiles,
            preferredService = RemoteCanonicalIdentity.providerToServiceId(provider)
        )
        val cleanMount = canonUri?.canonicalMountId ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(summary.mountId).ifBlank { summary.mountId }
        val cleanServer = canonicalServerLabelProvider?.invoke(cleanMount)?.takeIf { it.isNotBlank() }
            ?: canonUri?.canonicalServerSegment?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(summary.serverDisplayName)
        val cleanServerId = canonUri?.canonicalMountId
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(summary.serverId).ifBlank { cleanMount }
        return summary.copy(
            rootUri = canonUri?.canonicalUri ?: summary.rootUri,
            mountId = cleanMount,
            serverId = cleanServerId,
            serverDisplayName = cleanServer,
            albumRemotePath = ExplorerPathUtils.normalizePath(summary.albumRemotePath)
                .let { if (it.length > 1) it.trimEnd('/') else it }
        )
    }

    fun buildChildSubfolderCards(
        reg: IncludedNetworkGalleryFolderEntity,
        currentBucketId: String,
        cachedDirectChildDirs: List<ExplorerNode>,
        discoveredSummaries: List<LanGalleryAlbumSummary>,
        isOffline: Boolean,
        mirroredThumbDbStore: MirroredThumbDbStore?,
        canonicalServerLabel: String,
        uriParser: (String) -> Uri,
        sortOption: GallerySortOption = GallerySortOption.DATE_DESC
    ): List<GalleryFolder> {
        val currentSubPath = LanGalleryIds.parseSubPath(currentBucketId).trim('/')
        val currentRemotePath = if (currentSubPath.isBlank()) {
            ExplorerPathUtils.normalizePath(reg.remotePath)
        } else {
            ExplorerPathUtils.normalizePath("${reg.remotePath.trimEnd('/')}/$currentSubPath")
        }.trimEnd('/').ifEmpty { "/" }

        val provider = LanGalleryMappers.providerFromLabel(reg.protocolLabel)
        val cleanServer = canonicalServerLabel.ifBlank {
            RemoteCanonicalIdentity.stripProtocolBadgePrefix(reg.serverDisplayName)
        }
        val badge = formatLanServerBadge(reg.protocolLabel, cleanServer)
        val cardsByChildName = LinkedHashMap<String, GalleryFolder>()

        // 1. Direct children discovered via BFS summaries (carries exact item counts & covers)
        val summariesBySub = discoveredSummaries.associateBy { LanGalleryIds.parseSubPath(it.bucketId).trim('/') }
        val childNamesFromSummaries = LinkedHashSet<String>()
        for (summary in discoveredSummaries) {
            val sub = LanGalleryIds.parseSubPath(summary.bucketId).trim('/')
            if (sub.isEmpty()) continue
            val remainder = when {
                currentSubPath.isEmpty() -> sub
                sub.startsWith("$currentSubPath/", ignoreCase = true) -> sub.substring(currentSubPath.length + 1)
                else -> continue
            }
            val directChildName = remainder.substringBefore('/').trim()
            if (directChildName.isNotEmpty()) childNamesFromSummaries.add(directChildName)
        }

        // Union with live directory children (covers intermediate folders with 0 direct loose media!)
        val allChildNames = LinkedHashSet<String>()
        cachedDirectChildDirs.forEach { dir ->
            if (!LanGalleryDiscoveryScanner.shouldSkipSubfolder(dir.name, dir.path, showHiddenFolders = true)) {
                allChildNames.add(dir.name)
            }
        }
        allChildNames.addAll(childNamesFromSummaries)

        for (childName in allChildNames) {
            val childSub = if (currentSubPath.isEmpty()) childName else "$currentSubPath/$childName"
            val childBucketId = LanGalleryIds.albumBucketId(reg.folderId, childSub)
            val childPath = ExplorerPathUtils.normalizePath("$currentRemotePath/$childName")
            val exactSummary = summariesBySub[childSub]
            if (exactSummary != null) {
                cardsByChildName[childName.lowercase(Locale.US)] = with(LanGalleryMappers) {
                    exactSummary.copy(
                        displayName = childName,
                        serverDisplayName = cleanServer
                    ).toGalleryFolder(isOfflineCached = isOffline, uriParser = uriParser)
                }
                continue
            }

            // Intermediate folder: aggregate descendant media count & borrow first descendant cover
            val descendantPrefix = "$childSub/"
            val descendants = discoveredSummaries.filter {
                val s = LanGalleryIds.parseSubPath(it.bucketId).trim('/')
                s.startsWith(descendantPrefix, ignoreCase = true)
            }
            val descendantItemCount = descendants.sumOf { it.itemCount }
            val descendantCover = descendants.firstOrNull { it.coverRelativePath.isNotBlank() }
            val coverReq = if (descendantCover != null) {
                val coverParent = ExplorerPathUtils.normalizePath(
                    descendantCover.coverRelativePath.substringBeforeLast('/', descendantCover.albumRemotePath)
                        .ifBlank { "/" }
                )
                val coverNode = ExplorerEntry.createListed(
                    parentUri = ExplorerEntry.buildParentUri(provider, reg.mountId, coverParent),
                    parentPath = coverParent,
                    mountId = reg.mountId,
                    providerType = provider,
                    name = descendantCover.coverName.ifBlank { descendantCover.coverRelativePath.substringAfterLast('/') },
                    sizeBytes = descendantCover.coverSizeBytes,
                    modifiedMs = descendantCover.coverModifiedMs,
                    isDirectory = false,
                    isHidden = false
                )
                ExplorerThumbnailRequest(
                    node = coverNode,
                    serverLabelOrHost = cleanServer,
                    shareOrVolumeLabel = "",
                    isDirectoryPaginating = false,
                    allowRemoteDecode = !isOffline
                )
            } else {
                lookupLocalThumbsDbCoverRequest(
                    store = mirroredThumbDbStore,
                    mountId = reg.mountId,
                    provider = provider,
                    folderPath = childPath,
                    cleanServer = cleanServer
                )
            }

            val descendantLatestMs = descendants.maxOfOrNull {
                if (it.latestModifiedMs > 0L) it.latestModifiedMs
                else GallerySortComparators.normalizeEpochMs(it.latestModifiedSec)
            } ?: 0L
            val descendantTotalSize = descendants.sumOf { it.totalSizeBytes.coerceAtLeast(0L) }
            cardsByChildName[childName.lowercase(Locale.US)] = GalleryFolder(
                bucketId = childBucketId,
                displayName = childName,
                relativePath = badge,
                coverUri = uriParser(RemoteStreamUri.build(provider, reg.mountId, childPath)),
                coverIsVideo = descendantCover?.coverIsVideo ?: false,
                itemCount = descendantItemCount,
                latestModifiedSec = descendantLatestMs / 1_000L,
                isHiddenFolder = childName.startsWith("."),
                mediaTag = FolderMediaTag.MIXED,
                lanMeta = LanGalleryFolderMeta(
                    registrationFolderId = reg.folderId,
                    rootUri = reg.rootUri,
                    mountId = reg.mountId,
                    albumRemotePath = childPath,
                    serverId = reg.serverId,
                    protocolLabel = reg.protocolLabel,
                    serverDisplayName = cleanServer,
                    includeSubfolders = reg.includeSubfolders,
                    tieToHiddenToggle = reg.tieToHiddenToggle,
                    isOfflineCached = isOffline,
                    childSubfolderCount = descendants.size
                ),
                explorerThumbRequest = coverReq,
                totalSizeBytes = descendantTotalSize,
                latestModifiedMs = descendantLatestMs
            )
        }
        return GallerySortComparators.sortFolders(cardsByChildName.values.toList(), sortOption, keepPinnedFirst = true)
    }

    internal fun lookupLocalThumbsDbCoverRequest(
        store: MirroredThumbDbStore?,
        mountId: String,
        provider: com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType,
        folderPath: String,
        cleanServer: String
    ): ExplorerThumbnailRequest? {
        if (store == null) return null
        val spec = MirroredThumbFolderSpec(
            mountId = mountId,
            providerType = provider,
            folderPath = ExplorerPathUtils.normalizePath(folderPath),
            serverLabelOrHost = cleanServer,
            shareOrVolumeLabel = ""
        )
        val firstEntry = runCatching { store.loadExistingIndexMapSync(spec).values.firstOrNull() }.getOrNull()
            ?: return null
        val parentUri = ExplorerEntry.buildParentUri(provider, mountId, spec.folderPath)
        val node = ExplorerEntry.createListed(
            parentUri = parentUri,
            parentPath = spec.folderPath,
            mountId = mountId,
            providerType = provider,
            name = firstEntry.fileName,
            sizeBytes = firstEntry.sourceSizeBytes,
            modifiedMs = firstEntry.sourceModifiedMs,
            isDirectory = false,
            isHidden = false
        )
        return ExplorerThumbnailRequest(
            node = node,
            serverLabelOrHost = cleanServer,
            shareOrVolumeLabel = "",
            isDirectoryPaginating = false,
            allowRemoteDecode = false
        )
    }
}
