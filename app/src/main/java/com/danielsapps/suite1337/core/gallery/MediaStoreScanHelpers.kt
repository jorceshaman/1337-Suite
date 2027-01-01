package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import java.io.File
import java.util.Locale

internal object MediaStoreScanHelpers {
    private const val HIDDEN_BUCKET_PREFIX = MediaStoreRepository.HIDDEN_BUCKET_PREFIX
    private const val DISK_BUCKET_PREFIX = MediaStoreRepository.DISK_BUCKET_PREFIX

    fun collectAllMediaItems(
        context: Context,
        appSettingsPreferences: AppSettingsPreferences?,
        safScanner: SafNomediaScanner,
        includeHiddenFolders: Boolean,
        onEvictStaleUri: (Uri, String?) -> Unit
    ): List<GalleryMediaItem> {
        val thumbRootExcludePaths = buildThumbRootExcludePrefixes(appSettingsPreferences)
        if (!includeHiddenFolders) {
            return MediaStoreQueryAndSortHelpers.queryMediaStoreFilesSinglePass(
                context = context,
                excludedAbsolutePrefixes = thumbRootExcludePaths,
                onEvictStaleUri = onEvictStaleUri
            )
                .distinctBy { it.uri.toString() }
                .distinctBy { it.id }
        }
        val msImages = MediaStoreQueryAndSortHelpers.queryMediaStoreImages(context, null, onEvictStaleUri)
        val msVideos = MediaStoreQueryAndSortHelpers.queryMediaStoreVideos(context, null, onEvictStaleUri)
        val msAudio = MediaStoreQueryAndSortHelpers.queryMediaStoreAudio(context, null, onEvictStaleUri)
        val msAll = msImages + msVideos + msAudio
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val rootPath = root?.absolutePath?.trimEnd(File.separatorChar).orEmpty()
        val indexedPathsLower = HashSet<String>(msAll.size * 3)
        val bucketByRelDir = HashMap<String, Pair<String, String>>()
        msAll.forEach { item ->
            val relNorm = normalizeRelDir(item.relativePath)
            if (relNorm.isNotEmpty() && !bucketByRelDir.containsKey(relNorm)) {
                bucketByRelDir[relNorm] = item.bucketId to item.bucketName
            }
            if (rootPath.isNotEmpty()) {
                val inferred = buildAbsolutePath(rootPath, item.relativePath, item.displayName)
                indexedPathsLower += inferred.lowercase(Locale.US)
                runCatching { File(inferred).canonicalPath.lowercase(Locale.US) }.getOrNull()?.let { indexedPathsLower += it }
            }
        }
        queryMediaStoreDataPaths(context).forEach { dataPath ->
            indexedPathsLower += dataPath.lowercase(Locale.US)
            runCatching { File(dataPath).canonicalPath.lowercase(Locale.US) }.getOrNull()?.let { indexedPathsLower += it }
        }
        val diskItems = scanStorageForUnindexedAndHidden(context, root, indexedPathsLower, bucketByRelDir, includeHiddenFolders = true, thumbRootExcludePrefixes = thumbRootExcludePaths)
        return (msAll + diskItems + safHiddenItems(appSettingsPreferences, safScanner, includeHiddenFolders = true))
            .filterNot { item -> isUnderThumbnailsRoot(item.uri.path, item.relativePath, rootPath, thumbRootExcludePaths) }
            .distinctBy { it.uri.toString() }
            .distinctBy { it.id }
    }

    internal fun buildThumbRootExcludePrefixes(prefs: AppSettingsPreferences?): Set<String> {
        val defaultRoot = com.danielsapps.suite1337.core.settings.AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH
        val configured = prefs?.settingsState?.value?.thumbnailsRootFolderPath.orEmpty()
        return buildSet {
            add(defaultRoot.replace('\\', '/').trimEnd('/').lowercase(Locale.US))
            if (configured.isNotBlank()) add(configured.replace('\\', '/').trimEnd('/').lowercase(Locale.US))
        }
    }

    private fun isUnderThumbnailsRoot(uriPath: String?, relPath: String, rootPath: String, prefixes: Set<String>): Boolean {
        val candidate = uriPath?.takeIf { it.startsWith("/") }
            ?: if (rootPath.isNotEmpty() && relPath.isNotBlank()) "$rootPath/${relPath.trim('/')}" else return false
        val norm = candidate.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
        return prefixes.any { prefix -> norm == prefix || norm.startsWith("$prefix/") }
    }

    private fun queryMediaStoreDataPaths(context: Context): List<String> {
        val paths = ArrayList<String>()
        val proj = arrayOf(MediaStore.MediaColumns.DATA)
        listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        ).forEach { uri ->
            runCatching {
                context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                    val col = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (col >= 0) while (c.moveToNext()) c.getString(col)?.takeIf { it.isNotBlank() }?.let(paths::add)
                }
            }
        }
        return paths
    }

    internal fun safHiddenItems(
        appSettingsPreferences: AppSettingsPreferences?,
        safScanner: SafNomediaScanner,
        includeHiddenFolders: Boolean
    ): List<GalleryMediaItem> {
        if (!includeHiddenFolders || AllFilesAccess.isGranted()) return emptyList()
        val trees = appSettingsPreferences?.settingsState?.value?.nomediaSafTreeUris.orEmpty()
        if (trees.isEmpty()) return emptyList()
        return runCatching { safScanner.scanHiddenFolders(trees) }.getOrDefault(emptyList())
    }

    private fun mountedVolumeRoots(context: Context): List<File> {
        val roots = LinkedHashMap<String, File>()
        fun add(dir: File?) {
            if (dir == null || !dir.exists() || !dir.isDirectory || !dir.canRead()) return
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            roots.putIfAbsent(key, dir)
        }
        add(runCatching { Environment.getExternalStorageDirectory() }.getOrNull())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val sm = context.getSystemService(StorageManager::class.java)
                sm?.storageVolumes?.forEach { v ->
                    if (v.state == Environment.MEDIA_MOUNTED || v.state == Environment.MEDIA_MOUNTED_READ_ONLY) add(v.directory)
                }
            }
        }
        return roots.values.toList()
    }

    internal fun scanStorageForUnindexedAndHidden(
        context: Context,
        root: File?,
        indexedPathsLower: Set<String>,
        bucketByRelDir: Map<String, Pair<String, String>>,
        includeHiddenFolders: Boolean,
        thumbRootExcludePrefixes: Set<String> = emptySet()
    ): List<GalleryMediaItem> {
        val volumeRoots = mountedVolumeRoots(context).ifEmpty { listOfNotNull(root?.takeIf { it.exists() && it.canRead() }) }
        if (volumeRoots.isEmpty()) return emptyList()
        val primaryCanonical = root?.let { runCatching { it.canonicalPath }.getOrNull() }
        val collected = mutableListOf<GalleryMediaItem>()
        NomediaCrawler.crawl(
            volumeRoots = volumeRoots,
            excludedAbsoluteRoots = thumbRootExcludePrefixes
        ) { crawled ->
            if (crawled.supportedFiles.isEmpty()) return@crawl
            val dir = crawled.directory
            val dirNorm = dir.absolutePath.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
            if (thumbRootExcludePrefixes.any { p -> dirNorm == p || dirNorm.startsWith("$p/") }) return@crawl
            val relDisplay = crawled.relativePath
            val relNorm = normalizeRelDir(relDisplay)
            if (crawled.isNomediaHidden) {
                if (!includeHiddenFolders) return@crawl
                val bucketId = "$HIDDEN_BUCKET_PREFIX${dir.absolutePath}"
                val bucketName = dir.name.ifBlank { context.getString(R.string.gallery_fallback_hidden) }
                crawled.supportedFiles.forEach { child ->
                    fileToMediaItem(child, bucketId, bucketName, relDisplay, true)?.let(collected::add)
                }
            } else {
                val isPrimary = primaryCanonical != null && runCatching { crawled.volumeRoot.canonicalPath }.getOrNull() == primaryCanonical
                val existingBucket = if (isPrimary) bucketByRelDir[relNorm] else null
                val bucketId = existingBucket?.first ?: "$DISK_BUCKET_PREFIX${dir.absolutePath}"
                val bucketName = existingBucket?.second ?: dir.name.ifBlank { context.getString(R.string.gallery_fallback_storage) }
                crawled.supportedFiles.forEach { child ->
                    val childLower = child.absolutePath.lowercase(Locale.US)
                    val childCanon = runCatching { child.canonicalPath.lowercase(Locale.US) }.getOrNull()
                    if (childLower !in indexedPathsLower && (childCanon == null || childCanon !in indexedPathsLower)) {
                        fileToMediaItem(child, bucketId, bucketName, relDisplay, false)?.let(collected::add)
                    }
                }
            }
        }
        return collected
    }

    fun scanSingleDirectory(context: Context, folderAbsolutePath: String, asHidden: Boolean): List<GalleryMediaItem> {
        val dir = File(folderAbsolutePath)
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return emptyList()
        val rootPath = runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrDefault("")
        val relFromRoot = dir.absolutePath.removePrefix(rootPath).trimStart(File.separatorChar)
        val bucketId = "${if (asHidden) HIDDEN_BUCKET_PREFIX else DISK_BUCKET_PREFIX}${dir.absolutePath}"
        val bucketName = dir.name.ifBlank {
            if (asHidden) context.getString(R.string.gallery_fallback_hidden)
            else context.getString(R.string.gallery_fallback_folder)
        }
        val relDisplay = if (relFromRoot.isBlank()) "$bucketName/" else "$relFromRoot/"
        return dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") && it.length() > 0L }
            ?.mapNotNull { fileToMediaItem(it, bucketId, bucketName, relDisplay, asHidden) }.orEmpty()
    }

    fun fileToMediaItem(file: File, bucketId: String, bucketName: String, relativePath: String, isHidden: Boolean): GalleryMediaItem? {
        val ext = file.extension.lowercase(Locale.US)
        val spec = MediaFormatRegistry.fromExtension(ext) ?: return null
        val modMs = GallerySortComparators.normalizeEpochMs(file.lastModified())
        return GalleryMediaItem(
            id = "${if (isHidden) "hidden:" else "disk:"}${file.absolutePath}",
            mediaStoreId = null, uri = Uri.fromFile(file), displayName = file.name,
            mimeType = spec.canonicalMime, extension = ext, sizeBytes = file.length(),
            width = 0, height = 0, durationMs = 0L, dateModifiedSec = modMs / 1_000L, dateTakenMs = modMs,
            bucketId = bucketId, bucketName = bucketName, relativePath = relativePath,
            isVideo = spec.family == MediaFamily.VIDEO, isHiddenFile = isHidden, mediaFamily = spec.family,
            dateModifiedMs = modMs
        )
    }

    private fun normalizeRelDir(relativePath: String): String =
        relativePath.replace('\\', '/').trim('/').lowercase(Locale.US)

    private fun buildAbsolutePath(rootPath: String, relativePath: String, displayName: String): String {
        val cleanRel = relativePath.replace('\\', '/').trim('/')
        return if (cleanRel.isEmpty()) "$rootPath/$displayName" else "$rootPath/$cleanRel/$displayName"
    }
}
