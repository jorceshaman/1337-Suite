package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class FolderMediaTag(@param:StringRes @get:StringRes val labelRes: Int) {
    PHOTOS(R.string.folder_tag_photos),
    VIDEOS(R.string.folder_tag_videos),
    MUSIC(R.string.folder_tag_music),
    KEYGEN_TRACKERS(R.string.folder_tag_keygen_trackers),
    AUDIOBOOKS(R.string.folder_tag_audiobooks),
    MIXED(R.string.folder_tag_mixed)
}

/**
 * Coarse folder content classification used for manual overrides, eligible-folder filtering,
 * and **Sort by Folder Type** across Gallery, Music, Audiobooks, Books & Docs, Studio, and Search.
 */
enum class FolderCategoryType(@param:StringRes @get:StringRes val labelRes: Int) {
    PHOTOS_VIDEOS(R.string.folder_category_photos_videos),
    MUSIC(R.string.folder_category_music),
    AUDIOBOOKS(R.string.folder_category_audiobooks),
    BOOKS_DOCS(R.string.folder_category_books_docs),
    MIXED(R.string.folder_category_mixed),
    OTHER(R.string.folder_category_other);

    companion object {
        fun fromStored(raw: String?): FolderCategoryType? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Visibility scoping targets for [com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity].
 */
enum class FolderVisibilityScope(@param:StringRes @get:StringRes val labelRes: Int) {
    GLOBAL_APP(R.string.folder_scope_global_app),
    GALLERY(R.string.folder_scope_gallery),
    MUSIC(R.string.folder_scope_music),
    AUDIOBOOKS(R.string.folder_scope_audiobooks),
    BOOKS_DOCS(R.string.folder_scope_books_docs),
    STUDIO_PICKER(R.string.folder_scope_studio_picker),
    SEARCH_PLACES(R.string.folder_scope_search_places);

    companion object {
        fun fromStored(raw: String?): FolderVisibilityScope? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class FolderVisibilityRuleMode {
    INCLUDE,
    EXCLUDE;

    companion object {
        fun fromStored(raw: String?): FolderVisibilityRuleMode? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Automatic playback/browsing behavior controlled by a folder's resolved [FolderMediaTag] set.
 */
enum class FolderLaunchMode(@param:StringRes @get:StringRes val labelRes: Int) {
    STANDARD(R.string.folder_launch_standard),
    AUDIOBOOK_RESUME(R.string.folder_launch_audiobook),
    MUSIC_PLAYLIST(R.string.folder_launch_music)
}

data class FolderClassificationResult(
    val tag: FolderMediaTag,
    val isManualOverride: Boolean,
    val tags: Set<FolderMediaTag> = setOf(tag)
) {
    val launchMode: FolderLaunchMode
        get() = FolderMediaClassifier.resolveLaunchMode(tags, tag)
}

/**
 * Abstraction for manual user-assigned folder tag overrides (backed by Room + DataStore).
 */
interface FolderTagOverrideStore {
    fun getManualFolderTags(): Map<String, FolderMediaTag>
    fun getManualFolderTagSets(): Map<String, Set<FolderMediaTag>> =
        getManualFolderTags().mapValues { setOf(it.value) }
}

/**
 * Analyzes each discovered folder's files on [Dispatchers.IO] using [MediaFormatRegistry]
 * ratios and audio duration heuristics to assign a primary [FolderMediaTag], while always
 * honoring user-assigned manual single or combined tag overrides.
 */
class FolderMediaClassifier(
    private val context: Context? = null
) {
    private val durationCache = ConcurrentHashMap<String, Long>()

    suspend fun classifyFolder(
        bucketId: String,
        items: List<GalleryMediaItem>,
        manualOverrides: Map<String, FolderMediaTag> = emptyMap()
    ): FolderClassificationResult = classifyFolderWithTagSets(
        bucketId = bucketId,
        items = items,
        manualTagOverrides = manualOverrides.mapValues { setOf(it.value) }
    )

    suspend fun classifyFolderWithTagSets(
        bucketId: String,
        items: List<GalleryMediaItem>,
        manualTagOverrides: Map<String, Set<FolderMediaTag>> = emptyMap()
    ): FolderClassificationResult = withContext(Dispatchers.IO) {
        val manualSet = manualTagOverrides[bucketId]?.takeIf { it.isNotEmpty() }
        if (manualSet != null) {
            return@withContext FolderClassificationResult(
                tag = resolvePrimaryTag(manualSet),
                isManualOverride = true,
                tags = manualSet
            )
        }
        val autoTag = classifyItemsInternal(
            items = items,
            durationResolver = ::resolveAudioDurationMs
        )
        FolderClassificationResult(
            tag = autoTag,
            isManualOverride = false,
            tags = setOf(autoTag)
        )
    }

    private fun resolveAudioDurationMs(item: GalleryMediaItem): Long {
        if (item.durationMs > 0L) return item.durationMs
        val appContext = context ?: return 0L
        val cacheKey = "${item.uri}:${item.dateModifiedSec}:${item.sizeBytes}"
        durationCache[cacheKey]?.let { return it }

        val probed = probeDurationSafely(appContext, item.uri)
        if (probed > 0L) {
            if (durationCache.size > 1000) durationCache.clear()
            durationCache[cacheKey] = probed
        }
        return probed
    }

    private fun probeDurationSafely(appContext: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val file = File(uri.path!!)
                if (!file.exists() || file.length() <= 0L) return 0L
                retriever.setDataSource(file.absolutePath)
            } else {
                retriever.setDataSource(appContext, uri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    companion object {
        const val AUDIOBOOK_AVG_DURATION_THRESHOLD_MS = 15L * 60L * 1000L // 15 minutes
        const val DOMINANT_RATIO_THRESHOLD = 0.80
        private const val MAX_AUDIO_DURATION_PROBES = 5

        /**
         * Resolves the canonical primary badge tag when a user combines multiple [FolderMediaTag]s.
         */
        fun resolvePrimaryTag(tags: Set<FolderMediaTag>): FolderMediaTag {
            if (tags.isEmpty()) return FolderMediaTag.MIXED
            if (tags.size == 1) return tags.first()
            return when {
                FolderMediaTag.AUDIOBOOKS in tags -> FolderMediaTag.AUDIOBOOKS
                FolderMediaTag.KEYGEN_TRACKERS in tags -> FolderMediaTag.KEYGEN_TRACKERS
                FolderMediaTag.MUSIC in tags -> FolderMediaTag.MUSIC
                FolderMediaTag.MIXED in tags -> FolderMediaTag.MIXED
                FolderMediaTag.VIDEOS in tags && FolderMediaTag.PHOTOS in tags -> FolderMediaTag.MIXED
                FolderMediaTag.VIDEOS in tags -> FolderMediaTag.VIDEOS
                FolderMediaTag.PHOTOS in tags -> FolderMediaTag.PHOTOS
                else -> tags.first()
            }
        }

        /**
         * Determines whether opening a folder automatically launches Audiobook Resume Mode
         * or the Persistent Music Playlist engine.
         */
        fun resolveLaunchMode(
            tags: Set<FolderMediaTag>,
            primaryTag: FolderMediaTag = resolvePrimaryTag(tags)
        ): FolderLaunchMode {
            val all = if (tags.isEmpty()) setOf(primaryTag) else tags + primaryTag
            return when {
                FolderMediaTag.AUDIOBOOKS in all -> FolderLaunchMode.AUDIOBOOK_RESUME
                FolderMediaTag.MUSIC in all || FolderMediaTag.KEYGEN_TRACKERS in all ->
                    FolderLaunchMode.MUSIC_PLAYLIST
                else -> FolderLaunchMode.STANDARD
            }
        }

        /**
         * Pure deterministic classifier suitable for unit tests and background folder grouping.
         */
        fun classifyItems(
            items: List<GalleryMediaItem>,
            manualOverride: FolderMediaTag? = null,
            manualOverrides: Set<FolderMediaTag>? = null,
            durationResolver: (GalleryMediaItem) -> Long = { it.durationMs }
        ): FolderClassificationResult {
            val effectiveManual = when {
                !manualOverrides.isNullOrEmpty() -> manualOverrides
                manualOverride != null -> setOf(manualOverride)
                else -> null
            }
            if (effectiveManual != null) {
                return FolderClassificationResult(
                    tag = resolvePrimaryTag(effectiveManual),
                    isManualOverride = true,
                    tags = effectiveManual
                )
            }
            val resolved = classifyItemsInternal(items, durationResolver)
            return FolderClassificationResult(
                tag = resolved,
                isManualOverride = false,
                tags = setOf(resolved)
            )
        }

        internal fun classifyItemsInternal(
            items: List<GalleryMediaItem>,
            durationResolver: (GalleryMediaItem) -> Long
        ): FolderMediaTag {
            if (items.isEmpty()) return FolderMediaTag.MIXED

            var imageCount = 0
            var videoCount = 0
            var trackerOrMidiCount = 0
            var m4bCount = 0
            val standardAudioItems = mutableListOf<GalleryMediaItem>()

            items.forEach { item ->
                val ext = MediaFormatRegistry.normalizeExtension(item.extension)
                val spec = MediaFormatRegistry.fromExtension(ext) ?: MediaFormatRegistry.fromMimeType(item.mimeType)
                val family = spec?.family ?: when {
                    item.isVideo -> MediaFamily.VIDEO
                    item.mediaFamily != MediaFamily.IMAGE -> item.mediaFamily
                    item.mimeType.lowercase(Locale.US).startsWith("audio/") -> MediaFamily.AUDIO
                    else -> MediaFamily.IMAGE
                }

                when (family) {
                    MediaFamily.IMAGE -> imageCount++
                    MediaFamily.VIDEO -> videoCount++
                    MediaFamily.TRACKER, MediaFamily.MIDI -> trackerOrMidiCount++
                    MediaFamily.AUDIO -> {
                        if (ext == "m4b") m4bCount++
                        standardAudioItems += item
                    }
                }
            }

            val total = items.size.toDouble()
            val audioTotalCount = trackerOrMidiCount + standardAudioItems.size

            if (videoCount / total > DOMINANT_RATIO_THRESHOLD) {
                return FolderMediaTag.VIDEOS
            }
            if (imageCount / total > DOMINANT_RATIO_THRESHOLD) {
                return FolderMediaTag.PHOTOS
            }
            if (audioTotalCount / total > DOMINANT_RATIO_THRESHOLD) {
                if (trackerOrMidiCount > 0 && trackerOrMidiCount >= standardAudioItems.size) {
                    return FolderMediaTag.KEYGEN_TRACKERS
                }
                if (m4bCount > 0) {
                    return FolderMediaTag.AUDIOBOOKS
                }
                val durations = mutableListOf<Long>()
                var probesUsed = 0
                for (audioItem in standardAudioItems) {
                    val dur = if (audioItem.durationMs > 0L) {
                        audioItem.durationMs
                    } else if (probesUsed < MAX_AUDIO_DURATION_PROBES) {
                        probesUsed++
                        durationResolver(audioItem)
                    } else {
                        0L
                    }
                    if (dur > 0L) durations += dur
                }
                if (durations.isNotEmpty() && durations.average() > AUDIOBOOK_AVG_DURATION_THRESHOLD_MS) {
                    return FolderMediaTag.AUDIOBOOKS
                }
                return FolderMediaTag.MUSIC
            }

            // If tracker/MIDI files make up a clear majority even with album art cover images present
            if (trackerOrMidiCount > 0 && trackerOrMidiCount / total >= 0.50) {
                return FolderMediaTag.KEYGEN_TRACKERS
            }
            if (m4bCount > 0 && audioTotalCount / total >= 0.50) {
                return FolderMediaTag.AUDIOBOOKS
            }

            return FolderMediaTag.MIXED
        }

        val BOOKS_DOCS_EXTENSIONS: Set<String> = setOf(
            "epub", "mobi", "azw", "azw3", "kf8", "fb2", "pdf", "cbz", "cbr", "cb7", "cbt",
            "docx", "doc", "odt", "rtf", "txt", "md", "markdown",
            "csv", "html", "htm", "xhtml", "xml", "json"
        )

        fun categoryFromTag(tag: FolderMediaTag): FolderCategoryType = when (tag) {
            FolderMediaTag.PHOTOS, FolderMediaTag.VIDEOS -> FolderCategoryType.PHOTOS_VIDEOS
            FolderMediaTag.MUSIC, FolderMediaTag.KEYGEN_TRACKERS -> FolderCategoryType.MUSIC
            FolderMediaTag.AUDIOBOOKS -> FolderCategoryType.AUDIOBOOKS
            FolderMediaTag.MIXED -> FolderCategoryType.MIXED
        }

        /**
         * Pure-JVM extension-only classifier (safe for raw SMB `FileIdBothDirectoryInformation`
         * entries where `mimeType == null`).
         */
        fun classifyExtensions(extensions: Collection<String>): FolderMediaTag {
            if (extensions.isEmpty()) return FolderMediaTag.MIXED
            var imageCount = 0
            var videoCount = 0
            var trackerOrMidiCount = 0
            var m4bCount = 0
            var standardAudioCount = 0
            for (rawExt in extensions) {
                val ext = MediaFormatRegistry.normalizeExtension(rawExt)
                val family = MediaFormatRegistry.fromExtension(ext)?.family ?: continue
                when (family) {
                    MediaFamily.IMAGE -> imageCount++
                    MediaFamily.VIDEO -> videoCount++
                    MediaFamily.TRACKER, MediaFamily.MIDI -> trackerOrMidiCount++
                    MediaFamily.AUDIO -> {
                        if (ext == "m4b") m4bCount++ else standardAudioCount++
                    }
                }
            }
            val counted = imageCount + videoCount + trackerOrMidiCount + m4bCount + standardAudioCount
            if (counted == 0) return FolderMediaTag.MIXED
            val total = counted.toDouble()
            val audioTotal = trackerOrMidiCount + m4bCount + standardAudioCount
            return when {
                videoCount / total > DOMINANT_RATIO_THRESHOLD -> FolderMediaTag.VIDEOS
                imageCount / total > DOMINANT_RATIO_THRESHOLD -> FolderMediaTag.PHOTOS
                audioTotal / total > DOMINANT_RATIO_THRESHOLD -> when {
                    trackerOrMidiCount > 0 && trackerOrMidiCount >= (standardAudioCount + m4bCount) -> FolderMediaTag.KEYGEN_TRACKERS
                    m4bCount > 0 -> FolderMediaTag.AUDIOBOOKS
                    else -> FolderMediaTag.MUSIC
                }
                trackerOrMidiCount > 0 && trackerOrMidiCount / total >= 0.50 -> FolderMediaTag.KEYGEN_TRACKERS
                m4bCount > 0 && audioTotal / total >= 0.50 -> FolderMediaTag.AUDIOBOOKS
                else -> FolderMediaTag.MIXED
            }
        }

        /**
         * Classifies a folder into [FolderCategoryType] from file extensions and optional audio
         * duration probes, distinguishing `BOOKS_DOCS` and non-media `OTHER` folders.
         */
        fun classifyCategoryFromExtensions(
            extensions: List<String>,
            avgAudioDurationMs: Long = 0L,
            manualOverride: FolderCategoryType? = null
        ): FolderCategoryType {
            if (manualOverride != null) return manualOverride
            if (extensions.isEmpty()) return FolderCategoryType.OTHER

            var photosVideos = 0
            var music = 0
            var audiobooks = 0
            var booksDocs = 0
            var other = 0

            extensions.forEach { rawExt ->
                val ext = MediaFormatRegistry.normalizeExtension(rawExt)
                when {
                    ext in BOOKS_DOCS_EXTENSIONS -> booksDocs++
                    ext == "m4b" -> audiobooks++
                    else -> {
                        val spec = MediaFormatRegistry.fromExtension(ext)
                        when (spec?.family) {
                            MediaFamily.IMAGE, MediaFamily.VIDEO -> photosVideos++
                            MediaFamily.TRACKER, MediaFamily.MIDI -> music++
                            MediaFamily.AUDIO -> {
                                if (avgAudioDurationMs > AUDIOBOOK_AVG_DURATION_THRESHOLD_MS) {
                                    audiobooks++
                                } else {
                                    music++
                                }
                            }
                            null -> other++
                        }
                    }
                }
            }

            val total = extensions.size.toDouble()
            return when {
                photosVideos / total > DOMINANT_RATIO_THRESHOLD -> FolderCategoryType.PHOTOS_VIDEOS
                music / total > DOMINANT_RATIO_THRESHOLD -> FolderCategoryType.MUSIC
                audiobooks / total > DOMINANT_RATIO_THRESHOLD -> FolderCategoryType.AUDIOBOOKS
                booksDocs / total > DOMINANT_RATIO_THRESHOLD -> FolderCategoryType.BOOKS_DOCS
                other / total > DOMINANT_RATIO_THRESHOLD -> FolderCategoryType.OTHER
                (photosVideos + music + audiobooks + booksDocs) == 0 -> FolderCategoryType.OTHER
                else -> FolderCategoryType.MIXED
            }
        }
    }
}
