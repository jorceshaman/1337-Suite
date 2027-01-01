package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.collections.plusAssign

data class SearchMatchResult(
    val item: GalleryMediaItem,
    val matchBadges: List<UiText> = emptyList(),
    val matchedTags: List<String> = emptyList(),
    val cameraSummary: String? = null,
    val matchedSpokenTimestampMs: Long? = null,
    val matchedSpokenSnippet: String? = null
)

/**
 * 100% Offline Multi-Field Media Search Engine.
 *
 * Searches instantaneously across:
 * - Filename (`IMG_2026...`, `vacation_clip.mkv`)
 * - Folder / album name (`Camera`, `Downloads`, `Keygen Music`)
 * - File extensions & format badges (`JXL`, `DNG`, `MKV`, `MP4`, `AVIF`, `RAW`, `GIF`)
 * - EXIF camera make & model (`Google Pixel 9 Pro`, `Canon EOS`, `Sony`) via Room cache
 * - Human-readable dates (`"2026"`, `"October 2026"`, `"Oct 2026"`, `"2026-10"`)
 * - Room-stored **AI Image Tags** & custom user tags (`MediaTagDao`)
 */
class OfflineMediaSearchEngine(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val mediaTagDao: MediaTagDao,
    private val metadataCacheDao: MediaMetadataCacheDao
) {

    /**
     * Incrementally indexes EXIF camera make/model, capture date, and GPS coordinates
     * for uncached photos & videos on [Dispatchers.IO] without blocking UI search.
     */
    suspend fun indexMissingMetadata(
        items: List<GalleryMediaItem>,
        maxItemsPerPass: Int = 250
    ): Int = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext 0
        val existingByUri = metadataCacheDao
            .getModifiedTuplesForUris(items.map { it.uri.toString() })
            .associateBy { it.uri }
        val toIndex = items.filter { item ->
            val key = item.uri.toString()
            val cached = existingByUri[key]
            cached == null || cached.lastModifiedSec != item.dateModifiedSec
        }.take(maxItemsPerPass)

        if (toIndex.isEmpty()) return@withContext 0

        val batch = ArrayList<MediaMetadataCacheEntity>(toIndex.size)
        for (item in toIndex) {
            val entity = extractMetadataEntity(item, existingByUri[item.uri.toString()]?.placeLabel)
            if (entity != null) {
                batch += entity
            }
        }
        if (batch.isNotEmpty()) {
            metadataCacheDao.upsertAllChunked(batch)
        }
        batch.size
    }

    private fun extractMetadataEntity(
        item: GalleryMediaItem,
        existingPlaceLabel: String?
    ): MediaMetadataCacheEntity? {
        val uriStr = item.uri.toString()
        if (item.isAudio) {
            return MediaMetadataCacheEntity(
                uri = uriStr,
                dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                lastModifiedSec = item.dateModifiedSec
            )
        }
        if (item.isVideo) {
            val retriever = MediaMetadataRetriever()
            return try {
                if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
                    retriever.setDataSource(item.uri.path)
                } else {
                    retriever.setDataSource(context, item.uri)
                }
                val locStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                val coords = parseIso6709Location(locStr)
                MediaMetadataCacheEntity(
                    uri = uriStr,
                    dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                    latitude = coords?.first,
                    longitude = coords?.second,
                    placeLabel = existingPlaceLabel,
                    lastModifiedSec = item.dateModifiedSec
                )
            } catch (_: Throwable) {
                MediaMetadataCacheEntity(
                    uri = uriStr,
                    dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                    lastModifiedSec = item.dateModifiedSec
                )
            } finally {
                runCatching { retriever.release() }
            }
        }

        // Photo / RAW EXIF extraction
        return try {
            storage.openInputStream(item.uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()?.takeIf { it.isNotBlank() }
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotBlank() }
                val rawDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                val exifDateMs = rawDate?.let {
                    runCatching {
                        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time
                    }.getOrNull()
                } ?: item.effectiveDateTakenMs.takeIf { it > 0L }
                val latLong = exif.latLong
                MediaMetadataCacheEntity(
                    uri = uriStr,
                    dateTakenMs = exifDateMs,
                    cameraMake = make,
                    cameraModel = model,
                    latitude = latLong?.getOrNull(0),
                    longitude = latLong?.getOrNull(1),
                    placeLabel = existingPlaceLabel,
                    lastModifiedSec = item.dateModifiedSec
                )
            } ?: MediaMetadataCacheEntity(
                uri = uriStr,
                dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                lastModifiedSec = item.dateModifiedSec
            )
        } catch (_: Throwable) {
            MediaMetadataCacheEntity(
                uri = uriStr,
                dateTakenMs = item.effectiveDateTakenMs.takeIf { it > 0L },
                lastModifiedSec = item.dateModifiedSec
            )
        }
    }

    companion object {
        private val ISO_6709_REGEX = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)")

        fun parseIso6709Location(raw: String?): Pair<Double, Double>? {
            if (raw.isNullOrBlank()) return null
            val match = ISO_6709_REGEX.find(raw.trim()) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            if (lat == 0.0 && lon == 0.0) return null
            return lat to lon
        }

        /**
         * Pure, synchronous, unit-testable multi-field search matcher.
         *
         * All whitespace-separated tokens in [rawQuery] must match at least one searchable
         * field (filename, folder, extension, camera make/model, human-readable date, place, or AI/user tag).
         */
        fun search(
            items: List<GalleryMediaItem>,
            rawQuery: String,
            selectedTags: Set<String> = emptySet(),
            extensionFilter: String? = null,
            metadataByUri: Map<String, MediaMetadataCacheEntity> = emptyMap(),
            tagsByUri: Map<String, List<MediaTagEntity>> = emptyMap(),
            locale: Locale = Locale.US,
            includeHiddenFolders: Boolean = true,
            scopedBucketId: String? = null
        ): List<SearchMatchResult> {
            val tokens = rawQuery
                .trim()
                .lowercase(locale)
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
            val normalizedSelectedTags = selectedTags.map { it.lowercase(locale) }.toSet()
            val normalizedExt = extensionFilter?.trim()?.trimStart('.')?.lowercase(locale)
                ?.takeIf { it.isNotBlank() && it != "all" }

            if (tokens.isEmpty() && normalizedSelectedTags.isEmpty() && normalizedExt == null) {
                return emptyList()
            }

            val monthFullFmt = DateTimeFormatter.ofPattern("MMMM yyyy", locale)
            val monthShortFmt = DateTimeFormatter.ofPattern("MMM yyyy", locale)
            val isoDateFmt = DateTimeFormatter.ISO_LOCAL_DATE
            val yearFmt = DateTimeFormatter.ofPattern("yyyy", locale)
            val zoneId = ZoneId.systemDefault()
            // Cache date tokens by epoch day so 60,000+ photos across ~10 years format only unique days.
            val dayTokenCache = HashMap<Long, Triple<String, String, String>>(1024)

            val results = ArrayList<SearchMatchResult>(minOf(items.size, 128))
            val seenItemIds = HashSet<String>(minOf(items.size, 128))

            for (item in items) {
                if (!includeHiddenFolders &&
                    (item.isHiddenFile || item.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
                ) {
                    continue
                }
                if (!scopedBucketId.isNullOrBlank() && item.bucketId != scopedBucketId) {
                    continue
                }
                if (!seenItemIds.add(item.id)) {
                    continue
                }
                val uriStr = item.uri.toString()
                val extLower = item.extension.lowercase(locale)
                if (normalizedExt != null) {
                    val matchesExt = when (normalizedExt) {
                        "jpg" -> extLower == "jpg" || extLower == "jpeg"
                        "raw" -> item.isRawDng
                        else -> extLower == normalizedExt
                    }
                    if (!matchesExt) continue
                }

                val itemTags = tagsByUri[uriStr].orEmpty()
                val itemTagNamesLower = itemTags.map { it.tag.lowercase(locale) }.toSet()
                if (normalizedSelectedTags.isNotEmpty() &&
                    !normalizedSelectedTags.all { it in itemTagNamesLower }
                ) {
                    continue
                }

                val meta = metadataByUri[uriStr]
                val effectiveMs = meta?.dateTakenMs?.takeIf { it > 0L } ?: item.effectiveDateTakenMs
                val dateTriple = if (effectiveMs > 0L) {
                    val epochDay = effectiveMs / 86_400_000L
                    dayTokenCache.getOrPut(epochDay) {
                        val localDate = Instant.ofEpochMilli(effectiveMs).atZone(zoneId).toLocalDate()
                        val fullMonth = localDate.format(monthFullFmt)
                        val shortMonth = localDate.format(monthShortFmt)
                        val iso = localDate.format(isoDateFmt)
                        val year = localDate.format(yearFmt)
                        Triple(
                            fullMonth,
                            "$fullMonth $shortMonth $iso $year".lowercase(locale),
                            year
                        )
                    }
                } else null
                val fullMonthYear = dateTriple?.first.orEmpty()
                val dateLower = dateTriple?.second.orEmpty()

                val cameraSummary = listOfNotNull(
                    meta?.cameraMake?.takeIf { it.isNotBlank() },
                    meta?.cameraModel?.takeIf { it.isNotBlank() }
                ).distinct().joinToString(" ").takeIf { it.isNotBlank() }

                val nameLower = item.displayName.lowercase(locale)
                val folderLower = "${item.bucketName} ${item.relativePath}".lowercase(locale)
                val cameraLower = cameraSummary?.lowercase(locale).orEmpty()
                val placeLower = meta?.placeLabel?.lowercase(locale).orEmpty()
                val captionLower = meta?.resolvedAiCaption()?.lowercase(locale).orEmpty()
                val ocrLower = meta?.resolvedAiOcrText()?.lowercase(locale).orEmpty()
                val extField = "$extLower ${item.formatBadge.orEmpty().lowercase(locale)} ${item.mimeType.lowercase(locale)}"

                val badges = LinkedHashSet<UiText>()
                var allMatched = true
                for (token in tokens) {
                    val cleanToken = token.trimStart('.')
                    var tokenMatched = false

                    val matchingTag = itemTags.firstOrNull { it.tag.lowercase(locale).contains(cleanToken) }
                    if (matchingTag != null) {
                        tokenMatched = true
                        val badgeRes = if (matchingTag.source == MediaTagEntity.SOURCE_AI) {
                            R.string.search_badge_ai_tag
                        } else {
                            R.string.search_badge_custom_tag
                        }
                        badges += UiText.StringResource(badgeRes, matchingTag.tag)
                    }
                    if (cameraLower.isNotEmpty() && cameraLower.contains(cleanToken)) {
                        tokenMatched = true
                        badges += UiText.DynamicString(cameraSummary!!)
                    }
                    if (placeLower.isNotEmpty() && placeLower.contains(cleanToken)) {
                        tokenMatched = true
                        meta?.placeLabel?.takeIf { it.isNotBlank() }?.let { badges += UiText.DynamicString(it) }
                    }
                    if (dateLower.isNotEmpty() && dateLower.contains(cleanToken)) {
                        tokenMatched = true
                        if (fullMonthYear.isNotBlank()) badges += UiText.DynamicString(fullMonthYear)
                    }
                    if (extField.contains(cleanToken)) {
                        tokenMatched = true
                        if (extLower.isNotBlank()) badges += UiText.DynamicString(extLower.uppercase(locale))
                    }
                    if (nameLower.contains(cleanToken)) {
                        tokenMatched = true
                    }
                    if (folderLower.contains(cleanToken)) {
                        tokenMatched = true
                        if (item.bucketName.isNotBlank()) badges += UiText.DynamicString(item.bucketName)
                    }
                    if (captionLower.isNotEmpty() && captionLower.contains(cleanToken)) {
                        tokenMatched = true
                        badges += UiText.StringResource(R.string.search_badge_ai_caption)
                    }
                    if (ocrLower.isNotEmpty() && ocrLower.contains(cleanToken)) {
                        tokenMatched = true
                        badges += UiText.StringResource(R.string.search_badge_ocr_text)
                    }

                    if (!tokenMatched) {
                        allMatched = false
                        break
                    }
                }

                if (!allMatched) continue

                val matchedTags = itemTags.filter { entity ->
                    val low = entity.tag.lowercase(locale)
                    low in normalizedSelectedTags || tokens.any { low.contains(it.trimStart('.')) }
                }.map { it.tag }

                if (matchedTags.isNotEmpty() && badges.isEmpty()) {
                    badges += UiText.StringResource(R.string.search_badge_custom_tag, matchedTags.first())
                }

                results += SearchMatchResult(
                    item = item,
                    matchBadges = badges.filter { it !is UiText.DynamicString || it.value.isNotBlank() }.take(3),
                    matchedTags = matchedTags,
                    cameraSummary = cameraSummary
                )
            }

            return results
        }
    }
}
