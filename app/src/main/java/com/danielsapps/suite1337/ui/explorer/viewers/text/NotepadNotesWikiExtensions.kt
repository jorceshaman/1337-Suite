package com.danielsapps.suite1337.ui.explorer.viewers

import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.markdown.MarkdownBacklinkHit
import com.danielsapps.suite1337.core.documents.markdown.MarkdownKnowledgeBaseEngine
import com.danielsapps.suite1337.core.documents.markdown.MarkdownWikiGraphIndex
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLanguage
import com.danielsapps.suite1337.core.explorer.texteditor.PieceTableTextBuffer
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudEtagConflictException
import com.danielsapps.suite1337.core.remote.nextcloud.NoteSaveOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun TextCodeEditorViewModel.enterNextcloudNotesModeExt(initialNoteId: Long? = null) {
    val repo = nextcloudNotesRepository ?: return
    ensureNotesObserved()
    openJob?.cancel()
    openJob = viewModelScope.launch {
        releaseActiveRemoteLock()
        _uiState.value = _uiState.value.copy(
            isNextcloudNotesMode = true, isLogcatMode = false,
            language = NotepadLanguage.MARKDOWN, isLoading = true, errorMessage = null
        )
        val cached = runCatching { repo.getCachedNotes() }.getOrDefault(emptyList())
        val refreshed = runCatching { repo.refreshNotes() }.getOrDefault(cached)
        _uiState.value = _uiState.value.copy(notesList = refreshed, isLoading = false)
        val target = initialNoteId?.let { id -> refreshed.firstOrNull { it.id == id } } ?: refreshed.firstOrNull()
        if (target != null) openNextcloudNote(target.id)
        else _uiState.value = _uiState.value.copy(hasDocument = false, isNotesPickerOpen = true)
    }
}

fun TextCodeEditorViewModel.setNotesPickerOpen(open: Boolean) {
    _uiState.value = _uiState.value.copy(isNotesPickerOpen = open)
    if (open) nextcloudNotesRepository?.let { repo -> viewModelScope.launch { runCatching { repo.refreshNotes() } } }
}

fun TextCodeEditorViewModel.openNextcloudNote(noteId: Long) {
    val repo = nextcloudNotesRepository ?: return
    viewModelScope.launch {
        val note = repo.getCachedNote(noteId) ?: _uiState.value.notesList.firstOrNull { it.id == noteId } ?: return@launch
        activeBuffer = PieceTableTextBuffer.fromText(note.content)
        _uiState.value = _uiState.value.copy(
            hasDocument = true, isNextcloudNotesMode = true, isLoading = false, isReadOnly = note.readonly,
            fileName = note.title.ifBlank { appContext.getString(R.string.nextcloud_notes_title) },
            displayPath = note.category.ifBlank { appContext.getString(R.string.nextcloud_notes_uncategorized) },
            language = NotepadLanguage.MARKDOWN, activeNoteId = note.id, activeNoteTitle = note.title,
            activeNoteCategory = note.category, activeNoteFavorite = note.favorite, activeNoteEtag = note.etag,
            activeNoteHasPendingSave = note.hasPendingOfflineSave, isNotesPickerOpen = false, hasNoteConflict412 = false,
            isMarkdownKnowledgeMode = true
        )
        refreshBufferSnapshot()
    }
}

fun TextCodeEditorViewModel.createNewNextcloudNote(title: String, category: String) {
    val repo = nextcloudNotesRepository ?: return
    viewModelScope.launch {
        runCatching { repo.createNote(title = title, content = "", category = category) }.onSuccess { outcome ->
            val note = if (outcome is NoteSaveOutcome.SavedOnline) outcome.note else (outcome as NoteSaveOutcome.SavedOfflineQueued).note
            openNextcloudNote(note.id)
            showStatusRes(if (outcome is NoteSaveOutcome.SavedOnline) R.string.nextcloud_notes_saved_online else R.string.nextcloud_notes_saved_offline)
        }.onFailure { _uiState.value = _uiState.value.copy(statusMessage = mapEditorError(it, R.string.doc_editor_error_save_failed)) }
    }
}

fun TextCodeEditorViewModel.deleteActiveNextcloudNote() {
    val repo = nextcloudNotesRepository ?: return
    val noteId = _uiState.value.activeNoteId ?: return
    viewModelScope.launch {
        runCatching { repo.deleteNote(noteId) }.onSuccess {
            val next = repo.getCachedNotes().firstOrNull()
            if (next != null) openNextcloudNote(next.id) else _uiState.value = _uiState.value.copy(hasDocument = false, activeNoteId = null, isNotesPickerOpen = true)
            showStatusRes(R.string.nextcloud_notes_deleted)
        }
    }
}

fun TextCodeEditorViewModel.toggleActiveNextcloudNoteFavorite() {
    val st = _uiState.value; val noteId = st.activeNoteId ?: return; val repo = nextcloudNotesRepository ?: return; val buf = activeBuffer ?: return
    viewModelScope.launch {
        runCatching { repo.saveNote(noteId, st.activeNoteTitle, buf.exportAllText(), st.activeNoteCategory, !st.activeNoteFavorite, st.activeNoteEtag.takeIf { it.isNotBlank() }) }
            .onSuccess { o ->
                val s = if (o is NoteSaveOutcome.SavedOnline) o.note else (o as NoteSaveOutcome.SavedOfflineQueued).note
                _uiState.value = _uiState.value.copy(activeNoteFavorite = s.favorite, activeNoteEtag = s.etag, activeNoteHasPendingSave = s.hasPendingOfflineSave)
            }.onFailure { if (it is NextcloudEtagConflictException) _uiState.value = _uiState.value.copy(hasNoteConflict412 = true) }
    }
}

fun TextCodeEditorViewModel.syncPendingOfflineNotes() {
    val repo = nextcloudNotesRepository ?: return
    viewModelScope.launch {
        runCatching { repo.flushPendingSaves() }.onSuccess { res ->
            if (res.conflicts.isNotEmpty() && _uiState.value.activeNoteId in res.conflicts.map { it.id }) _uiState.value = _uiState.value.copy(hasNoteConflict412 = true)
            else showStatusRes(R.string.nextcloud_notes_synced_pending, res.syncedCount)
        }
    }
}

fun TextCodeEditorViewModel.dismissNoteConflictDialog() { _uiState.value = _uiState.value.copy(hasNoteConflict412 = false) }
fun TextCodeEditorViewModel.resolveNoteConflictReloadServer() {
    val repo = nextcloudNotesRepository ?: return; val id = _uiState.value.activeNoteId ?: return
    viewModelScope.launch { runCatching { repo.reloadNoteFromServer(id) }.onSuccess { openNextcloudNote(it.id) } }
}
fun TextCodeEditorViewModel.resolveNoteConflictSaveAsCopy() {
    val repo = nextcloudNotesRepository ?: return; val buf = activeBuffer ?: return; val st = _uiState.value
    viewModelScope.launch {
        runCatching { repo.createNote("${st.activeNoteTitle} (Copy)", buf.exportAllText(), st.activeNoteCategory, st.activeNoteFavorite) }
            .onSuccess { o ->
                val n = if (o is NoteSaveOutcome.SavedOnline) o.note else (o as NoteSaveOutcome.SavedOfflineQueued).note
                _uiState.value = _uiState.value.copy(hasNoteConflict412 = false); openNextcloudNote(n.id)
            }
    }
}
fun TextCodeEditorViewModel.resolveNoteConflictOverwriteServer() { saveNextcloudNoteInternalExt(forceOverwrite = true) }

internal fun TextCodeEditorViewModel.saveNextcloudNoteInternalExt(forceOverwrite: Boolean) {
    val repo = nextcloudNotesRepository ?: return; val buf = activeBuffer ?: return; val st = _uiState.value; val id = st.activeNoteId ?: return
    viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isSaving = true, hasNoteConflict412 = false)
        runCatching { repo.saveNote(id, st.activeNoteTitle, buf.exportAllText(), st.activeNoteCategory, st.activeNoteFavorite, st.activeNoteEtag.takeIf { it.isNotBlank() }, forceOverwrite) }
            .onSuccess { o ->
                val s = if (o is NoteSaveOutcome.SavedOnline) o.note else (o as NoteSaveOutcome.SavedOfflineQueued).note
                buf.markSaved()
                _uiState.value = _uiState.value.copy(isSaving = false, isDirty = false, activeNoteEtag = s.etag, activeNoteHasPendingSave = s.hasPendingOfflineSave)
                showStatusRes(if (o is NoteSaveOutcome.SavedOnline) R.string.nextcloud_notes_saved_online else R.string.nextcloud_notes_saved_offline)
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(isSaving = false, hasNoteConflict412 = err is NextcloudEtagConflictException)
            }
    }
}

fun TextCodeEditorViewModel.setMarkdownViewMode(mode: MarkdownViewMode) {
    _uiState.value = _uiState.value.copy(markdownViewMode = mode)
    if (mode != MarkdownViewMode.EDIT && _uiState.value.isMarkdownKnowledgeMode) refreshMarkdownLocalMetadata()
}
fun TextCodeEditorViewModel.setBacklinksSheetOpen(open: Boolean) {
    _uiState.value = _uiState.value.copy(isBacklinksSheetOpen = open)
    if (open && _uiState.value.isMarkdownKnowledgeMode) refreshMarkdownMetadataAndGraph()
}
fun TextCodeEditorViewModel.toggleMarkdownTaskAtLine(zeroBasedLine: Int) {
    val buf = activeBuffer ?: return
    if (_uiState.value.isReadOnly) return
    val updated = MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(buf.exportAllText(), zeroBasedLine)
    if (updated != buf.exportAllText()) { buf.replaceEntireText(updated); refreshBufferSnapshot() }
}
fun TextCodeEditorViewModel.openWikiLink(rawTarget: String) {
    val clean = rawTarget.substringBefore('|').substringBefore('#').trim()
    if (clean.isEmpty()) return
    val st = _uiState.value
    val activeKey = if (st.isNextcloudNotesMode) "nc:${st.activeNoteId ?: -1L}" else (openedPath ?: st.displayPath)
    val match = wikiGraphIndex.resolveWikiLink(clean, fromPath = activeKey) ?: run {
        showStatusRes(R.string.md_kb_link_not_found, clean); return
    }
    _uiState.value = st.copy(isBacklinksSheetOpen = false)
    if (st.isNextcloudNotesMode && match.noteId != null) openNextcloudNote(match.noteId)
    else if (!openedMountId.isNullOrBlank()) loadTarget(openedMountId, match.path, null, match.fileName)
}
fun TextCodeEditorViewModel.openBacklinkHit(hit: MarkdownBacklinkHit) {
    _uiState.value = _uiState.value.copy(isBacklinksSheetOpen = false)
    if (_uiState.value.isNextcloudNotesMode && hit.sourceNoteId != null) openNextcloudNote(hit.sourceNoteId)
    else if (!openedMountId.isNullOrBlank() && hit.sourcePath.isNotBlank()) loadTarget(openedMountId, hit.sourcePath, null, hit.sourcePath.substringAfterLast('/'))
}
internal fun TextCodeEditorViewModel.isMarkdownDoc(name: String, lang: NotepadLanguage, isNotes: Boolean): Boolean =
    isNotes || lang == NotepadLanguage.MARKDOWN || MarkdownKnowledgeBaseEngine.isMarkdownFileName(name)
internal fun TextCodeEditorViewModel.refreshMarkdownLocalMetadata() {
    if (!_uiState.value.isMarkdownKnowledgeMode) return
    val text = readDocumentExcerptForAi(200_000)
    _uiState.value = _uiState.value.copy(
        markdownFullText = text,
        markdownTags = MarkdownKnowledgeBaseEngine.parseFrontmatterAndTags(text).allTags,
        markdownOutgoingLinks = MarkdownKnowledgeBaseEngine.extractWikiLinks(text)
    )
}
internal fun TextCodeEditorViewModel.refreshMarkdownMetadataAndGraph() {
    refreshMarkdownLocalMetadata()
    wikiIndexJob?.cancel()
    val st = _uiState.value
    val activeId = if (st.isNextcloudNotesMode) "nc:${st.activeNoteId ?: -1L}" else (openedPath ?: st.displayPath)
    wikiIndexJob = viewModelScope.launch(Dispatchers.IO) {
        val idx = when {
            st.isNextcloudNotesMode -> MarkdownWikiGraphIndex.buildFromNextcloudNotes(st.notesList)
            !openedMountId.isNullOrBlank() && !openedPath.isNullOrBlank() -> {
                val fs = mountRegistry.getFileSystem(openedMountId!!)
                if (fs != null) runCatching { MarkdownWikiGraphIndex.buildFromExplorerFolder(fs, openedPath!!.substringBeforeLast('/', "/").ifBlank { "/" }) }.getOrDefault(MarkdownWikiGraphIndex.EMPTY)
                else MarkdownWikiGraphIndex.EMPTY
            }
            else -> MarkdownWikiGraphIndex.EMPTY
        }
        wikiGraphIndex = idx
        _uiState.value = _uiState.value.copy(markdownBacklinks = idx.backlinksFor(activeId))
    }
}
