package com.danielsapps.suite1337.ui.explorer.viewers.text

import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.CaretMoveDirection
import com.danielsapps.suite1337.core.explorer.texteditor.ColumnBlockSelection
import com.danielsapps.suite1337.core.explorer.texteditor.ColumnEditorSpec
import com.danielsapps.suite1337.core.explorer.texteditor.FoldRegion
import com.danielsapps.suite1337.core.explorer.texteditor.LineSortMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadBookmarkOps
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadCaret
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadCaseMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadEncoding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadEncodingEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLanguage
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLexerAndFoldingEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLineEnding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroCodec
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroPlayer
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroStep
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroStepType
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroTarget
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMultiCursorAndColumnEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchAndFilesEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchHit
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchOptions
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadTextTransforms
import com.danielsapps.suite1337.core.explorer.texteditor.PieceTableTextBuffer
import com.danielsapps.suite1337.core.explorer.texteditor.SavedNotepadMacro
import com.danielsapps.suite1337.core.explorer.tools.MyersLineDiffEngine
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorViewModel
import com.danielsapps.suite1337.ui.explorer.viewers.isMarkdownDoc
import com.danielsapps.suite1337.ui.explorer.viewers.refreshMarkdownMetadataAndGraph
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun computeFoldAndVisibilityState(
    buf: PieceTableTextBuffer,
    lang: NotepadLanguage,
    folded: Set<Int>
): Pair<List<FoldRegion>, IntArray> {
    if (buf.isChunkedLargeFileMode) {
        return emptyList<FoldRegion>() to IntArray(0)
    }
    val regions = NotepadLexerAndFoldingEngine.computeFoldRegions(buf, lang)
    val vis = NotepadLexerAndFoldingEngine.computeVisibleLineMap(buf.lineCount, regions, folded)
    return regions to vis
}

internal fun TextCodeEditorViewModel.updateCaretsAndBraceState(newCarets: List<NotepadCaret>) {
    val buf = activeBuffer ?: return
    val norm = NotepadMultiCursorAndColumnEngine.normalizeCarets(newCarets, buf.charLength)
    val pair = if (!buf.isChunkedLargeFileMode && buf.charLength <= 512_000) {
        NotepadLexerAndFoldingEngine.findMatchingPair(buf, norm.last().head, _uiState.value.language)
    } else null
    _uiState.value = _uiState.value.copy(carets = norm, activePairMatch = pair)
    _uiState.value.workspace.activeTabId?.let { tid ->
        sessionManager.updateTab(tid) { it.copy(caretOffset = norm.last().head) }
    }
}

// ---- Tab Management & 2-Pane Split / Clone ----

fun TextCodeEditorViewModel.togglePinTab(tabId: String) = sessionManager.togglePin(tabId)
fun TextCodeEditorViewModel.closeOtherTabs(keepTabId: String) = sessionManager.closeOtherTabs(keepTabId)
fun TextCodeEditorViewModel.closeTabsToRight(anchorTabId: String) = sessionManager.closeTabsToRight(anchorTabId)
fun TextCodeEditorViewModel.closeUnmodifiedTabs() = sessionManager.closeUnmodifiedTabs()

fun TextCodeEditorViewModel.moveTabToSplit(tabId: String) {
    sessionManager.moveTabToSecondaryPane(tabId)
    recomputeSplitDiffIfNeeded()
}

fun TextCodeEditorViewModel.cloneTabToSplit(tabId: String) {
    sessionManager.cloneTabToSecondaryPane(tabId)
    recomputeSplitDiffIfNeeded()
}

fun TextCodeEditorViewModel.closeSplitPane() {
    sessionManager.closeSecondaryPane()
    _uiState.value = _uiState.value.copy(splitDiffResult = null)
}

fun TextCodeEditorViewModel.updateSplitOptions(syncV: Boolean, syncH: Boolean, diffHighlight: Boolean) {
    sessionManager.setSplitOptions(syncV, syncH, diffHighlight)
    recomputeSplitDiffIfNeeded()
}

fun TextCodeEditorViewModel.recomputeSplitDiffIfNeeded() {
    val ws = _uiState.value.workspace
    if (!ws.isSplitActive || !ws.splitDiffHighlight) {
        _uiState.value = _uiState.value.copy(splitDiffResult = null); return
    }
    val leftBuf = ws.activeTabId?.let(sessionManager::getLiveBuffer) ?: return
    val rightBuf = ws.secondaryTabId?.let(sessionManager::getLiveBuffer) ?: return
    if (leftBuf.isChunkedLargeFileMode || rightBuf.isChunkedLargeFileMode) return
    viewModelScope.launch {
        val diff = withContext(Dispatchers.Default) {
            MyersLineDiffEngine.diffTexts(leftBuf.exportAllText(), rightBuf.exportAllText())
        }
        _uiState.value = _uiState.value.copy(splitDiffResult = diff)
    }
}

// ---- 3-Mode Search, Replace, Count, Find in Files & 5-Color Style Marking ----

fun TextCodeEditorViewModel.toggleSearchBar() {
    val opening = !_uiState.value.isSearchVisible
    _uiState.value = _uiState.value.copy(isSearchVisible = opening)
}

fun TextCodeEditorViewModel.updateSearchQuery(q: String) { _uiState.value = _uiState.value.copy(searchQuery = q) }
fun TextCodeEditorViewModel.updateReplaceQuery(r: String) { _uiState.value = _uiState.value.copy(replaceQuery = r) }
fun TextCodeEditorViewModel.setSearchMode(mode: NotepadSearchMode) {
    _uiState.value = _uiState.value.copy(searchMode = mode)
    if (_uiState.value.searchQuery.isNotEmpty()) runSearch()
}
fun TextCodeEditorViewModel.toggleCaseSensitive() { _uiState.value = _uiState.value.copy(caseSensitive = !_uiState.value.caseSensitive); if (_uiState.value.searchQuery.isNotEmpty()) runSearch() }
fun TextCodeEditorViewModel.toggleWholeWord() { _uiState.value = _uiState.value.copy(wholeWord = !_uiState.value.wholeWord); if (_uiState.value.searchQuery.isNotEmpty()) runSearch() }
fun TextCodeEditorViewModel.toggleWrapAround() { _uiState.value = _uiState.value.copy(wrapAround = !_uiState.value.wrapAround) }
fun TextCodeEditorViewModel.toggleDotMatchesNewline() { _uiState.value = _uiState.value.copy(dotMatchesNewline = !_uiState.value.dotMatchesNewline) }
fun TextCodeEditorViewModel.toggleInSelectionOnly() { _uiState.value = _uiState.value.copy(inSelectionOnly = !_uiState.value.inSelectionOnly) }
fun TextCodeEditorViewModel.toggleBookmarkOnMark() { _uiState.value = _uiState.value.copy(bookmarkOnMark = !_uiState.value.bookmarkOnMark) }
fun TextCodeEditorViewModel.setSearchResultsPanelOpen(open: Boolean) { _uiState.value = _uiState.value.copy(isSearchResultsPanelOpen = open) }
fun TextCodeEditorViewModel.clearSearchResults() { _uiState.value = _uiState.value.copy(searchHits = emptyList(), activeMatchIndex = -1, isSearchResultsPanelOpen = false) }

internal fun TextCodeEditorViewModel.buildSearchOptions(): NotepadSearchOptions {
    val st = _uiState.value
    val sel = st.primaryCaret.takeIf { it.hasSelection }?.let { it.start until it.end }
    return NotepadSearchOptions(
        query = st.searchQuery,
        replace = st.replaceQuery,
        mode = st.searchMode,
        caseSensitive = st.caseSensitive,
        wholeWord = st.wholeWord,
        wrapAround = st.wrapAround,
        dotMatchesNewline = st.dotMatchesNewline,
        inSelectionOnly = st.inSelectionOnly,
        selectionRange = sel
    )
}

fun TextCodeEditorViewModel.runSearch(allOpenTabs: Boolean = false) {
    val st = _uiState.value
    if (st.searchQuery.isEmpty()) { clearSearchResults(); return }
    val opts = buildSearchOptions()
    searchJob?.cancel()
    searchJob = viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isSearching = true)
        runCatching {
            withContext(Dispatchers.Default) {
                if (allOpenTabs) {
                    val out = ArrayList<NotepadSearchHit>()
                    for (tab in st.workspace.tabs) {
                        val b = sessionManager.getLiveBuffer(tab.tabId) ?: continue
                        out.addAll(NotepadSearchAndFilesEngine.findAllMatches(b, opts, tab.tabId, tab.title, tab.mountId, tab.path, maxHits = 2_000))
                    }
                    out
                } else {
                    val buf = activeBuffer ?: return@withContext emptyList()
                    NotepadSearchAndFilesEngine.findAllMatches(buf, opts, st.workspace.activeTabId.orEmpty(), st.fileName, openedMountId, openedPath)
                }
            }
        }.onSuccess { hits ->
            val firstLine = hits.firstOrNull()?.lineIndex
            _uiState.value = _uiState.value.copy(
                isSearching = false, searchHits = hits,
                activeMatchIndex = if (hits.isNotEmpty()) 0 else -1,
                isSearchResultsPanelOpen = allOpenTabs || hits.isNotEmpty(),
                scrollRequestLine = firstLine ?: _uiState.value.scrollRequestLine,
                scrollRequestVersion = if (firstLine != null) _uiState.value.scrollRequestVersion + 1 else _uiState.value.scrollRequestVersion
            )
        }.onFailure { if (it !is CancellationException) _uiState.value = _uiState.value.copy(isSearching = false, statusMessage = UiText.StringResource(R.string.doc_editor_error_search_failed)) }
    }
}

fun TextCodeEditorViewModel.countMatches() {
    val buf = activeBuffer ?: return
    val count = NotepadSearchAndFilesEngine.countMatches(buf, buildSearchOptions())
    showStatusRes(R.string.notepad_search_count_result, count)
}

fun TextCodeEditorViewModel.jumpToSearchHit(index: Int) {
    val hit = _uiState.value.searchHits.getOrNull(index) ?: return
    _uiState.value = _uiState.value.copy(activeMatchIndex = index)
    val activeId = _uiState.value.workspace.activeTabId
    if (hit.tabId.isNotBlank() && hit.tabId != activeId && hit.tabId.startsWith("file:")) {
        if (!hit.mountId.isNullOrBlank() && !hit.path.isNullOrBlank()) {
            loadTarget(hit.mountId, hit.path, null, hit.fileLabel)
        }
    } else if (hit.tabId.isNotBlank() && hit.tabId != activeId) {
        selectTab(hit.tabId)
    }
    jumpToLine(hit.lineIndex + 1)
    if (hit.tabId == activeId || hit.tabId.isBlank()) {
        updateCaretsAndBraceState(listOf(NotepadCaret(hit.startOffset, hit.endOffset)))
    }
}

fun TextCodeEditorViewModel.nextMatch() {
    val hits = _uiState.value.searchHits
    if (hits.isEmpty()) return
    val cur = _uiState.value.activeMatchIndex
    val next = if (_uiState.value.wrapAround) (cur + 1) % hits.size else (cur + 1).coerceAtMost(hits.lastIndex)
    jumpToSearchHit(next)
}

fun TextCodeEditorViewModel.prevMatch() {
    val hits = _uiState.value.searchHits
    if (hits.isEmpty()) return
    val cur = _uiState.value.activeMatchIndex
    val prev = if (cur <= 0) (if (_uiState.value.wrapAround) hits.lastIndex else 0) else cur - 1
    jumpToSearchHit(prev)
}

fun TextCodeEditorViewModel.replaceActiveMatch() {
    val buf = activeBuffer ?: return
    if (_uiState.value.isReadOnly) return
    val hit = _uiState.value.searchHits.getOrNull(_uiState.value.activeMatchIndex) ?: return
    if (NotepadSearchAndFilesEngine.replaceSingleMatch(buf, hit, buildSearchOptions())) {
        refreshBufferSnapshot(); runSearch()
    }
}

fun TextCodeEditorViewModel.replaceAllMatches() {
    val buf = activeBuffer ?: return
    if (_uiState.value.isReadOnly || _uiState.value.searchQuery.isEmpty()) return
    val count = NotepadSearchAndFilesEngine.replaceAllMatches(buf, buildSearchOptions())
    refreshBufferSnapshot()
    _uiState.value = _uiState.value.copy(statusMessage = UiText.PluralResource(R.plurals.doc_editor_status_replaced, count, count))
    runSearch()
}

fun TextCodeEditorViewModel.markAllStyleSlot(slot: Int) {
    val buf = activeBuffer ?: return
    val (count, lines) = styleMarks.markAll(buf, buildSearchOptions(), slot, _uiState.value.bookmarkOnMark)
    _uiState.value = _uiState.value.copy(
        styleMarks = styleMarks.all(),
        bookmarks = if (_uiState.value.bookmarkOnMark) _uiState.value.bookmarks + lines else _uiState.value.bookmarks
    )
    showStatusRes(R.string.notepad_mark_count_status, count, slot)
}

fun TextCodeEditorViewModel.clearStyleSlot(slot: Int) {
    styleMarks.clearSlot(slot)
    _uiState.value = _uiState.value.copy(styleMarks = styleMarks.all())
}

fun TextCodeEditorViewModel.clearAllStyleMarks() {
    styleMarks.clearAll()
    _uiState.value = _uiState.value.copy(styleMarks = emptyList())
}

fun TextCodeEditorViewModel.extractAllMarkedText(slotFilter: Int? = null): String =
    activeBuffer?.let { styleMarks.extractMarkedText(it, slotFilter) }.orEmpty()

fun TextCodeEditorViewModel.runFindInFiles(folderPath: String, masksRaw: String, includeSubfolders: Boolean) {
    val mountId = openedMountId ?: "local_primary"
    val fs = mountRegistry.getFileSystem(mountId) ?: run {
        showStatusRes(R.string.notepad_fif_no_folder); return
    }
    if (folderPath.isBlank() || _uiState.value.searchQuery.isEmpty()) {
        showStatusRes(R.string.notepad_fif_no_folder); return
    }
    val opts = buildSearchOptions()
    val filter = NotepadSearchAndFilesEngine.parseGlobMasks(masksRaw)
    searchJob?.cancel()
    searchJob = viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = true, isSearchResultsPanelOpen = true, searchHits = emptyList())
        val hits = NotepadSearchAndFilesEngine.searchFolder(fs, folderPath, mountId, opts, includeSubfolders, filter, editConversionRegistry)
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = false, searchHits = hits, activeMatchIndex = if (hits.isNotEmpty()) 0 else -1)
    }
}

fun TextCodeEditorViewModel.previewBatchReplaceInFiles() {
    val hits = _uiState.value.searchHits.filter { !it.path.isNullOrBlank() && !it.mountId.isNullOrBlank() }
    if (hits.isEmpty()) return
    val mountId = hits.first().mountId ?: return
    val fs = mountRegistry.getFileSystem(mountId) ?: return
    val opts = buildSearchOptions()
    viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = true)
        val previews = NotepadSearchAndFilesEngine.buildBatchReplacePreviews(fs, mountId, hits.mapNotNull { it.path }.distinct(), opts)
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = false, findInFilesPendingPreviews = previews)
    }
}

fun TextCodeEditorViewModel.dismissBatchReplacePreview() {
    _uiState.value = _uiState.value.copy(findInFilesPendingPreviews = emptyList())
}

fun TextCodeEditorViewModel.confirmBatchReplaceInFiles() {
    val previews = _uiState.value.findInFilesPendingPreviews
    if (previews.isEmpty()) return
    val fs = mountRegistry.getFileSystem(previews.first().mountId) ?: return
    viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = true, findInFilesPendingPreviews = emptyList())
        val outcome = NotepadSearchAndFilesEngine.applyConfirmedBatchReplace(fs, previews, editConversionRegistry)
        _uiState.value = _uiState.value.copy(isFindInFilesBusy = false)
        showStatusRes(R.string.notepad_fif_replaced_status, outcome.filesUpdated, outcome.totalReplacements)
    }
}

// ---- Gutter Bookmarks ----

fun TextCodeEditorViewModel.toggleBookmark(line: Int) {
    _uiState.value = _uiState.value.copy(bookmarks = NotepadBookmarkOps.toggle(_uiState.value.bookmarks, line))
    if (macroRecorder.isRecording) macroRecorder.record(NotepadMacroStep(NotepadMacroStepType.TOGGLE_BOOKMARK, intArg = line))
}
fun TextCodeEditorViewModel.nextBookmark() {
    val curLine = activeBuffer?.offsetToLineCol(_uiState.value.primaryCaret.head)?.line ?: 0
    NotepadBookmarkOps.next(_uiState.value.bookmarks, curLine, _uiState.value.lineCount)?.let {
        jumpToLine(it + 1)
        activeBuffer?.let { b -> updateCaretsAndBraceState(listOf(NotepadCaret(b.getLineStartOffset(it), b.getLineStartOffset(it)))) }
    }
}
fun TextCodeEditorViewModel.prevBookmark() {
    val curLine = activeBuffer?.offsetToLineCol(_uiState.value.primaryCaret.head)?.line ?: 0
    NotepadBookmarkOps.prev(_uiState.value.bookmarks, curLine, _uiState.value.lineCount)?.let {
        jumpToLine(it + 1)
        activeBuffer?.let { b -> updateCaretsAndBraceState(listOf(NotepadCaret(b.getLineStartOffset(it), b.getLineStartOffset(it)))) }
    }
}
fun TextCodeEditorViewModel.clearAllBookmarks() { _uiState.value = _uiState.value.copy(bookmarks = emptySet()) }
fun TextCodeEditorViewModel.inverseBookmarks() { _uiState.value = _uiState.value.copy(bookmarks = NotepadBookmarkOps.inverse(_uiState.value.bookmarks, _uiState.value.lineCount)) }
fun TextCodeEditorViewModel.copyBookmarkedLines(): String = activeBuffer?.let { NotepadBookmarkOps.copyBookmarkedLines(it, _uiState.value.bookmarks) }.orEmpty()
fun TextCodeEditorViewModel.cutBookmarkedLines(): String {
    val buf = activeBuffer ?: return ""
    val (copied, remaining) = NotepadBookmarkOps.cutBookmarkedLines(buf, _uiState.value.bookmarks)
    _uiState.value = _uiState.value.copy(bookmarks = remaining)
    refreshBufferSnapshot()
    return copied
}
fun TextCodeEditorViewModel.removeBookmarkedLines() {
    activeBuffer?.let { NotepadBookmarkOps.removeBookmarkedLines(it, _uiState.value.bookmarks) }
    _uiState.value = _uiState.value.copy(bookmarks = emptySet()); refreshBufferSnapshot()
}
fun TextCodeEditorViewModel.removeUnmarkedLines() {
    activeBuffer?.let { NotepadBookmarkOps.removeUnmarkedLines(it, _uiState.value.bookmarks) }
    _uiState.value = _uiState.value.copy(bookmarks = emptySet()); refreshBufferSnapshot()
}

// ---- Multi-Caret & Column Block / Column Editor ----

fun TextCodeEditorViewModel.toggleMultiCaretMode() { _uiState.value = _uiState.value.copy(multiCaretMode = !_uiState.value.multiCaretMode) }
fun TextCodeEditorViewModel.toggleColumnBlockMode() {
    val next = !_uiState.value.columnBlockMode
    val buf = activeBuffer
    val initialBlock = if (next && buf != null) {
        val lc = buf.offsetToLineCol(_uiState.value.primaryCaret.head)
        ColumnBlockSelection(lc.line, (lc.line + 2).coerceAtMost((buf.lineCount - 1).coerceAtLeast(0)), lc.col, lc.col)
    } else null
    _uiState.value = _uiState.value.copy(columnBlockMode = next, columnBlock = initialBlock)
}
fun TextCodeEditorViewModel.setColumnBlock(block: ColumnBlockSelection?) { _uiState.value = _uiState.value.copy(columnBlock = block) }
fun TextCodeEditorViewModel.addCaretBelow() { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.addCaretBelow(it, _uiState.value.carets)) } }
fun TextCodeEditorViewModel.addCaretAbove() { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.addCaretAbove(it, _uiState.value.carets)) } }
fun TextCodeEditorViewModel.selectNextOccurrence() { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.selectNextOccurrence(it, _uiState.value.carets, _uiState.value.caseSensitive)) } }
fun TextCodeEditorViewModel.selectAllOccurrences() { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.selectAllOccurrences(it, _uiState.value.carets, _uiState.value.caseSensitive)) } }
fun TextCodeEditorViewModel.splitSelectionIntoLines() { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.splitSelectionIntoLines(it, _uiState.value.carets)) } }
fun TextCodeEditorViewModel.moveCarets(dir: CaretMoveDirection, extend: Boolean = false) { activeBuffer?.let { updateCaretsAndBraceState(NotepadMultiCursorAndColumnEngine.moveCarets(it, _uiState.value.carets, dir, extend)) } }
fun TextCodeEditorViewModel.backspaceAtCarets() {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val next = NotepadMultiCursorAndColumnEngine.backspaceAtCarets(buf, _uiState.value.carets)
    refreshBufferSnapshot(); updateCaretsAndBraceState(next)
}
fun TextCodeEditorViewModel.deleteForwardAtCarets() {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val next = NotepadMultiCursorAndColumnEngine.deleteForwardAtCarets(buf, _uiState.value.carets)
    refreshBufferSnapshot(); updateCaretsAndBraceState(next)
}
fun TextCodeEditorViewModel.applyColumnEditorSpec(spec: ColumnEditorSpec) {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val lc = buf.offsetToLineCol(_uiState.value.primaryCaret.head)
    val block = _uiState.value.columnBlock ?: ColumnBlockSelection(0, (buf.lineCount - 1).coerceAtLeast(0), lc.col, lc.col)
    val rows = NotepadMultiCursorAndColumnEngine.applyColumnEditor(buf, block, spec)
    refreshBufferSnapshot(); showStatusRes(R.string.notepad_column_applied, rows)
}
fun TextCodeEditorViewModel.pasteColumnWise(clip: String) {
    val buf = activeBuffer ?: return; val block = _uiState.value.columnBlock ?: return; if (_uiState.value.isReadOnly) return
    NotepadMultiCursorAndColumnEngine.pasteColumnWise(buf, block, clip); refreshBufferSnapshot()
}
fun TextCodeEditorViewModel.cutColumnBlock(): String {
    val buf = activeBuffer ?: return ""; val block = _uiState.value.columnBlock ?: return ""
    val out = NotepadMultiCursorAndColumnEngine.cutColumnBlock(buf, block); refreshBufferSnapshot(); return out
}

// ---- Line, Blank, Sort, Comment, Case & Dev Tool Transforms ----

fun TextCodeEditorViewModel.applyTextTransform(transform: (String) -> String) {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val primary = _uiState.value.primaryCaret
    if (primary.hasSelection) {
        val original = buf.readRange(primary.start, primary.end)
        val out = transform(original)
        buf.replaceRange(primary.start, primary.end - primary.start, out)
        refreshBufferSnapshot()
        updateCaretsAndBraceState(listOf(NotepadCaret(primary.start, primary.start + out.length)))
    } else {
        buf.replaceEntireText(transform(buf.exportAllText()))
        refreshBufferSnapshot()
    }
}

fun TextCodeEditorViewModel.applySortLines(mode: LineSortMode, ascending: Boolean) =
    applyTextTransform { NotepadTextTransforms.sortLines(it, mode, ascending, _uiState.value.caseSensitive) }
fun TextCodeEditorViewModel.applyCaseTransform(mode: NotepadCaseMode) =
    applyTextTransform { NotepadTextTransforms.convertCase(it, mode) }
fun TextCodeEditorViewModel.toggleLineComment() =
    applyTextTransform { NotepadTextTransforms.toggleLineComment(it, _uiState.value.language) }
fun TextCodeEditorViewModel.toggleBlockComment() =
    applyTextTransform { NotepadTextTransforms.toggleBlockComment(it, _uiState.value.language) }
fun TextCodeEditorViewModel.duplicateActiveLine() {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val primary = _uiState.value.primaryCaret
    if (primary.hasSelection) {
        val sel = buf.readRange(primary.start, primary.end)
        buf.insert(primary.end, sel); refreshBufferSnapshot()
    } else {
        val lc = buf.offsetToLineCol(primary.head)
        val line = buf.getLine(lc.line)
        buf.insert(buf.getLineEndOffset(lc.line), "\n$line"); refreshBufferSnapshot()
    }
}
fun TextCodeEditorViewModel.moveActiveLine(up: Boolean) {
    val buf = activeBuffer ?: return; if (_uiState.value.isReadOnly) return
    val lc = buf.offsetToLineCol(_uiState.value.primaryCaret.head)
    val allLines = (0 until buf.lineCount).map(buf::getLine)
    val (updated, range) = if (up) NotepadTextTransforms.moveLinesUp(allLines, lc.line, lc.line)
    else NotepadTextTransforms.moveLinesDown(allLines, lc.line, lc.line)
    if (updated != allLines) {
        buf.replaceEntireText(updated.joinToString("\n"))
        refreshBufferSnapshot()
        updateCaretsAndBraceState(listOf(NotepadCaret(buf.getLineStartOffset(range.first), buf.getLineStartOffset(range.first))))
    }
}

fun TextCodeEditorViewModel.runDevTool(action: () -> Result<String>) {
    action().onSuccess { result ->
        val buf = activeBuffer
        if (buf != null && !_uiState.value.isReadOnly) {
            applyTextTransform { result }
        }
        _uiState.value = _uiState.value.copy(devToolOutput = result)
    }.onFailure { err ->
        showStatusRes(R.string.notepad_dev_error, err.message.orEmpty())
    }
}
fun TextCodeEditorViewModel.inspectJsonTree() {
    val raw = activeBuffer?.exportAllText().orEmpty()
    NotepadTextTransforms.parseJsonTree(raw)
        .onSuccess { _uiState.value = _uiState.value.copy(jsonTreeRoot = it) }
        .onFailure { showStatusRes(R.string.notepad_dev_error, it.message.orEmpty()) }
}
fun TextCodeEditorViewModel.runJsonPath(expr: String) {
    NotepadTextTransforms.queryJsonPath(activeBuffer?.exportAllText().orEmpty(), expr)
        .onSuccess { _uiState.value = _uiState.value.copy(jsonPathOutput = it) }
        .onFailure { showStatusRes(R.string.notepad_dev_error, it.message.orEmpty()) }
}
fun TextCodeEditorViewModel.checkXmlBalance() {
    val report = NotepadTextTransforms.checkXmlTagBalance(activeBuffer?.exportAllText().orEmpty())
    _uiState.value = _uiState.value.copy(xmlBalanceReport = report)
    if (report.isBalanced) showStatusRes(R.string.notepad_dev_xml_balanced)
}
fun TextCodeEditorViewModel.computeSelectionHash(algorithm: String) {
    val buf = activeBuffer ?: return
    val text = if (_uiState.value.primaryCaret.hasSelection) buf.readRange(_uiState.value.primaryCaret.start, _uiState.value.primaryCaret.end) else buf.exportAllText()
    val hex = NotepadTextTransforms.computeHashHex(text, algorithm)
    _uiState.value = _uiState.value.copy(devToolOutput = "$algorithm: $hex")
    showStatusRes(R.string.notepad_dev_hash_output, algorithm, hex.take(20))
}

// ---- Folding, Brace Jump, Outline, Encoding, EOL & Language ----

fun TextCodeEditorViewModel.setLanguage(lang: NotepadLanguage) {
    val buf = activeBuffer
    val isMd = isMarkdownDoc(_uiState.value.fileName, lang, _uiState.value.isNextcloudNotesMode)
    val outline = buf?.let { NotepadLexerAndFoldingEngine.extractOutline(it, lang) }.orEmpty()
    _uiState.value = _uiState.value.copy(language = lang, isMarkdownKnowledgeMode = isMd, outlineItems = outline)
    _uiState.value.workspace.activeTabId?.let { tid -> sessionManager.updateTab(tid) { it.copy(languageId = lang.id) } }
    if (buf != null) refreshBufferSnapshot()
    if (isMd) refreshMarkdownMetadataAndGraph()
}
fun TextCodeEditorViewModel.refreshOutline() {
    val buf = activeBuffer ?: return
    _uiState.value = _uiState.value.copy(outlineItems = NotepadLexerAndFoldingEngine.extractOutline(buf, _uiState.value.language))
}
fun TextCodeEditorViewModel.jumpToMatchingBrace() {
    val buf = activeBuffer ?: return
    val match = NotepadLexerAndFoldingEngine.findMatchingPair(buf, _uiState.value.primaryCaret.head, _uiState.value.language)
    if (match == null) { showStatusRes(R.string.notepad_brace_no_match); return }
    val cur = _uiState.value.primaryCaret.head
    val targetOffset = if (cur in match.openOffset..(match.openOffset + match.openLength)) match.closeOffset else match.openOffset
    val line = buf.offsetToLineCol(targetOffset).line
    jumpToLine(line + 1)
    updateCaretsAndBraceState(listOf(NotepadCaret(targetOffset, targetOffset)))
}
fun TextCodeEditorViewModel.toggleFoldAtLine(line: Int) {
    val next = LinkedHashSet(_uiState.value.foldedStartLines)
    if (!next.add(line)) next.remove(line)
    val buf = activeBuffer ?: return
    _uiState.value = _uiState.value.copy(
        foldedStartLines = next,
        visibleLineMap = NotepadLexerAndFoldingEngine.computeVisibleLineMap(buf.lineCount, _uiState.value.foldRegions, next)
    )
}
fun TextCodeEditorViewModel.foldAll() {
    val buf = activeBuffer ?: return
    val folded = NotepadLexerAndFoldingEngine.foldAll(_uiState.value.foldRegions)
    _uiState.value = _uiState.value.copy(foldedStartLines = folded, visibleLineMap = NotepadLexerAndFoldingEngine.computeVisibleLineMap(buf.lineCount, _uiState.value.foldRegions, folded))
}
fun TextCodeEditorViewModel.unfoldAll() {
    val buf = activeBuffer ?: return
    _uiState.value = _uiState.value.copy(foldedStartLines = emptySet(), visibleLineMap = IntArray(buf.lineCount) { it })
}
fun TextCodeEditorViewModel.foldLevel(level: Int) {
    val buf = activeBuffer ?: return
    val folded = NotepadLexerAndFoldingEngine.foldLevel(_uiState.value.foldRegions, level)
    _uiState.value = _uiState.value.copy(foldedStartLines = folded, visibleLineMap = NotepadLexerAndFoldingEngine.computeVisibleLineMap(buf.lineCount, _uiState.value.foldRegions, folded))
}

fun TextCodeEditorViewModel.reinterpretEncoding(enc: NotepadEncoding) {
    val buf = activeBuffer ?: return
    if (buf.reinterpretEncoding(enc)) {
        _uiState.value.workspace.activeTabId?.let { tid -> sessionManager.updateTab(tid) { it.copy(encodingId = enc.id) } }
        refreshBufferSnapshot()
        showStatusRes(R.string.notepad_encoding_reinterpreted, enc.displayLabel)
    } else {
        showStatusRes(R.string.doc_editor_error_unsupported_encoding)
    }
}
fun TextCodeEditorViewModel.convertEncoding(enc: NotepadEncoding) {
    val buf = activeBuffer ?: return
    buf.convertEncoding(enc)
    _uiState.value.workspace.activeTabId?.let { tid -> sessionManager.updateTab(tid) { it.copy(encodingId = enc.id) } }
    refreshBufferSnapshot()
    showStatusRes(R.string.notepad_encoding_converted, enc.displayLabel)
}
fun TextCodeEditorViewModel.convertLineEnding(le: NotepadLineEnding) {
    val buf = activeBuffer ?: return
    buf.convertLineEnding(le)
    _uiState.value.workspace.activeTabId?.let { tid -> sessionManager.updateTab(tid) { it.copy(lineEndingName = le.name) } }
    refreshBufferSnapshot()
    showStatusRes(R.string.doc_editor_status_line_endings_set, UiText.StringResource(le.labelRes))
}
fun TextCodeEditorViewModel.setTabWidth(width: Int) {
    _uiState.value = _uiState.value.copy(tabWidth = width)
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setNotepadTabWidth(width) } }
}
fun TextCodeEditorViewModel.setAutoTrimWhitespaceOnSave(enabled: Boolean) {
    _uiState.value = _uiState.value.copy(autoTrimWhitespaceOnSave = enabled)
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setNotepadAutoTrimTrailingWhitespaceOnSave(enabled) } }
}

// ---- Macro Recorder & Saved Macros ----

fun TextCodeEditorViewModel.toggleMacroRecording() {
    if (macroRecorder.isRecording) {
        val steps = macroRecorder.stop()
        _uiState.value = _uiState.value.copy(isRecordingMacro = false, recordedMacroStepCount = steps.size, lastRecordedMacroSteps = steps)
    } else {
        macroRecorder.start()
        _uiState.value = _uiState.value.copy(isRecordingMacro = true, recordedMacroStepCount = 0)
    }
}
fun TextCodeEditorViewModel.runMacro(steps: List<NotepadMacroStep>, repeatCount: Int = 1, untilEof: Boolean = false) {
    val buf = activeBuffer ?: return
    if (steps.isEmpty() || _uiState.value.isReadOnly) return
    val target = object : NotepadMacroTarget {
        override val caretOffset: Int get() = _uiState.value.primaryCaret.head
        override val bufferLength: Int get() = buf.charLength
        override val mutationGeneration: Long get() = buf.mutationGeneration
        override fun runAtomicGroup(block: () -> Unit) = buf.runAtomicUndoGroup(block)
        override fun executeStep(step: NotepadMacroStep): Boolean {
            val beforeCaret = _uiState.value.primaryCaret.head
            val beforeGen = buf.mutationGeneration
            when (step.type) {
                NotepadMacroStepType.INSERT_TEXT -> insertTextAtCursor(step.textArg)
                NotepadMacroStepType.BACKSPACE -> backspaceAtCarets()
                NotepadMacroStepType.DELETE_FORWARD -> deleteForwardAtCarets()
                NotepadMacroStepType.NEWLINE -> insertTextAtCursor("\n")
                NotepadMacroStepType.MOVE_CARET -> CaretMoveDirection.entries.firstOrNull { it.name == step.modeArg }?.let { moveCarets(it) }
                NotepadMacroStepType.TOGGLE_BOOKMARK -> toggleBookmark(buf.offsetToLineCol(beforeCaret).line)
                NotepadMacroStepType.NEXT_BOOKMARK -> nextBookmark()
                NotepadMacroStepType.PREV_BOOKMARK -> prevBookmark()
                NotepadMacroStepType.REMOVE_BOOKMARKED_LINES -> removeBookmarkedLines()
                NotepadMacroStepType.REMOVE_UNMARKED_LINES -> removeUnmarkedLines()
                NotepadMacroStepType.CASE_TRANSFORM -> NotepadCaseMode.entries.firstOrNull { it.name == step.modeArg }?.let(::applyCaseTransform)
                NotepadMacroStepType.REPLACE_ALL -> {
                    val opts = NotepadSearchOptions(step.textArg, step.textArg2, NotepadSearchMode.entries.firstOrNull { it.name == step.modeArg } ?: NotepadSearchMode.NORMAL, step.boolArg)
                    NotepadSearchAndFilesEngine.replaceAllMatches(buf, opts)
                }
                else -> Unit
            }
            return _uiState.value.primaryCaret.head != beforeCaret || buf.mutationGeneration != beforeGen
        }
    }
    val summary = if (untilEof) NotepadMacroPlayer.playUntilEndOfFile(target, steps)
    else NotepadMacroPlayer.playMultiple(target, steps, repeatCount)
    refreshBufferSnapshot()
    if (summary.stoppedByStallGuard) showStatusRes(R.string.notepad_macro_stalled)
    else showStatusRes(R.string.notepad_macro_ran_summary, summary.iterationsRun, summary.stepsExecuted)
}
fun TextCodeEditorViewModel.saveCurrentMacro(name: String) {
    val steps = _uiState.value.lastRecordedMacroSteps
    val cleanName = name.trim()
    if (cleanName.isEmpty() || steps.isEmpty()) return
    val next = _uiState.value.savedMacros + SavedNotepadMacro(id = UUID.randomUUID().toString(), name = cleanName, steps = steps)
    _uiState.value = _uiState.value.copy(savedMacros = next)
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setNotepadSavedMacrosJson(NotepadMacroCodec.encodeList(next)) } }
}
fun TextCodeEditorViewModel.deleteSavedMacro(macroId: String) {
    val next = _uiState.value.savedMacros.filterNot { it.id == macroId }
    _uiState.value = _uiState.value.copy(savedMacros = next)
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setNotepadSavedMacrosJson(NotepadMacroCodec.encodeList(next)) } }
}

// ---- Diff Compare Helper ----

internal fun TextCodeEditorViewModel.applyDiffInternal(leftLabel: String, loadLeftBytes: suspend () -> ByteArray) {
    val rightLabel = _uiState.value.fileName.ifBlank { appContext.getString(R.string.diff_right_label) }
    viewModelScope.launch {
        _uiState.value = _uiState.value.copy(isCompareLoading = true)
        runCatching {
            val leftBytes = withContext(Dispatchers.IO) { loadLeftBytes() }
            val det = NotepadEncodingEngine.detect(leftBytes, leftBytes.size)
            if (det.isLikelyBinary) throw IllegalArgumentException("binary")
            val leftText = NotepadEncodingEngine.reinterpretBytes(leftBytes, det.encoding).textLfNormalized
            val rightText = activeBuffer?.exportAllText().orEmpty()
            compareLeftTextCached = leftText; compareRightTextCached = rightText
            withContext(Dispatchers.Default) { MyersLineDiffEngine.diffTexts(leftText, rightText, _uiState.value.diffIgnoreWhitespace) }
        }.onSuccess { result ->
            val firstHunk = result.hunkRowIndices.firstOrNull()
            _uiState.value = _uiState.value.copy(
                isCompareMode = true, isCompareLoading = false, compareLeftLabel = leftLabel, compareRightLabel = rightLabel,
                diffResult = result, activeHunkIndex = if (firstHunk != null) 0 else -1,
                diffScrollRowIndex = firstHunk, diffScrollVersion = _uiState.value.diffScrollVersion + 1
            )
        }.onFailure { err ->
            val msg = if (err.message == "binary") UiText.StringResource(R.string.diff_error_binary)
            else UiText.StringResource(R.string.diff_error_load_failed, err.message.orEmpty())
            _uiState.value = _uiState.value.copy(isCompareLoading = false, statusMessage = msg)
        }
    }
}

fun TextCodeEditorViewModel.setDiffIgnoreWhitespace(ignore: Boolean) {
    val l = compareLeftTextCached ?: return; val r = compareRightTextCached ?: return
    _uiState.value = _uiState.value.copy(diffIgnoreWhitespace = ignore, isCompareLoading = true)
    viewModelScope.launch {
        val result = withContext(Dispatchers.Default) { MyersLineDiffEngine.diffTexts(l, r, ignore) }
        val h = result.hunkRowIndices.firstOrNull()
        _uiState.value = _uiState.value.copy(isCompareLoading = false, diffResult = result, activeHunkIndex = if (h != null) 0 else -1, diffScrollRowIndex = h, diffScrollVersion = _uiState.value.diffScrollVersion + 1)
    }
}
fun TextCodeEditorViewModel.setDiffChangesOnly(v: Boolean) { _uiState.value = _uiState.value.copy(diffChangesOnly = v) }
fun TextCodeEditorViewModel.setDiffStackedLayout(v: Boolean) { _uiState.value = _uiState.value.copy(diffStackedLayout = v) }
fun TextCodeEditorViewModel.jumpDiffHunk(delta: Int) {
    val hunks = _uiState.value.diffResult?.hunkRowIndices.orEmpty()
    if (hunks.isEmpty()) return
    val cur = if (_uiState.value.activeHunkIndex in hunks.indices) _uiState.value.activeHunkIndex else 0
    val next = (cur + delta + hunks.size) % hunks.size
    _uiState.value = _uiState.value.copy(activeHunkIndex = next, diffScrollRowIndex = hunks[next], diffScrollVersion = _uiState.value.diffScrollVersion + 1)
}
fun TextCodeEditorViewModel.exitCompareMode() {
    compareLeftTextCached = null; compareRightTextCached = null
    _uiState.value = _uiState.value.copy(isCompareMode = false, isCompareLoading = false, diffResult = null, activeHunkIndex = -1, diffScrollRowIndex = null)
}
