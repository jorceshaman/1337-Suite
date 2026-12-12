package com.danielsapps.suite1337.core.gallery

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import java.util.Locale

/**
 * MediaStore cursor queries and pure folder/item grouping, filtering, and sorting helpers
 * split out of [MediaStoreRepository].
 */
internal object MediaStoreQueryAndSortHelpers {

    private fun verifyMediaStoreEntry(dataPath: String?, sizeBytes: Long): Boolean =
        sizeBytes > 0L && !dataPath.isNullOrBlank()

    /**
     * Single indexed query pass against `MediaStore.Files` for cold-start Gallery loading when
     * `showHiddenFolders == false` (zero filesystem `File.walk` / `.nomedia` scans).
     */
    fun queryMediaStoreFilesSinglePass(
        context: Context,
        excludedAbsolutePrefixes: Set<String> = emptySet(),
        onEvictStaleUri: (Uri, String?) -> Unit
    ): List<GalleryMediaItem> {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.WIDTH,
            MediaStore.Files.FileColumns.HEIGHT,
            MediaStore.Files.FileColumns.DURATION,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_TAKEN,
            MediaStore.Files.FileColumns.BUCKET_ID,
            MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.DATA
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?, ?)"
        val selectionArgs = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO.toString()
        )
        val normalizedExclusions = excludedAbsolutePrefixes
            .map { it.replace('\\', '/').trimEnd('/').lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        val results = mutableListOf<GalleryMediaItem>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                selectionArgs,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val typeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val wCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.WIDTH)
                val hCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.HEIGHT)
                val durCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DURATION)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val takenCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_TAKEN)
                val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.BUCKET_DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val mediaType = cursor.getInt(typeCol)
                    val baseUri = when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> continue
                    }
                    val contentUri = ContentUris.withAppendedId(baseUri, id)
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val size = cursor.getLong(sizeCol)
                    if (!verifyMediaStoreEntry(dataPath, size)) {
                        onEvictStaleUri(contentUri, dataPath)
                        continue
                    }
                    val relPath = cursor.getString(relPathCol) ?: ""
                    if (NomediaCrawler.isSkippedDirectory(relPath, dataPath, normalizedExclusions)) {
                        continue
                    }
                    val modSec = cursor.getLong(modCol)
                    val name = cursor.getString(nameCol) ?: when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "video_$id"
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> "audio_$id"
                        else -> "image_$id"
                    }
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val family = when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaFamily.VIDEO
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ->
                            MediaFormatRegistry.fromExtension(ext)?.family ?: MediaFamily.AUDIO
                        else -> MediaFamily.IMAGE
                    }
                    val mime = cursor.getString(mimeCol) ?: MediaFormatRegistry.guessMimeType(ext, family)
                    val bucketId = cursor.getString(bucketIdCol) ?: when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "default_videos"
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> "default_audio"
                        else -> "default_images"
                    }
                    val bucketName = cursor.getString(bucketNameCol)?.takeIf { it.isNotBlank() }
                        ?: context.getString(
                            when (mediaType) {
                                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> R.string.gallery_fallback_movies
                                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> R.string.gallery_fallback_music
                                else -> R.string.gallery_fallback_pictures
                            }
                        )
                    val isVideo = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val idPrefix = when (mediaType) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "vid_"
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> "aud_"
                        else -> "img_"
                    }
                    val width = if (wCol >= 0 && !cursor.isNull(wCol) && mediaType != MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) cursor.getInt(wCol) else 0
                    val height = if (hCol >= 0 && !cursor.isNull(hCol) && mediaType != MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) cursor.getInt(hCol) else 0
                    val durationMs = if (durCol >= 0 && !cursor.isNull(durCol) && mediaType != MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE) {
                        cursor.getLong(durCol).coerceAtLeast(0L)
                    } else 0L
                    val takenMs = if (takenCol >= 0 && !cursor.isNull(takenCol) && mediaType != MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO) {
                        cursor.getLong(takenCol)
                    } else {
                        modSec * 1000L
                    }
                    results.add(
                        GalleryMediaItem(
                            id = "$idPrefix$id",
                            mediaStoreId = id,
                            uri = contentUri,
                            displayName = name,
                            mimeType = mime,
                            extension = ext,
                            sizeBytes = size,
                            width = width,
                            height = height,
                            durationMs = durationMs,
                            dateModifiedSec = modSec,
                            dateTakenMs = takenMs,
                            bucketId = bucketId,
                            bucketName = bucketName,
                            relativePath = relPath,
                            isVideo = isVideo,
                            isHiddenFile = false,
                            mediaFamily = family
                        )
                    )
                }
            }
        }
        return results
    }

    fun queryMediaStoreImages(
        context: Context,
        bucketIdFilter: String? = null,
        onEvictStaleUri: (Uri, String?) -> Unit
    ): List<GalleryMediaItem> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATA
        )
        val selection = if (bucketIdFilter != null) "${MediaStore.Images.Media.BUCKET_ID} = ?" else null
        val selectionArgs = if (bucketIdFilter != null) arrayOf(bucketIdFilter) else null
        val results = mutableListOf<GalleryMediaItem>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.Images.Media.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val size = cursor.getLong(sizeCol)
                    if (!verifyMediaStoreEntry(dataPath, size)) { onEvictStaleUri(contentUri, dataPath); continue }
                    val name = cursor.getString(nameCol) ?: "image_$id"
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val mime = cursor.getString(mimeCol) ?: MediaFormatRegistry.guessMimeType(ext, MediaFamily.IMAGE)
                    val bucketId = cursor.getString(bucketIdCol) ?: "default_images"
                    val bucketName = cursor.getString(bucketNameCol)?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.gallery_fallback_pictures)
                    results.add(
                        GalleryMediaItem(
                            id = "img_$id", mediaStoreId = id, uri = contentUri, displayName = name,
                            mimeType = mime, extension = ext, sizeBytes = size,
                            width = cursor.getInt(wCol), height = cursor.getInt(hCol), durationMs = 0L,
                            dateModifiedSec = cursor.getLong(modCol), dateTakenMs = cursor.getLong(takenCol),
                            bucketId = bucketId, bucketName = bucketName,
                            relativePath = cursor.getString(relPathCol) ?: "",
                            isVideo = false, isHiddenFile = false, mediaFamily = MediaFamily.IMAGE
                        )
                    )
                }
            }
        }
        return results
    }

    fun queryMediaStoreVideos(
        context: Context,
        bucketIdFilter: String? = null,
        onEvictStaleUri: (Uri, String?) -> Unit
    ): List<GalleryMediaItem> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE, MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.BUCKET_ID, MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH, MediaStore.Video.Media.DATA
        )
        val selection = if (bucketIdFilter != null) "${MediaStore.Video.Media.BUCKET_ID} = ?" else null
        val selectionArgs = if (bucketIdFilter != null) arrayOf(bucketIdFilter) else null
        val results = mutableListOf<GalleryMediaItem>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val takenCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val size = cursor.getLong(sizeCol)
                    if (!verifyMediaStoreEntry(dataPath, size)) { onEvictStaleUri(contentUri, dataPath); continue }
                    val name = cursor.getString(nameCol) ?: "video_$id"
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val mime = cursor.getString(mimeCol) ?: MediaFormatRegistry.guessMimeType(ext, MediaFamily.VIDEO)
                    val bucketId = cursor.getString(bucketIdCol) ?: "default_videos"
                    val bucketName = cursor.getString(bucketNameCol)?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.gallery_fallback_movies)
                    results.add(
                        GalleryMediaItem(
                            id = "vid_$id", mediaStoreId = id, uri = contentUri, displayName = name,
                            mimeType = mime, extension = ext, sizeBytes = size,
                            width = cursor.getInt(wCol), height = cursor.getInt(hCol),
                            durationMs = cursor.getLong(durCol).coerceAtLeast(0L),
                            dateModifiedSec = cursor.getLong(modCol), dateTakenMs = cursor.getLong(takenCol),
                            bucketId = bucketId, bucketName = bucketName,
                            relativePath = cursor.getString(relPathCol) ?: "",
                            isVideo = true, isHiddenFile = false, mediaFamily = MediaFamily.VIDEO
                        )
                    )
                }
            }
        }
        return results
    }

    fun queryMediaStoreAudio(
        context: Context,
        bucketIdFilter: String? = null,
        onEvictStaleUri: (Uri, String?) -> Unit
    ): List<GalleryMediaItem> {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.BUCKET_ID, MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Audio.Media.DATA
        )
        val selection = if (bucketIdFilter != null) "${MediaStore.Audio.Media.BUCKET_ID} = ?" else null
        val selectionArgs = if (bucketIdFilter != null) arrayOf(bucketIdFilter) else null
        val results = mutableListOf<GalleryMediaItem>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, selection, selectionArgs,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val bucketIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val size = cursor.getLong(sizeCol)
                    if (!verifyMediaStoreEntry(dataPath, size)) { onEvictStaleUri(contentUri, dataPath); continue }
                    val name = cursor.getString(nameCol) ?: "audio_$id"
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val spec = MediaFormatRegistry.fromExtension(ext)
                    val family = spec?.family ?: MediaFamily.AUDIO
                    val mime = cursor.getString(mimeCol) ?: MediaFormatRegistry.guessMimeType(ext, family)
                    val bucketId = cursor.getString(bucketIdCol) ?: "default_audio"
                    val bucketName = cursor.getString(bucketNameCol)?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.gallery_fallback_music)
                    val modSec = cursor.getLong(modCol)
                    results.add(
                        GalleryMediaItem(
                            id = "aud_$id", mediaStoreId = id, uri = contentUri, displayName = name,
                            mimeType = mime, extension = ext, sizeBytes = size,
                            width = 0, height = 0, durationMs = cursor.getLong(durCol).coerceAtLeast(0L),
                            dateModifiedSec = modSec, dateTakenMs = modSec * 1000L,
                            bucketId = bucketId, bucketName = bucketName,
                            relativePath = cursor.getString(relPathCol) ?: "",
                            isVideo = false, isHiddenFile = false, mediaFamily = family
                        )
                    )
                }
            }
        }
        return results
    }

    fun groupItemsIntoFolders(
        items: List<GalleryMediaItem>,
        isItemValid: (GalleryMediaItem) -> Boolean = { it.sizeBytes > 0L }
    ): List<GalleryFolder> = items.groupBy { it.bucketId }.mapNotNull { (bucketId, bucketItems) ->
        val validItems = bucketItems.filter(isItemValid)
        if (validItems.isEmpty()) return@mapNotNull null
        val sortedNewest = validItems.sortedByDescending { it.dateModifiedSec }
        val cover = sortedNewest.firstOrNull { !it.isAudio } ?: sortedNewest.first()
        val latest = sortedNewest.first()
        val classified = FolderMediaClassifier.classifyItems(validItems)
        GalleryFolder(
            bucketId = bucketId, displayName = latest.bucketName, relativePath = latest.relativePath,
            coverUri = cover.uri, coverIsVideo = cover.isVideo, itemCount = validItems.size,
            latestModifiedSec = latest.dateModifiedSec, isHiddenFolder = validItems.any { it.isHiddenFile },
            mediaTag = classified.tag, isManualTag = false, mediaTags = classified.tags
        )
    }

    fun filterAndSortFolders(
        folders: List<GalleryFolder>,
        prefs: GalleryPreferencesState,
        searchQuery: String,
        sortOption: GallerySortOption,
        mediaTypeFilter: FolderMediaTag? = null,
        tagSearchLabel: (FolderMediaTag) -> String = { it.name.replace('_', ' ') }
    ): List<GalleryFolder> {
        val q = searchQuery.trim().lowercase(Locale.US)
        val filtered = folders.filter { folder ->
            val matchesVisibility = prefs.isFolderVisible(folder.bucketId, folder.isHiddenFolder)
            val matchesMediaType = mediaTypeFilter == null ||
                mediaTypeFilter in folder.effectiveTags || folder.mediaTag == mediaTypeFilter
            val matchesQuery = q.isEmpty() ||
                folder.displayName.lowercase(Locale.US).contains(q) ||
                folder.relativePath.lowercase(Locale.US).contains(q) ||
                tagSearchLabel(folder.mediaTag).lowercase(Locale.US).contains(q) ||
                folder.effectiveTags.any { tagSearchLabel(it).lowercase(Locale.US).contains(q) }
            matchesVisibility && matchesMediaType && matchesQuery
        }
        return sortFolders(filtered, sortOption)
    }

    fun sortFolders(filtered: List<GalleryFolder>, sortOption: GallerySortOption): List<GalleryFolder> {
        val baseComparator = when (sortOption) {
            GallerySortOption.NAME_ASC -> compareBy<GalleryFolder> { it.displayName.lowercase(Locale.US) }
            GallerySortOption.NAME_DESC -> compareByDescending<GalleryFolder> { it.displayName.lowercase(Locale.US) }
            GallerySortOption.DATE_ASC, GallerySortOption.DATE_TAKEN_ASC -> compareBy<GalleryFolder> { it.latestModifiedSec }
            GallerySortOption.SIZE_DESC, GallerySortOption.RESOLUTION_DESC -> compareByDescending<GalleryFolder> { it.itemCount }
            GallerySortOption.SIZE_ASC, GallerySortOption.RESOLUTION_ASC -> compareBy<GalleryFolder> { it.itemCount }
            GallerySortOption.FOLDER_TYPE -> compareBy<GalleryFolder> { it.categoryType.ordinal }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.displayName }
            GallerySortOption.DATE_DESC, GallerySortOption.DATE_TAKEN_DESC, GallerySortOption.MIME_TYPE ->
                compareByDescending<GalleryFolder> { it.latestModifiedSec }
        }
        return filtered.sortedWith(
            compareByDescending<GalleryFolder> { it.isVirtualFavorites }
                .thenByDescending<GalleryFolder> { it.isPinned }
                .then(baseComparator)
        )
    }

    fun filterAndSortItems(
        items: List<GalleryMediaItem>,
        filter: GalleryMediaFilter,
        searchQuery: String,
        sortOption: GallerySortOption
    ): List<GalleryMediaItem> {
        val q = searchQuery.trim().lowercase(Locale.US)
        val filtered = items.filter { item ->
            val matchesFilter = when (filter) {
                GalleryMediaFilter.ALL -> true
                GalleryMediaFilter.PHOTOS -> item.isImage
                GalleryMediaFilter.VIDEOS -> item.isVideo
                GalleryMediaFilter.GIF_ANIMATED -> item.isAnimatedGifOrApng
                GalleryMediaFilter.RAW_DNG -> item.isRawDng || item.isRawOrExotic
                GalleryMediaFilter.MOTION_PHOTOS -> item.isLikelyMotionPhoto
                GalleryMediaFilter.AUDIO -> item.isAudio
            }
            val matchesQuery = q.isEmpty() ||
                item.displayName.lowercase(Locale.US).contains(q) ||
                item.mimeType.lowercase(Locale.US).contains(q) ||
                item.extension.lowercase(Locale.US).contains(q)
            matchesFilter && matchesQuery
        }
        return when (sortOption) {
            GallerySortOption.DATE_TAKEN_DESC -> filtered.sortedByDescending { it.effectiveDateTakenMs }
            GallerySortOption.DATE_TAKEN_ASC -> filtered.sortedBy { it.effectiveDateTakenMs }
            GallerySortOption.DATE_DESC -> filtered.sortedByDescending { it.dateModifiedSec }
            GallerySortOption.DATE_ASC -> filtered.sortedBy { it.dateModifiedSec }
            GallerySortOption.NAME_ASC -> filtered.sortedBy { it.displayName.lowercase(Locale.US) }
            GallerySortOption.NAME_DESC -> filtered.sortedByDescending { it.displayName.lowercase(Locale.US) }
            GallerySortOption.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            GallerySortOption.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
            GallerySortOption.RESOLUTION_DESC -> filtered.sortedWith(compareByDescending<GalleryMediaItem> { it.pixelCount }.thenByDescending { it.dateModifiedSec })
            GallerySortOption.RESOLUTION_ASC -> filtered.sortedWith(compareBy<GalleryMediaItem> { it.pixelCount }.thenByDescending { it.dateModifiedSec })
            GallerySortOption.MIME_TYPE -> filtered.sortedWith(compareBy<GalleryMediaItem> { it.mimeType.lowercase(Locale.US) }.thenByDescending { it.dateModifiedSec })
            GallerySortOption.FOLDER_TYPE -> filtered.sortedWith(compareBy<GalleryMediaItem> { it.bucketName.lowercase(Locale.US) }.thenBy { it.mediaFamily.ordinal }.thenByDescending { it.dateModifiedSec })
        }
    }
}
