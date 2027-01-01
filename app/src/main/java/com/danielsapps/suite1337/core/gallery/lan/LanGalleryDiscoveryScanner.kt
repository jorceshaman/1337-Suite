package com.danielsapps.suite1337.core.gallery.lan

import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbCanonicalKeys
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

object LanGalleryDiscoveryScanner {
    const val DEFAULT_MAX_DEPTH = 8
    const val DEFAULT_MAX_DIRECTORIES = 500
    const val DEFAULT_BFS_CONCURRENCY = 4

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
        thumbnailsRootFolderPath: String = "",
        showHiddenFolders: Boolean = false
    ): Boolean {
        val cleanName = folderName.trim()
        if (cleanName.isEmpty()) return true
        val lower = cleanName.lowercase(Locale.US)
        if (lower in EXCLUDED_DIR_NAMES_LOWER) return true
        if (!showHiddenFolders && cleanName.startsWith(".")) return true
        val normPath = ExplorerPathUtils.normalizePath(fullRemotePath).lowercase(Locale.US)
        val normThumbRoot = thumbnailsRootFolderPath.trim()
            .replace('\\', '/')
            .trimEnd('/')
            .lowercase(Locale.US)
        if (normThumbRoot.isNotEmpty()) {
            val thumbLeaf = normThumbRoot.substringAfterLast('/').takeIf { it.isNotBlank() }
            if (normPath == normThumbRoot || normPath.startsWith("$normThumbRoot/")) return true
            if (thumbLeaf != null && lower == thumbLeaf && thumbLeaf.contains("1337")) return true
        }
        return false
    }

    /**
     * Classifies media strictly via case-insensitive filename extension in [MediaFormatRegistry]
     * first (because raw SMB `FileIdBothDirectoryInformation` entries have `mimeType == null`),
     * falling back to [ExplorerNode.isVisualMedia] / MIME type only if extension is unrecognized.
     */
    fun resolveMediaFamily(node: ExplorerNode): MediaFamily? {
        if (node.isDirectory) return null
        val extFromName = node.name.substringAfterLast('.', "")
            .takeIf { it.isNotBlank() && '.' in node.name }
            ?.lowercase(Locale.US)
            .orEmpty()
        val ext = extFromName.ifBlank { node.extension.lowercase(Locale.US) }
        if (ext.isNotEmpty()) {
            MediaFormatRegistry.fromExtension(ext)?.family?.let { return it }
        }
        if (node.isVisualMedia) {
            return if (node.isVideo) MediaFamily.VIDEO else MediaFamily.IMAGE
        }
        return node.mimeType.takeIf { it.isNotBlank() }
            ?.let { MediaFormatRegistry.fromMimeType(it)?.family }
    }

    fun isSupportedGalleryMediaNode(node: ExplorerNode): Boolean {
        val family = resolveMediaFamily(node) ?: return false
        return family == MediaFamily.IMAGE ||
            family == MediaFamily.VIDEO ||
            family == MediaFamily.AUDIO ||
            family == MediaFamily.TRACKER ||
            family == MediaFamily.MIDI
    }

    fun defaultDisplayNameFor(remotePath: String, serverDisplayName: String): String {
        val norm = ExplorerPathUtils.normalizePath(remotePath)
        val leaf = norm.trimEnd('/').substringAfterLast('/')
        return leaf.ifBlank {
            RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverDisplayName).ifBlank { "Network Folder" }
        }
    }

    suspend fun discoverAlbums(
        registration: IncludedNetworkGalleryFolderEntity,
        fileSystem: ExplorerFileSystem,
        thumbnailsRootFolderPath: String = "",
        showHiddenFolders: Boolean = false,
        mirroredThumbDbStore: MirroredThumbDbStore? = null,
        canonicalServerLabel: String = "",
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxDirectories: Int = DEFAULT_MAX_DIRECTORIES,
        concurrency: Int = DEFAULT_BFS_CONCURRENCY,
        onProgressAlbums: (suspend (List<LanGalleryAlbumSummary>) -> Unit)? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): List<LanGalleryAlbumSummary> = withContext(ioDispatcher) {
        val rootPath = ExplorerPathUtils.normalizePath(registration.remotePath).let {
            if (it.length > 1) it.trimEnd('/') else it
        }
        val cleanServer = canonicalServerLabel.ifBlank {
            RemoteCanonicalIdentity.stripProtocolBadgePrefix(registration.serverDisplayName)
        }
        val baseTitle = registration.customDisplayName.ifBlank {
            defaultDisplayNameFor(rootPath, cleanServer)
        }
        val provider = fileSystem.providerType
        val discovered = ArrayList<LanGalleryAlbumSummary>()

        if (!registration.includeSubfolders) {
            val entries = fileSystem.listDirectory(rootPath, includeHidden = showHiddenFolders)
            val directChildDirs = entries.filter {
                it.isDirectory && !shouldSkipSubfolder(it.name, it.path, thumbnailsRootFolderPath, showHiddenFolders)
            }
            val directSummary = summarizeDirectory(
                registration = registration,
                cleanServer = cleanServer,
                baseTitle = baseTitle,
                provider = provider,
                dirPath = rootPath,
                relativeSubPath = "",
                entries = entries,
                mirroredThumbDbStore = mirroredThumbDbStore,
                childSubfolderCount = directChildDirs.size
            )
            // If root has 0 direct loose media files but has child subfolders, borrow a cached cover from child 1.
            val enriched = if (directSummary.itemCount == 0 && directChildDirs.isNotEmpty() && mirroredThumbDbStore != null) {
                val firstChildPath = ExplorerPathUtils.normalizePath(directChildDirs.first().path)
                val firstChildSpec = MirroredThumbFolderSpec(
                    mountId = registration.mountId,
                    providerType = provider,
                    folderPath = firstChildPath,
                    serverLabelOrHost = cleanServer,
                    shareOrVolumeLabel = ""
                )
                val cachedEntry = runCatching {
                    mirroredThumbDbStore.loadExistingIndexMapSync(firstChildSpec).values.firstOrNull()
                }.getOrNull()
                if (cachedEntry != null) {
                    directSummary.copy(
                        coverRelativePath = "$firstChildPath/${cachedEntry.fileName}",
                        coverName = cachedEntry.fileName,
                        coverSizeBytes = cachedEntry.sourceSizeBytes,
                        coverModifiedMs = cachedEntry.sourceModifiedMs
                    )
                } else directSummary
            } else directSummary
            discovered.add(enriched)
            return@withContext discovered
        }

        // Level-by-level parallel BFS bounded by Semaphore(4).
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        val visited = HashSet<String>()
        var currentLevel: List<Pair<String, Int>> = listOf(rootPath to 0)
        visited.add(rootPath.lowercase(Locale.US))
        var rootDirectSubfolderCount = 0

        while (currentLevel.isNotEmpty() && visited.size <= maxDirectories) {
            currentCoroutineContext().ensureActive()
            val levelResults = coroutineScope {
                currentLevel.map { (currentPath, depth) ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val entries = if (depth == 0) {
                                // Root failure bubbles up so caller keeps snapshot or shows Offline · Tap to Retry.
                                fileSystem.listDirectory(currentPath, includeHidden = showHiddenFolders)
                            } else {
                                runCatching {
                                    fileSystem.listDirectory(currentPath, includeHidden = showHiddenFolders)
                                }.getOrElse { return@withPermit null }
                            }
                            Triple(currentPath, depth, entries)
                        }
                    }
                }.awaitAll().filterNotNull()
            }

            val nextLevel = ArrayList<Pair<String, Int>>()
            var addedThisLevel = false
            for ((currentPath, depth, entries) in levelResults) {
                val relSub = relativeSubPath(rootPath, currentPath)
                val childDirs = entries.filter {
                    it.isDirectory && !shouldSkipSubfolder(it.name, it.path, thumbnailsRootFolderPath, showHiddenFolders)
                }
                if (depth == 0) {
                    rootDirectSubfolderCount = childDirs.size
                }
                val directMediaCount = entries.count(::isSupportedGalleryMediaNode)
                if (directMediaCount > 0) {
                    discovered.add(
                        summarizeDirectory(
                            registration = registration,
                            cleanServer = cleanServer,
                            baseTitle = baseTitle,
                            provider = provider,
                            dirPath = currentPath,
                            relativeSubPath = relSub,
                            entries = entries,
                            mirroredThumbDbStore = mirroredThumbDbStore,
                            childSubfolderCount = childDirs.size
                        )
                    )
                    addedThisLevel = true
                }
                if (depth < maxDepth) {
                    for (dir in childDirs) {
                        val childPath = ExplorerPathUtils.normalizePath(dir.path).let {
                            if (it.length > 1) it.trimEnd('/') else it
                        }
                        val key = childPath.lowercase(Locale.US)
                        if (visited.size >= maxDirectories) break
                        if (visited.add(key)) {
                            nextLevel.add(childPath to (depth + 1))
                        }
                    }
                }
            }
            if (addedThisLevel && onProgressAlbums != null) {
                onProgressAlbums(discovered.toList())
            }
            currentLevel = nextLevel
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
                    serverDisplayName = cleanServer,
                    displayName = baseTitle,
                    itemCount = 0,
                    latestModifiedSec = 0L,
                    coverRelativePath = "",
                    coverName = "",
                    coverIsVideo = false,
                    coverSizeBytes = 0L,
                    coverModifiedMs = 0L,
                    includeSubfolders = true,
                    tieToHiddenToggle = registration.tieToHiddenToggle,
                    isOfflineCached = false,
                    parentRelativePath = "",
                    mediaTagName = FolderMediaTag.MIXED.name,
                    childSubfolderCount = rootDirectSubfolderCount
                )
            )
        }
        discovered
    }

    private fun summarizeDirectory(
        registration: IncludedNetworkGalleryFolderEntity,
        cleanServer: String,
        baseTitle: String,
        provider: ExplorerProviderType,
        dirPath: String,
        relativeSubPath: String,
        entries: List<ExplorerNode>,
        mirroredThumbDbStore: MirroredThumbDbStore?,
        childSubfolderCount: Int
    ): LanGalleryAlbumSummary {
        var count = 0
        var latestMs = 0L
        var totalSizeBytes = 0L
        val mediaExtensions = ArrayList<String>()
        var firstCachedVisualCover: ExplorerNode? = null
        var bestVisualCover: ExplorerNode? = null
        var bestAnyCover: ExplorerNode? = null

        val normDirPath = ExplorerPathUtils.normalizePath(dirPath).let {
            if (it.length > 1) it.trimEnd('/') else it
        }
        val cachedThumbNames: Set<String> = if (mirroredThumbDbStore != null) {
            runCatching {
                val spec = MirroredThumbFolderSpec(
                    mountId = registration.mountId,
                    providerType = provider,
                    folderPath = normDirPath,
                    serverLabelOrHost = cleanServer,
                    shareOrVolumeLabel = ""
                )
                mirroredThumbDbStore.loadExistingIndexMapSync(spec).keys
            }.getOrDefault(emptySet())
        } else emptySet()

        for (node in entries) {
            val family = resolveMediaFamily(node) ?: continue
            count++
            totalSizeBytes += node.sizeBytes.coerceAtLeast(0L)
            val ext = node.name.substringAfterLast('.', "").lowercase(Locale.US)
                .ifBlank { node.extension.lowercase(Locale.US) }
            if (ext.isNotEmpty()) mediaExtensions.add(ext)
            val modMs = GallerySortComparators.normalizeEpochMs(node.modifiedMs)
            if (modMs > latestMs) latestMs = modMs
            val isVisual = family == MediaFamily.IMAGE || family == MediaFamily.VIDEO
            if (isVisual) {
                if (cachedThumbNames.isNotEmpty() && ThumbCanonicalKeys.entryName(node.name) in cachedThumbNames) {
                    val curCached = firstCachedVisualCover
                    if (curCached == null ||
                        GallerySortComparators.compareNaturalCaseInsensitive(node.name, curCached.name) < 0
                    ) {
                        firstCachedVisualCover = node
                    }
                }
                val curBestVisual = bestVisualCover
                val curBestVisualMs = curBestVisual?.let { GallerySortComparators.normalizeEpochMs(it.modifiedMs) } ?: Long.MIN_VALUE
                if (curBestVisual == null ||
                    modMs > curBestVisualMs ||
                    (modMs == curBestVisualMs &&
                        GallerySortComparators.compareNaturalCaseInsensitive(node.name, curBestVisual.name) < 0)
                ) {
                    bestVisualCover = node
                }
            }
            val curBestAny = bestAnyCover
            val curBestAnyMs = curBestAny?.let { GallerySortComparators.normalizeEpochMs(it.modifiedMs) } ?: Long.MIN_VALUE
            if (curBestAny == null ||
                modMs > curBestAnyMs ||
                (modMs == curBestAnyMs &&
                    GallerySortComparators.compareNaturalCaseInsensitive(node.name, curBestAny.name) < 0)
            ) {
                bestAnyCover = node
            }
        }

        val cover = firstCachedVisualCover ?: bestVisualCover ?: bestAnyCover
        val coverFamily = cover?.let(::resolveMediaFamily)
        val albumTitle = if (relativeSubPath.isBlank()) {
            baseTitle
        } else {
            relativeSubPath.substringAfterLast('/').ifBlank { baseTitle }
        }
        val parentRel = if (relativeSubPath.isBlank()) {
            ""
        } else {
            val parentPart = relativeSubPath.substringBeforeLast('/', "").takeIf { '/' in relativeSubPath }.orEmpty()
            if (parentPart.isEmpty()) baseTitle else "$baseTitle/$parentPart"
        }
        val classifiedTag = FolderMediaClassifier.classifyExtensions(mediaExtensions)
        val coverFullPath = if (cover != null) {
            if (normDirPath == "/") "/${cover.name}" else "$normDirPath/${cover.name}"
        } else ""

        return LanGalleryAlbumSummary(
            bucketId = LanGalleryIds.albumBucketId(registration.folderId, relativeSubPath),
            registrationFolderId = registration.folderId,
            rootUri = registration.rootUri,
            mountId = registration.mountId,
            albumRemotePath = normDirPath,
            serverId = registration.serverId,
            protocolLabel = registration.protocolLabel,
            serverDisplayName = cleanServer,
            displayName = albumTitle,
            itemCount = count,
            latestModifiedSec = latestMs / 1_000L,
            coverRelativePath = coverFullPath,
            coverName = cover?.name.orEmpty(),
            coverIsVideo = coverFamily == MediaFamily.VIDEO,
            coverSizeBytes = cover?.sizeBytes?.coerceAtLeast(0L) ?: 0L,
            coverModifiedMs = cover?.let { GallerySortComparators.normalizeEpochMs(it.modifiedMs) } ?: 0L,
            includeSubfolders = registration.includeSubfolders,
            tieToHiddenToggle = registration.tieToHiddenToggle,
            isOfflineCached = false,
            parentRelativePath = parentRel,
            mediaTagName = classifiedTag.name,
            childSubfolderCount = childSubfolderCount,
            totalSizeBytes = totalSizeBytes,
            latestModifiedMs = latestMs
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
