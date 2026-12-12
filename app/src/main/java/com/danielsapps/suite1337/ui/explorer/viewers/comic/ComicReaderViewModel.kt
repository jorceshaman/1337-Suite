package com.danielsapps.suite1337.ui.explorer.viewers.comic

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleLookaheadScheduler
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicSpeechBubble
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRollingOcrScheduler
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ComicReaderUiState(
    val isLoading: Boolean = false,
    val displayName: String = "",
    val documentKey: String = "",
    val pageCount: Int = 0,
    val currentPageIndex: Int = 0,
    val primaryPageBitmap: Bitmap? = null,
    val secondaryPageBitmap: Bitmap? = null,
    val webtoonBitmaps: Map<Int, Bitmap> = emptyMap(),
    val readingMode: ComicReadingMode = ComicReadingMode.LEFT_TO_RIGHT,
    val trimWhitespace: Boolean = false,
    val metadata: ComicInfoMetadata = ComicInfoMetadata(),
    val needsPassword: Boolean = false,
    val errorText: UiText? = null,
    val statusMessage: UiText? = null,
    val bubbleFollowAlongEnabled: Boolean = false,
    val bubbleOcrScript: OcrScript = OcrScript.ENGLISH,
    val isBubbleOcrRunning: Boolean = false,
    val currentPageBubbles: List<ComicSpeechBubble> = emptyList(),
    val bubbleAdapterRevision: Int = 0
)

class ComicReaderViewModel(
    appContext: Context,
    archiveManager: ArchiveManager,
    private val playbackProgressStore: PlaybackProgressStore,
    private val settingsPreferences: AppSettingsPreferences,
    mountRegistry: MountRegistry? = null,
    private val localAiImageEngine: LocalAiImageEngine? = null,
    private val ocrCacheStore: PdfOcrPageCacheStore? = null
) : ViewModel() {

    private val appCtx = appContext.applicationContext
    private val session = ComicArchiveSession(appCtx, archiveManager, mountRegistry)

    private val _bubbleAdapter = MutableStateFlow<ComicBubbleReadAlongAdapter?>(null)
    val bubbleAdapter: StateFlow<ComicBubbleReadAlongAdapter?> = _bubbleAdapter.asStateFlow()

    private val _companionDescriptor = MutableStateFlow<CompanionDescriptor?>(null)
    val companionDescriptor: StateFlow<CompanionDescriptor?> = _companionDescriptor.asStateFlow()

    private var bubbleOcrJob: Job? = null
    private var bubbleScheduler: ComicBubbleLookaheadScheduler? = null
    private var onBubbleAdapterUpdated: (() -> Unit)? = null

    private val _uiState = MutableStateFlow(
        ComicReaderUiState(
            readingMode = ComicReadingMode.fromStored(settingsPreferences.settingsState.value.comicReadingMode),
            trimWhitespace = settingsPreferences.settingsState.value.comicTrimWhitespace
        )
    )
    val uiState: StateFlow<ComicReaderUiState> = _uiState.asStateFlow()

    private var activeMountId: String? = null
    private var activePath: String? = null
    private var activeUri: Uri? = null
    private var activeName: String? = null
    private var pageJob: Job? = null

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
            val curIdx = _uiState.value.currentPageIndex
            val retain = if (_uiState.value.secondaryPageBitmap != null) {
                setOf(curIdx, curIdx + 1)
            } else {
                setOf(curIdx)
            }
            session.onTrimMemory(level, retainPageIndices = retain)
            _uiState.update { state ->
                val keepWebtoon = state.webtoonBitmaps.filterKeys { it == curIdx }
                if (keepWebtoon.size == state.webtoonBitmaps.size) state else state.copy(webtoonBitmaps = keepWebtoon)
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }

    init {
        appCtx.registerComponentCallbacks(trimCallbacks)
    }

    fun openComic(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null,
        passwordChars: CharArray? = null
    ) {
        activeMountId = mountId
        activePath = path
        activeUri = uri
        activeName = name
        val docKey = when {
            !mountId.isNullOrBlank() && !path.isNullOrBlank() -> "comic:$mountId:$path"
            uri != null -> "comic:$uri"
            else -> "comic:unknown"
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorText = null,
                    needsPassword = false,
                    documentKey = docKey,
                    primaryPageBitmap = null,
                    secondaryPageBitmap = null,
                    webtoonBitmaps = emptyMap()
                )
            }
            try {
                session.open(mountId, path, uri, name, passwordChars)
                val saved = runCatching { playbackProgressStore.getDocumentPageProgress(docKey) }.getOrNull()
                val resumeIdx = (saved?.first ?: 0).coerceIn(0, (session.pageCount - 1).coerceAtLeast(0))

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        displayName = session.displayName,
                        pageCount = session.pageCount,
                        currentPageIndex = resumeIdx,
                        metadata = session.metadata,
                        statusMessage = if (resumeIdx > 0) {
                            UiText.StringResource(R.string.comic_reader_resumed_page, resumeIdx + 1)
                        } else null
                    )
                }
                if (session.pageCount > 0) {
                    loadAroundPage(resumeIdx)
                }
            } catch (_: ArchivePasswordRequiredException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        needsPassword = true,
                        displayName = name ?: "Comic.cbz"
                    )
                }
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(t))
                }
            } finally {
                passwordChars?.fill('\u0000')
            }
        }
    }

    fun submitPassword(password: String) {
        val chars = password.toCharArray()
        openComic(activeMountId, activePath, activeUri, activeName, chars)
    }

    fun goToPage(index: Int) {
        if (session.pageCount == 0) return
        val clamped = index.coerceIn(0, session.pageCount - 1)
        loadAroundPage(clamped)
    }

    fun stepPage(forward: Boolean) {
        val state = _uiState.value
        val step = if (state.readingMode == ComicReadingMode.DOUBLE_PAGE_SPREAD && state.secondaryPageBitmap != null) 2 else 1
        val target = if (forward) state.currentPageIndex + step else state.currentPageIndex - step
        goToPage(target)
    }

    fun setReadingMode(mode: ComicReadingMode) {
        _uiState.update { it.copy(readingMode = mode) }
        _bubbleAdapter.value?.setMangaRtl(mode == ComicReadingMode.MANGA_RTL)
        refreshCurrentPageBubbles()
        viewModelScope.launch { settingsPreferences.setComicReadingMode(mode.name) }
        loadAroundPage(_uiState.value.currentPageIndex)
    }

    fun setBubbleFollowAlongCallback(callback: (() -> Unit)?) {
        onBubbleAdapterUpdated = callback
    }

    fun setBubbleFollowAlongEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                bubbleFollowAlongEnabled = enabled,
                currentPageBubbles = if (enabled) it.currentPageBubbles else emptyList(),
                isBubbleOcrRunning = if (enabled) it.isBubbleOcrRunning else false
            )
        }
        if (!enabled) {
            bubbleOcrJob?.cancel()
            _bubbleAdapter.value = null
            _companionDescriptor.value = null
            bubbleScheduler = null
            return
        }
        if (session.pageCount > 0) {
            ensureBubbleAdapterAndSchedule(_uiState.value.currentPageIndex)
        }
    }

    fun setBubbleOcrScript(script: OcrScript) {
        if (_uiState.value.bubbleOcrScript == script) return
        _uiState.update { it.copy(bubbleOcrScript = script) }
        if (_uiState.value.bubbleFollowAlongEnabled && session.pageCount > 0) {
            _bubbleAdapter.value = null
            bubbleScheduler = null
            ensureBubbleAdapterAndSchedule(_uiState.value.currentPageIndex)
        }
    }

    private fun ensureBubbleAdapterAndSchedule(pageIndex: Int) {
        if (!_uiState.value.bubbleFollowAlongEnabled || session.pageCount <= 0) return
        val cache = ocrCacheStore ?: return
        val docHash = session.docContentHash.ifBlank { _uiState.value.documentKey }
        val ext = session.displayName.substringAfterLast('.', "cbz").lowercase()
        val existing = _bubbleAdapter.value
        val adapter = if (existing != null && existing.docContentHash == docHash) {
            existing.apply { setMangaRtl(_uiState.value.readingMode == ComicReadingMode.MANGA_RTL) }
        } else {
            ComicBubbleReadAlongAdapter(
                companionId = _uiState.value.documentKey,
                displayTitle = session.displayName.substringBeforeLast('.').ifBlank { session.displayName },
                docContentHash = docHash,
                pageCount = session.pageCount,
                formatExtension = ext,
                isMangaRtl = _uiState.value.readingMode == ComicReadingMode.MANGA_RTL
            ).also { created ->
                _bubbleAdapter.value = created
                _companionDescriptor.value = CompanionDescriptor(
                    companionId = _uiState.value.documentKey,
                    bookKey = _uiState.value.documentKey,
                    displayName = session.displayName,
                    formatExtension = ext,
                    uriOrPath = activeUri?.toString() ?: activePath.orEmpty(),
                    mountId = activeMountId.orEmpty(),
                    path = activePath.orEmpty()
                )
            }
        }
        val scheduler = bubbleScheduler ?: ComicBubbleLookaheadScheduler(
            cacheStore = cache,
            pageBitmapProvider = { pIdx -> session.getPageBitmap(pIdx, trimWhitespace = false, maxEdgePx = 1600) },
            ocrRunner = { bmp, script ->
                PdfRollingOcrScheduler.runLocalPpOcrForPage(
                    localAiImageEngine = localAiImageEngine,
                    docContentHash = docHash,
                    pageIndex = pageIndex,
                    bitmap = bmp,
                    script = script
                )
            },
            onBubblesUpdated = {
                refreshCurrentPageBubbles()
                onBubbleAdapterUpdated?.invoke()
            }
        ).also { bubbleScheduler = it }

        bubbleOcrJob?.cancel()
        bubbleOcrJob = viewModelScope.launch {
            _uiState.update { it.copy(isBubbleOcrRunning = true) }
            try {
                scheduler.ensureLookaheadIndexed(
                    adapter = adapter,
                    currentPageIndex = pageIndex,
                    script = _uiState.value.bubbleOcrScript
                )
                refreshCurrentPageBubbles()
            } finally {
                _uiState.update { it.copy(isBubbleOcrRunning = false) }
            }
        }
    }

    private fun refreshCurrentPageBubbles() {
        val adapter = _bubbleAdapter.value ?: return
        val cur = _uiState.value.currentPageIndex
        _uiState.update {
            it.copy(
                currentPageBubbles = adapter.bubblesForPage(cur),
                bubbleAdapterRevision = adapter.revisionFlow.value
            )
        }
    }

    fun setTrimWhitespace(enabled: Boolean) {
        _uiState.update { it.copy(trimWhitespace = enabled, webtoonBitmaps = emptyMap()) }
        viewModelScope.launch { settingsPreferences.setComicTrimWhitespace(enabled) }
        loadAroundPage(_uiState.value.currentPageIndex)
    }

    fun ensureWebtoonPageLoaded(pageIndex: Int) {
        val trim = _uiState.value.trimWhitespace
        if (_uiState.value.webtoonBitmaps[pageIndex]?.isRecycled == false) return
        viewModelScope.launch {
            val bmp = runCatching { session.getPageBitmap(pageIndex, trimWhitespace = trim) }.getOrNull() ?: return@launch
            _uiState.update { state ->
                val updated = LinkedHashMap<Int, Bitmap>(state.webtoonBitmaps)
                updated[pageIndex] = bmp
                val keepMin = (pageIndex - 2).coerceAtLeast(0)
                val keepMax = (pageIndex + 3).coerceAtMost((state.pageCount - 1).coerceAtLeast(0))
                val keep = updated.filterKeys { it in keepMin..keepMax }
                state.copy(webtoonBitmaps = keep)
            }
            session.updateLookaheadWindow(pageIndex, trimWhitespace = trim)
        }
    }

    private fun loadAroundPage(pageIndex: Int) {
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            val state = _uiState.value
            val trim = state.trimWhitespace
            val primary = runCatching { session.getPageBitmap(pageIndex, trimWhitespace = trim) }.getOrNull()
            var secondary: Bitmap? = null
            if (state.readingMode == ComicReadingMode.DOUBLE_PAGE_SPREAD &&
                primary != null && primary.height >= primary.width &&
                pageIndex + 1 < session.pageCount
            ) {
                val cand = runCatching { session.getPageBitmap(pageIndex + 1, trimWhitespace = trim) }.getOrNull()
                if (cand != null && cand.height >= cand.width) {
                    secondary = cand
                }
            }
            _uiState.update {
                it.copy(
                    currentPageIndex = pageIndex,
                    primaryPageBitmap = primary,
                    secondaryPageBitmap = secondary
                )
            }
            val docKey = _uiState.value.documentKey
            if (docKey.isNotBlank()) {
                playbackProgressStore.saveDocumentPageProgress(
                    documentKey = docKey,
                    title = session.displayName,
                    pageIndex = pageIndex,
                    pageCount = session.pageCount
                )
            }
            // Prefetch bounded 3-page lookahead window in background
            session.updateLookaheadWindow(pageIndex, trimWhitespace = trim)
            if (_uiState.value.bubbleFollowAlongEnabled) {
                refreshCurrentPageBubbles()
                ensureBubbleAdapterAndSchedule(pageIndex)
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        runCatching { appCtx.unregisterComponentCallbacks(trimCallbacks) }
        pageJob?.cancel()
        bubbleOcrJob?.cancel()
        session.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            archiveManager: ArchiveManager,
            playbackProgressStore: PlaybackProgressStore,
            settingsPreferences: AppSettingsPreferences,
            mountRegistry: MountRegistry? = null,
            localAiImageEngine: LocalAiImageEngine? = null,
            ocrCacheStore: PdfOcrPageCacheStore? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ComicReaderViewModel(
                    appContext = context.applicationContext,
                    archiveManager = archiveManager,
                    playbackProgressStore = playbackProgressStore,
                    settingsPreferences = settingsPreferences,
                    mountRegistry = mountRegistry,
                    localAiImageEngine = localAiImageEngine,
                    ocrCacheStore = ocrCacheStore
                ) as T
            }
        }
    }
}
