package com.danielsapps.suite1337.ui.audiobook

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.AudiobookShelfStatus
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class AudiobookLibraryFilter {
    ALL,
    NEW,
    STARTED,
    FINISHED
}

data class AudiobookLibraryEntry(
    val entity: AudiobookBookTimelineEntity,
    val timeline: AudiobookBookTimeline,
    val shelfStatus: AudiobookShelfStatus,
    val progressFraction: Float,
    val remainingMs: Long,
    val noteCount: Int
)

data class AudiobookLibraryUiState(
    val filter: AudiobookLibraryFilter = AudiobookLibraryFilter.ALL,
    val allBooks: List<AudiobookLibraryEntry> = emptyList(),
    val visibleBooks: List<AudiobookLibraryEntry> = emptyList(),
    val newCount: Int = 0,
    val startedCount: Int = 0,
    val finishedCount: Int = 0,
    val selectedBookForNotes: AudiobookLibraryEntry? = null,
    val selectedBookNotes: List<AudiobookCharacterNoteEntity> = emptyList()
)

class AudiobookLibraryViewModel(
    private val audiobookDao: AudiobookDao,
    private val audioSessionController: FolderAudioSessionController
) : ViewModel() {

    private val filterFlow = MutableStateFlow(AudiobookLibraryFilter.ALL)
    private val selectedBookKeyFlow = MutableStateFlow<String?>(null)
    private val selectedBookNotesFlow = MutableStateFlow<List<AudiobookCharacterNoteEntity>>(emptyList())
    private val noteCountMapFlow = MutableStateFlow<Map<String, Int>>(emptyMap())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.observeAllTimelines().collect {
                val allNotes = audiobookDao.getAllCharacterNotes()
                noteCountMapFlow.value = allNotes.groupingBy { it.bookKey }.eachCount()
            }
        }
    }

    val uiState: StateFlow<AudiobookLibraryUiState> = combine(
        audiobookDao.observeAllTimelines(),
        filterFlow,
        selectedBookKeyFlow,
        selectedBookNotesFlow,
        noteCountMapFlow
    ) { entities, filter, selectedKey, selectedNotes, noteCounts ->
        val entries = entities.map { entity ->
            val timeline = AudiobookBookTimeline.fromEntity(entity)
            val status = timeline.shelfStatus(entity.globalPositionMs)
            AudiobookLibraryEntry(
                entity = entity,
                timeline = timeline,
                shelfStatus = status,
                progressFraction = timeline.progressFraction(entity.globalPositionMs),
                remainingMs = timeline.remainingMs(entity.globalPositionMs),
                noteCount = noteCounts[entity.bookKey] ?: 0
            )
        }
        val visible = when (filter) {
            AudiobookLibraryFilter.ALL -> entries
            AudiobookLibraryFilter.NEW -> entries.filter { it.shelfStatus == AudiobookShelfStatus.NEW }
            AudiobookLibraryFilter.STARTED -> entries.filter { it.shelfStatus == AudiobookShelfStatus.STARTED }
            AudiobookLibraryFilter.FINISHED -> entries.filter { it.shelfStatus == AudiobookShelfStatus.FINISHED }
        }
        AudiobookLibraryUiState(
            filter = filter,
            allBooks = entries,
            visibleBooks = visible,
            newCount = entries.count { it.shelfStatus == AudiobookShelfStatus.NEW },
            startedCount = entries.count { it.shelfStatus == AudiobookShelfStatus.STARTED },
            finishedCount = entries.count { it.shelfStatus == AudiobookShelfStatus.FINISHED },
            selectedBookForNotes = selectedKey?.let { key -> entries.firstOrNull { it.entity.bookKey == key } },
            selectedBookNotes = selectedNotes
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), AudiobookLibraryUiState())

    fun selectFilter(filter: AudiobookLibraryFilter) {
        filterFlow.value = filter
    }

    fun playOrResume(entry: AudiobookLibraryEntry) {
        val timeline = entry.timeline
        if (timeline.tracks.isEmpty()) return
        val items = timeline.tracks.mapIndexed { idx, track ->
            GalleryMediaItem(
                id = "${entry.entity.bookKey}_$idx",
                mediaStoreId = null,
                uri = Uri.parse(track.uri),
                displayName = track.title,
                mimeType = "audio/*",
                extension = track.extension.ifBlank { "mp3" },
                sizeBytes = 0L,
                width = 0,
                height = 0,
                durationMs = track.durationMs,
                dateModifiedSec = 0L,
                dateTakenMs = 0L,
                bucketId = entry.entity.bucketId,
                bucketName = entry.entity.displayTitle,
                relativePath = entry.entity.authorOrFolder,
                isVideo = false,
                mediaFamily = MediaFamily.AUDIO
            )
        }
        val (targetIdx, localOffsetMs) = if (entry.shelfStatus == AudiobookShelfStatus.FINISHED) {
            0 to 0L
        } else {
            timeline.globalToTrackOffset(entry.entity.globalPositionMs)
        }
        val startTrack = items.getOrElse(targetIdx) { items.first() }
        audioSessionController.playTrack(
            track = startTrack,
            explicitStartPositionMs = localOffsetMs,
            applySavedResume = false,
            folderTagsOverride = setOf(FolderMediaTag.AUDIOBOOKS),
            folderTracks = items,
            folderNameOverride = entry.entity.displayTitle
        )
    }

    fun markFinished(entry: AudiobookLibraryEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.updateTimelineProgressAndStatus(
                bookKey = entry.entity.bookKey,
                statusOverride = AudiobookShelfStatus.FINISHED.name,
                globalPositionMs = entry.timeline.totalDurationMs,
                trackIndex = (entry.timeline.tracks.lastIndex).coerceAtLeast(0)
            )
        }
    }

    fun resetToNew(entry: AudiobookLibraryEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.updateTimelineProgressAndStatus(
                bookKey = entry.entity.bookKey,
                statusOverride = AudiobookShelfStatus.NEW.name,
                globalPositionMs = 0L,
                trackIndex = 0
            )
        }
    }

    fun removeBook(entry: AudiobookLibraryEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.deleteTimeline(entry.entity.bookKey)
            audiobookDao.deleteNotesForBook(entry.entity.bookKey)
        }
    }

    fun openCharacterNotes(entry: AudiobookLibraryEntry) {
        selectedBookKeyFlow.value = entry.entity.bookKey
        viewModelScope.launch(Dispatchers.IO) {
            val notes = audiobookDao.getNotesForBook(entry.entity.bookKey)
            selectedBookNotesFlow.value = notes
        }
    }

    fun closeCharacterNotes() {
        selectedBookKeyFlow.value = null
        selectedBookNotesFlow.value = emptyList()
    }

    fun saveCharacterNote(name: String, roleOrNotes: String, timestampMs: Long, existingId: Long) {
        val bookKey = selectedBookKeyFlow.value ?: return
        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.upsertCharacterNote(
                AudiobookCharacterNoteEntity(
                    id = existingId,
                    bookKey = bookKey,
                    characterName = name.trim(),
                    roleOrNotes = roleOrNotes.trim(),
                    firstTimestampMs = timestampMs.coerceAtLeast(0L),
                    createdAtMs = now,
                    updatedAtMs = now
                )
            )
            val refreshed = audiobookDao.getNotesForBook(bookKey)
            selectedBookNotesFlow.value = refreshed
            noteCountMapFlow.value = audiobookDao.getAllCharacterNotes().groupingBy { it.bookKey }.eachCount()
        }
    }

    fun deleteCharacterNote(noteId: Long) {
        val bookKey = selectedBookKeyFlow.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            audiobookDao.deleteCharacterNoteById(noteId)
            val refreshed = audiobookDao.getNotesForBook(bookKey)
            selectedBookNotesFlow.value = refreshed
            noteCountMapFlow.value = audiobookDao.getAllCharacterNotes().groupingBy { it.bookKey }.eachCount()
        }
    }

    fun jumpToNoteTimestamp(entry: AudiobookLibraryEntry, globalTimestampMs: Long) {
        val timeline = entry.timeline
        if (timeline.tracks.isEmpty()) return
        val (idx, localOffset) = timeline.globalToTrackOffset(globalTimestampMs)
        val items = timeline.tracks.mapIndexed { i, track ->
            GalleryMediaItem(
                id = "${entry.entity.bookKey}_$i",
                mediaStoreId = null,
                uri = Uri.parse(track.uri),
                displayName = track.title,
                mimeType = "audio/*",
                extension = track.extension.ifBlank { "mp3" },
                sizeBytes = 0L,
                width = 0,
                height = 0,
                durationMs = track.durationMs,
                dateModifiedSec = 0L,
                dateTakenMs = 0L,
                bucketId = entry.entity.bucketId,
                bucketName = entry.entity.displayTitle,
                relativePath = entry.entity.authorOrFolder,
                isVideo = false,
                mediaFamily = MediaFamily.AUDIO
            )
        }
        audioSessionController.playTrack(
            track = items.getOrElse(idx) { items.first() },
            explicitStartPositionMs = localOffset,
            applySavedResume = false,
            folderTagsOverride = setOf(FolderMediaTag.AUDIOBOOKS),
            folderTracks = items,
            folderNameOverride = entry.entity.displayTitle
        )
    }

    companion object {
        fun factory(
            audiobookDao: AudiobookDao,
            audioSessionController: FolderAudioSessionController
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AudiobookLibraryViewModel(audiobookDao, audioSessionController) as T
        }
    }
}
