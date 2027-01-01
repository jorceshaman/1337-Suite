package com.danielsapps.suite1337.core.gallery

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import java.util.Locale

enum class GalleryViewMode(@param:StringRes @get:StringRes val labelRes: Int) {
    FOLDERS(R.string.view_mode_folders),
    ALL_MEDIA(R.string.view_mode_all_media)
}

enum class FolderFilterMode(@param:StringRes @get:StringRes val labelRes: Int) {
    EXCLUDE_MODE(R.string.gallery_filter_mode_exclude),
    INCLUDE_ONLY_MODE(R.string.gallery_filter_mode_include)
}

enum class GalleryMediaFilter(@param:StringRes @get:StringRes val labelRes: Int) {
    ALL(R.string.gallery_filter_all),
    PHOTOS(R.string.gallery_filter_photos),
    VIDEOS(R.string.gallery_filter_videos),
    GIF_ANIMATED(R.string.gallery_filter_gif_animated),
    RAW_DNG(R.string.gallery_filter_raw_dng),
    MOTION_PHOTOS(R.string.gallery_filter_motion_photos),
    AUDIO(R.string.gallery_filter_audio_trackers)
}

enum class GallerySortOption(@param:StringRes @get:StringRes val labelRes: Int) {
    DATE_TAKEN_DESC(R.string.sort_date_taken_desc),
    DATE_TAKEN_ASC(R.string.sort_date_taken_asc),
    DATE_DESC(R.string.sort_date_desc),
    DATE_ASC(R.string.sort_date_asc),
    NAME_ASC(R.string.sort_name_asc),
    NAME_DESC(R.string.sort_name_desc),
    SIZE_DESC(R.string.sort_size_desc),
    SIZE_ASC(R.string.sort_size_asc),
    RESOLUTION_DESC(R.string.sort_resolution_desc),
    RESOLUTION_ASC(R.string.sort_resolution_asc),
    MIME_TYPE(R.string.sort_mime_type),
    FOLDER_TYPE(R.string.sort_folder_type)
}

data class GalleryFolder(
    val bucketId: String,
    val displayName: String,
    val relativePath: String,
    val coverUri: Uri,
    val coverIsVideo: Boolean,
    val itemCount: Int,
    val latestModifiedSec: Long,
    val isHiddenFolder: Boolean = false,
    val mediaTag: FolderMediaTag = FolderMediaTag.MIXED,
    val isManualTag: Boolean = false,
    val mediaTags: Set<FolderMediaTag> = setOf(mediaTag),
    val isPinned: Boolean = false,
    val isProtected: Boolean = false,
    val isVirtualFavorites: Boolean = false,
    val hasCustomCover: Boolean = false,
    /** Non-[RollupKind.NONE] when this card is a collapsed parent produced by [FolderRollup]. */
    val rollupKind: RollupKind = RollupKind.NONE,
    /** Every descendant leaf bucket id represented by this parent card (excludes [bucketId] itself). */
    val memberBucketIds: List<String> = emptyList(),
    /** True when the folder sits on disk behind a `.nomedia` marker (own or inherited from an ancestor). */
    val hasNomedia: Boolean = isHiddenFolder,
    val categoryType: FolderCategoryType = FolderMediaClassifier.categoryFromTag(mediaTag),
    val isManualCategory: Boolean = false,
    val lanMeta: com.danielsapps.suite1337.core.gallery.lan.LanGalleryFolderMeta? = null,
    val explorerThumbRequest: com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest? = null,
    /** Count of descendant subfolders folded into this card by [GallerySubfolderGroupingEngine]. */
    val groupedSubfolderCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val latestModifiedMs: Long = 0L
) {
    val effectiveLatestModifiedMs: Long
        get() = GallerySortComparators.effectiveFolderModifiedMs(this)
    val isLanFolder: Boolean
        get() = lanMeta != null || bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)

    val isRollupParent: Boolean
        get() = rollupKind != RollupKind.NONE

    /** Virtual parent cards own no files themselves; only real buckets list direct media. */
    val ownsDirectMedia: Boolean
        get() = !FolderRollup.isRollupId(bucketId)

    /** `File`-backed Coil model for `.nomedia` `file://` covers, or the `content://` [coverUri]. */
    val coverCoilModel: Any
        get() = WideFormatImageLoader.coilModelFor(coverUri)

    val effectiveTags: Set<FolderMediaTag>
        get() = mediaTags.ifEmpty { setOf(mediaTag) }

    val launchMode: FolderLaunchMode
        get() = FolderMediaClassifier.resolveLaunchMode(effectiveTags, mediaTag)
}

@Composable
fun GalleryFolder.resolveAllTagsLabel(): String =
    if (effectiveTags.size <= 1) {
        stringResource(mediaTag.labelRes)
    } else {
        buildList {
            for (tag in effectiveTags) {
                add(stringResource(tag.labelRes))
            }
        }.joinToString(" · ")
    }

data class GalleryMediaItem(
    val id: String,
    val mediaStoreId: Long?,
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val extension: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val dateModifiedSec: Long,
    val dateTakenMs: Long,
    val bucketId: String,
    val bucketName: String,
    val relativePath: String,
    val isVideo: Boolean,
    val isHiddenFile: Boolean = false,
    val mediaFamily: MediaFamily = if (isVideo) {
        MediaFamily.VIDEO
    } else {
        MediaFormatRegistry.fromExtension(extension)?.family
            ?: MediaFormatRegistry.fromMimeType(mimeType)?.family
            ?: MediaFamily.IMAGE
    },
    val explorerThumbRequest: com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest? = null,
    val dateModifiedMs: Long = 0L
) {
    val isLanItem: Boolean
        get() = explorerThumbRequest != null || bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)

    val isAudio: Boolean
        get() = mediaFamily == MediaFamily.AUDIO ||
            mediaFamily == MediaFamily.TRACKER ||
            mediaFamily == MediaFamily.MIDI

    val isTrackerOrMidi: Boolean
        get() = mediaFamily == MediaFamily.TRACKER || mediaFamily == MediaFamily.MIDI

    val isImage: Boolean
        get() = mediaFamily == MediaFamily.IMAGE && !isVideo

    /** `File`-backed Coil model for `.nomedia` `file://` items, or the `content://` [uri]. */
    val coilModel: Any
        get() = WideFormatImageLoader.coilModelFor(uri)

    val formatBadge: String?
        get() = GalleryFormatUtils.computeFormatBadge(
            extension = extension,
            mimeType = mimeType,
            isVideo = isVideo
        )

    val isRawOrExotic: Boolean
        get() = isImage && GalleryFormatUtils.isRawOrExoticImage(extension, mimeType)

    val isRawDng: Boolean
        get() {
            if (!isImage) return false
            val ext = extension.lowercase(Locale.US)
            val mime = mimeType.lowercase(Locale.US)
            return ext in MediaFormatRegistry.RAW_EXTENSIONS ||
                mime.contains("x-adobe-dng") ||
                mime.contains("raw")
        }

    val isAnimatedGifOrApng: Boolean
        get() {
            if (!isImage) return false
            val ext = extension.lowercase(Locale.US)
            val mime = mimeType.lowercase(Locale.US)
            return ext == "gif" || ext == "apng" ||
                mime == "image/gif" || mime == "image/apng"
        }

    val isLikelyMotionPhoto: Boolean
        get() {
            if (!isImage) return false
            val ext = extension.lowercase(Locale.US)
            if (ext != "jpg" && ext != "jpeg" && ext != "heic" && ext != "heif") return false
            val upper = displayName.uppercase(Locale.US)
            return upper.startsWith("MVIMG_") ||
                upper.contains(".MP.") ||
                upper.contains("_MP.") ||
                upper.contains("MOTION") ||
                (upper.startsWith("PXL_") && upper.endsWith(".MP.JPG"))
        }

    val isTiff: Boolean
        get() = isImage && (extension.equals("tif", true) ||
            extension.equals("tiff", true) ||
            mimeType.equals("image/tiff", true))

    val pixelCount: Long
        get() = width.toLong().coerceAtLeast(0L) * height.toLong().coerceAtLeast(0L)

    val effectiveDateTakenMs: Long
        get() = GallerySortComparators.effectiveDateTakenMs(this)

    val effectiveDateModifiedMs: Long
        get() = GallerySortComparators.effectiveDateModifiedMs(this)

    val dateDayKey: Long
        get() = effectiveDateTakenMs / 86_400_000L
}

/**
 * Facade delegating all format lookups to the canonical [MediaFormatRegistry].
 */
object GalleryFormatUtils {

    val SUPPORTED_IMAGE_EXTENSIONS: Set<String>
        get() = MediaFormatRegistry.IMAGE_EXTENSIONS

    val SUPPORTED_VIDEO_EXTENSIONS: Set<String>
        get() = MediaFormatRegistry.VIDEO_EXTENSIONS

    val SUPPORTED_AUDIO_EXTENSIONS: Set<String>
        get() = MediaFormatRegistry.ALL_AUDIO_LIKE_EXTENSIONS

    val RAW_EXTENSIONS: Set<String>
        get() = MediaFormatRegistry.RAW_EXTENSIONS

    val EXOTIC_IMAGE_EXTENSIONS: Set<String>
        get() = MediaFormatRegistry.EXOTIC_IMAGE_EXTENSIONS

    fun isRawOrExoticImage(extension: String, mimeType: String): Boolean {
        return MediaFormatRegistry.isRawOrExoticImage(extension, mimeType)
    }

    fun computeFormatBadge(extension: String, mimeType: String, isVideo: Boolean): String? {
        return MediaFormatRegistry.computeFormatBadge(extension, mimeType, isVideo)
    }

    fun guessMimeType(extension: String, isVideo: Boolean): String {
        val fallback = if (isVideo) MediaFamily.VIDEO else MediaFamily.IMAGE
        return MediaFormatRegistry.guessMimeType(extension, fallback)
    }
}

enum class ThumbnailFitMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val shortLabelRes: Int
) {
    SQUARED_CROP(R.string.thumbnail_fit_squared_crop, R.string.thumbnail_fit_squared_short),
    NO_CROP(R.string.thumbnail_fit_no_crop, R.string.thumbnail_fit_no_crop_short);

    fun toggled(): ThumbnailFitMode = if (this == SQUARED_CROP) NO_CROP else SQUARED_CROP
}

enum class FolderDetailSubfolderLayout(@param:StringRes @get:StringRes val labelRes: Int) {
    TOP_GRID_TILES(R.string.gallery_subfolder_layout_top_grid_tiles),
    HORIZONTAL_STRIP(R.string.gallery_subfolder_layout_horizontal_strip);

    companion object {
        fun fromStored(raw: String?): FolderDetailSubfolderLayout =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: TOP_GRID_TILES
    }
}

/**
 * Pure JVM-testable sizing, column clamping, pinch-zoom step math, and dynamic Coil pixel target
 * sizing shared by Folders View, Folder Detail, All Media, Offline Search, and Explorer grids.
 */
object GalleryGridSizing {
    const val MIN_FOLDER_GRID_COLUMNS = 1
    const val MAX_FOLDER_GRID_COLUMNS = 5
    const val DEFAULT_FOLDER_GRID_COLUMNS = 2

    const val MIN_MEDIA_GRID_COLUMNS = 1
    const val MAX_MEDIA_GRID_COLUMNS = 8
    const val DEFAULT_MEDIA_GRID_COLUMNS = 3

    fun clampFolderColumns(columns: Int): Int =
        columns.coerceIn(MIN_FOLDER_GRID_COLUMNS, MAX_FOLDER_GRID_COLUMNS)

    fun clampMediaColumns(columns: Int): Int =
        columns.coerceIn(MIN_MEDIA_GRID_COLUMNS, MAX_MEDIA_GRID_COLUMNS)

    fun cycleFolderColumns(current: Int): Int {
        val clamped = clampFolderColumns(current)
        return if (clamped >= MAX_FOLDER_GRID_COLUMNS) MIN_FOLDER_GRID_COLUMNS else clamped + 1
    }

    fun cycleMediaColumns(current: Int): Int {
        val clamped = clampMediaColumns(current)
        return if (clamped >= MAX_MEDIA_GRID_COLUMNS) MIN_MEDIA_GRID_COLUMNS else clamped + 1
    }

    data class PinchZoomStep(val columns: Int, val nextAccumulator: Float)

    fun stepColumnsFromPinch(
        currentColumns: Int,
        accumulatedZoom: Float,
        zoomDelta: Float,
        minColumns: Int,
        maxColumns: Int,
        zoomInThreshold: Float = 1.20f,
        zoomOutThreshold: Float = 0.82f
    ): PinchZoomStep {
        val base = currentColumns.coerceIn(minColumns, maxColumns)
        if (zoomDelta <= 0f || !zoomDelta.isFinite()) {
            return PinchZoomStep(base, accumulatedZoom)
        }
        val updated = (accumulatedZoom * zoomDelta).coerceIn(0.25f, 4.0f)
        return when {
            updated >= zoomInThreshold -> PinchZoomStep((base - 1).coerceAtLeast(minColumns), 1f)
            updated <= zoomOutThreshold -> PinchZoomStep((base + 1).coerceAtMost(maxColumns), 1f)
            else -> PinchZoomStep(base, updated)
        }
    }

    fun computeTargetThumbnailPx(
        containerWidthPx: Int,
        columns: Int,
        spacingPx: Int = 0,
        fitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
    ): Int {
        val safeCols = columns.coerceIn(1, MAX_MEDIA_GRID_COLUMNS)
        val safeWidth = containerWidthPx.coerceAtLeast(320)
        val rawCellPx = ((safeWidth - spacingPx * (safeCols - 1)) / safeCols).coerceAtLeast(64)
        val scaled = if (fitMode == ThumbnailFitMode.NO_CROP) {
            (rawCellPx * 1.25f).toInt()
        } else {
            rawCellPx
        }
        val clamped = when {
            safeCols <= 2 -> scaled.coerceIn(512, 1600)
            safeCols <= 5 -> scaled.coerceIn(224, 768)
            else -> scaled.coerceIn(96, 256)
        }
        return (((clamped + 31) / 64).coerceAtLeast(1) * 64)
    }

    fun resolveNoCropAspectRatio(width: Int, height: Int, fallback: Float = 1f): Float {
        return if (width > 0 && height > 0) {
            (width.toFloat() / height.toFloat()).coerceIn(0.38f, 2.60f)
        } else {
            fallback
        }
    }
}
