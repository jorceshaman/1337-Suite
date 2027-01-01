package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.markdown.MarkdownBacklinkHit
import com.danielsapps.suite1337.core.documents.markdown.MarkdownKnowledgeBaseEngine
import com.danielsapps.suite1337.core.documents.markdown.MarkdownWikiGraphIndex
import com.danielsapps.suite1337.core.documents.markdown.WikiLinkRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.tools.MyersDiffResult
import com.danielsapps.suite1337.core.explorer.tools.MyersLineDiffEngine
import com.danielsapps.suite1337.core.explorer.viewers.ChunkedTextBuffer
import com.danielsapps.suite1337.core.explorer.viewers.TextLineEnding
import com.danielsapps.suite1337.core.explorer.viewers.TextSearchMatch
import com.danielsapps.suite1337.core.explorer.viewers.TextVisualLine
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudEtagConflictException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudLockedException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNote
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNotesRepository
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils
import com.danielsapps.suite1337.core.remote.nextcloud.NoteSaveOutcome
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class TextCodeEditorUiState(
    val hasDocument: Boolean = false,
    val fileName: String = "",
    val displayPath: String = "",
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isReadOnly: Boolean = false,
    val isLikelyBinary: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val charsetName: String = "UTF-8",
    val lineEnding: TextLineEnding = TextLineEnding.LF,
    val language: CodeLanguage = CodeLanguage.PLAIN,
    val totalVisualLines: Int = 0,
    val chunkCount: Int = 0,
    val wordWrap: Boolean = true,
    val showLineNumbers: Boolean = true,
    val isDirty: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val editingChunkIndex: Int? = null,
    val editingChunkText: String = "",
    val editingChunkStartLine: Int = 1,
    val isSearchVisible: Boolean = false,
    val searchQuery: String = "",
    val replaceQuery: String = "",
    val caseSensitive: Boolean = false,
    val useRegex: Boolean = false,
    val isSearching: Boolean = false,
    val searchMatches: List<TextSearchMatch> = emptyList(),
    val activeMatchIndex: Int = -1,
    val scrollRequestVisualLine: Int? = null,
    val scrollRequestVersion: Int = 0,
    val bufferVersion: Int = 0,
    val errorMessage: UiText? = null,
    val statusMessage: UiText? = null,
    val isNextcloudNotesMode: Boolean = false,
    val notesList: List<NextcloudNote> = emptyList(),
    val pendingOfflineNotesCount: Int = 0,
    val activeNoteId: Long? = null,
    val activeNoteTitle: String = "",
    val activeNoteCategory: String = "",
    val activeNoteFavorite: Boolean = false,
    val activeNoteEtag: String = "",
    val activeNoteHasPendingSave: Boolean = false,
    val isNotesPickerOpen: Boolean = false,
    val hasNoteConflict412: Boolean = false,
    val activeWebDavLockHeld: Boolean = false,
    val isCompareMode: Boolean = false,
    val isCompareLoading: Boolean = false,
    val compareLeftLabel: String = "",
    val compareRightLabel: String = "",
    val diffResult: MyersDiffResult? = null,
    val diffIgnoreWhitespace: Boolean = false,
    val diffChangesOnly: Boolean = false,
    val diffStackedLayout: Boolean = false,
    val activeHunkIndex: Int = -1,
    val diffScrollRowIndex: Int? = null,
    val diffScrollVersion: Int = 0,
    val canCompareNextcloudVersions: Boolean = false,
    val isVersionsSheetOpen: Boolean = false,
    val isVersionsLoading: Boolean = false,
    val nextcloudVersions: List<NextcloudFileVersion> = emptyList(),
    val isMarkdownKnowledgeMode: Boolean = false,
    val markdownViewMode: MarkdownViewMode = MarkdownViewMode.EDIT,
    val markdownFullText: String = "",
    val markdownTags: List<String> = emptyList(),
    val markdownBacklinks: List<MarkdownBacklinkHit> = emptyList(),
    val markdownOutgoingLinks: List<WikiLinkRef> = emptyList(),
    val isBacklinksSheetOpen: Boolean = false
)

class TextCodeEditorViewModel(
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val nextcloudNotesRepository: NextcloudNotesRepository? = null,
    private val remoteStorageCoordinator: RemoteStorageCoordinator? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(TextCodeEditorUiState())
    val uiState: StateFlow<TextCodeEditorUiState> = _uiState.asStateFlow()

    private var buffer: ChunkedTextBuffer? = null
    private var openedMountId: String? = null
    private var openedPath: String? = null
    private var openedUri: Uri? = null
    private var openedEtag: String? = null
    private var openedRemoteFileId: String? = null
    private var compareLeftTextCached: String? = null
    private var compareRightTextCached: String? = null
    private var activeLockToken: String? = null
    private var lockedMountId: String? = null
    private var lockedPath: String? = null
    private var openJob: Job? = null
    private var searchJob: Job? = null
    private var wikiIndexJob: Job? = null
    private var wikiGraphIndex: MarkdownWikiGraphIndex = MarkdownWikiGraphIndex.EMPTY
    private var observingNotes = false

    private fun ensureNotesObserved() {
        val repo = nextcloudNotesRepository ?: return
        if (observingNotes) return
        observingNotes = true
        viewModelScope.launch {
            repo.notesFlow.collectLatest { list ->
                _uiState.value = _uiState.value.copy(notesList = list)
            }
        }
        viewModelScope.launch {
            repo.pendingSaveCountFlow.collectLatest { count ->
                _uiState.value = _uiState.value.copy(pendingOfflineNotesCount = count)
            }
        }
    }

    private suspend fun releaseActiveRemoteLock() {
        val token = activeLockToken ?: return
        val mId = lockedMountId
        val p = lockedPath
        activeLockToken = null
        lockedMountId = null
        lockedPath = null
        if (!mId.isNullOrBlank() && !p.isNullOrBlank()) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    mountRegistry.getFileSystem(mId)?.releaseWriteLock(p, token)
                }
            }
        }
    }

    fun loadTarget(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileNameHint: String? = null
    ) {
        if (mountId == NextcloudUrlUtils.NOTES_MOUNT_ID) {
            enterNextcloudNotesMode(path?.toLongOrNull())
            return
        }
        if (mountId.isNullOrBlank() && path.isNullOrBlank() && uri == null) return
        val resolvedName = fileNameHint?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.let(::resolveDisplayNameFromUri)
            ?: appContext.getString(R.string.doc_editor_default_filename)

        openJob?.cancel()
        openJob = viewModelScope.launch {
            releaseActiveRemoteLock()
            _uiState.value = TextCodeEditorUiState(
                hasDocument = true,
                fileName = resolvedName,
                displayPath = path ?: uri?.toString().orEmpty(),
                isLoading = true,
                language = CodeLanguage.fromFileName(resolvedName),
                wordWrap = _uiState.value.wordWrap,
                showLineNumbers = _uiState.value.showLineNumbers
            )
            runCatching {
                buffer?.close()
                buffer = null
                val stagingDir = File(appContext.cacheDir, "explorer_staging")
                if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                    val fs = mountRegistry.getFileSystem(mountId)
                        ?: throw IllegalStateException("Storage mount unavailable: $mountId")
                    val node = fs.stat(path)
                    openedMountId = mountId
                    openedPath = path
                    openedUri = null
                    openedEtag = node?.etag
                    openedRemoteFileId = node?.remoteFileId?.takeIf {
                        fs.providerType == ExplorerProviderType.NEXTCLOUD && it.isNotBlank()
                    }
                    val readOnly = fs.providerType == ExplorerProviderType.ARCHIVE || node?.isWritable == false
                    val isDav = fs.providerType == ExplorerProviderType.WEBDAV ||
                        fs.providerType == ExplorerProviderType.NEXTCLOUD
                    var acquiredLock: String? = null
                    if (isDav && !readOnly) {
                        acquiredLock = try {
                            fs.acquireWriteLock(path)
                        } catch (locked: NextcloudLockedException) {
                            throw locked
                        } catch (_: Throwable) {
                            null
                        }
                        if (!acquiredLock.isNullOrBlank()) {
                            activeLockToken = acquiredLock
                            lockedMountId = mountId
                            lockedPath = path
                        }
                    }
                    val opened = ChunkedTextBuffer.open(fs, path, stagingDir)
                    Triple(opened, readOnly, !acquiredLock.isNullOrBlank())
                } else if (uri != null) {
                    openedMountId = null
                    openedPath = null
                    openedUri = uri
                    openedEtag = null
                    openedRemoteFileId = null
                    val opened = ChunkedTextBuffer.openUri(appContext, uri, stagingDir)
                    Triple(opened, false, false)
                } else {
                    throw MissingEditorTargetException()
                }
            }.onSuccess { (openedBuffer, readOnly, lockHeld) ->
                buffer = openedBuffer
                val isMd = isMarkdownDoc(resolvedName, CodeLanguage.fromFileName(resolvedName), isNotesMode = false)
                _uiState.value = _uiState.value.copy(
                    hasDocument = true,
                    isLoading = false,
                    isReadOnly = readOnly,
                    isLikelyBinary = openedBuffer.isLikelyBinary,
                    fileSizeBytes = openedBuffer.fileLengthBytes,
                    charsetName = openedBuffer.charsetName,
                    lineEnding = openedBuffer.lineEnding,
                    totalVisualLines = openedBuffer.totalVisualLineCount,
                    chunkCount = openedBuffer.chunkCount,
                    isDirty = false,
                    canUndo = false,
                    canRedo = false,
                    bufferVersion = _uiState.value.bufferVersion + 1,
                    errorMessage = null,
                    activeWebDavLockHeld = lockHeld,
                    canCompareNextcloudVersions = openedRemoteFileId != null && remoteStorageCoordinator != null,
                    isMarkdownKnowledgeMode = isMd
                )
                if (isMd) {
                    refreshMarkdownMetadataAndGraph()
                }
            }.onFailure { err ->
                if (err !is CancellationException) {
                    val friendly = if (err is MissingEditorTargetException) {
                        UiText.StringResource(R.string.doc_editor_error_no_target)
                    } else {
                        mapEditorError(err, R.string.doc_editor_error_open_failed)
                    }
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorMessage = friendly
                    )
                }
            }
        }
    }

    // ---- Nextcloud Notes Mode ----

    fun enterNextcloudNotesMode(initialNoteId: Long? = null) {
        val repo = nextcloudNotesRepository ?: return
        ensureNotesObserved()
        openJob?.cancel()
        openJob = viewModelScope.launch {
            releaseActiveRemoteLock()
            _uiState.value = _uiState.value.copy(
                isNextcloudNotesMode = true,
                language = CodeLanguage.MARKDOWN,
                isLoading = true,
                errorMessage = null
            )
            val cached = runCatching { repo.getCachedNotes() }.getOrDefault(emptyList())
            val refreshed = runCatching { repo.refreshNotes() }.getOrDefault(cached)
            _uiState.value = _uiState.value.copy(
                notesList = refreshed,
                isLoading = false
            )
            val target = initialNoteId?.let { id -> refreshed.firstOrNull { it.id == id } }
                ?: refreshed.firstOrNull()
            if (target != null) {
                openNextcloudNote(target.id)
            } else {
                _uiState.value = _uiState.value.copy(
                    hasDocument = false,
                    isNotesPickerOpen = true
                )
            }
        }
    }

    fun setNotesPickerOpen(open: Boolean) {
        _uiState.value = _uiState.value.copy(isNotesPickerOpen = open)
        if (open) {
            nextcloudNotesRepository?.let { repo ->
                viewModelScope.launch {
                    runCatching { repo.refreshNotes() }
                }
            }
        }
    }

    fun openNextcloudNote(noteId: Long) {
        val repo = nextcloudNotesRepository ?: return
        viewModelScope.launch {
            val note = repo.getCachedNote(noteId) ?: _uiState.value.notesList.firstOrNull { it.id == noteId } ?: return@launch
            buffer?.close()
            val stagingDir = File(appContext.cacheDir, "explorer_staging")
            val opened = ChunkedTextBuffer.openFromText(note.content, stagingDir)
            buffer = opened
            _uiState.value = _uiState.value.copy(
                hasDocument = true,
                isNextcloudNotesMode = true,
                isLoading = false,
                isReadOnly = note.readonly,
                isLikelyBinary = false,
                fileName = note.title.ifBlank { appContext.getString(R.string.nextcloud_notes_title) },
                displayPath = note.category.ifBlank { appContext.getString(R.string.nextcloud_notes_uncategorized) },
                fileSizeBytes = opened.fileLengthBytes,
                charsetName = opened.charsetName,
                lineEnding = opened.lineEnding,
                language = CodeLanguage.MARKDOWN,
                totalVisualLines = opened.totalVisualLineCount,
                chunkCount = opened.chunkCount,
                isDirty = false,
                canUndo = false,
                canRedo = false,
                editingChunkIndex = null,
                editingChunkText = "",
                activeNoteId = note.id,
                activeNoteTitle = note.title,
                activeNoteCategory = note.category,
                activeNoteFavorite = note.favorite,
                activeNoteEtag = note.etag,
                activeNoteHasPendingSave = note.hasPendingOfflineSave,
                isNotesPickerOpen = false,
                hasNoteConflict412 = false,
                bufferVersion = _uiState.value.bufferVersion + 1,
                errorMessage = null,
                isMarkdownKnowledgeMode = true
            )
            refreshMarkdownMetadataAndGraph()
        }
    }

    fun createNewNextcloudNote(title: String, category: String) {
        val repo = nextcloudNotesRepository ?: return
        viewModelScope.launch {
            runCatching { repo.createNote(title = title, content = "", category = category) }
                .onSuccess { outcome ->
                    val note = when (outcome) {
                        is NoteSaveOutcome.SavedOnline -> outcome.note
                        is NoteSaveOutcome.SavedOfflineQueued -> outcome.note
                    }
                    openNextcloudNote(note.id)
                    _uiState.value = _uiState.value.copy(
                        statusMessage = UiText.StringResource(
                            if (outcome is NoteSaveOutcome.SavedOnline) {
                                R.string.nextcloud_notes_saved_online
                            } else {
                                R.string.nextcloud_notes_saved_offline
                            }
                        )
                    )
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed))
                }
        }
    }

    fun deleteActiveNextcloudNote() {
        val repo = nextcloudNotesRepository ?: return
        val noteId = _uiState.value.activeNoteId ?: return
        viewModelScope.launch {
            runCatching { repo.deleteNote(noteId) }
                .onSuccess {
                    buffer?.close()
                    buffer = null
                    val nextNote = repo.getCachedNotes().firstOrNull()
                    if (nextNote != null) {
                        openNextcloudNote(nextNote.id)
                    } else {
                        _uiState.value = _uiState.value.copy(
                            hasDocument = false,
                            activeNoteId = null,
                            activeNoteTitle = "",
                            isNotesPickerOpen = true
                        )
                    }
                    _uiState.value = _uiState.value.copy(
                        statusMessage = UiText.StringResource(R.string.nextcloud_notes_deleted)
                    )
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed))
                }
        }
    }

    fun toggleActiveNextcloudNoteFavorite() {
        val st = _uiState.value
        val noteId = st.activeNoteId ?: return
        val repo = nextcloudNotesRepository ?: return
        val buf = buffer ?: return
        st.editingChunkIndex?.let { idx -> buf.updateChunkText(idx, st.editingChunkText) }
        val nextFav = !st.activeNoteFavorite
        viewModelScope.launch {
            val content = buf.exportFullText()
            runCatching {
                repo.saveNote(
                    noteId = noteId,
                    title = st.activeNoteTitle,
                    content = content,
                    category = st.activeNoteCategory,
                    favorite = nextFav,
                    baseEtag = st.activeNoteEtag.takeIf { it.isNotBlank() }
                )
            }.onSuccess { outcome ->
                val saved = when (outcome) {
                    is NoteSaveOutcome.SavedOnline -> outcome.note
                    is NoteSaveOutcome.SavedOfflineQueued -> outcome.note
                }
                _uiState.value = _uiState.value.copy(
                    activeNoteFavorite = saved.favorite,
                    activeNoteEtag = saved.etag,
                    activeNoteHasPendingSave = saved.hasPendingOfflineSave
                )
            }.onFailure { err ->
                if (err is NextcloudEtagConflictException) {
                    _uiState.value = _uiState.value.copy(hasNoteConflict412 = true)
                } else {
                    _uiState.value = _uiState.value.copy(statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed))
                }
            }
        }
    }

    fun syncPendingOfflineNotes() {
        val repo = nextcloudNotesRepository ?: return
        viewModelScope.launch {
            runCatching { repo.flushPendingSaves() }
                .onSuccess { res ->
                    if (res.conflicts.isNotEmpty() && _uiState.value.activeNoteId in res.conflicts.map { it.id }) {
                        _uiState.value = _uiState.value.copy(hasNoteConflict412 = true)
                    } else {
                        _uiState.value = _uiState.value.copy(
                            statusMessage = UiText.StringResource(
                                R.string.nextcloud_notes_synced_pending,
                                res.syncedCount
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed))
                }
        }
    }

    fun dismissNoteConflictDialog() {
        _uiState.value = _uiState.value.copy(hasNoteConflict412 = false)
    }

    fun resolveNoteConflictReloadServer() {
        val repo = nextcloudNotesRepository ?: return
        val noteId = _uiState.value.activeNoteId ?: return
        viewModelScope.launch {
            runCatching { repo.reloadNoteFromServer(noteId) }
                .onSuccess { openNextcloudNote(it.id) }
                .onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        hasNoteConflict412 = false,
                        statusMessage = mapEditorError(err, R.string.doc_editor_error_open_failed)
                    )
                }
        }
    }

    fun resolveNoteConflictSaveAsCopy() {
        val repo = nextcloudNotesRepository ?: return
        val buf = buffer ?: return
        val st = _uiState.value
        st.editingChunkIndex?.let { idx -> buf.updateChunkText(idx, st.editingChunkText) }
        viewModelScope.launch {
            val content = buf.exportFullText()
            runCatching {
                repo.createNote(
                    title = "${st.activeNoteTitle} (Copy)",
                    content = content,
                    category = st.activeNoteCategory,
                    favorite = st.activeNoteFavorite
                )
            }.onSuccess { outcome ->
                val note = when (outcome) {
                    is NoteSaveOutcome.SavedOnline -> outcome.note
                    is NoteSaveOutcome.SavedOfflineQueued -> outcome.note
                }
                _uiState.value = _uiState.value.copy(hasNoteConflict412 = false)
                openNextcloudNote(note.id)
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(
                    hasNoteConflict412 = false,
                    statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed)
                )
            }
        }
    }

    fun resolveNoteConflictOverwriteServer() {
        saveNextcloudNoteInternal(forceOverwrite = true)
    }

    private fun saveNextcloudNoteInternal(forceOverwrite: Boolean) {
        val repo = nextcloudNotesRepository ?: return
        val buf = buffer ?: return
        val st = _uiState.value
        val noteId = st.activeNoteId ?: return
        st.editingChunkIndex?.let { idx -> buf.updateChunkText(idx, st.editingChunkText) }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, hasNoteConflict412 = false)
            runCatching {
                val content = buf.exportFullText()
                repo.saveNote(
                    noteId = noteId,
                    title = st.activeNoteTitle,
                    content = content,
                    category = st.activeNoteCategory,
                    favorite = st.activeNoteFavorite,
                    baseEtag = st.activeNoteEtag.takeIf { it.isNotBlank() },
                    forceOverwrite = forceOverwrite
                )
            }.onSuccess { outcome ->
                val saved = when (outcome) {
                    is NoteSaveOutcome.SavedOnline -> outcome.note
                    is NoteSaveOutcome.SavedOfflineQueued -> outcome.note
                }
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    isDirty = false,
                    activeNoteId = saved.id,
                    activeNoteTitle = saved.title,
                    activeNoteEtag = saved.etag,
                    activeNoteHasPendingSave = saved.hasPendingOfflineSave,
                    statusMessage = UiText.StringResource(
                        if (outcome is NoteSaveOutcome.SavedOnline) {
                            R.string.nextcloud_notes_saved_online
                        } else {
                            R.string.nextcloud_notes_saved_offline
                        }
                    )
                )
            }.onFailure { err ->
                if (err is NextcloudEtagConflictException) {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        hasNoteConflict412 = true
                    )
                } else {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed)
                    )
                }
            }
        }
    }

    fun readVisualLine(visualLineIndex: Int): Pair<TextVisualLine, Int>? =
        buffer?.getVisualLine(visualLineIndex)

    fun setLanguage(language: CodeLanguage) {
        val isMd = isMarkdownDoc(_uiState.value.fileName, language, _uiState.value.isNextcloudNotesMode)
        _uiState.value = _uiState.value.copy(language = language, isMarkdownKnowledgeMode = isMd)
        if (isMd) refreshMarkdownMetadataAndGraph()
    }

    // ---- Obsidian-Style Markdown Knowledge Base ----

    fun setMarkdownViewMode(mode: MarkdownViewMode) {
        _uiState.value = _uiState.value.copy(markdownViewMode = mode)
        if (mode != MarkdownViewMode.EDIT && _uiState.value.isMarkdownKnowledgeMode) {
            refreshMarkdownLocalMetadata()
        }
    }

    fun setBacklinksSheetOpen(open: Boolean) {
        _uiState.value = _uiState.value.copy(isBacklinksSheetOpen = open)
        if (open && _uiState.value.isMarkdownKnowledgeMode) {
            refreshMarkdownMetadataAndGraph()
        }
    }

    fun toggleMarkdownTaskAtLine(zeroBasedLineIndex: Int) {
        if (_uiState.value.isReadOnly) return
        val buf = buffer ?: return
        val currentIdx = _uiState.value.editingChunkIndex
        if (currentIdx != null) {
            buf.updateChunkText(currentIdx, _uiState.value.editingChunkText)
        }
        var lineCursor = 0
        var toggled = false
        for (cIdx in 0 until buf.chunkCount) {
            val raw = buf.getChunkEditableText(cIdx)
            val lineCountInChunk = raw.replace("\r\n", "\n").replace('\r', '\n').count { it == '\n' } +
                if (raw.endsWith('\n') || raw.isEmpty()) 0 else 1
            if (zeroBasedLineIndex in lineCursor until (lineCursor + lineCountInChunk.coerceAtLeast(1))) {
                val updated = MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(raw, zeroBasedLineIndex - lineCursor)
                if (updated != raw) {
                    buf.updateChunkText(cIdx, updated)
                    if (_uiState.value.editingChunkIndex == cIdx) {
                        _uiState.value = _uiState.value.copy(editingChunkText = updated)
                    }
                    toggled = true
                }
                break
            }
            lineCursor += lineCountInChunk.coerceAtLeast(1)
        }
        if (toggled) {
            _uiState.value = _uiState.value.copy(
                totalVisualLines = buf.totalVisualLineCount,
                isDirty = buf.isDirty,
                canUndo = buf.canUndo,
                canRedo = buf.canRedo,
                bufferVersion = _uiState.value.bufferVersion + 1
            )
            refreshMarkdownLocalMetadata()
        }
    }

    fun openWikiLink(rawTarget: String) {
        val clean = rawTarget.substringBefore('|').substringBefore('#').trim()
        if (clean.isEmpty()) return
        val state = _uiState.value
        val activeKey = if (state.isNextcloudNotesMode) {
            "nc:${state.activeNoteId ?: -1L}"
        } else {
            openedPath ?: state.displayPath
        }
        val match = wikiGraphIndex.resolveWikiLink(clean, fromPath = activeKey)
        if (match != null) {
            _uiState.value = _uiState.value.copy(isBacklinksSheetOpen = false)
            if (state.isNextcloudNotesMode && match.noteId != null) {
                openNextcloudNote(match.noteId)
            } else if (!openedMountId.isNullOrBlank()) {
                loadTarget(openedMountId, match.path, null, match.fileName)
            }
            return
        }
        _uiState.value = _uiState.value.copy(
            statusMessage = UiText.StringResource(R.string.md_kb_link_not_found, clean)
        )
    }

    fun openBacklinkHit(hit: MarkdownBacklinkHit) {
        _uiState.value = _uiState.value.copy(isBacklinksSheetOpen = false)
        if (_uiState.value.isNextcloudNotesMode && hit.sourceNoteId != null) {
            openNextcloudNote(hit.sourceNoteId)
        } else if (!openedMountId.isNullOrBlank() && hit.sourcePath.isNotBlank()) {
            loadTarget(openedMountId, hit.sourcePath, null, hit.sourcePath.substringAfterLast('/'))
        }
    }

    private fun isMarkdownDoc(fileName: String, lang: CodeLanguage, isNotesMode: Boolean): Boolean =
        isNotesMode ||
            lang == CodeLanguage.MARKDOWN ||
            MarkdownKnowledgeBaseEngine.isMarkdownFileName(fileName)

    private fun readBoundedMarkdownText(): String {
        val buf = buffer ?: return ""
        val count = buf.chunkCount.coerceAtMost(16)
        return buildString {
            for (i in 0 until count) {
                append(buf.getChunkEditableText(i))
            }
        }
    }

    private fun refreshMarkdownLocalMetadata() {
        val state = _uiState.value
        if (!state.isMarkdownKnowledgeMode) return
        val text = readBoundedMarkdownText()
        val meta = MarkdownKnowledgeBaseEngine.parseFrontmatterAndTags(text)
        val outgoing = MarkdownKnowledgeBaseEngine.extractWikiLinks(text)
        _uiState.value = _uiState.value.copy(
            markdownFullText = text,
            markdownTags = meta.allTags,
            markdownOutgoingLinks = outgoing
        )
    }

    private fun refreshMarkdownMetadataAndGraph() {
        refreshMarkdownLocalMetadata()
        wikiIndexJob?.cancel()
        val state = _uiState.value
        val activeId = if (state.isNextcloudNotesMode) {
            "nc:${state.activeNoteId ?: -1L}"
        } else {
            openedPath ?: state.displayPath
        }
        val mId = openedMountId
        val p = openedPath
        val isNotes = state.isNextcloudNotesMode
        val notesSnapshot = state.notesList
        wikiIndexJob = viewModelScope.launch(Dispatchers.IO) {
            val index = when {
                isNotes -> MarkdownWikiGraphIndex.buildFromNextcloudNotes(notesSnapshot)
                !mId.isNullOrBlank() && !p.isNullOrBlank() -> {
                    val fs = mountRegistry.getFileSystem(mId)
                    if (fs != null) {
                        val parentDir = p.replace('\\', '/').substringBeforeLast('/', "/")
                            .ifBlank { "/" }
                        runCatching {
                            MarkdownWikiGraphIndex.buildFromExplorerFolder(fs, parentDir)
                        }.getOrDefault(MarkdownWikiGraphIndex.EMPTY)
                    } else MarkdownWikiGraphIndex.EMPTY
                }
                else -> MarkdownWikiGraphIndex.EMPTY
            }
            wikiGraphIndex = index
            val backlinks = index.backlinksFor(activeId)
            _uiState.value = _uiState.value.copy(markdownBacklinks = backlinks)
        }
    }

    fun setCharset(charsetName: String) {
        val buf = buffer ?: return
        runCatching {
            buf.setCharset(charsetName)
            _uiState.value = _uiState.value.copy(
                charsetName = buf.charsetName,
                bufferVersion = _uiState.value.bufferVersion + 1,
                statusMessage = UiText.StringResource(
                    R.string.doc_editor_status_encoding_switched,
                    buf.charsetName
                )
            )
            if (_uiState.value.editingChunkIndex != null) {
                val idx = _uiState.value.editingChunkIndex!!
                _uiState.value = _uiState.value.copy(editingChunkText = buf.getChunkEditableText(idx))
            }
        }.onFailure {
            _uiState.value = _uiState.value.copy(
                statusMessage = UiText.StringResource(R.string.doc_editor_error_unsupported_encoding)
            )
        }
    }

    fun toggleLineEnding() {
        val buf = buffer ?: return
        val next = if (buf.lineEnding == TextLineEnding.LF) TextLineEnding.CRLF else TextLineEnding.LF
        buf.lineEnding = next
        _uiState.value = _uiState.value.copy(
            lineEnding = next,
            statusMessage = UiText.StringResource(
                R.string.doc_editor_status_line_endings_set,
                UiText.StringResource(next.labelRes)
            )
        )
    }

    fun toggleWordWrap() {
        _uiState.value = _uiState.value.copy(wordWrap = !_uiState.value.wordWrap)
    }

    fun toggleLineNumbers() {
        _uiState.value = _uiState.value.copy(showLineNumbers = !_uiState.value.showLineNumbers)
    }

    fun startEditingChunkAtVisualLine(visualLineIndex: Int) {
        if (_uiState.value.isReadOnly) {
            _uiState.value = _uiState.value.copy(
                statusMessage = UiText.StringResource(R.string.doc_editor_status_read_only_export)
            )
            return
        }
        val buf = buffer ?: return
        val currentIdx = _uiState.value.editingChunkIndex
        if (currentIdx != null) {
            buf.updateChunkText(currentIdx, _uiState.value.editingChunkText)
        }
        val chunkIdx = buf.getChunkIndexForVisualLine(visualLineIndex)
        val meta = buf.getChunkMeta(chunkIdx)
        val text = buf.getChunkEditableText(chunkIdx)
        _uiState.value = _uiState.value.copy(
            editingChunkIndex = chunkIdx,
            editingChunkText = text,
            editingChunkStartLine = (meta?.startLogicalLine ?: 0) + 1,
            totalVisualLines = buf.totalVisualLineCount,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            bufferVersion = _uiState.value.bufferVersion + 1
        )
    }

    fun updateEditingChunkText(newText: String) {
        val idx = _uiState.value.editingChunkIndex ?: return
        val buf = buffer ?: return
        buf.updateChunkText(idx, newText)
        _uiState.value = _uiState.value.copy(
            editingChunkText = newText,
            totalVisualLines = buf.totalVisualLineCount,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            bufferVersion = _uiState.value.bufferVersion + 1
        )
        if (_uiState.value.isMarkdownKnowledgeMode) {
            refreshMarkdownLocalMetadata()
        }
    }

    fun finishChunkEdit() {
        val idx = _uiState.value.editingChunkIndex ?: return
        val buf = buffer ?: return
        buf.updateChunkText(idx, _uiState.value.editingChunkText)
        _uiState.value = _uiState.value.copy(
            editingChunkIndex = null,
            editingChunkText = "",
            totalVisualLines = buf.totalVisualLineCount,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            bufferVersion = _uiState.value.bufferVersion + 1
        )
        if (_uiState.value.isMarkdownKnowledgeMode) {
            refreshMarkdownMetadataAndGraph()
        }
    }

    fun insertTextAtCursor(text: String) {
        if (text.isBlank()) return
        val buf = buffer ?: return
        val curIdx = _uiState.value.editingChunkIndex
        if (curIdx != null) {
            val existing = _uiState.value.editingChunkText
            val sep = if (existing.isEmpty() || existing.endsWith('\n') || existing.endsWith(' ')) "" else " "
            updateEditingChunkText(existing + sep + text)
        } else {
            val targetChunk = (buf.chunkCount - 1).coerceAtLeast(0)
            val existing = buf.getChunkEditableText(targetChunk)
            val sep = if (existing.isEmpty() || existing.endsWith('\n')) "" else "\n"
            buf.updateChunkText(targetChunk, existing + sep + text)
            _uiState.value = _uiState.value.copy(
                totalVisualLines = buf.totalVisualLineCount,
                isDirty = buf.isDirty,
                canUndo = buf.canUndo,
                canRedo = buf.canRedo,
                bufferVersion = _uiState.value.bufferVersion + 1
            )
            if (_uiState.value.isMarkdownKnowledgeMode) {
                refreshMarkdownMetadataAndGraph()
            }
        }
    }

    fun readDocumentExcerptForAi(maxChars: Int = 18_000): String {
        val buf = buffer ?: return ""
        val sb = StringBuilder(minOf(maxChars, 4096))
        for (i in 0 until buf.chunkCount) {
            if (sb.length >= maxChars) break
            val chunk = buf.getChunkEditableText(i)
            val take = minOf(chunk.length, maxChars - sb.length)
            sb.append(chunk, 0, take)
            if (take == chunk.length && i < buf.chunkCount - 1 && sb.length < maxChars) sb.append('\n')
        }
        return sb.toString()
    }

    fun undo() {
        val buf = buffer ?: return
        if (!buf.undo()) return
        val activeChunk = _uiState.value.editingChunkIndex
        _uiState.value = _uiState.value.copy(
            editingChunkText = if (activeChunk != null) buf.getChunkEditableText(activeChunk) else "",
            totalVisualLines = buf.totalVisualLineCount,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            bufferVersion = _uiState.value.bufferVersion + 1
        )
    }

    fun redo() {
        val buf = buffer ?: return
        if (!buf.redo()) return
        val activeChunk = _uiState.value.editingChunkIndex
        _uiState.value = _uiState.value.copy(
            editingChunkText = if (activeChunk != null) buf.getChunkEditableText(activeChunk) else "",
            totalVisualLines = buf.totalVisualLineCount,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            bufferVersion = _uiState.value.bufferVersion + 1
        )
    }

    // ---- Search & Replace ----

    fun toggleSearchBar() {
        val opening = !_uiState.value.isSearchVisible
        _uiState.value = _uiState.value.copy(
            isSearchVisible = opening,
            searchMatches = if (opening) _uiState.value.searchMatches else emptyList(),
            activeMatchIndex = if (opening) _uiState.value.activeMatchIndex else -1
        )
    }

    fun updateSearchQuery(query: String) {
        _uiState.value = _uiState.value.copy(searchQuery = query)
    }

    fun updateReplaceQuery(replace: String) {
        _uiState.value = _uiState.value.copy(replaceQuery = replace)
    }

    fun toggleCaseSensitive() {
        _uiState.value = _uiState.value.copy(caseSensitive = !_uiState.value.caseSensitive)
        if (_uiState.value.searchQuery.isNotEmpty()) runSearch()
    }

    fun toggleUseRegex() {
        _uiState.value = _uiState.value.copy(useRegex = !_uiState.value.useRegex)
        if (_uiState.value.searchQuery.isNotEmpty()) runSearch()
    }

    fun runSearch() {
        val buf = buffer ?: return
        val q = _uiState.value.searchQuery
        searchJob?.cancel()
        if (q.isEmpty()) {
            _uiState.value = _uiState.value.copy(searchMatches = emptyList(), activeMatchIndex = -1, isSearching = false)
            return
        }
        searchJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSearching = true)
            runCatching {
                buf.findMatches(
                    query = q,
                    caseSensitive = _uiState.value.caseSensitive,
                    useRegex = _uiState.value.useRegex
                )
            }.onSuccess { matches ->
                val firstLine = matches.firstOrNull()?.globalVisualLine
                _uiState.value = _uiState.value.copy(
                    isSearching = false,
                    searchMatches = matches,
                    activeMatchIndex = if (matches.isNotEmpty()) 0 else -1,
                    scrollRequestVisualLine = firstLine ?: _uiState.value.scrollRequestVisualLine,
                    scrollRequestVersion = if (firstLine != null) _uiState.value.scrollRequestVersion + 1 else _uiState.value.scrollRequestVersion
                )
            }.onFailure { err ->
                if (err !is CancellationException) {
                    _uiState.value = _uiState.value.copy(
                        isSearching = false,
                        statusMessage = UiText.StringResource(R.string.doc_editor_error_search_failed)
                    )
                }
            }
        }
    }

    fun nextMatch() {
        val matches = _uiState.value.searchMatches
        if (matches.isEmpty()) return
        val next = (_uiState.value.activeMatchIndex + 1) % matches.size
        _uiState.value = _uiState.value.copy(
            activeMatchIndex = next,
            scrollRequestVisualLine = matches[next].globalVisualLine,
            scrollRequestVersion = _uiState.value.scrollRequestVersion + 1
        )
    }

    fun prevMatch() {
        val matches = _uiState.value.searchMatches
        if (matches.isEmpty()) return
        val prev = if (_uiState.value.activeMatchIndex <= 0) matches.lastIndex else _uiState.value.activeMatchIndex - 1
        _uiState.value = _uiState.value.copy(
            activeMatchIndex = prev,
            scrollRequestVisualLine = matches[prev].globalVisualLine,
            scrollRequestVersion = _uiState.value.scrollRequestVersion + 1
        )
    }

    fun replaceActiveMatch() {
        if (_uiState.value.isReadOnly) return
        val buf = buffer ?: return
        val match = _uiState.value.searchMatches.getOrNull(_uiState.value.activeMatchIndex) ?: return
        if (buf.replaceSingleMatch(match, _uiState.value.replaceQuery)) {
            val activeChunk = _uiState.value.editingChunkIndex
            _uiState.value = _uiState.value.copy(
                editingChunkText = if (activeChunk != null) buf.getChunkEditableText(activeChunk) else "",
                isDirty = buf.isDirty,
                canUndo = buf.canUndo,
                canRedo = buf.canRedo,
                totalVisualLines = buf.totalVisualLineCount,
                bufferVersion = _uiState.value.bufferVersion + 1
            )
            runSearch()
        }
    }

    fun replaceAllMatches() {
        if (_uiState.value.isReadOnly) return
        val buf = buffer ?: return
        val q = _uiState.value.searchQuery
        if (q.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                buf.replaceAll(
                    query = q,
                    replacement = _uiState.value.replaceQuery,
                    caseSensitive = _uiState.value.caseSensitive,
                    useRegex = _uiState.value.useRegex
                )
            }.onSuccess { count ->
                val activeChunk = _uiState.value.editingChunkIndex
                _uiState.value = _uiState.value.copy(
                    editingChunkText = if (activeChunk != null) buf.getChunkEditableText(activeChunk) else "",
                    isDirty = buf.isDirty,
                    canUndo = buf.canUndo,
                    canRedo = buf.canRedo,
                    totalVisualLines = buf.totalVisualLineCount,
                    bufferVersion = _uiState.value.bufferVersion + 1,
                    statusMessage = UiText.PluralResource(
                        R.plurals.doc_editor_status_replaced,
                        count,
                        count
                    )
                )
                runSearch()
            }.onFailure {
                _uiState.value = _uiState.value.copy(
                    statusMessage = UiText.StringResource(R.string.doc_editor_error_replace_failed)
                )
            }
        }
    }

    fun jumpToLine(oneBasedLine: Int) {
        val target = (oneBasedLine - 1).coerceIn(0, (_uiState.value.totalVisualLines - 1).coerceAtLeast(0))
        _uiState.value = _uiState.value.copy(
            scrollRequestVisualLine = target,
            scrollRequestVersion = _uiState.value.scrollRequestVersion + 1
        )
    }

    // ---- Atomic Save & Save Copy ----

    fun saveFile() {
        if (_uiState.value.isNextcloudNotesMode) {
            saveNextcloudNoteInternal(forceOverwrite = false)
            return
        }
        val buf = buffer ?: return
        if (_uiState.value.isReadOnly) {
            _uiState.value = _uiState.value.copy(
                statusMessage = UiText.StringResource(R.string.doc_editor_status_read_only_export)
            )
            return
        }
        _uiState.value.editingChunkIndex?.let { idx ->
            buf.updateChunkText(idx, _uiState.value.editingChunkText)
        }

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true)
            val mId = openedMountId
            val p = openedPath
            val u = openedUri
            runCatching {
                when {
                    mId != null && p != null -> {
                        val fs = mountRegistry.getFileSystem(mId)
                            ?: throw IllegalStateException("Mount unavailable.")
                        val isDav = fs.providerType == ExplorerProviderType.WEBDAV ||
                            fs.providerType == ExplorerProviderType.NEXTCLOUD
                        if (isDav) {
                            buf.saveWithRemoteLockAndEtag(
                                targetFs = fs,
                                targetPath = p,
                                lockToken = activeLockToken,
                                ifMatchEtag = openedEtag
                            )
                            releaseActiveRemoteLock()
                        } else {
                            buf.saveAtomically(fs, p)
                        }
                        loadTarget(mId, p, null, _uiState.value.fileName)
                    }
                    u != null -> {
                        buf.saveAtomicallyToUri(appContext, u)
                        loadTarget(null, null, u, _uiState.value.fileName)
                    }
                    else -> throw MissingSaveDestinationException()
                }
            }.onSuccess {
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    isDirty = false,
                    activeWebDavLockHeld = false,
                    statusMessage = UiText.StringResource(
                        R.string.doc_editor_status_saved,
                        _uiState.value.charsetName
                    )
                )
            }.onFailure { err ->
                val friendly = if (err is MissingSaveDestinationException) {
                    UiText.StringResource(R.string.doc_editor_error_no_save_destination)
                } else {
                    mapEditorError(err, R.string.doc_editor_error_save_failed)
                }
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    statusMessage = friendly
                )
            }
        }
    }

    fun saveCopyToUri(destUri: Uri) {
        val buf = buffer ?: return
        _uiState.value.editingChunkIndex?.let { idx ->
            buf.updateChunkText(idx, _uiState.value.editingChunkText)
        }
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true)
            runCatching {
                buf.saveAtomicallyToUri(appContext, destUri)
            }.onSuccess {
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    statusMessage = UiText.StringResource(R.string.doc_editor_status_saved_copy)
                )
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    statusMessage = mapEditorError(err, R.string.doc_editor_error_save_copy_failed)
                )
            }
        }
    }

    private fun mapEditorError(err: Throwable, fallbackResId: Int): UiText {
        val mapped = UserFriendlyErrorMapper.map(err)
        return if (mapped == UiText.StringResource(R.string.error_unexpected_fallback)) {
            UiText.StringResource(fallbackResId)
        } else {
            mapped
        }
    }

    private class MissingEditorTargetException : IllegalArgumentException()
    private class MissingSaveDestinationException : IllegalStateException()

    fun clearStatusMessage() {
        _uiState.value = _uiState.value.copy(statusMessage = null)
    }

    // ---- 2-Pane Myers Diff Compare Mode ----

    private fun readCurrentBufferText(maxChars: Int = 2_000_000): String {
        val buf = buffer ?: return ""
        val sb = StringBuilder()
        val count = _uiState.value.chunkCount
        for (idx in 0 until count) {
            if (sb.length >= maxChars) break
            val chunk = buf.getChunkEditableText(idx)
            val remaining = maxChars - sb.length
            sb.append(if (chunk.length <= remaining) chunk else chunk.substring(0, remaining))
        }
        return sb.toString()
    }

    private fun decodeBoundedTextOrThrowBinary(input: java.io.InputStream, maxBytes: Int = 2 * 1024 * 1024): String {
        val out = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(16 * 1024)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(tmp, 0, minOf(tmp.size, maxBytes - total))
            if (n < 0) break
            out.write(tmp, 0, n)
            total += n
        }
        val bytes = out.toByteArray()
        val checkLen = minOf(bytes.size, 4096)
        for (i in 0 until checkLen) {
            if (bytes[i] == 0.toByte()) {
                throw BinaryCompareException()
            }
        }
        return String(bytes, java.nio.charset.Charset.forName(_uiState.value.charsetName))
    }

    private class BinaryCompareException : IllegalArgumentException()

    fun compareWithUri(uri: Uri) {
        viewModelScope.launch {
            val leftLabel = resolveDisplayNameFromUri(uri)
            val rightLabel = _uiState.value.fileName.ifBlank { appContext.getString(R.string.diff_right_label) }
            _uiState.value = _uiState.value.copy(isCompareLoading = true)
            runCatching {
                val leftText = withContext(Dispatchers.IO) {
                    appContext.contentResolver.openInputStream(uri)?.use { decodeBoundedTextOrThrowBinary(it) }
                        ?: throw java.io.IOException("Unable to read selected file.")
                }
                val rightText = withContext(Dispatchers.IO) { readCurrentBufferText() }
                leftText to rightText
            }.onSuccess { (leftText, rightText) ->
                applyComputedDiff(leftLabel, rightLabel, leftText, rightText)
            }.onFailure { err ->
                val msg = if (err is BinaryCompareException) {
                    UiText.StringResource(R.string.diff_error_binary)
                } else {
                    UiText.StringResource(R.string.diff_error_load_failed, err.message.orEmpty())
                }
                _uiState.value = _uiState.value.copy(isCompareLoading = false, statusMessage = msg)
            }
        }
    }

    fun compareWithExplorerPath(mountId: String, path: String) {
        viewModelScope.launch {
            val leftLabel = path.substringAfterLast('/').ifBlank { appContext.getString(R.string.diff_left_label) }
            val rightLabel = _uiState.value.fileName.ifBlank { appContext.getString(R.string.diff_right_label) }
            _uiState.value = _uiState.value.copy(isCompareLoading = true)
            runCatching {
                val fs = mountRegistry.getFileSystem(mountId)
                    ?: throw java.io.IOException("Storage mount unavailable.")
                val leftText = withContext(Dispatchers.IO) {
                    fs.openInputStream(path).use { decodeBoundedTextOrThrowBinary(it) }
                }
                val rightText = withContext(Dispatchers.IO) { readCurrentBufferText() }
                leftText to rightText
            }.onSuccess { (leftText, rightText) ->
                applyComputedDiff(leftLabel, rightLabel, leftText, rightText)
            }.onFailure { err ->
                val msg = if (err is BinaryCompareException) {
                    UiText.StringResource(R.string.diff_error_binary)
                } else {
                    UiText.StringResource(R.string.diff_error_load_failed, err.message.orEmpty())
                }
                _uiState.value = _uiState.value.copy(isCompareLoading = false, statusMessage = msg)
            }
        }
    }

    fun openNextcloudVersionsForCompare() {
        val fileId = openedRemoteFileId ?: return
        val client = remoteStorageCoordinator?.nextcloudClient ?: return
        _uiState.value = _uiState.value.copy(isVersionsSheetOpen = true, isVersionsLoading = true)
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { client.listFileVersions(fileId) }.getOrDefault(emptyList())
            }
            _uiState.value = _uiState.value.copy(isVersionsLoading = false, nextcloudVersions = list)
        }
    }

    fun dismissNextcloudVersionsSheet() {
        _uiState.value = _uiState.value.copy(isVersionsSheetOpen = false)
    }

    fun compareWithNextcloudVersion(version: NextcloudFileVersion) {
        val client = remoteStorageCoordinator?.nextcloudClient ?: return
        _uiState.value = _uiState.value.copy(isVersionsSheetOpen = false, isCompareLoading = true)
        viewModelScope.launch {
            val leftLabel = "v${version.versionId}"
            val rightLabel = _uiState.value.fileName.ifBlank { appContext.getString(R.string.diff_right_label) }
            runCatching {
                val leftText = withContext(Dispatchers.IO) {
                    client.openVersionInputStream(version).use { decodeBoundedTextOrThrowBinary(it) }
                }
                val rightText = withContext(Dispatchers.IO) { readCurrentBufferText() }
                leftText to rightText
            }.onSuccess { (leftText, rightText) ->
                applyComputedDiff(leftLabel, rightLabel, leftText, rightText)
            }.onFailure { err ->
                val msg = if (err is BinaryCompareException) {
                    UiText.StringResource(R.string.diff_error_binary)
                } else {
                    UiText.StringResource(R.string.diff_error_load_failed, err.message.orEmpty())
                }
                _uiState.value = _uiState.value.copy(isCompareLoading = false, statusMessage = msg)
            }
        }
    }

    private suspend fun applyComputedDiff(
        leftLabel: String,
        rightLabel: String,
        leftText: String,
        rightText: String
    ) {
        compareLeftTextCached = leftText
        compareRightTextCached = rightText
        val ignoreWs = _uiState.value.diffIgnoreWhitespace
        val result = withContext(Dispatchers.Default) {
            MyersLineDiffEngine.diffTexts(leftText, rightText, ignoreWhitespace = ignoreWs)
        }
        val firstHunk = result.hunkRowIndices.firstOrNull()
        _uiState.value = _uiState.value.copy(
            isCompareMode = true,
            isCompareLoading = false,
            compareLeftLabel = leftLabel,
            compareRightLabel = rightLabel,
            diffResult = result,
            activeHunkIndex = if (firstHunk != null) 0 else -1,
            diffScrollRowIndex = firstHunk,
            diffScrollVersion = _uiState.value.diffScrollVersion + 1
        )
    }

    fun setDiffIgnoreWhitespace(ignore: Boolean) {
        val left = compareLeftTextCached ?: return
        val right = compareRightTextCached ?: return
        _uiState.value = _uiState.value.copy(diffIgnoreWhitespace = ignore, isCompareLoading = true)
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                MyersLineDiffEngine.diffTexts(left, right, ignoreWhitespace = ignore)
            }
            val firstHunk = result.hunkRowIndices.firstOrNull()
            _uiState.value = _uiState.value.copy(
                isCompareLoading = false,
                diffResult = result,
                activeHunkIndex = if (firstHunk != null) 0 else -1,
                diffScrollRowIndex = firstHunk,
                diffScrollVersion = _uiState.value.diffScrollVersion + 1
            )
        }
    }

    fun setDiffChangesOnly(changesOnly: Boolean) {
        _uiState.value = _uiState.value.copy(diffChangesOnly = changesOnly)
    }

    fun setDiffStackedLayout(stacked: Boolean) {
        _uiState.value = _uiState.value.copy(diffStackedLayout = stacked)
    }

    fun jumpDiffHunk(delta: Int) {
        val hunks = _uiState.value.diffResult?.hunkRowIndices.orEmpty()
        if (hunks.isEmpty()) return
        val cur = if (_uiState.value.activeHunkIndex in hunks.indices) _uiState.value.activeHunkIndex else 0
        val next = (cur + delta + hunks.size) % hunks.size
        _uiState.value = _uiState.value.copy(
            activeHunkIndex = next,
            diffScrollRowIndex = hunks[next],
            diffScrollVersion = _uiState.value.diffScrollVersion + 1
        )
    }

    fun exitCompareMode() {
        compareLeftTextCached = null
        compareRightTextCached = null
        _uiState.value = _uiState.value.copy(
            isCompareMode = false,
            isCompareLoading = false,
            diffResult = null,
            activeHunkIndex = -1,
            diffScrollRowIndex = null,
            isVersionsSheetOpen = false
        )
    }

    private fun resolveDisplayNameFromUri(uri: Uri): String {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).name
        }
        val defaultName = appContext.getString(R.string.doc_editor_default_filename)
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: defaultName
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: defaultName
    }

    override fun onCleared() {
        val token = activeLockToken
        val mId = lockedMountId
        val p = lockedPath
        activeLockToken = null
        lockedMountId = null
        lockedPath = null
        if (!token.isNullOrBlank() && !mId.isNullOrBlank() && !p.isNullOrBlank()) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
                runCatching { mountRegistry.getFileSystem(mId)?.releaseWriteLock(p, token) }
            }
        }
        super.onCleared()
        openJob?.cancel()
        searchJob?.cancel()
        runCatching { buffer?.close() }
        buffer = null
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            nextcloudNotesRepository: NextcloudNotesRepository? = null,
            remoteStorageCoordinator: RemoteStorageCoordinator? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return TextCodeEditorViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    nextcloudNotesRepository = nextcloudNotesRepository,
                    remoteStorageCoordinator = remoteStorageCoordinator
                ) as T
            }
        }
    }
}
