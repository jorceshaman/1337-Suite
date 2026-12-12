package com.danielsapps.suite1337.core.audiobook

import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import java.util.Locale

enum class AudiobookShelfStatus {
    NEW,
    STARTED,
    FINISHED;

    companion object {
        const val FINISHED_THRESHOLD_RATIO = 0.95

        fun fromStored(raw: String?): AudiobookShelfStatus? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

        fun classify(
            globalPositionMs: Long,
            totalDurationMs: Long,
            statusOverride: String? = null
        ): AudiobookShelfStatus {
            val override = fromStored(statusOverride)
            if (override != null) return override
            val pos = globalPositionMs.coerceAtLeast(0L)
            if (pos <= 0L) return NEW
            if (totalDurationMs > 0L && pos.toDouble() / totalDurationMs.toDouble() >= FINISHED_THRESHOLD_RATIO) {
                return FINISHED
            }
            return STARTED
        }
    }
}

data class AudiobookTimelineTrack(
    val uri: String,
    val title: String,
    val durationMs: Long,
    val extension: String = "",
    val startOffsetMs: Long = 0L,
    val endOffsetMs: Long = 0L
)

/**
 * Pure-JVM unified multi-file virtual audiobook timeline grouping multi-part MP3/M4A/Opus/FLAC/MKA
 * folders under a single book-wide progress axis with natural alphanumeric track ordering.
 */
data class AudiobookBookTimeline(
    val bookKey: String,
    val displayTitle: String,
    val bucketId: String,
    val tracks: List<AudiobookTimelineTrack>,
    val totalDurationMs: Long,
    val authorOrFolder: String = "",
    val coverUri: String? = null,
    val statusOverride: String? = null
) {
    /**
     * Maps a book-wide millisecond position `[0..totalDurationMs]` into `(trackIndex, trackOffsetMs)`.
     */
    fun globalToTrackOffset(globalPositionMs: Long): Pair<Int, Long> {
        if (tracks.isEmpty()) return 0 to 0L
        val clamped = if (totalDurationMs > 0L) {
            globalPositionMs.coerceIn(0L, totalDurationMs)
        } else {
            globalPositionMs.coerceAtLeast(0L)
        }
        for (i in tracks.indices) {
            val tr = tracks[i]
            val isLast = i == tracks.lastIndex
            if (isLast || clamped < tr.endOffsetMs) {
                val localPos = (clamped - tr.startOffsetMs).coerceAtLeast(0L)
                val bounded = if (tr.durationMs > 0L) localPos.coerceAtMost(tr.durationMs) else localPos
                return i to bounded
            }
        }
        val last = tracks.last()
        return tracks.lastIndex to last.durationMs.coerceAtLeast(0L)
    }

    /**
     * Maps `(trackIndex, trackPositionMs)` into a book-wide global millisecond offset.
     */
    fun trackToGlobalOffset(trackIndex: Int, trackPositionMs: Long): Long {
        if (tracks.isEmpty()) return trackPositionMs.coerceAtLeast(0L)
        val safeIdx = trackIndex.coerceIn(0, tracks.lastIndex)
        val track = tracks[safeIdx]
        val local = if (track.durationMs > 0L) {
            trackPositionMs.coerceIn(0L, track.durationMs)
        } else {
            trackPositionMs.coerceAtLeast(0L)
        }
        return (track.startOffsetMs + local).coerceAtLeast(0L)
    }

    fun progressFraction(globalPositionMs: Long): Float {
        if (totalDurationMs <= 0L) return 0f
        return (globalPositionMs.toDouble() / totalDurationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun remainingMs(globalPositionMs: Long): Long =
        (totalDurationMs - globalPositionMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    fun shelfStatus(globalPositionMs: Long): AudiobookShelfStatus =
        AudiobookShelfStatus.classify(globalPositionMs, totalDurationMs, statusOverride)

    fun toEntity(
        currentTrackIndex: Int,
        globalPositionMs: Long,
        updatedAtMs: Long = System.currentTimeMillis()
    ): AudiobookBookTimelineEntity = AudiobookBookTimelineEntity(
        bookKey = bookKey,
        displayTitle = displayTitle,
        bucketId = bucketId,
        authorOrFolder = authorOrFolder,
        trackUrisJson = encodeStringArray(tracks.map { it.uri }),
        trackDurationsMsJson = encodeLongArray(tracks.map { it.durationMs }),
        totalDurationMs = totalDurationMs,
        currentTrackIndex = currentTrackIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
        globalPositionMs = globalPositionMs.coerceAtLeast(0L),
        statusOverride = statusOverride,
        coverUri = coverUri,
        updatedAtMs = updatedAtMs
    )

    companion object {
        val SUPPORTED_EXTENSIONS: Set<String> = setOf(
            "mp3", "m4a", "m4b", "opus", "ogg", "oga", "flac", "mka", "aac", "wav"
        )

        /**
         * Safely parses a numeric MediaStore row ID, returning `null` for synthetic IDs such as
         * `"hidden:..."`, `"lan:..."`, `"exp:..."`, or compact URI strings so callers never throw
         * `NumberFormatException` into `ContentUris.withAppendedId`.
         */
        fun safeParseMediaStoreIdOrNull(rawIdOrUri: String?): Long? {
            val clean = rawIdOrUri?.trim().orEmpty()
            if (clean.isEmpty()) return null
            if (clean.startsWith("hidden:", ignoreCase = true) ||
                clean.startsWith("lan:", ignoreCase = true) ||
                clean.startsWith("exp:", ignoreCase = true) ||
                clean.startsWith("abs:", ignoreCase = true) ||
                clean.startsWith("radio:", ignoreCase = true)
            ) {
                return null
            }
            val tail = clean.substringAfterLast('/').substringBefore('?').substringBefore('#')
            return tail.toLongOrNull()?.takeIf { it > 0L }
        }

        fun isAudiobookAudioExtension(ext: String?): Boolean =
            ext?.lowercase(Locale.US)?.trimStart('.') in SUPPORTED_EXTENSIONS

        fun bookKeyForFolder(bucketId: String, folderTracks: List<GalleryMediaItem>): String {
            return if (folderTracks.size == 1) {
                "single:${folderTracks.first().uri}"
            } else {
                "folder:$bucketId"
            }
        }

        fun bookKeyForTrackList(bucketId: String, trackUris: List<String>): String {
            return if (trackUris.size == 1) {
                "single:${trackUris.first()}"
            } else {
                "folder:$bucketId"
            }
        }

        fun buildFromTracks(
            bookKey: String,
            displayTitle: String,
            bucketId: String,
            rawTracks: List<AudiobookTimelineTrack>,
            authorOrFolder: String = "",
            coverUri: String? = null,
            statusOverride: String? = null,
            sortNaturally: Boolean = true
        ): AudiobookBookTimeline {
            val ordered = if (sortNaturally) {
                rawTracks.sortedWith { a, b -> naturalCompare(a.title, b.title) }
            } else {
                rawTracks
            }
            var running = 0L
            val indexed = ArrayList<AudiobookTimelineTrack>(ordered.size)
            for (tr in ordered) {
                val safeDur = tr.durationMs.coerceAtLeast(0L)
                indexed += tr.copy(
                    durationMs = safeDur,
                    startOffsetMs = running,
                    endOffsetMs = running + safeDur
                )
                running += safeDur
            }
            return AudiobookBookTimeline(
                bookKey = bookKey,
                displayTitle = displayTitle,
                bucketId = bucketId,
                tracks = indexed,
                totalDurationMs = running,
                authorOrFolder = authorOrFolder,
                coverUri = coverUri,
                statusOverride = statusOverride
            )
        }

        fun fromGalleryItems(
            bucketId: String,
            folderName: String,
            items: List<GalleryMediaItem>,
            statusOverride: String? = null
        ): AudiobookBookTimeline {
            val audioTracks = items.filter { it.isAudio || isAudiobookAudioExtension(it.extension) }
            val key = bookKeyForFolder(bucketId, audioTracks)
            val title = if (audioTracks.size == 1) {
                audioTracks.first().displayName.substringBeforeLast('.')
            } else {
                folderName.ifBlank { audioTracks.firstOrNull()?.bucketName.orEmpty() }
            }
            return buildFromTracks(
                bookKey = key,
                displayTitle = title.ifBlank { key },
                bucketId = bucketId,
                rawTracks = audioTracks.map { item ->
                    AudiobookTimelineTrack(
                        uri = item.uri.toString(),
                        title = item.displayName,
                        durationMs = item.durationMs.coerceAtLeast(0L),
                        extension = item.extension
                    )
                },
                authorOrFolder = folderName,
                coverUri = audioTracks.firstOrNull()?.uri?.toString(),
                statusOverride = statusOverride,
                sortNaturally = true
            )
        }

        fun fromEntity(entity: AudiobookBookTimelineEntity): AudiobookBookTimeline {
            val uris = decodeStringArray(entity.trackUrisJson)
            val durations = decodeLongArray(entity.trackDurationsMsJson)
            val tracks = uris.mapIndexed { idx, uri ->
                val name = uri.substringAfterLast('/').substringAfterLast("%2F").ifBlank { "Part ${idx + 1}" }
                AudiobookTimelineTrack(
                    uri = uri,
                    title = name,
                    durationMs = durations.getOrElse(idx) { 0L },
                    extension = name.substringAfterLast('.', "")
                )
            }
            return buildFromTracks(
                bookKey = entity.bookKey,
                displayTitle = entity.displayTitle,
                bucketId = entity.bucketId,
                rawTracks = tracks,
                authorOrFolder = entity.authorOrFolder,
                coverUri = entity.coverUri,
                statusOverride = entity.statusOverride,
                sortNaturally = false
            )
        }

        /**
         * Natural alphanumeric comparator (`Part 2` before `Part 10`, `01.mp3` before `2.mp3`).
         */
        fun naturalCompare(a: String, b: String): Int {
            var ia = 0
            var ib = 0
            val la = a.length
            val lb = b.length
            while (ia < la && ib < lb) {
                val ca = a[ia]
                val cb = b[ib]
                if (ca.isDigit() && cb.isDigit()) {
                    val startA = ia
                    while (ia < la && a[ia].isDigit()) ia++
                    val startB = ib
                    while (ib < lb && b[ib].isDigit()) ib++
                    val numA = a.substring(startA, ia).trimStart('0').ifEmpty { "0" }
                    val numB = b.substring(startB, ib).trimStart('0').ifEmpty { "0" }
                    if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                    val cmp = numA.compareTo(numB)
                    if (cmp != 0) return cmp
                    val lenCmp = (ia - startA).compareTo(ib - startB)
                    if (lenCmp != 0) return lenCmp
                } else {
                    val lcA = ca.lowercaseChar()
                    val lcB = cb.lowercaseChar()
                    if (lcA != lcB) return lcA.compareTo(lcB)
                    ia++
                    ib++
                }
            }
            return (la - ia).compareTo(lb - ib)
        }

        private fun encodeStringArray(values: List<String>): String =
            ImmichJson.stringify(ImmichJson.arr(values))

        private fun decodeStringArray(raw: String): List<String> = runCatching {
            val arr = ImmichJson.parse(raw) as? ImmichJsonArray ?: return emptyList()
            arr.strings().filter { it.isNotBlank() }
        }.getOrDefault(emptyList())

        private fun encodeLongArray(values: List<Long>): String =
            ImmichJson.stringify(ImmichJson.arr(values))

        private fun decodeLongArray(raw: String): List<Long> = runCatching {
            val arr = ImmichJson.parse(raw) as? ImmichJsonArray ?: return emptyList()
            arr.elements.mapNotNull { (it as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive)?.asLong }
        }.getOrDefault(emptyList())
    }
}
