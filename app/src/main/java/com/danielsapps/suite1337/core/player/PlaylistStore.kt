package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.data.local.PlaylistDao
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.data.local.PlaylistTrackEntity
import com.danielsapps.suite1337.data.local.PlaylistWithTracks
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.random.Random

/**
 * Domain model representing a persisted named playlist or folder playback queue.
 */
data class PlaylistRecord(
    val playlistId: String,
    val name: String,
    val sourceFolderId: String? = null,
    val orderedTrackUris: List<String> = emptyList(),
    val shuffledTrackUris: List<String> = emptyList(),
    val isShuffled: Boolean = false,
    val currentTrackIndex: Int = 0,
    val currentPositionMs: Long = 0L,
    val repeatMode: String = PlaylistEntity.REPEAT_ALL,
    val isActiveQueue: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    /** The exact playback sequence currently active (shuffled if enabled, else ordered). */
    val activeTrackUris: List<String>
        get() = if (isShuffled && shuffledTrackUris.isNotEmpty()) {
            shuffledTrackUris
        } else {
            orderedTrackUris
        }

    val currentTrackUri: String?
        get() = activeTrackUris.getOrNull(currentTrackIndex)
}

/**
 * Room-backed persistent music & keygen tracker playlist engine with deterministic,
 * non-repeating shuffle across app restarts and device reboots.
 *
 * Invariants:
 * 1. Enabling Shuffle physically shuffles the current track list ONCE, placing the currently
 *    playing track at index `0` so playback continues uninterrupted, and persists that exact
 *    `shuffledTrackUris` sequence and `currentTrackIndex` in Room.
 * 2. Advancing (`next` / auto-advance) walks `currentTrackIndex + 1` linearly through
 *    `shuffledTrackUris` so tracks NEVER repeat until the entire list finishes.
 * 3. Only explicit **Re-Shuffle**, turning Shuffle **Off** (which restores `orderedTrackUris`
 *    at the currently playing track's index), or switching to a different folder/playlist
 *    changes the persisted sequence.
 */
class PlaylistStore(
    private val playlistDao: PlaylistDao
) {

    fun observeAllPlaylists(): Flow<List<PlaylistRecord>> =
        playlistDao.observeAllWithTracks().map { list -> list.map(::toRecord) }

    fun observeActiveQueue(): Flow<PlaylistRecord?> =
        playlistDao.observeActiveQueueWithTracks().map { it?.let(::toRecord) }

    suspend fun getActiveQueue(): PlaylistRecord? =
        playlistDao.getActiveQueueWithTracks()?.let(::toRecord)

    suspend fun getPlaylist(playlistId: String): PlaylistRecord? =
        playlistDao.getWithTracksById(playlistId)?.let(::toRecord)

    /**
     * Loads or creates the persistent playlist for a folder, reconciling newly added/removed
     * files while preserving any persisted [PlaylistRecord.shuffledTrackUris] sequence and
     * [PlaylistRecord.currentTrackIndex].
     */
    suspend fun getOrSyncFolderPlaylist(
        bucketId: String,
        folderName: String,
        orderedTrackUris: List<String>,
        markActive: Boolean = false
    ): PlaylistRecord {
        val playlistId = PlaylistEntity.folderPlaylistId(bucketId)
        val existing = getPlaylist(playlistId)

        val reconciled = if (existing == null) {
            PlaylistRecord(
                playlistId = playlistId,
                name = folderName,
                sourceFolderId = bucketId,
                orderedTrackUris = orderedTrackUris,
                shuffledTrackUris = emptyList(),
                isShuffled = false,
                currentTrackIndex = 0,
                currentPositionMs = 0L,
                repeatMode = PlaylistEntity.REPEAT_ALL,
                isActiveQueue = markActive
            )
        } else {
            reconcileTrackList(
                existing = existing.copy(
                    name = folderName.ifBlank { existing.name },
                    isActiveQueue = markActive || existing.isActiveQueue
                ),
                latestOrderedUris = orderedTrackUris
            )
        }

        val tracksUnchanged = existing != null &&
            existing.orderedTrackUris == reconciled.orderedTrackUris &&
            existing.shuffledTrackUris == reconciled.shuffledTrackUris
        if (tracksUnchanged) {
            val needsActiveOrCursorUpdate =
                (markActive && !existing.isActiveQueue) ||
                    existing.currentTrackIndex != reconciled.currentTrackIndex
            if (!needsActiveOrCursorUpdate && existing.name == reconciled.name) {
                return existing
            }
            if (existing.name == reconciled.name) {
                playlistDao.updateCursorTransactional(
                    playlistId = playlistId,
                    trackIndex = reconciled.currentTrackIndex,
                    positionMs = reconciled.currentPositionMs,
                    repeatMode = null,
                    setAsActiveQueue = markActive,
                    updatedAtMs = reconciled.updatedAtMs
                )
                return reconciled
            }
        }

        save(reconciled, setAsActiveQueue = markActive)
        return reconciled
    }

    suspend fun createNamedPlaylist(
        name: String,
        orderedTrackUris: List<String>,
        sourceFolderId: String? = null,
        markActive: Boolean = false
    ): PlaylistRecord {
        val record = PlaylistRecord(
            playlistId = "user:${UUID.randomUUID()}",
            name = name.trim(),
            sourceFolderId = sourceFolderId,
            orderedTrackUris = orderedTrackUris.distinct(),
            shuffledTrackUris = emptyList(),
            isShuffled = false,
            currentTrackIndex = 0,
            currentPositionMs = 0L,
            repeatMode = PlaylistEntity.REPEAT_ALL,
            isActiveQueue = markActive
        )
        save(record, setAsActiveQueue = markActive)
        return record
    }

    suspend fun deletePlaylist(playlistId: String) {
        playlistDao.deleteById(playlistId)
    }

    suspend fun setActivePlaylist(playlistId: String): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = existing.copy(isActiveQueue = true, updatedAtMs = System.currentTimeMillis())
        save(updated, setAsActiveQueue = true)
        return updated
    }

    /**
     * Enables Shuffle by physically shuffling [PlaylistRecord.orderedTrackUris] once, pinning
     * [currentTrackUri] at index `0` so playback continues without interruption, and saving
     * the exact sequence in Room.
     */
    suspend fun enableShuffle(
        playlistId: String,
        currentTrackUri: String?,
        random: Random = Random.Default
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeEnabledShuffle(existing, currentTrackUri, random)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    /**
     * Explicitly creates a brand-new non-repeating shuffle with [currentTrackUri] at index `0`
     * and persists it to Room.
     */
    suspend fun reshuffle(
        playlistId: String,
        currentTrackUri: String?,
        random: Random = Random.Default
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeReshuffle(existing, currentTrackUri, random)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    /**
     * Disables Shuffle, restoring [PlaylistRecord.orderedTrackUris] and updating
     * [PlaylistRecord.currentTrackIndex] to match [currentTrackUri] so playback continues smoothly.
     */
    suspend fun disableShuffle(
        playlistId: String,
        currentTrackUri: String?
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeDisabledShuffle(existing, currentTrackUri)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    /**
     * Reorders a track inside the active queue (either `shuffledTrackUris` or `orderedTrackUris`)
     * and adjusts [PlaylistRecord.currentTrackIndex] so the currently playing track stays tracked.
     */
    suspend fun reorderTrack(
        playlistId: String,
        fromIndex: Int,
        toIndex: Int
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeReorderedQueue(existing, fromIndex, toIndex)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    suspend fun updatePlaybackCursor(
        playlistId: String,
        currentTrackIndex: Int,
        currentPositionMs: Long,
        repeatMode: String? = null,
        setAsActiveQueue: Boolean = true
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val maxIdx = (existing.activeTrackUris.size - 1).coerceAtLeast(0)
        val clampedIndex = currentTrackIndex.coerceIn(0, maxIdx)
        val clampedPos = currentPositionMs.coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        playlistDao.updateCursorTransactional(
            playlistId = playlistId,
            trackIndex = clampedIndex,
            positionMs = clampedPos,
            repeatMode = repeatMode,
            setAsActiveQueue = setAsActiveQueue,
            updatedAtMs = now
        )
        return existing.copy(
            currentTrackIndex = clampedIndex,
            currentPositionMs = clampedPos,
            repeatMode = repeatMode ?: existing.repeatMode,
            isActiveQueue = setAsActiveQueue || existing.isActiveQueue,
            updatedAtMs = now
        )
    }

    /**
     * Replaces or starts a persistent queue (album, artist, genre, folder, or Smart Playlist).
     * When [shuffle] is `true`, builds a deterministic non-repeating shuffle placing
     * [initialTrackUri] at index `0`.
     */
    suspend fun startOrReplaceQueue(
        playlistId: String,
        name: String,
        sourceFolderId: String? = null,
        orderedTrackUris: List<String>,
        shuffle: Boolean,
        initialTrackUri: String? = null,
        random: Random = Random.Default
    ): PlaylistRecord {
        val unique = orderedTrackUris.filter { it.isNotBlank() }.distinct()
        val chosenInitial = initialTrackUri?.takeIf { it in unique } ?: unique.firstOrNull()
        val shuffled = if (shuffle) {
            buildDeterministicShuffle(unique, chosenInitial, random)
        } else {
            emptyList()
        }
        val activeIndex = if (shuffle || chosenInitial == null) {
            0
        } else {
            unique.indexOf(chosenInitial).coerceAtLeast(0)
        }
        val record = PlaylistRecord(
            playlistId = playlistId,
            name = name.trim(),
            sourceFolderId = sourceFolderId,
            orderedTrackUris = unique,
            shuffledTrackUris = shuffled,
            isShuffled = shuffle,
            currentTrackIndex = activeIndex,
            currentPositionMs = 0L,
            repeatMode = PlaylistEntity.REPEAT_ALL,
            isActiveQueue = true,
            updatedAtMs = System.currentTimeMillis()
        )
        save(record, setAsActiveQueue = true)
        return record
    }

    suspend fun insertPlayNext(
        playlistId: String,
        insertUris: List<String>
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeInsertedPlayNext(existing, insertUris)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    suspend fun appendToQueue(
        playlistId: String,
        appendUris: List<String>
    ): PlaylistRecord? {
        val existing = getPlaylist(playlistId) ?: return null
        val updated = computeAppendedQueue(existing, appendUris)
        save(updated, setAsActiveQueue = updated.isActiveQueue)
        return updated
    }

    private suspend fun save(record: PlaylistRecord, setAsActiveQueue: Boolean) {
        val normalizedRecord = record.copy(isActiveQueue = setAsActiveQueue || record.isActiveQueue)
        val shufflePosByUri = HashMap<String, Int>(normalizedRecord.shuffledTrackUris.size * 2)
        normalizedRecord.shuffledTrackUris.forEachIndexed { idx, uri ->
            shufflePosByUri.putIfAbsent(uri, idx)
        }
        val trackEntities = normalizedRecord.orderedTrackUris.mapIndexed { orderIdx, uri ->
            PlaylistTrackEntity(
                playlistId = normalizedRecord.playlistId,
                orderIndex = orderIdx,
                shuffleIndex = shufflePosByUri[uri] ?: orderIdx,
                trackUri = uri
            )
        }
        playlistDao.savePlaylistWithTracks(
            entity = toEntity(normalizedRecord),
            tracks = trackEntities,
            setAsActiveQueue = setAsActiveQueue
        )
    }

    companion object {
        private const val DELIMITER = "\n"

        fun serializeUris(uris: List<String>): String =
            uris.filter { it.isNotBlank() }.joinToString(DELIMITER)

        fun deserializeUris(serialized: String): List<String> =
            if (serialized.isBlank()) emptyList()
            else serialized.split(DELIMITER).filter { it.isNotBlank() }

        /**
         * Physically shuffles [orderedUris] once, placing [currentTrackUri] at index `0`
         * so playback continues uninterrupted while guaranteeing zero repeats until exhausted.
         */
        fun buildDeterministicShuffle(
            orderedUris: List<String>,
            currentTrackUri: String?,
            random: Random = Random.Default
        ): List<String> {
            val unique = orderedUris.distinct()
            if (unique.size <= 1) return unique
            val current = currentTrackUri?.takeIf { it in unique }
            return if (current != null) {
                val remainder = unique.filter { it != current }.shuffled(random)
                buildList(unique.size) {
                    add(current)
                    addAll(remainder)
                }
            } else {
                unique.shuffled(random)
            }
        }

        fun computeEnabledShuffle(
            record: PlaylistRecord,
            currentTrackUri: String?,
            random: Random = Random.Default
        ): PlaylistRecord {
            val activeCurrent = currentTrackUri ?: record.currentTrackUri
            val shuffled = buildDeterministicShuffle(record.orderedTrackUris, activeCurrent, random)
            return record.copy(
                shuffledTrackUris = shuffled,
                isShuffled = true,
                currentTrackIndex = 0,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        fun computeReshuffle(
            record: PlaylistRecord,
            currentTrackUri: String?,
            random: Random = Random.Default
        ): PlaylistRecord {
            val activeCurrent = currentTrackUri ?: record.currentTrackUri
            var shuffled = buildDeterministicShuffle(record.orderedTrackUris, activeCurrent, random)
            // If >2 tracks exist and a random draw happened to match the previous shuffle, draw once more
            if (shuffled.size > 2 && shuffled == record.shuffledTrackUris) {
                shuffled = buildDeterministicShuffle(record.orderedTrackUris, activeCurrent, random)
            }
            return record.copy(
                shuffledTrackUris = shuffled,
                isShuffled = true,
                currentTrackIndex = 0,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        fun computeDisabledShuffle(
            record: PlaylistRecord,
            currentTrackUri: String?
        ): PlaylistRecord {
            val activeCurrent = currentTrackUri ?: record.currentTrackUri
            val restoredIndex = if (activeCurrent != null) {
                record.orderedTrackUris.indexOf(activeCurrent).coerceAtLeast(0)
            } else {
                0
            }
            return record.copy(
                isShuffled = false,
                currentTrackIndex = restoredIndex,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        fun computeReorderedQueue(
            record: PlaylistRecord,
            fromIndex: Int,
            toIndex: Int
        ): PlaylistRecord {
            val active = record.activeTrackUris.toMutableList()
            if (fromIndex !in active.indices || toIndex !in active.indices || fromIndex == toIndex) {
                return record
            }
            val currentlyPlayingUri = active.getOrNull(record.currentTrackIndex)
            val moved = active.removeAt(fromIndex)
            active.add(toIndex, moved)
            val newCurrentIndex = currentlyPlayingUri?.let { active.indexOf(it) }
                ?.takeIf { it >= 0 }
                ?: record.currentTrackIndex.coerceIn(0, active.lastIndex)

            return if (record.isShuffled) {
                record.copy(
                    shuffledTrackUris = active,
                    currentTrackIndex = newCurrentIndex,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                record.copy(
                    orderedTrackUris = active,
                    currentTrackIndex = newCurrentIndex,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }

        fun computeInsertedPlayNext(
            record: PlaylistRecord,
            insertUris: List<String>
        ): PlaylistRecord {
            val cleanInsert = insertUris.filter { it.isNotBlank() }.distinct()
            if (cleanInsert.isEmpty()) return record
            val currentUri = record.currentTrackUri
            val activeBase = record.activeTrackUris.toMutableList()
            val insertSet = cleanInsert.toSet()
            // Avoid duplicates while never removing the currently playing track itself.
            val toRemove = activeBase.filter { it in insertSet && it != currentUri }.toSet()
            activeBase.removeAll(toRemove)
            val insertFiltered = cleanInsert.filter { it != currentUri }
            if (insertFiltered.isEmpty()) return record
            val anchorIdx = currentUri?.let { activeBase.indexOf(it) }?.takeIf { it >= 0 }
                ?: record.currentTrackIndex.coerceIn(0, activeBase.lastIndex.coerceAtLeast(0))
            val insertAt = if (activeBase.isEmpty()) 0 else (anchorIdx + 1).coerceIn(0, activeBase.size)
            activeBase.addAll(insertAt, insertFiltered)
            val newOrdered = (record.orderedTrackUris + insertFiltered).distinct()
            return if (record.isShuffled) {
                record.copy(
                    orderedTrackUris = newOrdered,
                    shuffledTrackUris = activeBase,
                    currentTrackIndex = currentUri?.let { activeBase.indexOf(it) }?.takeIf { it >= 0 } ?: 0,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                record.copy(
                    orderedTrackUris = activeBase,
                    currentTrackIndex = currentUri?.let { activeBase.indexOf(it) }?.takeIf { it >= 0 } ?: 0,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }

        fun computeAppendedQueue(
            record: PlaylistRecord,
            appendUris: List<String>
        ): PlaylistRecord {
            val cleanAppend = appendUris.filter { it.isNotBlank() }.distinct()
            if (cleanAppend.isEmpty()) return record
            val activeSet = record.activeTrackUris.toSet()
            val fresh = cleanAppend.filter { it !in activeSet }
            if (fresh.isEmpty()) return record
            val newOrdered = (record.orderedTrackUris + fresh).distinct()
            return if (record.isShuffled) {
                record.copy(
                    orderedTrackUris = newOrdered,
                    shuffledTrackUris = record.shuffledTrackUris + fresh,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                record.copy(
                    orderedTrackUris = newOrdered,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }

        /**
         * Updates [PlaylistRecord.orderedTrackUris] when files are added/removed in a folder,
         * preserving the exact persisted [PlaylistRecord.shuffledTrackUris] order for existing
         * tracks and appending newly added tracks at the end.
         */
        fun reconcileTrackList(
            existing: PlaylistRecord,
            latestOrderedUris: List<String>
        ): PlaylistRecord {
            val latestUnique = latestOrderedUris.distinct()
            val latestSet = latestUnique.toSet()
            val prevCurrentUri = existing.currentTrackUri

            val reconciledShuffled = if (existing.isShuffled && existing.shuffledTrackUris.isNotEmpty()) {
                val kept = existing.shuffledTrackUris.filter { it in latestSet }
                val keptSet = kept.toSet()
                val added = latestUnique.filter { it !in keptSet }
                kept + added
            } else if (existing.isShuffled) {
                buildDeterministicShuffle(latestUnique, prevCurrentUri)
            } else {
                emptyList()
            }

            val activeAfter = if (existing.isShuffled && reconciledShuffled.isNotEmpty()) {
                reconciledShuffled
            } else {
                latestUnique
            }

            val reconciledIndex = when {
                activeAfter.isEmpty() -> 0
                prevCurrentUri != null && prevCurrentUri in activeAfter -> activeAfter.indexOf(prevCurrentUri)
                else -> existing.currentTrackIndex.coerceIn(0, activeAfter.lastIndex)
            }

            return existing.copy(
                orderedTrackUris = latestUnique,
                shuffledTrackUris = reconciledShuffled,
                currentTrackIndex = reconciledIndex,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        private fun toRecord(withTracks: PlaylistWithTracks): PlaylistRecord {
            val entity = withTracks.playlist
            val tracks = withTracks.tracks
            val ordered = if (tracks.isNotEmpty()) {
                tracks.sortedBy { it.orderIndex }.map { it.trackUri }
            } else {
                deserializeUris(entity.orderedTrackUrisSerialized)
            }
            val shuffled = if (tracks.isNotEmpty() && entity.isShuffled) {
                tracks.sortedBy { it.shuffleIndex }.map { it.trackUri }
            } else if (entity.shuffledTrackUrisSerialized.isNotBlank()) {
                deserializeUris(entity.shuffledTrackUrisSerialized)
            } else {
                emptyList()
            }
            return PlaylistRecord(
                playlistId = entity.playlistId,
                name = entity.name,
                sourceFolderId = entity.sourceFolderId,
                orderedTrackUris = ordered,
                shuffledTrackUris = shuffled,
                isShuffled = entity.isShuffled,
                currentTrackIndex = entity.currentTrackIndex,
                currentPositionMs = entity.currentPositionMs,
                repeatMode = entity.repeatMode,
                isActiveQueue = entity.isActiveQueue,
                updatedAtMs = entity.updatedAtMs
            )
        }

        private fun toEntity(record: PlaylistRecord): PlaylistEntity = PlaylistEntity(
            playlistId = record.playlistId,
            name = record.name,
            sourceFolderId = record.sourceFolderId,
            // Tracks live in normalized `playlist_tracks` table to avoid >2 MB CursorWindow errors.
            orderedTrackUrisSerialized = "",
            shuffledTrackUrisSerialized = "",
            isShuffled = record.isShuffled,
            currentTrackIndex = record.currentTrackIndex,
            currentPositionMs = record.currentPositionMs,
            repeatMode = record.repeatMode,
            isActiveQueue = record.isActiveQueue,
            updatedAtMs = record.updatedAtMs
        )
    }
}
