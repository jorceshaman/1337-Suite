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
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Locale

internal object LanGalleryMappers {

    fun decodeOrSynthesizeCachedAlbums(
        reg: IncludedNetworkGalleryFolderEntity,
        isOffline: Boolean
    ): List<LanGalleryAlbumSummary> {
        val decoded = LanGalleryAlbumsJsonCodec.decode(reg.cachedAlbumsJson)
        if (decoded.isNotEmpty()) return decoded.map { it.copy(tieToHiddenToggle = reg.tieToHiddenToggle) }
        return listOf(
            LanGalleryAlbumSummary(
                bucketId = LanGalleryIds.albumBucketId(reg.folderId, ""),
                registrationFolderId = reg.folderId,
                rootUri = reg.rootUri,
                mountId = reg.mountId,
                albumRemotePath = ExplorerPathUtils.normalizePath(reg.remotePath),
                serverId = reg.serverId,
                protocolLabel = reg.protocolLabel,
                serverDisplayName = reg.serverDisplayName,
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
                isOfflineCached = isOffline
            )
        )
    }

    fun LanGalleryAlbumSummary.toGalleryFolder(
        isOfflineCached: Boolean,
        uriParser: (String) -> Uri
    ): GalleryFolder {
        val badge = formatLanServerBadge(protocolLabel, serverDisplayName)
        val thumbReq = if (coverRelativePath.isNotBlank()) {
            val coverParent = ExplorerPathUtils.normalizePath(
                coverRelativePath.substringBeforeLast('/', albumRemotePath).ifBlank { "/" }
            )
            val coverNode = ExplorerEntry.createListed(
                parentUri = coverParent,
                parentPath = coverParent,
                mountId = mountId,
                providerType = providerFromLabel(protocolLabel),
                name = coverName.ifBlank { coverRelativePath.substringAfterLast('/') },
                sizeBytes = coverSizeBytes,
                modifiedMs = coverModifiedMs,
                isDirectory = false,
                isHidden = false
            )
            ExplorerThumbnailRequest(
                node = coverNode,
                serverLabelOrHost = serverDisplayName.ifBlank { protocolLabel },
                shareOrVolumeLabel = mountId,
                isDirectoryPaginating = false,
                allowRemoteDecode = !isOfflineCached
            )
        } else {
            null
        }
        return GalleryFolder(
            bucketId = bucketId,
            displayName = displayName,
            relativePath = badge,
            coverUri = uriParser(rootUri),
            coverIsVideo = coverIsVideo,
            itemCount = itemCount,
            latestModifiedSec = latestModifiedSec,
            isHiddenFolder = false,
            mediaTag = FolderMediaTag.MIXED,
            hasNomedia = false,
            lanMeta = LanGalleryFolderMeta(
                registrationFolderId = registrationFolderId,
                rootUri = rootUri,
                mountId = mountId,
                albumRemotePath = albumRemotePath,
                serverId = serverId,
                protocolLabel = protocolLabel,
                serverDisplayName = serverDisplayName,
                includeSubfolders = includeSubfolders,
                tieToHiddenToggle = tieToHiddenToggle,
                isOfflineCached = isOfflineCached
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
        val serverBadge = formatLanServerBadge(reg.protocolLabel, reg.serverDisplayName)
        val items = ArrayList<GalleryMediaItem>(nodes.size)
        for (node in nodes) {
            val streamUriStr = ExplorerMediaGalleryBridge.canonicalStreamUriFor(node)
            val ext = node.extension.ifBlank {
                node.name.substringAfterLast('.', "").lowercase(Locale.US)
            }
            val isVid = ExplorerMediaGalleryBridge.isVisualVideo(node)
            val family = MediaFormatRegistry.fromExtension(ext)?.family
                ?: MediaFormatRegistry.fromMimeType(node.mimeType)?.family
                ?: if (isVid) MediaFamily.VIDEO else MediaFamily.IMAGE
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
                    mediaFamily = family,
                    explorerThumbRequest = if (node.isVisualMedia) {
                        ExplorerThumbnailRequest(
                            node = node,
                            serverLabelOrHost = reg.serverDisplayName.ifBlank { reg.protocolLabel },
                            shareOrVolumeLabel = reg.mountId,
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
        when (label.trim().lowercase(Locale.US)) {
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
