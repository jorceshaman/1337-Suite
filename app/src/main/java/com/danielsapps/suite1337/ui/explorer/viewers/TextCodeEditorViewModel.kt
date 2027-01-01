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
import com.danielsapps.suite1337.core.explorer.texteditor.BatchReplaceFilePreview
import com.danielsapps.suite1337.core.explorer.texteditor.ColumnBlockSelection
import com.danielsapps.suite1337.core.explorer.texteditor.ExternalDiskChange
import com.danielsapps.suite1337.core.explorer.texteditor.FoldRegion
import com.danielsapps.suite1337.core.explorer.texteditor.JsonTreeNode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadCaret
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadEncoding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLanguage
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLexerAndFoldingEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLineEnding
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroCodec
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroRecorder
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroStep
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadOutlineItem
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchHit
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSessionManager
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadStyleMarkStore
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadTabRecord
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadWorkspaceState
import com.danielsapps.suite1337.core.explorer.texteditor.PairMatchResult
import com.danielsapps.suite1337.core.explorer.texteditor.PieceTableTextBuffer
import com.danielsapps.suite1337.core.explorer.texteditor.SavedNotepadMacro
import com.danielsapps.suite1337.core.explorer.texteditor.StyleMark
import com.danielsapps.suite1337.core.explorer.texteditor.XmlBalanceReport
import com.danielsapps.suite1337.core.explorer.tools.MyersDiffResult
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudEtagConflictException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudLockedException
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNote
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNotesRepository
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils
import com.danielsapps.suite1337.core.remote.nextcloud.NoteSaveOutcome
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.system.appmanager.LiveLogcatStreamEngine
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.ui.explorer.viewers.text.applyDiffInternal
import com.danielsapps.suite1337.ui.explorer.viewers.text.computeFoldAndVisibilityState
import com.danielsapps.suite1337.ui.explorer.viewers.text.updateCaretsAndBraceState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TextCodeEditorUiState(
    val workspace: NotepadWorkspaceState = NotepadWorkspaceState(),
    val hasDocument: Boolean = false,
    val fileName: String = "",
    val displayPath: String = "",
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isReadOnly: Boolean = false,
    val isLargeFileReadOnly: Boolean = false,
    val isChunkedLargeFileMode: Boolean = false,
    val isLikelyBinary: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val encoding: NotepadEncoding = NotepadEncoding.UTF_8,
    val lineEnding: NotepadLineEnding = NotepadLineEnding.LF,
    val language: NotepadLanguage = NotepadLanguage.PLAIN,
    val tabWidth: Int = 4,
    val autoTrimWhitespaceOnSave: Boolean = false,
    val lineCount: Int = 1,
    val visibleLineMap: IntArray = IntArray(0),
    val foldRegions: List<FoldRegion> = emptyList(),
    val foldedStartLines: Set<Int> = emptySet(),
    val wordWrap: Boolean = true,
    val showLineNumbers: Boolean = true,
    val showAllCharacters: Boolean = false,
    val showMinimap: Boolean = false,
    val isDirty: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val carets: List<NotepadCaret> = listOf(NotepadCaret(0, 0)),
    val multiCaretMode: Boolean = false,
    val columnBlockMode: Boolean = false,
    val columnBlock: ColumnBlockSelection? = null,
    val activePairMatch: PairMatchResult? = null,
    val bookmarks: Set<Int> = emptySet(),
    val styleMarks: List<StyleMark> = emptyList(),
    val bookmarkOnMark: Boolean = false,
    val csvHeaders: List<String> = emptyList(),
    val editingLineIndex: Int? = null,
    val editingLineText: String = "",
    val isSearchVisible: Boolean = false,
    val searchQuery: String = "",
    val replaceQuery: String = "",
    val searchMode: NotepadSearchMode = NotepadSearchMode.NORMAL,
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
    val wrapAround: Boolean = true,
    val dotMatchesNewline: Boolean = false,
    val inSelectionOnly: Boolean = false,
    val isSearching: Boolean = false,
    val searchHits: List<NotepadSearchHit> = emptyList(),
    val activeMatchIndex: Int = -1,
    val isSearchResultsPanelOpen: Boolean = false,
    val findInFilesPendingPreviews: List<BatchReplaceFilePreview> = emptyList(),
    val isFindInFilesBusy: Boolean = false,
    val isRecordingMacro: Boolean = false,
    val recordedMacroStepCount: Int = 0,
    val lastRecordedMacroSteps: List<NotepadMacroStep> = emptyList(),
    val savedMacros: List<SavedNotepadMacro> = emptyList(),
    val outlineItems: List<NotepadOutlineItem> = emptyList(),
    val jsonTreeRoot: JsonTreeNode? = null,
    val jsonPathOutput: List<String> = emptyList(),
    val xmlBalanceReport: XmlBalanceReport? = null,
    val devToolOutput: String? = null,
    val externalChangeTabId: String? = null,
    val externalChangeKind: ExternalDiskChange = ExternalDiskChange.UNCHANGED,
    val splitDiffResult: MyersDiffResult? = null,
    val scrollRequestLine: Int? = null,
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
    val isBacklinksSheetOpen: Boolean = false,
    val isLogcatMode: Boolean = false,
    val logcatPackageFilter: String = ""
) {
    val charsetName: String get() = encoding.displayLabel
    val primaryCaret: NotepadCaret get() = carets.lastOrNull() ?: NotepadCaret(0, 0)
    val selectionLength: Int get() = carets.sumOf { it.end - it.start }
}

class TextCodeEditorViewModel(
    internal val appContext: Context,
    internal val mountRegistry: MountRegistry,
    internal val nextcloudNotesRepository: NextcloudNotesRepository? = null,
    internal val remoteStorageCoordinator: RemoteStorageCoordinator? = null,
    val liveLogcatEngine: LiveLogcatStreamEngine = LiveLogcatStreamEngine(),
    internal val sessionManager: NotepadSessionManager = NotepadSessionManager(File(appContext.filesDir, "notepad_sessions")),
    internal val settingsPreferences: AppSettingsPreferences? = null,
    internal val editConversionRegistry: UnifiedEditConversionRegistry? = null,
    private val privacyLockManager: PrivacyLockManager? = null
) : ViewModel() {

    internal val _uiState = MutableStateFlow(TextCodeEditorUiState())
    val uiState: StateFlow<TextCodeEditorUiState> = _uiState.asStateFlow()

    internal val styleMarks = NotepadStyleMarkStore()
    internal val macroRecorder = NotepadMacroRecorder()

    internal var activeBuffer: PieceTableTextBuffer? = null
    private var isMountReadOnly: Boolean = false
    internal var openedMountId: String? = null
    internal var openedPath: String? = null
    internal var openedUri: Uri? = null
    internal var openedEtag: String? = null
    internal var openedRemoteFileId: String? = null
    internal var compareLeftTextCached: String? = null
    internal var compareRightTextCached: String? = null
    private var activeLockToken: String? = null
    private var lockedMountId: String? = null
    private var lockedPath: String? = null
    internal var openJob: Job? = null
    internal var searchJob: Job? = null
    private var hotExitJob: Job? = null
    internal var wikiIndexJob: Job? = null
    internal var wikiGraphIndex: MarkdownWikiGraphIndex = MarkdownWikiGraphIndex.EMPTY
    private var observingNotes = false
    private var workspaceRestored = false

    init {
        viewModelScope.launch {
            sessionManager.workspace.collectLatest { ws ->
                _uiState.value = _uiState.value.copy(workspace = ws)
            }
        }
        settingsPreferences?.let { prefs ->
            viewModelScope.launch {
                prefs.settingsFlow.collectLatest { s ->
                    val macros = NotepadMacroCodec.decodeList(s.notepadSavedMacrosJson)
                    _uiState.value = _uiState.value.copy(
                        savedMacros = macros,
                        autoTrimWhitespaceOnSave = s.notepadAutoTrimTrailingWhitespaceOnSave,
                        tabWidth = s.notepadTabWidth
                    )
                }
            }
        }
        privacyLockManager?.let { lockMgr ->
            viewModelScope.launch {
                lockMgr.isUnlocked.collectLatest { unlocked ->
                    if (!unlocked) {
                        val activePrivate = _uiState.value.workspace.activeTab?.let {
                            it.isPrivateOrVault || it.isCryptomatorVault
                        } == true
                        sessionManager.evictPrivateTabsFromRam()
                        if (activePrivate) {
                            activeBuffer = null
                            openedMountId = null
                            openedPath = null
                            openedUri = null
                            _uiState.value = _uiState.value.copy(
                                hasDocument = false,
                                fileName = "",
                                displayPath = "",
                                isDirty = false,
                                editingLineIndex = null,
                                editingLineText = ""
                            )
                        }
                    }
                }
            }
        }
        restoreWorkspaceIfNeeded()
    }

    private fun restoreWorkspaceIfNeeded() {
        if (workspaceRestored) return
        workspaceRestored = true
        val unlocked = privacyLockManager?.isUnlocked?.value ?: false
        val ws = sessionManager.loadPersistedWorkspace(isPrivacyUnlocked = unlocked)
        val active = ws.activeTab ?: return
        viewModelScope.launch { activateTab(active) }
    }

    internal fun ensureNotesObserved() {
        val repo = nextcloudNotesRepository ?: return
        if (observingNotes) return
        observingNotes = true
        viewModelScope.launch { repo.notesFlow.collectLatest { _uiState.value = _uiState.value.copy(notesList = it) } }
        viewModelScope.launch { repo.pendingSaveCountFlow.collectLatest { _uiState.value = _uiState.value.copy(pendingOfflineNotesCount = it) } }
    }

    internal suspend fun releaseActiveRemoteLock() {
        val token = activeLockToken ?: return
        val mId = lockedMountId
        val p = lockedPath
        activeLockToken = null; lockedMountId = null; lockedPath = null
        if (!mId.isNullOrBlank() && !p.isNullOrBlank()) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { mountRegistry.getFileSystem(mId)?.releaseWriteLock(p, token) }
            }
        }
    }

    fun loadTarget(mountId: String?, path: String?, uri: Uri?, fileNameHint: String? = null) {
        if (mountId == NextcloudUrlUtils.NOTES_MOUNT_ID) {
            enterNextcloudNotesMode(path?.toLongOrNull()); return
        }
        if (mountId == LiveLogcatStreamEngine.LOGCAT_MOUNT_ID) {
            enterLogcatMode(path.orEmpty()); return
        }
        if (mountId.isNullOrBlank() && path.isNullOrBlank() && uri == null) return
        val resolvedName = fileNameHint?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.let(::resolveDisplayNameFromUri)
            ?: appContext.getString(R.string.doc_editor_default_filename)
        val isPrivate = NotepadSessionManager.classifyPrivatePath(mountId, path, uri?.toString(), emptySet())
        val (record, _) = sessionManager.openOrFocusFile(mountId, path, uri?.toString(), resolvedName, isPrivate)
        viewModelScope.launch { activateTab(record) }
    }

    fun createScratchpadTab() {
        val record = sessionManager.createScratchpad()
        val buf = PieceTableTextBuffer.fromText("")
        sessionManager.putLiveBuffer(record.tabId, buf)
        viewModelScope.launch { activateTab(record) }
    }

    fun selectTab(tabId: String) {
        val record = sessionManager.workspace.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        sessionManager.selectTab(tabId)
        viewModelScope.launch { activateTab(record) }
    }

    fun closeTab(tabId: String) {
        val wasActive = _uiState.value.workspace.activeTabId == tabId
        if (!sessionManager.closeTab(tabId)) return
        if (wasActive) {
            val next = sessionManager.workspace.value.activeTab
            if (next != null) viewModelScope.launch { activateTab(next) }
            else {
                activeBuffer = null; openedMountId = null; openedPath = null; openedUri = null
                _uiState.value = _uiState.value.copy(hasDocument = false, fileName = "", displayPath = "", isDirty = false, editingLineIndex = null, editingLineText = "")
            }
        }
    }

    internal suspend fun activateTab(record: NotepadTabRecord) {
        openJob?.cancel()
        releaseActiveRemoteLock()
        flushPendingLineEdit()
        styleMarks.clearAll()
        val lang = NotepadLanguage.fromId(record.languageId).let {
            if (it == NotepadLanguage.PLAIN && !record.isScratchpad) NotepadLanguage.fromFileName(record.title) else it
        }
        val cached = sessionManager.getLiveBuffer(record.tabId)
        if (cached != null) {
            activeBuffer = cached
            openedMountId = record.mountId; openedPath = record.path
            openedUri = record.uriString?.let(Uri::parse)
            bindBufferToUi(record, cached, lang, readOnly = cached.isLargeFileReadOnly, lockHeld = false)
            checkExternalChangeForTab(record)
            return
        }
        _uiState.value = _uiState.value.copy(
            hasDocument = true, isLogcatMode = false, isNextcloudNotesMode = false,
            fileName = record.title, displayPath = record.path ?: record.uriString.orEmpty(),
            isLoading = true, language = lang, errorMessage = null, editingLineIndex = null, editingLineText = ""
        )
        runCatching {
            val stagingDir = File(appContext.cacheDir, "explorer_staging")
            if (record.isScratchpad) {
                val draft = sessionManager.loadHotExitDraft(record).orEmpty()
                val buf = PieceTableTextBuffer.fromText(draft, NotepadEncoding.fromId(record.encodingId), NotepadLineEnding.fromStored(record.lineEndingName))
                Triple(buf, false, false)
            } else if (!record.mountId.isNullOrBlank() && !record.path.isNullOrBlank()) {
                val fs = mountRegistry.getFileSystem(record.mountId) ?: throw IllegalStateException("Storage mount unavailable.")
                val node = fs.stat(record.path)
                openedMountId = record.mountId; openedPath = record.path; openedUri = null
                openedEtag = node?.etag
                openedRemoteFileId = node?.remoteFileId?.takeIf { fs.providerType == ExplorerProviderType.NEXTCLOUD && it.isNotBlank() }
                val readOnly = fs.providerType == ExplorerProviderType.ARCHIVE || node?.isWritable == false
                val isDav = fs.providerType == ExplorerProviderType.WEBDAV || fs.providerType == ExplorerProviderType.NEXTCLOUD
                var acquiredLock: String? = null
                if (isDav && !readOnly) {
                    acquiredLock = try { fs.acquireWriteLock(record.path) } catch (l: NextcloudLockedException) { throw l } catch (_: Throwable) { null }
                    if (!acquiredLock.isNullOrBlank()) { activeLockToken = acquiredLock; lockedMountId = record.mountId; lockedPath = record.path }
                }
                val draft = if (record.isDirty) sessionManager.loadHotExitDraft(record) else null
                val buf = if (draft != null) {
                    PieceTableTextBuffer.fromText(draft, NotepadEncoding.fromId(record.encodingId), NotepadLineEnding.fromStored(record.lineEndingName))
                } else {
                    PieceTableTextBuffer.openFromFileSystem(fs, record.path, stagingDir)
                }
                sessionManager.updateTab(record.tabId) {
                    it.copy(diskLastModifiedMs = node?.lastModifiedMs ?: it.diskLastModifiedMs, diskSizeBytes = node?.sizeBytes ?: it.diskSizeBytes)
                }
                Triple(buf, readOnly, !acquiredLock.isNullOrBlank())
            } else if (!record.uriString.isNullOrBlank()) {
                val uri = Uri.parse(record.uriString)
                openedMountId = null; openedPath = null; openedUri = uri; openedEtag = null; openedRemoteFileId = null
                val draft = if (record.isDirty) sessionManager.loadHotExitDraft(record) else null
                val buf = if (draft != null) PieceTableTextBuffer.fromText(draft) else PieceTableTextBuffer.openFromUri(appContext, uri, stagingDir)
                Triple(buf, false, false)
            } else {
                Triple(PieceTableTextBuffer.fromText(""), false, false)
            }
        }.onSuccess { (buf, ro, lockHeld) ->
            sessionManager.putLiveBuffer(record.tabId, buf)
            activeBuffer = buf
            bindBufferToUi(record, buf, lang, ro, lockHeld)
            if (isMarkdownDoc(record.title, lang, false)) refreshMarkdownMetadataAndGraph()
        }.onFailure { err ->
            if (err !is CancellationException) {
                _uiState.value = _uiState.value.copy(isLoading = false, errorMessage = mapEditorError(err, R.string.doc_editor_error_open_failed))
            }
        }
    }

    internal fun bindBufferToUi(
        record: NotepadTabRecord,
        buf: PieceTableTextBuffer,
        lang: NotepadLanguage,
        readOnly: Boolean,
        lockHeld: Boolean
    ) {
        val (regions, visMap) = computeFoldAndVisibilityState(buf, lang, emptySet())
        val csvHeaders = if (lang.isDelimitedTable && buf.lineCount > 0) {
            NotepadLexerAndFoldingEngine.parseDelimitedColumns(buf.getLine(0), lang.delimiterChar)
        } else emptyList()
        val isMd = isMarkdownDoc(record.title, lang, _uiState.value.isNextcloudNotesMode)
        isMountReadOnly = readOnly
        _uiState.value = _uiState.value.copy(
            hasDocument = true, isLoading = false, fileName = record.title,
            displayPath = record.path ?: record.uriString.orEmpty(),
            isReadOnly = readOnly || buf.isLargeFileReadOnly,
            isLargeFileReadOnly = buf.isLargeFileReadOnly,
            isChunkedLargeFileMode = buf.isChunkedLargeFileMode,
            isLikelyBinary = buf.isLikelyBinary,
            fileSizeBytes = buf.fileLengthBytes,
            encoding = buf.encoding,
            lineEnding = buf.lineEnding,
            language = lang,
            lineCount = buf.lineCount,
            foldRegions = regions,
            foldedStartLines = emptySet(),
            visibleLineMap = visMap,
            csvHeaders = csvHeaders,
            isDirty = buf.isDirty || record.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            carets = listOf(NotepadCaret(record.caretOffset.coerceIn(0, buf.charLength), record.caretOffset.coerceIn(0, buf.charLength))),
            bookmarks = emptySet(),
            styleMarks = styleMarks.all(),
            bufferVersion = _uiState.value.bufferVersion + 1,
            errorMessage = null,
            activeWebDavLockHeld = lockHeld,
            canCompareNextcloudVersions = openedRemoteFileId != null && remoteStorageCoordinator != null,
            isMarkdownKnowledgeMode = isMd,
            outlineItems = NotepadLexerAndFoldingEngine.extractOutline(buf, lang)
        )
        updateCaretsAndBraceState(_uiState.value.carets)
    }

    private fun checkExternalChangeForTab(record: NotepadTabRecord) {
        val mId = record.mountId ?: return
        val path = record.path ?: return
        if (record.isScratchpad) return
        viewModelScope.launch(Dispatchers.IO) {
            val fs = mountRegistry.getFileSystem(mId) ?: return@launch
            val node = runCatching { fs.stat(path) }.getOrNull()
            val change = sessionManager.checkExternalFileChange(
                tab = record, existsOnDisk = node != null,
                currentLastModifiedMs = node?.lastModifiedMs ?: 0L,
                currentSizeBytes = node?.sizeBytes ?: 0L
            )
            if (change != ExternalDiskChange.UNCHANGED) {
                _uiState.value = _uiState.value.copy(externalChangeTabId = record.tabId, externalChangeKind = change)
            }
        }
    }

    fun resolveExternalChangeReload() {
        val tabId = _uiState.value.externalChangeTabId ?: return
        val tab = sessionManager.workspace.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        sessionManager.removeLiveBuffer(tabId, close = true)
        sessionManager.updateTab(tabId) { it.copy(isDirty = false, draftFileName = null) }
        _uiState.value = _uiState.value.copy(externalChangeTabId = null, externalChangeKind = ExternalDiskChange.UNCHANGED)
        viewModelScope.launch { activateTab(tab.copy(isDirty = false, draftFileName = null)) }
    }

    fun resolveExternalChangeKeepEdits() {
        _uiState.value = _uiState.value.copy(externalChangeTabId = null, externalChangeKind = ExternalDiskChange.UNCHANGED)
    }

    fun resolveExternalChangeCompare() {
        val tabId = _uiState.value.externalChangeTabId ?: return
        val tab = sessionManager.workspace.value.tabs.firstOrNull { it.tabId == tabId } ?: return
        _uiState.value = _uiState.value.copy(externalChangeTabId = null, externalChangeKind = ExternalDiskChange.UNCHANGED)
        if (!tab.mountId.isNullOrBlank() && !tab.path.isNullOrBlank()) {
            compareWithExplorerPath(tab.mountId, tab.path)
        }
    }

    fun scheduleHotExitSave() {
        val tabId = _uiState.value.workspace.activeTabId ?: return
        val buf = activeBuffer ?: return
        if (buf.isChunkedLargeFileMode) return
        hotExitJob?.cancel()
        hotExitJob = viewModelScope.launch {
            delay(450L)
            sessionManager.saveHotExitDraft(tabId, buf.exportAllText(), buf.isDirty)
        }
    }

    fun readLineText(lineIndex: Int): String = activeBuffer?.getLine(lineIndex).orEmpty()
    fun getLineStartOffset(lineIndex: Int): Int = activeBuffer?.getLineStartOffset(lineIndex) ?: 0
    fun getSecondaryLineText(lineIndex: Int): String {
        val secId = _uiState.value.workspace.secondaryTabId ?: return ""
        return sessionManager.getLiveBuffer(secId)?.getLine(lineIndex).orEmpty()
    }
    fun getSecondaryLineCount(): Int {
        val secId = _uiState.value.workspace.secondaryTabId ?: return 0
        return sessionManager.getLiveBuffer(secId)?.lineCount ?: 0
    }

    internal fun refreshBufferSnapshot(bumpVersion: Boolean = true) {
        val buf = activeBuffer ?: return
        val st = _uiState.value
        val (regions, visMap) = computeFoldAndVisibilityState(buf, st.language, st.foldedStartLines)
        val csvHeaders = if (st.language.isDelimitedTable && buf.lineCount > 0) {
            NotepadLexerAndFoldingEngine.parseDelimitedColumns(buf.getLine(0), st.language.delimiterChar)
        } else emptyList()
        _uiState.value = st.copy(
            lineCount = buf.lineCount,
            foldRegions = regions,
            visibleLineMap = visMap,
            csvHeaders = csvHeaders,
            isDirty = buf.isDirty,
            canUndo = buf.canUndo,
            canRedo = buf.canRedo,
            encoding = buf.encoding,
            lineEnding = buf.lineEnding,
            styleMarks = styleMarks.all(),
            isLargeFileReadOnly = buf.isLargeFileReadOnly,
            isReadOnly = isMountReadOnly || buf.isLargeFileReadOnly,
            bufferVersion = if (bumpVersion) st.bufferVersion + 1 else st.bufferVersion
        )
        if (st.isMarkdownKnowledgeMode) refreshMarkdownLocalMetadata()
        scheduleHotExitSave()
    }

    fun enableChunkedLargeFileEditing() {
        val buf = activeBuffer ?: return
        buf.enableChunkedEditing()
        _uiState.value = _uiState.value.copy(isLargeFileReadOnly = false, isReadOnly = isMountReadOnly)
    }

    fun startEditingLine(lineIndex: Int) {
        if (_uiState.value.isReadOnly) {
            _uiState.value = _uiState.value.copy(statusMessage = UiText.StringResource(R.string.doc_editor_status_read_only_export))
            return
        }
        flushPendingLineEdit()
        val buf = activeBuffer ?: return
        val clamped = lineIndex.coerceIn(0, (buf.lineCount - 1).coerceAtLeast(0))
        val text = buf.getLine(clamped)
        val offset = buf.getLineStartOffset(clamped)
        _uiState.value = _uiState.value.copy(editingLineIndex = clamped, editingLineText = text)
        updateCaretsAndBraceState(listOf(NotepadCaret(offset, offset)))
    }

    fun updateEditingLineText(newText: String) {
        val idx = _uiState.value.editingLineIndex ?: return
        val buf = activeBuffer ?: return
        val range = buf.getLineRange(idx)
        buf.replaceRange(range.first, (range.last + 1) - range.first, newText)
        if (macroRecorder.isRecording) {
            macroRecorder.record(NotepadMacroStep(com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroStepType.INSERT_TEXT, textArg = newText))
        }
        _uiState.value = _uiState.value.copy(editingLineText = newText)
        refreshBufferSnapshot()
    }

    fun flushPendingLineEdit() {
        val idx = _uiState.value.editingLineIndex ?: return
        _uiState.value = _uiState.value.copy(editingLineIndex = null, editingLineText = "")
        if (activeBuffer != null && idx >= 0) refreshBufferSnapshot(bumpVersion = false)
    }

    fun insertTextAtCursor(text: String) {
        val buf = activeBuffer ?: return
        if (text.isEmpty() || _uiState.value.isReadOnly) return
        val carets = _uiState.value.carets
        val shifted = com.danielsapps.suite1337.core.explorer.texteditor.NotepadMultiCursorAndColumnEngine.insertAtCarets(buf, carets, text)
        if (macroRecorder.isRecording) {
            macroRecorder.record(NotepadMacroStep(com.danielsapps.suite1337.core.explorer.texteditor.NotepadMacroStepType.INSERT_TEXT, textArg = text))
        }
        refreshBufferSnapshot()
        updateCaretsAndBraceState(shifted)
    }

    fun readDocumentExcerptForAi(maxChars: Int = 18_000): String {
        val buf = activeBuffer ?: return ""
        return buf.readRange(0, minOf(buf.charLength, maxChars))
    }

    fun undo() {
        if (activeBuffer?.undo() == true) {
            _uiState.value = _uiState.value.copy(editingLineIndex = null, editingLineText = "")
            refreshBufferSnapshot()
        }
    }

    fun redo() {
        if (activeBuffer?.redo() == true) {
            _uiState.value = _uiState.value.copy(editingLineIndex = null, editingLineText = "")
            refreshBufferSnapshot()
        }
    }

    fun saveFile() {
        if (_uiState.value.isNextcloudNotesMode) { saveNextcloudNoteInternalExt(forceOverwrite = false); return }
        val buf = activeBuffer ?: return
        if (_uiState.value.isReadOnly) {
            _uiState.value = _uiState.value.copy(statusMessage = UiText.StringResource(R.string.doc_editor_status_read_only_export)); return
        }
        flushPendingLineEdit()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true)
            val mId = openedMountId; val p = openedPath; val u = openedUri
            val trimWs = _uiState.value.autoTrimWhitespaceOnSave
            runCatching {
                when {
                    mId != null && p != null -> {
                        val fs = mountRegistry.getFileSystem(mId) ?: throw IllegalStateException("Mount unavailable.")
                        buf.saveAtomically(fs, p, trimTrailingWhitespace = trimWs, lockToken = activeLockToken, ifMatchEtag = openedEtag)
                        releaseActiveRemoteLock()
                        val updatedNode = runCatching { fs.stat(p) }.getOrNull()
                        _uiState.value.workspace.activeTabId?.let { tid ->
                            sessionManager.updateTab(tid) {
                                it.copy(isDirty = false, draftFileName = null, diskLastModifiedMs = updatedNode?.lastModifiedMs ?: it.diskLastModifiedMs, diskSizeBytes = updatedNode?.sizeBytes ?: buf.fileLengthBytes)
                            }
                        }
                    }
                    u != null -> {
                        buf.saveAtomicallyToUri(appContext, u, trimTrailingWhitespace = trimWs)
                        _uiState.value.workspace.activeTabId?.let { tid ->
                            sessionManager.updateTab(tid) { it.copy(isDirty = false, draftFileName = null) }
                        }
                    }
                    else -> throw IllegalStateException("No save destination for scratchpad. Use Save Copy.")
                }
            }.onSuccess {
                _uiState.value = _uiState.value.copy(
                    isSaving = false, isDirty = false, fileSizeBytes = buf.fileLengthBytes, activeWebDavLockHeld = false,
                    statusMessage = UiText.StringResource(R.string.doc_editor_status_saved, buf.encoding.displayLabel)
                )
            }.onFailure { err ->
                _uiState.value = _uiState.value.copy(isSaving = false, statusMessage = mapEditorError(err, R.string.doc_editor_error_save_failed))
            }
        }
    }

    fun saveCopyToUri(destUri: Uri) {
        val buf = activeBuffer ?: return
        flushPendingLineEdit()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true)
            runCatching { buf.saveAtomicallyToUri(appContext, destUri, trimTrailingWhitespace = _uiState.value.autoTrimWhitespaceOnSave) }
                .onSuccess { _uiState.value = _uiState.value.copy(isSaving = false, statusMessage = UiText.StringResource(R.string.doc_editor_status_saved_copy)) }
                .onFailure { err -> _uiState.value = _uiState.value.copy(isSaving = false, statusMessage = mapEditorError(err, R.string.doc_editor_error_save_copy_failed)) }
        }
    }

    fun jumpToLine(oneBasedLine: Int) {
        val target = (oneBasedLine - 1).coerceIn(0, (_uiState.value.lineCount - 1).coerceAtLeast(0))
        _uiState.value = _uiState.value.copy(scrollRequestLine = target, scrollRequestVersion = _uiState.value.scrollRequestVersion + 1)
    }

    fun toggleWordWrap() { _uiState.value = _uiState.value.copy(wordWrap = !_uiState.value.wordWrap) }
    fun toggleLineNumbers() { _uiState.value = _uiState.value.copy(showLineNumbers = !_uiState.value.showLineNumbers) }
    fun toggleShowAllCharacters() { _uiState.value = _uiState.value.copy(showAllCharacters = !_uiState.value.showAllCharacters) }
    fun toggleMinimap() { _uiState.value = _uiState.value.copy(showMinimap = !_uiState.value.showMinimap) }
    fun clearStatusMessage() { _uiState.value = _uiState.value.copy(statusMessage = null) }
    fun showStatusMessage(message: String) { _uiState.value = _uiState.value.copy(statusMessage = UiText.DynamicString(message)) }
    fun showStatusRes(resId: Int, vararg args: Any) { _uiState.value = _uiState.value.copy(statusMessage = UiText.StringResource(resId, *args)) }

    // ---- Preserved Nextcloud Notes, Markdown Wiki, Compare & Logcat ----

    fun enterNextcloudNotesMode(initialNoteId: Long? = null) = enterNextcloudNotesModeExt(initialNoteId)

    fun compareWithUri(uri: Uri) = applyDiffInternal(resolveDisplayNameFromUri(uri)) {
        appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException("Read failed")
    }
    fun compareWithExplorerPath(mountId: String, path: String) = applyDiffInternal(path.substringAfterLast('/')) {
        val fs = mountRegistry.getFileSystem(mountId) ?: throw java.io.IOException("Mount unavailable")
        fs.openInputStream(path).use { it.readBytes() }
    }
    fun openNextcloudVersionsForCompare() {
        val fid = openedRemoteFileId ?: return; val c = remoteStorageCoordinator?.nextcloudClient ?: return
        _uiState.value = _uiState.value.copy(isVersionsSheetOpen = true, isVersionsLoading = true)
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.listFileVersions(fid) }.getOrDefault(emptyList()) }
            _uiState.value = _uiState.value.copy(isVersionsLoading = false, nextcloudVersions = list)
        }
    }
    fun dismissNextcloudVersionsSheet() { _uiState.value = _uiState.value.copy(isVersionsSheetOpen = false) }
    fun compareWithNextcloudVersion(v: NextcloudFileVersion) {
        val c = remoteStorageCoordinator?.nextcloudClient ?: return
        _uiState.value = _uiState.value.copy(isVersionsSheetOpen = false)
        applyDiffInternal("v${v.versionId}") { c.openVersionInputStream(v).use { it.readBytes() } }
    }
    fun enterLogcatMode(initialPackageFilter: String = "") {
        openJob?.cancel()
        _uiState.value = TextCodeEditorUiState(hasDocument = true, fileName = appContext.getString(R.string.logcat_viewer_title), isReadOnly = true, isLogcatMode = true, logcatPackageFilter = initialPackageFilter.trim())
    }

    internal fun mapEditorError(err: Throwable, fallbackResId: Int): UiText {
        val mapped = UserFriendlyErrorMapper.map(err)
        return if (mapped == UiText.StringResource(R.string.error_unexpected_fallback)) UiText.StringResource(fallbackResId) else mapped
    }
    internal fun resolveDisplayNameFromUri(uri: Uri): String {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) return File(uri.path!!).name
        val def = appContext.getString(R.string.doc_editor_default_filename)
        runCatching { appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0) ?: def } }
        return uri.lastPathSegment?.substringAfterLast('/') ?: def
    }

    override fun onCleared() {
        val token = activeLockToken; val mId = lockedMountId; val p = lockedPath
        activeLockToken = null; lockedMountId = null; lockedPath = null
        if (!token.isNullOrBlank() && !mId.isNullOrBlank() && !p.isNullOrBlank()) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch { runCatching { mountRegistry.getFileSystem(mId)?.releaseWriteLock(p, token) } }
        }
        super.onCleared()
        openJob?.cancel(); searchJob?.cancel(); hotExitJob?.cancel(); wikiIndexJob?.cancel()
        liveLogcatEngine.stop()
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            nextcloudNotesRepository: NextcloudNotesRepository? = null,
            remoteStorageCoordinator: RemoteStorageCoordinator? = null,
            liveLogcatEngine: LiveLogcatStreamEngine? = null,
            sessionManager: NotepadSessionManager? = null,
            settingsPreferences: AppSettingsPreferences? = null,
            editConversionRegistry: UnifiedEditConversionRegistry? = null,
            privacyLockManager: PrivacyLockManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = TextCodeEditorViewModel(
                appContext = context.applicationContext,
                mountRegistry = mountRegistry,
                nextcloudNotesRepository = nextcloudNotesRepository,
                remoteStorageCoordinator = remoteStorageCoordinator,
                liveLogcatEngine = liveLogcatEngine ?: LiveLogcatStreamEngine(),
                sessionManager = sessionManager ?: NotepadSessionManager(File(context.applicationContext.filesDir, "notepad_sessions")),
                settingsPreferences = settingsPreferences,
                editConversionRegistry = editConversionRegistry,
                privacyLockManager = privacyLockManager
            ) as T
        }
    }
}
