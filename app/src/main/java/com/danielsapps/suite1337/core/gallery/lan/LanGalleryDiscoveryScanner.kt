package com.danielsapps.suite1337.core.gallery.lan

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.ArrayDeque
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object LanGalleryDiscoveryScanner {
    const val DEFAULT_MAX_DEPTH = 5
    const val DEFAULT_MAX_DIRECTORIES = 250

    private val EXCLUDED_DIR_NAMES_LOWER = setOf(
        ".",
        "..",
        "@eadir",
        ".@__thumb",
        ".1337trash",
        ".thumbnails",
        "\$recycle.bin",
        "#recycle",
        ".trash-1000",
        "system volume information"
    )

    private val ELIGIBLE_PROVIDERS = setOf(
        ExplorerProviderType.SMB,
        ExplorerProviderType.SFTP,
        ExplorerProviderType.FTPS,
        ExplorerProviderType.WEBDAV,
        ExplorerProviderType.NEXTCLOUD,
        ExplorerProviderType.GOOGLE_DRIVE,
        ExplorerProviderType.DROPBOX,
        ExplorerProviderType.ONEDRIVE,
        ExplorerProviderType.BOX,
        ExplorerProviderType.S3
    )

    fun isEligibleNetworkProvider(providerType: ExplorerProviderType): Boolean =
        providerType in ELIGIBLE_PROVIDERS

    fun isEligibleNetworkMount(mount: ExplorerMount?): Boolean {
        if (mount == null) return false
        if (VirtualProtocolRoots.isVirtualMountId(mount.mountId)) return false
        return isEligibleNetworkProvider(mount.providerType)
    }

    fun isEligibleNetworkUri(uriString: String?): Boolean =
        RemoteStreamUri.isRemoteUriString(uriString)

    fun protocolLabelFor(providerType: ExplorerProviderType): String = when (providerType) {
        ExplorerProviderType.SMB -> "SMB"
        ExplorerProviderType.SFTP -> "SFTP"
        ExplorerProviderType.FTPS -> "FTPS"
        ExplorerProviderType.WEBDAV -> "WebDAV"
        ExplorerProviderType.NEXTCLOUD -> "Nextcloud"
        ExplorerProviderType.GOOGLE_DRIVE -> "Google Drive"
        ExplorerProviderType.DROPBOX -> "Dropbox"
        ExplorerProviderType.ONEDRIVE -> "OneDrive"
        ExplorerProviderType.BOX -> "Box"
        ExplorerProviderType.S3 -> "S3"
        else -> providerType.name
    }

    fun shouldSkipSubfolder(
        folderName: String,
        fullRemotePath: String,
        thumbnailsRootFolderPath: String = ""
    ): Boolean {
        val cleanName = folderName.trim()
        if (cleanName.isEmpty()) return true
        val lower = cleanName.lowercase(Locale.US)
        if (lower in EXCLUDED_DIR_NAMES_LOWER) return true
        val normPath = ExplorerPathUtils.normalizePath(fullRemotePath).lowercase(Locale.US)
        val normThumbRoot = thumbnailsRootFolderPath.trim()
            .replace('\\', '/')
            .trimEnd('/')
            .lowercase(Locale.US)
        if (normThumbRoot.isNotEmpty()) {
            val thumbLeaf = normThumbRoot.substringAfterLast('/').takeIf { it.isNotBlank() }
            if (normPath == normThumbRoot || normPath.startsWith("$normThumbRoot/")) return true
            if (thumbLeaf != null && (lower == thumbLeaf && thumbLeaf.contains("1337"))) return true
        }
        return false
    }

    fun isSupportedGalleryMediaNode(node: ExplorerNode): Boolean {
        if (node.isDirectory) return false
        if (node.isVisualMedia) return true
        val ext = node.extension.ifBlank {
            node.name.substringAfterLast('.', "").lowercase(Locale.US)
        }
        val family = MediaFormatRegistry.fromExtension(ext)?.family
            ?: MediaFormatRegistry.fromMimeType(node.mimeType)?.family
            ?: return false
        return family == MediaFamily.IMAGE ||
            family == MediaFamily.VIDEO ||
            family == MediaFamily.AUDIO ||
            family == MediaFamily.TRACKER ||
            family == MediaFamily.MIDI
    }

    fun defaultDisplayNameFor(remotePath: String, serverDisplayName: String): String {
        val norm = ExplorerPathUtils.normalizePath(remotePath)
        val leaf = norm.trimEnd('/').substringAfterLast('/')
        return leaf.ifBlank { serverDisplayName.ifBlank { "Network Folder" } }
    }

    suspend fun discoverAlbums(
        registration: IncludedNetworkGalleryFolderEntity,
        fileSystem: ExplorerFileSystem,
        thumbnailsRootFolderPath: String = "",
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxDirectories: Int = DEFAULT_MAX_DIRECTORIES
    ): List<LanGalleryAlbumSummary> {
        val rootPath = ExplorerPathUtils.normalizePath(registration.remotePath)
        val discovered = ArrayList<LanGalleryAlbumSummary>()

        if (!registration.includeSubfolders) {
            val entries = fileSystem.listDirectory(rootPath, includeHidden = false)
            discovered.add(
                summarizeDirectory(
                    registration = registration,
                    dirPath = rootPath,
                    relativeSubPath = "",
                    entries = entries
                )
            )
            return discovered
        }

        val queue = ArrayDeque<Pair<String, Int>>()
        val visited = HashSet<String>()
        queue.addLast(rootPath to 0)
        visited.add(rootPath)

        while (queue.isNotEmpty() && visited.size <= maxDirectories) {
            currentCoroutineContext().ensureActive()
            val (currentPath, depth) = queue.removeFirst()
            val entries = fileSystem.listDirectory(currentPath, includeHidden = false)
            val relativeSub = relativeSubPath(rootPath, currentPath)
            val mediaCount = entries.count(::isSupportedGalleryMediaNode)
            if (mediaCount > 0) {
                discovered.add(
                    summarizeDirectory(
                        registration = registration,
                        dirPath = currentPath,
                        relativeSubPath = relativeSub,
                        entries = entries
                    )
                )
            }
            if (depth < maxDepth) {
                for (entry in entries) {
                    if (!entry.isDirectory) continue
                    val childPath = ExplorerPathUtils.normalizePath(entry.path)
                    if (childPath in visited) continue
                    if (shouldSkipSubfolder(entry.name, childPath, thumbnailsRootFolderPath)) continue
                    if (visited.size >= maxDirectories) break
                    visited.add(childPath)
                    queue.addLast(childPath to (depth + 1))
                }
            }
        }

        if (discovered.isEmpty()) {
            discovered.add(
                LanGalleryAlbumSummary(
                    bucketId = LanGalleryIds.albumBucketId(registration.folderId, ""),
                    registrationFolderId = registration.folderId,
                    rootUri = registration.rootUri,
                    mountId = registration.mountId,
                    albumRemotePath = rootPath,
                    serverId = registration.serverId,
                    protocolLabel = registration.protocolLabel,
                    serverDisplayName = registration.serverDisplayName,
                    displayName = registration.customDisplayName.ifBlank {
                        defaultDisplayNameFor(rootPath, registration.serverDisplayName)
                    },
                    itemCount = 0,
                    latestModifiedSec = 0L,
                    coverRelativePath = "",
                    coverName = "",
                    coverIsVideo = false,
                    coverSizeBytes = 0L,
                    coverModifiedMs = 0L,
                    includeSubfolders = true,
                    tieToHiddenToggle = registration.tieToHiddenToggle,
                    isOfflineCached = false
                )
            )
        }
        return discovered
    }

    private fun summarizeDirectory(
        registration: IncludedNetworkGalleryFolderEntity,
        dirPath: String,
        relativeSubPath: String,
        entries: List<ExplorerNode>
    ): LanGalleryAlbumSummary {
        var count = 0
        var latestMs = 0L
        var bestVisualCover: ExplorerNode? = null
        var bestAnyCover: ExplorerNode? = null

        for (node in entries) {
            if (!isSupportedGalleryMediaNode(node)) continue
            count++
            if (node.modifiedMs > latestMs) latestMs = node.modifiedMs
            if (node.isVisualMedia) {
                if (bestVisualCover == null || node.modifiedMs > bestVisualCover.modifiedMs) {
                    bestVisualCover = node
                }
            }
            if (bestAnyCover == null || node.modifiedMs > bestAnyCover.modifiedMs) {
                bestAnyCover = node
            }
        }

        val cover = bestVisualCover ?: bestAnyCover
        val baseTitle = registration.customDisplayName.ifBlank {
            defaultDisplayNameFor(registration.remotePath, registration.serverDisplayName)
        }
        val albumTitle = if (relativeSubPath.isBlank()) {
            baseTitle
        } else {
            val subLeaf = relativeSubPath.substringAfterLast('/')
            if (subLeaf.isBlank()) baseTitle else "$baseTitle / $subLeaf"
        }
        return LanGalleryAlbumSummary(
            bucketId = LanGalleryIds.albumBucketId(registration.folderId, relativeSubPath),
            registrationFolderId = registration.folderId,
            rootUri = registration.rootUri,
            mountId = registration.mountId,
            albumRemotePath = ExplorerPathUtils.normalizePath(dirPath),
            serverId = registration.serverId,
            protocolLabel = registration.protocolLabel,
            serverDisplayName = registration.serverDisplayName,
            displayName = albumTitle,
            itemCount = count,
            latestModifiedSec = (latestMs / 1000L).coerceAtLeast(0L),
            coverRelativePath = cover?.path.orEmpty(),
            coverName = cover?.name.orEmpty(),
            coverIsVideo = cover?.isVideo == true,
            coverSizeBytes = cover?.sizeBytes?.coerceAtLeast(0L) ?: 0L,
            coverModifiedMs = cover?.modifiedMs?.coerceAtLeast(0L) ?: 0L,
            includeSubfolders = registration.includeSubfolders,
            tieToHiddenToggle = registration.tieToHiddenToggle,
            isOfflineCached = false
        )
    }

    private fun relativeSubPath(rootPath: String, currentPath: String): String {
        val normRoot = ExplorerPathUtils.normalizePath(rootPath).trimEnd('/')
        val normCur = ExplorerPathUtils.normalizePath(currentPath).trimEnd('/')
        if (normCur == normRoot) return ""
        return if (normRoot.isEmpty()) {
            normCur.trimStart('/')
        } else {
            normCur.removePrefix("$normRoot/").trim('/')
        }
    }
}
