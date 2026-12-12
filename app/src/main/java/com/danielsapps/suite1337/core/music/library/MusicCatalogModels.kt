package com.danielsapps.suite1337.core.music.library

import android.net.Uri
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import java.util.Locale

/**
 * Pure-Kotlin non-destructive visibility scope controlling which indexed tracks appear across
 * Music Surface, Classic Library, Folders, and Smart Playlists without modifying files on disk.
 */
data class MusicVisibilityScope(
    val allowedFolderBuckets: Set<String> = emptySet(),
    val hiddenArtists: Set<String> = emptySet(),
    val hiddenAlbums: Set<String> = emptySet(),
    val sourceFilter: String = AppSettings.DEFAULT_MUSIC_SOURCE_FILTER,
    val includeHiddenNomedia: Boolean = false,
    val activeConfiguredRemoteServiceIds: Set<String> = emptySet()
) {
    private val normalizedHiddenArtists: Set<String> =
        hiddenArtists.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }

    private val normalizedHiddenAlbums: Set<String> =
        hiddenAlbums.mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }

    /**
     * Returns allowed `sourceType` values or `null` when both local and active remote servers
     * are allowed. Disabled/unconfigured remote services are always excluded.
     */
    fun effectiveAllowedSources(): Set<String> = when (sourceFilter.uppercase(Locale.US)) {
        AppSettings.DEFAULT_MUSIC_SOURCE_FILTER ->
            buildSet {
                add(MusicTrackEntity.SOURCE_LOCAL)
                addAll(activeConfiguredRemoteServiceIds)
            }
        MusicTrackEntity.SOURCE_LOCAL -> setOf(MusicTrackEntity.SOURCE_LOCAL)
        else -> {
            val lowered = sourceFilter.lowercase(Locale.US)
            if (lowered in activeConfiguredRemoteServiceIds || sourceFilter in activeConfiguredRemoteServiceIds) {
                setOf(sourceFilter)
            } else {
                emptySet()
            }
        }
    }

    fun isAlbumHidden(artist: String, album: String): Boolean {
        val key = albumKey(artist, album).lowercase(Locale.ROOT)
        return key in normalizedHiddenAlbums
    }

    fun isArtistHidden(artist: String): Boolean =
        artist.trim().lowercase(Locale.ROOT) in normalizedHiddenArtists

    fun matches(track: MusicTrackEntity): Boolean {
        if (track.isHiddenNomedia && !includeHiddenNomedia) return false
        val allowedSources = effectiveAllowedSources()
        val trackSrcLower = track.sourceType.lowercase(Locale.US)
        val navidromeMatch = NavidromeUriCodec.isNavidromeSourceType(trackSrcLower) &&
            allowedSources.any { it.equals("navidrome", ignoreCase = true) || NavidromeUriCodec.isNavidromeSourceType(it) }
        if (!navidromeMatch &&
            track.sourceType !in allowedSources &&
            trackSrcLower !in allowedSources
        ) {
            return false
        }
        if (allowedFolderBuckets.isNotEmpty() && track.folderBucketId !in allowedFolderBuckets) {
            return false
        }
        val effectiveArtist = track.albumArtist.ifBlank { track.artist }
        if (isArtistHidden(track.artist) || isArtistHidden(effectiveArtist)) {
            return false
        }
        if (isAlbumHidden(effectiveArtist, track.album) || isAlbumHidden(track.artist, track.album)) {
            return false
        }
        return true
    }

    companion object {
        const val ALBUM_KEY_DELIMITER = "\u001F"

        fun albumKey(artist: String, album: String): String =
            "${artist.trim()}$ALBUM_KEY_DELIMITER${album.trim()}"

        fun parseAlbumKey(key: String): Pair<String, String> {
            val sep = key.indexOf(ALBUM_KEY_DELIMITER)
            return if (sep >= 0) {
                key.substring(0, sep) to key.substring(sep + 1)
            } else {
                "" to key
            }
        }

        val LOSSLESS_FORMATS: Set<String> = setOf(
            "FLAC", "WAV", "ALAC", "AIFF", "AIF", "APE", "WV", "DSF", "DFF", "PCM"
        )

        fun isLosslessFormat(format: String): Boolean =
            format.trim().uppercase(Locale.US) in LOSSLESS_FORMATS
    }
}

data class MusicAlbumSummary(
    val albumKey: String,
    val album: String,
    val artist: String,
    val albumArtist: String,
    val year: Int,
    val genre: String,
    val artworkUri: String?,
    val sourceType: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val averageRating: Float,
    val hasFavorites: Boolean,
    val isLossless: Boolean,
    val tracks: List<MusicTrackEntity>
)

data class MusicArtistSummary(
    val artist: String,
    val albumCount: Int,
    val trackCount: Int,
    val totalDurationMs: Long,
    val albums: List<MusicAlbumSummary>
)

data class MusicGenreSummary(
    val genre: String,
    val albumCount: Int,
    val trackCount: Int,
    val albums: List<MusicAlbumSummary>
)

data class MusicYearSummary(
    val year: Int,
    val trackCount: Int,
    val albums: List<MusicAlbumSummary>
)

data class MusicFolderBucketSummary(
    val bucketId: String,
    val bucketName: String,
    val relativePath: String,
    val sourceType: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val isIncludedInScope: Boolean,
    val tracks: List<MusicTrackEntity>
)

data class MusicCatalogAggregates(
    val albums: List<MusicAlbumSummary> = emptyList(),
    val artists: List<MusicArtistSummary> = emptyList(),
    val genres: List<MusicGenreSummary> = emptyList(),
    val years: List<MusicYearSummary> = emptyList(),
    val folders: List<MusicFolderBucketSummary> = emptyList()
)

object MusicCatalogAggregator {

    fun aggregate(
        tracks: List<MusicTrackEntity>,
        allowedFolderBuckets: Set<String> = emptySet(),
        unknownArtistLabel: String = "Unknown Artist",
        unknownAlbumLabel: String = "Unknown Album",
        unknownGenreLabel: String = "Unclassified"
    ): MusicCatalogAggregates {
        if (tracks.isEmpty()) return MusicCatalogAggregates()

        val tracksByAlbum = LinkedHashMap<String, MutableList<MusicTrackEntity>>()
        tracks.forEach { track ->
            val artistName = track.albumArtist.ifBlank { track.artist }.ifBlank { unknownArtistLabel }
            val albumName = track.album.ifBlank { unknownAlbumLabel }
            val key = MusicVisibilityScope.albumKey(artistName, albumName)
            tracksByAlbum.getOrPut(key) { ArrayList() }.add(track)
        }

        val albumComparator = compareBy<MusicTrackEntity>(
            { if (it.discNumber > 0) it.discNumber else 1 },
            { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE },
            { it.title.lowercase(Locale.ROOT) }
        )

        val albums = tracksByAlbum.entries.map { (key, albumTracks) ->
            val sorted = albumTracks.sortedWith(albumComparator)
            val rep = sorted.first()
            val artistName = rep.albumArtist.ifBlank { rep.artist }.ifBlank { unknownArtistLabel }
            val albumName = rep.album.ifBlank { unknownAlbumLabel }
            val rated = sorted.filter { it.userRating > 0 }
            val avgRating = if (rated.isNotEmpty()) rated.map { it.userRating }.average().toFloat() else 0f
            val artUri = sorted.firstNotNullOfOrNull { it.albumArtUri?.takeIf { u -> u.isNotBlank() } }
            val yearVal = sorted.maxOfOrNull { it.year } ?: 0
            val genreVal = sorted.firstOrNull { it.genre.isNotBlank() }?.genre ?: unknownGenreLabel
            val lossless = sorted.any { MusicVisibilityScope.isLosslessFormat(it.format) }
            MusicAlbumSummary(
                albumKey = key,
                album = albumName,
                artist = artistName,
                albumArtist = artistName,
                year = yearVal,
                genre = genreVal,
                artworkUri = artUri,
                sourceType = rep.sourceType,
                trackCount = sorted.size,
                totalDurationMs = sorted.sumOf { it.durationMs.coerceAtLeast(0L) },
                averageRating = avgRating,
                hasFavorites = sorted.any { it.isFavorite },
                isLossless = lossless,
                tracks = sorted
            )
        }.sortedWith(
            compareBy<MusicAlbumSummary>(
                { it.artist.lowercase(Locale.ROOT) },
                { it.album.lowercase(Locale.ROOT) }
            )
        )

        val artists = albums.groupBy { it.artist.ifBlank { unknownArtistLabel } }
            .entries
            .map { (artistName, artistAlbums) ->
                MusicArtistSummary(
                    artist = artistName,
                    albumCount = artistAlbums.size,
                    trackCount = artistAlbums.sumOf { it.trackCount },
                    totalDurationMs = artistAlbums.sumOf { it.totalDurationMs },
                    albums = artistAlbums.sortedWith(
                        compareBy<MusicAlbumSummary>({ if (it.year > 0) -it.year else 0 }, { it.album.lowercase(Locale.ROOT) })
                    )
                )
            }
            .sortedBy { it.artist.lowercase(Locale.ROOT) }

        val genres = albums.groupBy { it.genre.ifBlank { unknownGenreLabel } }
            .entries
            .map { (genreName, genreAlbums) ->
                MusicGenreSummary(
                    genre = genreName,
                    albumCount = genreAlbums.size,
                    trackCount = genreAlbums.sumOf { it.trackCount },
                    albums = genreAlbums
                )
            }
            .sortedBy { it.genre.lowercase(Locale.ROOT) }

        val years = albums.groupBy { it.year }
            .entries
            .map { (yr, yrAlbums) ->
                MusicYearSummary(
                    year = yr,
                    trackCount = yrAlbums.sumOf { it.trackCount },
                    albums = yrAlbums
                )
            }
            .sortedByDescending { it.year }

        val folders = tracks.groupBy { it.folderBucketId.ifBlank { it.relativePath } }
            .entries
            .map { (bucketId, bucketTracks) ->
                val rep = bucketTracks.first()
                MusicFolderBucketSummary(
                    bucketId = bucketId,
                    bucketName = rep.folderBucketName.ifBlank {
                        rep.relativePath.trimEnd('/').substringAfterLast('/').ifBlank { bucketId }
                    },
                    relativePath = rep.relativePath,
                    sourceType = rep.sourceType,
                    trackCount = bucketTracks.size,
                    totalDurationMs = bucketTracks.sumOf { it.durationMs.coerceAtLeast(0L) },
                    isIncludedInScope = allowedFolderBuckets.isEmpty() || bucketId in allowedFolderBuckets,
                    tracks = bucketTracks
                )
            }
            .sortedBy { it.bucketName.lowercase(Locale.ROOT) }

        return MusicCatalogAggregates(
            albums = albums,
            artists = artists,
            genres = genres,
            years = years,
            folders = folders
        )
    }

    fun formatDurationMs(durationMs: Long): String {
        val totalSec = (durationMs.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }

    fun formatSampleRate(sampleRateHz: Int): String =
        if (sampleRateHz <= 0) "" else {
            val khz = sampleRateHz / 1000.0
            if (sampleRateHz % 1000 == 0) {
                "${sampleRateHz / 1000} kHz"
            } else {
                String.format(Locale.US, "%.1f kHz", khz)
            }
        }
}

fun MusicTrackEntity.toGalleryMediaItem(): GalleryMediaItem {
    val ext = format.lowercase(Locale.US).ifBlank {
        trackUri.substringAfterLast('.', "").substringBefore('?').lowercase(Locale.US)
    }
    val family = MediaFormatRegistry.fromExtension(ext)?.family
        ?: MediaFormatRegistry.fromMimeType(mimeType)?.family
        ?: MediaFamily.AUDIO
    return GalleryMediaItem(
        id = trackUri,
        mediaStoreId = mediaStoreId,
        uri = Uri.parse(trackUri),
        displayName = title.ifBlank { trackUri.substringAfterLast('/') },
        mimeType = mimeType.ifBlank { "audio/*" },
        extension = ext,
        sizeBytes = sizeBytes,
        width = 0,
        height = 0,
        durationMs = durationMs,
        dateModifiedSec = dateModifiedMs / 1000L,
        dateTakenMs = dateAddedMs,
        bucketId = folderBucketId.ifBlank { "music" },
        bucketName = folderBucketName.ifBlank { album.ifBlank { "Music" } },
        relativePath = relativePath,
        isVideo = false,
        isHiddenFile = isHiddenNomedia,
        mediaFamily = family
    )
}
