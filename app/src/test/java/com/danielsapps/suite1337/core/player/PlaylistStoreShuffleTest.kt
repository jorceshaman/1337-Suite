package com.danielsapps.suite1337.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaylistStoreShuffleTest {

    private val sampleTracks = (1..12).map { "content://media/external/audio/$it" }

    private fun baseRecord(currentIndex: Int = 4): PlaylistRecord = PlaylistRecord(
        playlistId = "folder:music_1",
        name = "Synthwave",
        sourceFolderId = "music_1",
        orderedTrackUris = sampleTracks,
        shuffledTrackUris = emptyList(),
        isShuffled = false,
        currentTrackIndex = currentIndex
    )

    @Test
    fun `enabling shuffle pins current track at index 0 and contains every track exactly once`() {
        val initial = baseRecord(currentIndex = 4) // track #5
        val playingUri = sampleTracks[4]

        val shuffled = PlaylistStore.computeEnabledShuffle(
            record = initial,
            currentTrackUri = playingUri,
            random = Random(42)
        )

        assertTrue(shuffled.isShuffled)
        assertEquals(0, shuffled.currentTrackIndex)
        assertEquals(playingUri, shuffled.activeTrackUris.first())
        assertEquals(sampleTracks.size, shuffled.shuffledTrackUris.size)
        assertEquals(sampleTracks.toSet(), shuffled.shuffledTrackUris.toSet())
        // Walking linearly through activeTrackUris visits every single track with zero repeats
        assertEquals(sampleTracks.size, shuffled.activeTrackUris.distinct().size)
    }

    @Test
    fun `disabling shuffle restores orderedTrackUris and points to currently playing track`() {
        val initial = baseRecord(currentIndex = 2)
        val shuffled = PlaylistStore.computeEnabledShuffle(initial, sampleTracks[2], Random(99))
        // Simulate advancing to index 6 in the persisted shuffled queue
        val advanced = shuffled.copy(currentTrackIndex = 6)
        val playingMidSession = advanced.currentTrackUri!!

        val restored = PlaylistStore.computeDisabledShuffle(advanced, playingMidSession)

        assertFalse(restored.isShuffled)
        assertEquals(sampleTracks, restored.activeTrackUris)
        assertEquals(sampleTracks.indexOf(playingMidSession), restored.currentTrackIndex)
        assertEquals(playingMidSession, restored.currentTrackUri)
    }

    @Test
    fun `reshuffle produces a new deterministic sequence with current track pinned at index 0`() {
        val initial = baseRecord(currentIndex = 0)
        val firstShuffle = PlaylistStore.computeEnabledShuffle(initial, sampleTracks[0], Random(7))
        val midQueue = firstShuffle.copy(currentTrackIndex = 5)
        val currentPlaying = midQueue.currentTrackUri!!

        val reshuffled = PlaylistStore.computeReshuffle(midQueue, currentPlaying, Random(1337))

        assertTrue(reshuffled.isShuffled)
        assertEquals(0, reshuffled.currentTrackIndex)
        assertEquals(currentPlaying, reshuffled.shuffledTrackUris.first())
        assertEquals(sampleTracks.toSet(), reshuffled.shuffledTrackUris.toSet())
        assertNotEquals(firstShuffle.shuffledTrackUris, reshuffled.shuffledTrackUris)
    }

    @Test
    fun `reordering active queue preserves currently playing track index`() {
        val shuffled = PlaylistStore.computeEnabledShuffle(baseRecord(0), sampleTracks[0], Random(11))
            .copy(currentTrackIndex = 3)
        val playingUri = shuffled.currentTrackUri!!

        val moved = PlaylistStore.computeReorderedQueue(shuffled, fromIndex = 3, toIndex = 1)

        assertEquals(1, moved.currentTrackIndex)
        assertEquals(playingUri, moved.currentTrackUri)
        assertEquals(sampleTracks.toSet(), moved.shuffledTrackUris.toSet())
    }

    @Test
    fun `reconcileTrackList preserves persisted shuffled order when folder adds or removes tracks`() {
        val shuffled = PlaylistStore.computeEnabledShuffle(baseRecord(0), sampleTracks[0], Random(5))
            .copy(currentTrackIndex = 4)
        val currentUri = shuffled.currentTrackUri!!

        // Remove track #2 (if not current) and append track #13
        val removedUri = sampleTracks.first { it != currentUri && it != sampleTracks[0] }
        val newUri = "content://media/external/audio/13"
        val updatedFolderTracks = sampleTracks.filterNot { it == removedUri } + newUri

        val reconciled = PlaylistStore.reconcileTrackList(shuffled, updatedFolderTracks)

        val expectedPrefix = shuffled.shuffledTrackUris.filterNot { it == removedUri }
        assertEquals(expectedPrefix + newUri, reconciled.shuffledTrackUris)
        assertEquals(currentUri, reconciled.currentTrackUri)
        assertTrue(reconciled.isShuffled)
    }

    @Test
    fun `shouldSeekVlcImmediately requires attached player and parsed positive length`() {
        assertFalse(shouldSeekVlcImmediately(playerPresent = false, lengthMs = 0L))
        assertFalse(shouldSeekVlcImmediately(playerPresent = false, lengthMs = 12_000L))
        assertFalse(shouldSeekVlcImmediately(playerPresent = true, lengthMs = 0L))
        assertFalse(shouldSeekVlcImmediately(playerPresent = true, lengthMs = -1L))
        assertTrue(shouldSeekVlcImmediately(playerPresent = true, lengthMs = 1L))
        assertTrue(shouldSeekVlcImmediately(playerPresent = true, lengthMs = 120_000L))
    }
}
