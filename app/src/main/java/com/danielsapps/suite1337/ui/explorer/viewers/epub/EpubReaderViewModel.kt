package com.danielsapps.suite1337.ui.explorer.viewers.epub

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats
import com.danielsapps.suite1337.core.audiobook.readalong.ReflowableBookReadAlongAdapter
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichFootnoteDef
import com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class EpubTheme {
    PAPER,
    SEPIA,
    DARK,
    AMOLED;

    companion object {
        fun fromStored(raw: String?): EpubTheme =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PAPER
    }
}

enum class EpubFontFamily {
    SERIF,
    SANS,
    MONO;

    companion object {
        fun fromStored(raw: String?): EpubFontFamily =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SERIF
    }
}

data class EpubReaderUiState(
    val isLoading: Boolean = false,
    val displayName: String = "",
    val documentKey: String = "",
    val bookTitle: String = "",
    val author: String = "",
    val formatLabel: String = "EPUB",
    val spineCount: Int = 0,
    val currentSpineIndex: Int = 0,
    val initialScrollBlockIndex: Int = 0,
    val scrollJumpToken: Int = 0,
    val chapterTitle: String = "",
    val blocks: List<EpubContentBlock> = emptyList(),
    val richBlocks: List<RichDocumentBlock> = emptyList(),
    val chapterFootnotes: Map<String, RichFootnoteDef> = emptyMap(),
    val inlineImages: Map<String, Bitmap> = emptyMap(),
    val toc: List<EpubTocEntry> = emptyList(),
    val bookmarks: List<AudiobookBookmarkEntity> = emptyList(),
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchHits: List<EpubSearchHit> = emptyList(),
    val theme: EpubTheme = EpubTheme.PAPER,
    val fontFamily: EpubFontFamily = EpubFontFamily.SERIF,
    val fontSizeSp: Int = 17,
    val lineHeightMultiplier: Float = 1.5f,
    val marginDp: Int = 20,
    val errorText: UiText? = null,
    val statusMessage: UiText? = null
)

class EpubReaderViewModel(
    private val appContext: Context,
    private val archiveManager: ArchiveManager,
    private val playbackProgressStore: PlaybackProgressStore,
    private val settingsPreferences: AppSettingsPreferences,
    private val mountRegistry: MountRegistry? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        settingsPreferences.settingsState.value.let { s ->
            EpubReaderUiState(
                theme = EpubTheme.fromStored(s.epubTheme),
                fontFamily = EpubFontFamily.fromStored(s.epubFontFamily),
                fontSizeSp = s.epubFontSizeSp,
                lineHeightMultiplier = s.epubLineHeightMultiplier,
                marginDp = s.epubMarginDp
            )
        }
    )
    val uiState: StateFlow<EpubReaderUiState> = _uiState.asStateFlow()

    private val _readAlongAdapter = MutableStateFlow<ReadAlongDocumentAdapter?>(null)
    val readAlongAdapter: StateFlow<ReadAlongDocumentAdapter?> = _readAlongAdapter.asStateFlow()

    private val _companionDescriptor = MutableStateFlow<CompanionDescriptor?>(null)
    val companionDescriptor: StateFlow<CompanionDescriptor?> = _companionDescriptor.asStateFlow()

    private var activeSource: EpubReaderBookLoader.ArchiveBackedEpubSource? = null
    private var bookPackage: EpubBookPackage? = null
    private var directRichBook: RichDocumentBook? = null
    private var activeMountId: String? = null
    private var activePath: String? = null
    private var activeUri: Uri? = null
    private var activeName: String? = null
    private var openJob: Job? = null
    private var chapterLoadJob: Job? = null
    private var bookmarksJob: Job? = null
    private var searchJob: Job? = null
    private var lastSavedBlockOffset = -1
    private val imageCacheLock = Any()
    private val chapterImageCache = LinkedHashMap<String, Bitmap>()

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
            val retained = _uiState.value.inlineImages.values.toHashSet()
            val toRecycle = ArrayList<Bitmap>()
            synchronized(imageCacheLock) {
                val iterator = chapterImageCache.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value !in retained) {
                        toRecycle.add(entry.value)
                        iterator.remove()
                    }
                }
            }
            toRecycle.forEach { if (!it.isRecycled) it.recycle() }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }

    init {
        appContext.registerComponentCallbacks(trimCallbacks)
    }

    fun openEpub(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null
    ) {
        activeMountId = mountId
        activePath = path
        activeUri = uri
        activeName = name
        val docKey = when {
            !mountId.isNullOrBlank() && !path.isNullOrBlank() -> "epub:$mountId:$path"
            uri != null -> "epub:$uri"
            else -> "epub:unknown"
        }

        openJob?.cancel()
        chapterLoadJob?.cancel()
        searchJob?.cancel()
        bookmarksJob?.cancel()
        openJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorText = null,
                    documentKey = docKey,
                    blocks = emptyList(),
                    richBlocks = emptyList(),
                    chapterFootnotes = emptyMap(),
                    inlineImages = emptyMap(),
                    searchHits = emptyList()
                )
            }
            var pendingStagedDir: File? = null
            var sourceAssigned = false
            try {
                closeCurrentSource()
                val resolvedName = name?.takeIf { it.isNotBlank() }
                    ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?: uri?.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    ?: "Book.epub"
                val lowerName = resolvedName.lowercase(Locale.US)

                if (EpubReaderBookLoader.isDirectRichFormat(lowerName)) {
                    val parsedBook = withContext(Dispatchers.IO) {
                        currentCoroutineContext().ensureActive()
                        EpubReaderBookLoader.openDirectRichBook(
                            appContext, mountRegistry, mountId, path, uri, resolvedName, lowerName
                        )
                    }
                    currentCoroutineContext().ensureActive()
                    directRichBook = parsedBook
                    val toc = parsedBook.chapters.mapIndexed { idx, ch ->
                        EpubTocEntry(
                            title = ch.title.ifBlank { "Chapter ${idx + 1}" },
                            resolvedPath = ch.id,
                            anchorId = null,
                            spineIndex = idx,
                            depth = 0
                        )
                    }
                    val savedPos = runCatching { playbackProgressStore.getEpubProgress(docKey) }.getOrNull()
                    val resumeIdx = (savedPos?.first ?: 0).coerceIn(0, (parsedBook.chapters.size - 1).coerceAtLeast(0))
                    val resumeBlock = (savedPos?.second ?: 0).coerceAtLeast(0)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            displayName = resolvedName,
                            bookTitle = parsedBook.title.ifBlank { resolvedName.substringBeforeLast('.') },
                            author = parsedBook.author,
                            formatLabel = parsedBook.formatLabel,
                            spineCount = parsedBook.chapters.size,
                            toc = toc,
                            statusMessage = if (resumeIdx > 0) {
                                UiText.StringResource(
                                    R.string.epub_reader_resumed_chapter,
                                    toc.getOrNull(resumeIdx)?.title ?: resolvedName
                                )
                            } else null
                        )
                    }
                    observeBookmarks(docKey)
                    val ext = ReadAlongFormats.extractExtension(lowerName)
                    val companionUri = when {
                        !mountId.isNullOrBlank() && !path.isNullOrBlank() -> path
                        uri != null -> uri.toString()
                        else -> docKey
                    }
                    val adapter = withContext(Dispatchers.IO) {
                        EpubReaderBookLoader.buildReadAlongAdapterForDirectFile(
                            appContext = appContext,
                            mountRegistry = mountRegistry,
                            mountId = mountId,
                            path = path,
                            uri = uri,
                            resolvedName = resolvedName,
                            lowerName = lowerName,
                            parsedBook = parsedBook,
                            companionId = companionUri
                        )
                    }
                    _companionDescriptor.value = CompanionDescriptor(
                        companionId = companionUri,
                        bookKey = docKey,
                        displayName = resolvedName,
                        formatExtension = ext,
                        uriOrPath = companionUri,
                        mountId = mountId.orEmpty(),
                        path = path.orEmpty(),
                        isPreTimed = ReadAlongFormats.isPreTimedExtension(ext)
                    )
                    _readAlongAdapter.value = adapter
                    if (parsedBook.chapters.isNotEmpty()) {
                        loadSpineChapter(resumeIdx, targetBlockIndex = resumeBlock)
                    }
                    return@launch
                }

                val (effectiveMount, effectivePath, stagedDir) = withContext(Dispatchers.IO) {
                    EpubReaderBookLoader.resolveEpubArchiveTarget(
                        appContext = appContext,
                        mountRegistry = mountRegistry,
                        mountId = mountId,
                        path = path,
                        uri = uri,
                        onStagedDirCreated = { pendingStagedDir = it }
                    )
                }
                val archiveAliasName = if (effectivePath.endsWith(".zip", true)) {
                    effectivePath.substringAfterLast('/')
                } else {
                    "book_container.zip"
                }
                val source = EpubReaderBookLoader.ArchiveBackedEpubSource(
                    archiveManager = archiveManager,
                    mountId = effectiveMount,
                    archivePath = effectivePath,
                    archiveAliasName = archiveAliasName,
                    stagedDir = stagedDir
                )
                val parsedPkg = withContext(Dispatchers.IO) {
                    currentCoroutineContext().ensureActive()
                    EpubParserEngine.parsePackage(source)
                }
                currentCoroutineContext().ensureActive()
                activeSource = source
                bookPackage = parsedPkg
                sourceAssigned = true

                val savedPos = runCatching { playbackProgressStore.getEpubProgress(docKey) }.getOrNull()
                val resumeSpine = (savedPos?.first ?: 0).coerceIn(0, (parsedPkg.spine.size - 1).coerceAtLeast(0))
                val resumeBlock = (savedPos?.second ?: 0).coerceAtLeast(0)

                val title = parsedPkg.metadata.title.ifBlank { resolvedName.substringBeforeLast('.') }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        displayName = resolvedName,
                        bookTitle = title,
                        author = parsedPkg.metadata.author,
                        spineCount = parsedPkg.spine.size,
                        toc = parsedPkg.toc,
                        statusMessage = if (resumeSpine > 0) {
                            UiText.StringResource(
                                R.string.epub_reader_resumed_chapter,
                                resolveChapterTitle(parsedPkg, resumeSpine)
                            )
                        } else null
                    )
                }
                observeBookmarks(docKey)
                val companionUri = when {
                    !mountId.isNullOrBlank() && !path.isNullOrBlank() -> path
                    uri != null -> uri.toString()
                    else -> docKey
                }
                val epubAdapter = withContext(Dispatchers.IO) {
                    val embeddedSmil = EpubReaderBookLoader.extractEmbeddedSmilAdapter(
                        pkg = parsedPkg,
                        source = source,
                        companionId = companionUri,
                        title = title
                    )
                    if (embeddedSmil != null) {
                        embeddedSmil
                    } else {
                        val allChapters = parsedPkg.spine.mapIndexedNotNull { idx, sp ->
                            currentCoroutineContext().ensureActive()
                            val raw = source.readBytes(sp.resolvedPath)?.toString(StandardCharsets.UTF_8) ?: return@mapIndexedNotNull null
                            RichHtmlAstParser.parseHtmlToChapter(
                                html = raw,
                                chapterId = sp.resolvedPath,
                                defaultTitle = resolveChapterTitle(parsedPkg, idx)
                            )
                        }
                        ReflowableBookReadAlongAdapter(
                            companionId = companionUri,
                            book = RichDocumentBook(
                                title = title,
                                author = parsedPkg.metadata.author,
                                chapters = allChapters,
                                formatLabel = "EPUB"
                            ),
                            formatExtension = "epub"
                        )
                    }
                }
                _companionDescriptor.value = CompanionDescriptor(
                    companionId = companionUri,
                    bookKey = docKey,
                    displayName = resolvedName,
                    formatExtension = "epub",
                    uriOrPath = companionUri,
                    mountId = mountId.orEmpty(),
                    path = path.orEmpty(),
                    isPreTimed = epubAdapter.isPreTimed,
                    matchReason = if (epubAdapter.isPreTimed) {
                        CompanionDescriptor.MatchReason.EMBEDDED_SMIL
                    } else {
                        CompanionDescriptor.MatchReason.STEM_SIMILARITY
                    }
                )
                _readAlongAdapter.value = epubAdapter
                if (parsedPkg.spine.isNotEmpty()) {
                    loadSpineChapter(resumeSpine, targetBlockIndex = resumeBlock)
                }
            } catch (ce: CancellationException) {
                if (!sourceAssigned) runCatching { pendingStagedDir?.deleteRecursively() }
                throw ce
            } catch (t: Throwable) {
                if (!sourceAssigned) runCatching { pendingStagedDir?.deleteRecursively() }
                _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun extractCurrentChapterParagraphs(): List<String> {
        val state = _uiState.value
        if (state.richBlocks.isNotEmpty()) {
            return state.richBlocks.map { block ->
                when (block) {
                    is RichDocumentBlock.Heading -> block.runs.joinToString("") { it.text }.trim()
                    is RichDocumentBlock.Paragraph -> block.runs.joinToString("") { it.text }.trim()
                    is RichDocumentBlock.BlockQuote -> block.blocks
                        .filterIsInstance<RichDocumentBlock.Paragraph>()
                        .joinToString(" ") { p -> p.runs.joinToString("") { it.text }.trim() }
                    is RichDocumentBlock.ListBlock -> block.items.joinToString(". ") { it.plainText.trim() }
                    else -> ""
                }
            }
        }
        return state.blocks.map { it.plainText.trim() }
    }

    suspend fun prepareSourceUriForM4b(): Uri? = withContext(Dispatchers.IO) {
        val fileName = _uiState.value.displayName.ifBlank { activeName ?: "book.epub" }
        EpubReaderBookLoader.stageSourceUriForM4b(
            appContext = appContext,
            mountRegistry = mountRegistry,
            mountId = activeMountId,
            path = activePath,
            uri = activeUri,
            fileName = fileName
        )
    }

    fun loadSpineChapter(spineIndex: Int, targetBlockIndex: Int = 0) {
        val richBook = directRichBook
        if (richBook != null) {
            if (spineIndex !in richBook.chapters.indices) return
            chapterLoadJob?.cancel()
            chapterLoadJob = viewModelScope.launch {
                val chapter = richBook.chapters[spineIndex]
                val decodedImgs = LinkedHashMap<String, Bitmap>()
                withContext(Dispatchers.IO) {
                    chapter.blocks.filterIsInstance<RichDocumentBlock.ImageBlock>()
                        .take(24)
                        .forEach { blk ->
                            val raw = blk.inlineBytes ?: richBook.embeddedImages[blk.imageRef] ?: return@forEach
                            EpubReaderBookLoader.decodeBoundedBitmap(raw, maxEdgePx = 1280)?.let { bmp ->
                                decodedImgs[blk.imageRef] = bmp
                            }
                        }
                }
                val safeBlock = targetBlockIndex.coerceIn(0, (chapter.blocks.size - 1).coerceAtLeast(0))
                lastSavedBlockOffset = safeBlock
                _uiState.update {
                    it.copy(
                        currentSpineIndex = spineIndex,
                        chapterTitle = chapter.title.ifBlank {
                            appContext.getString(R.string.epub_reader_unknown_chapter, spineIndex + 1)
                        },
                        richBlocks = chapter.blocks,
                        chapterFootnotes = chapter.footnotes,
                        inlineImages = decodedImgs,
                        initialScrollBlockIndex = safeBlock,
                        scrollJumpToken = it.scrollJumpToken + 1
                    )
                }
                swapImageCache(decodedImgs)
                persistReadingPosition(spineIndex, safeBlock)
            }
            return
        }

        val pkg = bookPackage ?: return
        val src = activeSource ?: return
        if (spineIndex !in pkg.spine.indices) return
        chapterLoadJob?.cancel()
        chapterLoadJob = viewModelScope.launch {
            val spineItem = pkg.spine[spineIndex]
            val chapterDir = spineItem.resolvedPath.substringBeforeLast('/', "")
            val (parsedBlocks, parsedRich) = withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val raw = src.readBytes(spineItem.resolvedPath)?.toString(StandardCharsets.UTF_8).orEmpty()
                val flat = EpubXhtmlSanitizer.parseChapterBlocks(raw, chapterDir)
                val rich = RichHtmlAstParser.parseHtmlToChapter(
                    html = raw,
                    chapterId = spineItem.resolvedPath,
                    defaultTitle = resolveChapterTitle(pkg, spineIndex),
                    imageResolver = null
                ).let { ch ->
                    ch.copy(
                        blocks = ch.blocks.map { blk ->
                            if (blk is RichDocumentBlock.ImageBlock) {
                                val resolved = runCatching {
                                    EpubParserEngine.normalizeArchivePath(chapterDir, blk.imageRef)
                                }.getOrDefault(blk.imageRef)
                                blk.copy(imageRef = resolved)
                            } else blk
                        }
                    )
                }
                flat to rich
            }

            val decodedImgs = LinkedHashMap<String, Bitmap>()
            try {
                withContext(Dispatchers.IO) {
                    val imgPaths = (parsedBlocks.filterIsInstance<EpubContentBlock.ImageBlock>().map { it.resolvedArchivePath } +
                        parsedRich.blocks.filterIsInstance<RichDocumentBlock.ImageBlock>().map { it.imageRef })
                        .distinct()
                        .take(24)
                    imgPaths.forEach { imgPath ->
                        currentCoroutineContext().ensureActive()
                        val bytes = runCatching { src.readBytes(imgPath) }.getOrNull() ?: return@forEach
                        EpubReaderBookLoader.decodeBoundedBitmap(bytes, maxEdgePx = 1280)?.let { bmp ->
                            decodedImgs[imgPath] = bmp
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
            } catch (ce: CancellationException) {
                decodedImgs.values.forEach { if (!it.isRecycled) it.recycle() }
                throw ce
            }

            val chapterTitle = resolveChapterTitle(pkg, spineIndex)
            val safeBlock = targetBlockIndex.coerceIn(0, (parsedRich.blocks.size - 1).coerceAtLeast(0))
            lastSavedBlockOffset = safeBlock
            _uiState.update {
                it.copy(
                    currentSpineIndex = spineIndex,
                    chapterTitle = chapterTitle,
                    blocks = parsedBlocks,
                    richBlocks = parsedRich.blocks,
                    chapterFootnotes = parsedRich.footnotes,
                    inlineImages = decodedImgs,
                    initialScrollBlockIndex = safeBlock,
                    scrollJumpToken = it.scrollJumpToken + 1
                )
            }
            swapImageCache(decodedImgs)
            persistReadingPosition(spineIndex, safeBlock)
        }
    }

    private fun swapImageCache(decodedImgs: Map<String, Bitmap>) {
        val newBitmaps = decodedImgs.values.toHashSet()
        val toRecycle = ArrayList<Bitmap>()
        synchronized(imageCacheLock) {
            chapterImageCache.values.forEach { existing ->
                if (existing !in newBitmaps) toRecycle.add(existing)
            }
            chapterImageCache.clear()
            chapterImageCache.putAll(decodedImgs)
        }
        toRecycle.forEach { if (!it.isRecycled) it.recycle() }
    }

    fun handleLinkTap(href: String) {
        val pkg = bookPackage ?: return
        val curItem = pkg.spine.getOrNull(_uiState.value.currentSpineIndex) ?: return
        val curDir = curItem.resolvedPath.substringBeforeLast('/', "")
        val resolved = runCatching { EpubParserEngine.normalizeArchivePath(curDir, href) }.getOrNull() ?: return
        val targetSpine = pkg.spine.indexOfFirst { it.resolvedPath.equals(resolved, ignoreCase = true) }
        if (targetSpine >= 0) loadSpineChapter(targetSpine, 0)
    }

    fun onVisibleBlockChanged(blockIndex: Int) {
        val safe = blockIndex.coerceAtLeast(0)
        if (safe == lastSavedBlockOffset) return
        lastSavedBlockOffset = safe
        persistReadingPosition(_uiState.value.currentSpineIndex, safe)
    }

    private fun persistReadingPosition(spineIndex: Int, blockOffset: Int) {
        val state = _uiState.value
        if (state.documentKey.isBlank() || state.spineCount <= 0) return
        viewModelScope.launch {
            playbackProgressStore.saveEpubProgress(
                documentKey = state.documentKey,
                title = state.bookTitle.ifBlank { state.displayName },
                spineIndex = spineIndex,
                blockOffset = blockOffset,
                spineCount = state.spineCount
            )
        }
    }

    fun toggleCurrentChapterBookmark() {
        val state = _uiState.value
        if (state.documentKey.isBlank()) return
        val packed = PlaybackProgressStore.encodeEpubPosition(state.currentSpineIndex, lastSavedBlockOffset.coerceAtLeast(0))
        val existing = state.bookmarks.firstOrNull {
            PlaybackProgressStore.decodeEpubPosition(it.positionMs).first == state.currentSpineIndex
        }
        viewModelScope.launch {
            if (existing != null) {
                playbackProgressStore.deleteBookmark(existing.id)
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.epub_reader_bookmark_removed)) }
            } else {
                playbackProgressStore.addBookmark(
                    mediaUri = state.documentKey,
                    positionMs = packed,
                    label = state.chapterTitle.ifBlank {
                        appContext.getString(R.string.epub_reader_unknown_chapter, state.currentSpineIndex + 1)
                    },
                    chapterTitle = state.chapterTitle
                )
                _uiState.update {
                    it.copy(
                        statusMessage = UiText.StringResource(R.string.epub_reader_bookmark_added, state.currentSpineIndex + 1)
                    )
                }
            }
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            playbackProgressStore.deleteBookmark(id)
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.epub_reader_bookmark_removed)) }
        }
    }

    fun jumpToBookmark(bookmark: AudiobookBookmarkEntity) {
        val (spineIdx, blockOffset) = PlaybackProgressStore.decodeEpubPosition(bookmark.positionMs)
        loadSpineChapter(spineIdx, blockOffset)
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun runFullTextSearch() {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) {
            _uiState.update { it.copy(searchHits = emptyList()) }
            return
        }
        val richBook = directRichBook
        if (richBook != null) {
            searchJob?.cancel()
            searchJob = viewModelScope.launch {
                _uiState.update { it.copy(isSearching = true) }
                val hits = withContext(Dispatchers.IO) {
                    val results = mutableListOf<EpubSearchHit>()
                    richBook.chapters.forEachIndexed { chIdx, ch ->
                        if (results.size >= 120) return@forEachIndexed
                        val txt = ch.plainText()
                        val pos = txt.indexOf(query, ignoreCase = true)
                        if (pos >= 0) {
                            val start = (pos - 36).coerceAtLeast(0)
                            val end = (pos + query.length + 52).coerceAtMost(txt.length)
                            val snippet = (if (start > 0) "…" else "") +
                                txt.substring(start, end).replace('\n', ' ').trim() +
                                (if (end < txt.length) "…" else "")
                            results += EpubSearchHit(chIdx, 0, ch.title.ifBlank { "Chapter ${chIdx + 1}" }, snippet)
                        }
                    }
                    results
                }
                _uiState.update { it.copy(isSearching = false, searchHits = hits) }
            }
            return
        }
        val pkg = bookPackage ?: return
        val src = activeSource ?: return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            try {
                val hits = withContext(Dispatchers.IO) {
                    val results = mutableListOf<EpubSearchHit>()
                    for ((spineIdx, spineItem) in pkg.spine.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        if (results.size >= 120) break
                        val raw = runCatching {
                            src.readBytes(spineItem.resolvedPath)?.toString(StandardCharsets.UTF_8)
                        }.getOrNull() ?: continue
                        val blocks = EpubXhtmlSanitizer.parseChapterBlocks(raw, spineItem.resolvedPath.substringBeforeLast('/', ""))
                        val chTitle = resolveChapterTitle(pkg, spineIdx)
                        for ((blkIdx, blk) in blocks.withIndex()) {
                            val txt = blk.plainText
                            val pos = txt.indexOf(query, ignoreCase = true)
                            if (pos >= 0) {
                                val start = (pos - 36).coerceAtLeast(0)
                                val end = (pos + query.length + 52).coerceAtMost(txt.length)
                                val snippet = (if (start > 0) "…" else "") +
                                    txt.substring(start, end).trim() +
                                    (if (end < txt.length) "…" else "")
                                results.add(EpubSearchHit(spineIdx, blkIdx, chTitle, snippet))
                                if (results.size >= 120) break
                            }
                        }
                    }
                    results
                }
                _uiState.update { it.copy(isSearching = false, searchHits = hits) }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isSearching = false) }
                throw ce
            }
        }
    }

    fun setTheme(theme: EpubTheme) {
        _uiState.update { it.copy(theme = theme) }
        viewModelScope.launch { settingsPreferences.setEpubTheme(theme.name) }
    }

    fun setFontFamily(family: EpubFontFamily) {
        _uiState.update { it.copy(fontFamily = family) }
        viewModelScope.launch { settingsPreferences.setEpubFontFamily(family.name) }
    }

    fun setFontSizeSp(sizeSp: Int) {
        val clamped = sizeSp.coerceIn(12, 32)
        _uiState.update { it.copy(fontSizeSp = clamped) }
        viewModelScope.launch { settingsPreferences.setEpubFontSizeSp(clamped) }
    }

    fun setLineHeightMultiplier(mult: Float) {
        val clamped = mult.coerceIn(1.15f, 2.2f)
        _uiState.update { it.copy(lineHeightMultiplier = clamped) }
        viewModelScope.launch { settingsPreferences.setEpubLineHeightMultiplier(clamped) }
    }

    fun setMarginDp(dp: Int) {
        val clamped = dp.coerceIn(8, 48)
        _uiState.update { it.copy(marginDp = clamped) }
        viewModelScope.launch { settingsPreferences.setEpubMarginDp(clamped) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun observeBookmarks(docKey: String) {
        bookmarksJob?.cancel()
        bookmarksJob = viewModelScope.launch {
            playbackProgressStore.observeBookmarks(docKey).collect { list ->
                _uiState.update { it.copy(bookmarks = list) }
            }
        }
    }

    private fun resolveChapterTitle(pkg: EpubBookPackage, spineIndex: Int): String {
        val tocTitle = pkg.toc.firstOrNull { it.spineIndex == spineIndex }?.title
        if (!tocTitle.isNullOrBlank()) return tocTitle
        return appContext.getString(R.string.epub_reader_unknown_chapter, spineIndex + 1)
    }

    private fun clearChapterImages() {
        val imgs = synchronized(imageCacheLock) {
            chapterImageCache.values.toList().also { chapterImageCache.clear() }
        }
        imgs.forEach { if (!it.isRecycled) it.recycle() }
    }

    private fun closeCurrentSource() {
        runCatching { _readAlongAdapter.value?.close() }
        _readAlongAdapter.value = null
        _companionDescriptor.value = null
        clearChapterImages()
        runCatching { activeSource?.close() }
        activeSource = null
        bookPackage = null
        directRichBook = null
    }

    override fun onCleared() {
        runCatching { appContext.unregisterComponentCallbacks(trimCallbacks) }
        openJob?.cancel()
        chapterLoadJob?.cancel()
        bookmarksJob?.cancel()
        searchJob?.cancel()
        closeCurrentSource()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            archiveManager: ArchiveManager,
            playbackProgressStore: PlaybackProgressStore,
            settingsPreferences: AppSettingsPreferences,
            mountRegistry: MountRegistry? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return EpubReaderViewModel(
                    appContext = context.applicationContext,
                    archiveManager = archiveManager,
                    playbackProgressStore = playbackProgressStore,
                    settingsPreferences = settingsPreferences,
                    mountRegistry = mountRegistry
                ) as T
            }
        }
    }
}
