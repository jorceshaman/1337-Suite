package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.data.local.AudiobookBookmarkDao
import com.danielsapps.suite1337.data.local.FavoriteMediaDao
import com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.VideoTranscriptIndexDao

/**
 * Migrates Room metadata keyed by media URI (favorites, AI/manual tags, EXIF/place/OCR cache,
 * playback resume progress, audiobook bookmarks, CLIP embeddings, and spoken transcript index)
 * whenever a media item is moved to a new URI.
 */
class MediaUriMigrationCoordinator(
    private val favoriteMediaDao: FavoriteMediaDao? = null,
    private val mediaTagDao: MediaTagDao? = null,
    private val metadataCacheDao: MediaMetadataCacheDao? = null,
    private val playbackProgressDao: PlaybackProgressDao? = null,
    private val audiobookBookmarkDao: AudiobookBookmarkDao? = null,
    private val mediaClipEmbeddingDao: MediaClipEmbeddingDao? = null,
    private val videoTranscriptIndexDao: VideoTranscriptIndexDao? = null
) {
    suspend fun migrateMovedMediaUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        runCatching { favoriteMediaDao?.migrateUri(oldUri, newUri) }
        runCatching { mediaTagDao?.migrateUri(oldUri, newUri) }
        runCatching { metadataCacheDao?.migrateUri(oldUri, newUri) }
        runCatching { playbackProgressDao?.migrateUri(oldUri, newUri) }
        runCatching { audiobookBookmarkDao?.migrateUri(oldUri, newUri) }
        runCatching { mediaClipEmbeddingDao?.migrateUri(oldUri, newUri) }
        runCatching { videoTranscriptIndexDao?.migrateUri(oldUri, newUri) }
    }
}
