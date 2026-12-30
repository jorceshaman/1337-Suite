package com.danielsapps.suite1337.core.gallery.lan

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Locale

internal object LanGalleryMappers {

    fun decodeOrSynthesizeCachedAlbums(
        reg: IncludedNetworkGalleryFolderEntity,
        isOffline: Boolean,
        hasSyncError: Boolean = false
    ): List<LanGalleryAlbumSummary> {
        val decoded = LanGalleryAlbumsJsonCodec.decode(reg.cachedAlbumsJson)
        if (decoded.isNotEmpty()) {
            return decoded.map {
                it.copy(
                    tieToHiddenToggle = reg.tieToHiddenToggle,
                    isOfflineCached = isOffline,
                    hasSyncError = hasSyncError && it.itemCount == 0
                )
            }
        }
        return listOf(
            LanGalleryAlbumSummary(
                bucketId = LanGalleryIds.albumBucketId(reg.folderId, ""),
                registrationFolderId = reg.folderId,
                rootUri = reg.rootUri,
                mountId = reg.mountId,
                albumRemotePath = ExplorerPathUtils.normalizePath(reg.remotePath),
                serverId = reg.serverId,
                protocolLabel = reg.protocolLabel,
                serverDisplayName = RemoteCanonicalIdentity.stripProtocolBadgePrefix(reg.serverDisplayName),
                displayName = reg.customDisplayName.ifBlank {
                    LanGalleryDiscoveryScanner.defaultDisplayNameFor(reg.remotePath, reg.serverDisplayName)
                },
                itemCount = reg.cachedItemCount,
                latestModifiedSec = (reg.lastSyncedAtMs / 1000L).coerceAtLeast(0L),
                coverRelativePath = reg.cachedCoverRelativePath,
                coverName = reg.cachedCoverRelativePath.substringAfterLast('/'),
                coverIsVideo = reg.cachedCoverIsVideo,
                coverSizeBytes = reg.cachedCoverSizeBytes,
                coverModifiedMs = reg.cachedCoverModifiedMs,
                includeSubfolders = reg.includeSubfolders,
                tieToHiddenToggle = reg.tieToHiddenToggle,
                isOfflineCached = isOffline,
                childSubfolderCount = reg.cachedSubfolderCount,
                hasSyncError = hasSyncError && reg.cachedItemCount == 0
            )
        )
    }

    fun LanGalleryAlbumSummary.toGalleryFolder(
        isOfflineCached: Boolean,
        uriParser: (String) -> Uri,
        hasSyncError: Boolean = this.hasSyncError
    ): GalleryFolder {
        val cleanServer = RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverDisplayName)
        val badge = formatLanServerBadge(protocolLabel, cleanServer)
        val subtitle = if (parentRelativePath.isNotBlank()) "$parentRelativePath • $badge" else badge
        val resolvedTag = FolderMediaTag.entries.firstOrNull { it.name == mediaTagName } ?: FolderMediaTag.MIXED
        val thumbReq = if (coverRelativePath.isNotBlank()) {
            val provider = providerFromLabel(protocolLabel)
            val coverParent = ExplorerPathUtils.normalizePath(
                coverRelativePath.substringBeforeLast('/', albumRemotePath).ifBlank { "/" }
            )
            val coverParentUri = ExplorerEntry.buildParentUri(provider, mountId, coverParent)
            val coverNode = ExplorerEntry.createListed(
                parentUri = coverParentUri,
                parentPath = coverParent,
                mountId = mountId,
                providerType = provider,
                name = coverName.ifBlank { coverRelativePath.substringAfterLast('/') },
                sizeBytes = coverSizeBytes,
                modifiedMs = coverModifiedMs,
                isDirectory = false,
                isHidden = false
            )
            ExplorerThumbnailRequest(
                node = coverNode,
                serverLabelOrHost = cleanServer,
                shareOrVolumeLabel = "",
                isDirectoryPaginating = false,
                allowRemoteDecode = !isOfflineCached
            )
        } else {
            null
        }
        return GalleryFolder(
            bucketId = bucketId,
            displayName = displayName,
            relativePath = subtitle,
            coverUri = uriParser(rootUri),
            coverIsVideo = coverIsVideo,
            itemCount = itemCount,
            latestModifiedSec = latestModifiedSec,
            isHiddenFolder = false,
            mediaTag = resolvedTag,
            hasNomedia = false,
            lanMeta = LanGalleryFolderMeta(
                registrationFolderId = registrationFolderId,
                rootUri = rootUri,
                mountId = mountId,
                albumRemotePath = albumRemotePath,
                serverId = serverId,
                protocolLabel = protocolLabel,
                serverDisplayName = cleanServer,
                includeSubfolders = includeSubfolders,
                tieToHiddenToggle = tieToHiddenToggle,
                isOfflineCached = isOfflineCached,
                childSubfolderCount = childSubfolderCount,
                hasSyncError = hasSyncError
            ),
            explorerThumbRequest = thumbReq
        )
    }

    fun nodesToMediaItems(
        reg: IncludedNetworkGalleryFolderEntity,
        bucketId: String,
        albumPath: String,
        nodes: List<ExplorerNode>,
        allowRemote: Boolean,
        uriParser: (String) -> Uri
    ): List<GalleryMediaItem> {
        val cleanServer = RemoteCanonicalIdentity.stripProtocolBadgePrefix(reg.serverDisplayName)
        val serverBadge = formatLanServerBadge(reg.protocolLabel, cleanServer)
        val items = ArrayList<GalleryMediaItem>(nodes.size)
        for (node in nodes) {
            val streamUriStr = ExplorerMediaGalleryBridge.canonicalStreamUriFor(node)
            val ext = node.name.substringAfterLast('.', "")
                .takeIf { it.isNotBlank() && '.' in node.name }
                ?.lowercase(Locale.US)
                ?: node.extension.lowercase(Locale.US)
            val resolvedFamily = LanGalleryDiscoveryScanner.resolveMediaFamily(node)
                ?: MediaFormatRegistry.fromExtension(ext)?.family
                ?: MediaFormatRegistry.fromMimeType(node.mimeType)?.family
                ?: if (ExplorerMediaGalleryBridge.isVisualVideo(node)) MediaFamily.VIDEO else MediaFamily.IMAGE
            val isVid = resolvedFamily == MediaFamily.VIDEO
            val isVisual = resolvedFamily == MediaFamily.IMAGE || isVid
            items.add(
                GalleryMediaItem(
                    id = ExplorerMediaGalleryBridge.nodeItemId(node),
                    mediaStoreId = null,
                    uri = uriParser(streamUriStr),
                    displayName = node.name,
                    mimeType = node.mimeType,
                    extension = ext,
                    sizeBytes = node.sizeBytes.coerceAtLeast(0L),
                    width = 0,
                    height = 0,
                    durationMs = 0L,
                    dateModifiedSec = (node.modifiedMs / 1000L).coerceAtLeast(0L),
                    dateTakenMs = node.modifiedMs.coerceAtLeast(0L),
                    bucketId = bucketId,
                    bucketName = reg.customDisplayName.ifBlank { serverBadge },
                    relativePath = albumPath,
                    isVideo = isVid,
                    isHiddenFile = reg.tieToHiddenToggle,
                    mediaFamily = resolvedFamily,
                    explorerThumbRequest = if (isVisual) {
                        ExplorerThumbnailRequest(
                            node = node,
                            serverLabelOrHost = cleanServer,
                            shareOrVolumeLabel = "",
                            isDirectoryPaginating = false,
                            allowRemoteDecode = allowRemote
                        )
                    } else {
                        null
                    }
                )
            )
        }
        return items
    }

    fun resolveAlbumRemotePath(reg: IncludedNetworkGalleryFolderEntity, bucketId: String): String {
        val sub = LanGalleryIds.parseSubPath(bucketId)
        return if (sub.isBlank()) {
            ExplorerPathUtils.normalizePath(reg.remotePath)
        } else {
            ExplorerPathUtils.normalizePath("${reg.remotePath.trimEnd('/')}/$sub")
        }
    }

    fun sortLanFolders(folders: List<GalleryFolder>, sortOption: GallerySortOption): List<GalleryFolder> =
        when (sortOption) {
            GallerySortOption.NAME_ASC -> folders.sortedBy { it.displayName.lowercase(Locale.US) }
            GallerySortOption.NAME_DESC -> folders.sortedByDescending { it.displayName.lowercase(Locale.US) }
            GallerySortOption.DATE_ASC, GallerySortOption.DATE_TAKEN_ASC ->
                folders.sortedBy { it.latestModifiedSec }
            else -> folders.sortedWith(
                compareByDescending<GalleryFolder> { it.latestModifiedSec }
                    .thenBy { it.displayName.lowercase(Locale.US) }
            )
        }

    fun matchesFilterAndQuery(
        item: GalleryMediaItem,
        filter: GalleryMediaFilter,
        queryLower: String
    ): Boolean {
        if (queryLower.isNotEmpty() && !item.displayName.lowercase(Locale.US).contains(queryLower)) {
            return false
        }
        return when (filter) {
            GalleryMediaFilter.ALL -> true
            GalleryMediaFilter.PHOTOS -> item.isImage
            GalleryMediaFilter.VIDEOS -> item.isVideo
            GalleryMediaFilter.GIF_ANIMATED -> item.isAnimatedGifOrApng
            GalleryMediaFilter.RAW_DNG -> item.isRawDng
            GalleryMediaFilter.MOTION_PHOTOS -> item.isLikelyMotionPhoto
            GalleryMediaFilter.AUDIO -> item.isAudio
        }
    }

    fun filterAndSortMediaItems(
        items: List<GalleryMediaItem>,
        filter: GalleryMediaFilter,
        searchQuery: String,
        sortOption: GallerySortOption
    ): List<GalleryMediaItem> {
        val queryLower = searchQuery.trim().lowercase(Locale.US)
        val filtered = items.filter { matchesFilterAndQuery(it, filter, queryLower) }
        return when (sortOption) {
            GallerySortOption.NAME_ASC -> filtered.sortedBy { it.displayName.lowercase(Locale.US) }
            GallerySortOption.NAME_DESC -> filtered.sortedByDescending { it.displayName.lowercase(Locale.US) }
            GallerySortOption.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            GallerySortOption.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
            GallerySortOption.DATE_ASC, GallerySortOption.DATE_TAKEN_ASC ->
                filtered.sortedBy { it.dateModifiedSec }
            else -> filtered.sortedByDescending { it.dateModifiedSec }
        }
    }

    fun providerFromLabel(label: String): ExplorerProviderType =
        when (RemoteCanonicalIdentity.stripProtocolBadgePrefix(label).trim().lowercase(Locale.US)) {
            "smb" -> ExplorerProviderType.SMB
            "sftp" -> ExplorerProviderType.SFTP
            "ftps", "ftp" -> ExplorerProviderType.FTPS
            "webdav" -> ExplorerProviderType.WEBDAV
            "nextcloud" -> ExplorerProviderType.NEXTCLOUD
            "google drive", "gdrive" -> ExplorerProviderType.GOOGLE_DRIVE
            "dropbox" -> ExplorerProviderType.DROPBOX
            "onedrive" -> ExplorerProviderType.ONEDRIVE
            "box" -> ExplorerProviderType.BOX
            "s3" -> ExplorerProviderType.S3
            else -> ExplorerProviderType.SMB
        }
}
