package com.danielsapps.suite1337.ui.explorer.viewers.epub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.PowerManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudState
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongBookSyncManager
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongBookSyncRequest
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.documents.rich.RichFootnoteDef
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.ui.audiobook.CompanionBookPickerSheet
import com.danielsapps.suite1337.ui.books.GenerateNeuralM4bSheet
import com.danielsapps.suite1337.ui.books.NeuralAloudControlBar
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot
import com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Zero-`WebView` native Jetpack Compose EPUB/multi-format reader with offline neural TTS
 * read-aloud highlighting and chaptered `.m4b` audiobook export.
 */
@Composable
fun EpubReaderScreen(
    viewModel: EpubReaderViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    liveReaderAloudController: LiveReaderAloudController? = null,
    ebookToM4bGenerator: EbookToM4bGenerator? = null,
    readAlongSyncController: ReadAlongSyncController? = null,
    readAlongBookSyncManager: ReadAlongBookSyncManager? = null,
    folderAudioSessionController: FolderAudioSessionController? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onOpenTransfersQueue: () -> Unit = {},
    onOpenTtsModelManager: () -> Unit = {},
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val readAlongAdapter by viewModel.readAlongAdapter.collectAsStateWithLifecycle()
    val companionDescriptor by viewModel.companionDescriptor.collectAsStateWithLifecycle()
    val readAlongState by (readAlongSyncController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(ReadAlongUiState()) })
    val audioSession by (folderAudioSessionController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(FolderAudioSessionState()) })
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val aloudState by (liveReaderAloudController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(LiveReaderAloudState()) })
    val isAloudForThisBook = aloudState.isActive && aloudState.documentUri == state.documentKey

    var showTocSheet by remember { mutableStateOf(false) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showTypographySheet by remember { mutableStateOf(false) }
    var showGenerateM4bSheet by remember { mutableStateOf(false) }
    var showPreSyncSheet by remember { mutableStateOf(false) }
    var showLinkCompanionSheet by remember { mutableStateOf(false) }
    var showDocAiSheet by remember { mutableStateOf(false) }
    var activeFootnote by remember { mutableStateOf<RichFootnoteDef?>(null) }
    var isTtsModelAvailable by remember { mutableStateOf(true) }
    var pendingAutoAdvanceChapter by remember { mutableStateOf<Int?>(null) }

    val listState = rememberLazyListState()

    DisposableEffect(context, lifecycleOwner, readAlongSyncController) {
        if (readAlongSyncController == null) {
            return@DisposableEffect onDispose {}
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        var screenOn = pm?.isInteractive != false
        var isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        readAlongSyncController.setReaderVisibleAndInteractive(isResumed, screenOn)

        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOn = false
                        readAlongSyncController.setReaderVisibleAndInteractive(false, false)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOn = true
                        readAlongSyncController.setReaderVisibleAndInteractive(isResumed, true)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            ContextCompat.registerReceiver(context, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            readAlongSyncController.setReaderVisibleAndInteractive(isResumed, screenOn)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            readAlongSyncController.setReaderVisibleAndInteractive(false, screenOn)
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(screenReceiver) }
        }
    }

    LaunchedEffect(readAlongAdapter, companionDescriptor, readAlongSyncController) {
        val adapter = readAlongAdapter ?: return@LaunchedEffect
        val comp = companionDescriptor ?: return@LaunchedEffect
        readAlongSyncController?.startObservingAudio()
        readAlongSyncController?.bindOpenedReaderDocument(comp, adapter)
    }

    LaunchedEffect(audioSession.hasActiveSession, companionDescriptor, state.displayName, readAlongSyncController) {
        val comp = companionDescriptor ?: return@LaunchedEffect
        if (!audioSession.hasActiveSession) {
            readAlongSyncController?.findIdleMatchingAudiobook(
                uriOrPath = comp.uriOrPath,
                displayName = state.displayName.ifBlank { comp.displayName },
                mountId = comp.mountId,
                path = comp.path
            )
        }
    }

    LaunchedEffect(listState, readAlongSyncController) {
        if (readAlongSyncController == null) return@LaunchedEffect
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                readAlongSyncController.onUserScrolledManually()
            }
        }
    }

    val readAlongCharTarget: HighlightTarget.ReflowableCharRange? = remember(
        readAlongState.activeHighlight,
        readAlongAdapter,
        isAloudForThisBook
    ) {
        if (isAloudForThisBook) return@remember null
        val active = readAlongState.activeHighlight ?: return@remember null
        when (val t = active.target) {
            is HighlightTarget.ReflowableCharRange -> t
            is HighlightTarget.PreTimedCue -> when (val a = readAlongAdapter) {
                is PreTimedTranscriptReadAlongAdapter -> a.proseRangeForSegment(active.segmentIndex)
                is SmilMediaOverlayReadAlongAdapter -> a.proseRangeForSegment(active.segmentIndex)
                else -> null
            }
            else -> null
        }
    }

    LaunchedEffect(readAlongCharTarget, audioSession.isPlaying, readAlongState.autoScrollPausedByUser, state.currentSpineIndex) {
        val tgt = readAlongCharTarget ?: return@LaunchedEffect
        if (!audioSession.isPlaying || readAlongState.autoScrollPausedByUser || isAloudForThisBook) return@LaunchedEffect
        if (tgt.chapterIndex != state.currentSpineIndex && tgt.chapterIndex in 0 until state.spineCount) {
            viewModel.loadSpineChapter(tgt.chapterIndex, tgt.blockIndex)
        } else if (state.richBlocks.isNotEmpty() && tgt.blockIndex in state.richBlocks.indices) {
            runCatching { listState.animateScrollToItem(tgt.blockIndex) }
        }
    }

    LaunchedEffect(initialMountId, initialPath, initialUri, initialName) {
        viewModel.openEpub(initialMountId, initialPath, initialUri, initialName)
    }

    LaunchedEffect(state.scrollJumpToken) {
        if (state.richBlocks.isNotEmpty()) {
            listState.scrollToItem(state.initialScrollBlockIndex.coerceIn(0, state.richBlocks.lastIndex))
        } else if (state.blocks.isNotEmpty()) {
            listState.scrollToItem(state.initialScrollBlockIndex.coerceIn(0, state.blocks.lastIndex))
        }
    }

    LaunchedEffect(pendingAutoAdvanceChapter, state.currentSpineIndex, state.richBlocks, state.blocks) {
        val target = pendingAutoAdvanceChapter ?: return@LaunchedEffect
        if (state.currentSpineIndex == target && (state.richBlocks.isNotEmpty() || state.blocks.isNotEmpty())) {
            pendingAutoAdvanceChapter = null
            delay(150L)
            val paragraphs = viewModel.extractCurrentChapterParagraphs()
            liveReaderAloudController?.startNarration(
                documentUri = state.documentKey,
                documentTitle = state.bookTitle.ifBlank { state.displayName },
                chapterOrPageIndex = target,
                paragraphs = paragraphs,
                startBlockIndex = 0,
                onSectionFinished = { done ->
                    if (done + 1 < state.spineCount) {
                        pendingAutoAdvanceChapter = done + 1
                        viewModel.loadSpineChapter(done + 1, 0)
                    }
                }
            )
        }
    }

    LaunchedEffect(listState, state.currentSpineIndex) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { idx -> viewModel.onVisibleBlockChanged(idx) }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    val (bgColor, fgColor, mutedColor) = remember(state.theme) {
        when (state.theme) {
            EpubTheme.PAPER -> Triple(Color(0xFFFAF9F6), Color(0xFF1E1E1E), Color(0xFF616161))
            EpubTheme.SEPIA -> Triple(Color(0xFFF4ECD8), Color(0xFF3E3022), Color(0xFF705B45))
            EpubTheme.DARK -> Triple(Color(0xFF181A1F), Color(0xFFE4E6EB), Color(0xFFA2A8B4))
            EpubTheme.AMOLED -> Triple(Color.Black, Color(0xFFE5E5E5), Color(0xFF9E9E9E))
        }
    }
    val composeFontFamily = remember(state.fontFamily) {
        when (state.fontFamily) {
            EpubFontFamily.SERIF -> FontFamily.Serif
            EpubFontFamily.SANS -> FontFamily.SansSerif
            EpubFontFamily.MONO -> FontFamily.Monospace
        }
    }
    val isBookmarked = remember(state.bookmarks, state.currentSpineIndex) {
        state.bookmarks.any { PlaybackProgressStore.decodeEpubPosition(it.positionMs).first == state.currentSpineIndex }
    }
    val activeChunk = if (isAloudForThisBook && aloudState.chapterOrPageIndex == state.currentSpineIndex) {
        aloudState.activeChunk
    } else null

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = bgColor,
        topBar = {
            AppTopBar(
                title = state.bookTitle.ifBlank { state.displayName.ifBlank { stringResource(R.string.epub_reader_title) } },
                subtitle = if (state.spineCount > 0) {
                    stringResource(
                        R.string.epub_reader_chapter_meta,
                        state.chapterTitle.ifBlank {
                            stringResource(R.string.epub_reader_unknown_chapter, state.currentSpineIndex + 1)
                        },
                        state.currentSpineIndex + 1,
                        state.spineCount
                    )
                } else null,
                onBack = onBack,
                actions = {
                    if (state.spineCount > 0) {
                        IconButton(onClick = { showSearchSheet = true }) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.epub_reader_cd_search))
                        }
                        IconButton(onClick = { showTocSheet = true }) {
                            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, contentDescription = stringResource(R.string.epub_reader_cd_toc))
                        }
                        IconButton(onClick = viewModel::toggleCurrentChapterBookmark) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                                contentDescription = stringResource(R.string.epub_reader_cd_bookmark)
                            )
                        }
                    }
                    IconButton(onClick = { showTypographySheet = true }) {
                        Icon(Icons.Rounded.FormatSize, contentDescription = stringResource(R.string.epub_reader_cd_typography))
                    }
                    val conversionLauncher = LocalFormatConversionLauncher.current
                    val appSettings = LocalAppSettingsSnapshot.current
                    val epubRef = remember(initialMountId, initialPath, initialUri, state.displayName) {
                        ConversionSourceRef(
                            mountId = initialMountId,
                            path = initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" },
                            uriString = initialUri?.toString().orEmpty(),
                            displayName = state.displayName.ifBlank { initialName ?: "book.epub" },
                            mimeType = "application/epub+zip"
                        )
                    }
                    val canConvert = conversionLauncher != null &&
                        (epubRef.path != null || epubRef.uriString.isNotBlank()) &&
                        FormatConversionRegistry.canConvert(listOf(epubRef), appSettings)
                    if (state.spineCount > 0 || canConvert) {
                        var showOverflow by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.viewer_cd_more_options))
                            }
                            DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                                if (liveReaderAloudController != null && state.spineCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null) },
                                        text = { Text(stringResource(R.string.reader_aloud_menu_item)) },
                                        onClick = {
                                            showOverflow = false
                                            val startBlock = listState.firstVisibleItemIndex.coerceAtLeast(0)
                                            val paragraphs = viewModel.extractCurrentChapterParagraphs()
                                            liveReaderAloudController.startNarration(
                                                documentUri = state.documentKey,
                                                documentTitle = state.bookTitle.ifBlank { state.displayName },
                                                chapterOrPageIndex = state.currentSpineIndex,
                                                paragraphs = paragraphs,
                                                startBlockIndex = startBlock,
                                                onSectionFinished = { done ->
                                                    if (done + 1 < state.spineCount) {
                                                        pendingAutoAdvanceChapter = done + 1
                                                        viewModel.loadSpineChapter(done + 1, 0)
                                                    }
                                                }
                                            )
                                        }
                                    )
                                }
                                if (ebookToM4bGenerator != null && state.spineCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Headphones, contentDescription = null) },
                                        text = { Text(stringResource(R.string.reader_aloud_generate_m4b_menu)) },
                                        onClick = {
                                            showOverflow = false
                                            scope.launch {
                                                isTtsModelAvailable = liveReaderAloudController?.refreshModelAvailability() ?: true
                                                showGenerateM4bSheet = true
                                            }
                                        }
                                    )
                                }
                                if (aiTextAssistantEngine != null && state.spineCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null) },
                                        text = { Text(stringResource(R.string.doc_ai_menu_item)) },
                                        onClick = { showOverflow = false; showDocAiSheet = true }
                                    )
                                }
                                if (readAlongBookSyncManager != null && audioSession.hasActiveSession && companionDescriptor != null) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null) },
                                        text = { Text(stringResource(R.string.read_along_pre_sync_title)) },
                                        onClick = {
                                            showOverflow = false
                                            showPreSyncSheet = true
                                        }
                                    )
                                }
                                if (readAlongSyncController != null && audioSession.hasActiveSession) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                                        text = { Text(stringResource(R.string.read_along_link_companion_title)) },
                                        onClick = {
                                            showOverflow = false
                                            showLinkCompanionSheet = true
                                        }
                                    )
                                }
                                if (canConvert && conversionLauncher != null) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = {
                                            showOverflow = false
                                            conversionLauncher(listOf(epubRef))
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (isAloudForThisBook || state.spineCount > 1) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    if (isAloudForThisBook && liveReaderAloudController != null) {
                        NeuralAloudControlBar(
                            state = aloudState,
                            onTogglePlayPause = liveReaderAloudController::togglePlayPause,
                            onPrevSentence = liveReaderAloudController::skipPreviousSentence,
                            onNextSentence = liveReaderAloudController::skipNextSentence,
                            onStop = liveReaderAloudController::stop,
                            onSelectVoice = liveReaderAloudController::selectVoice,
                            onSelectSpeed = liveReaderAloudController::selectSpeed,
                            onOpenTtsModelManager = onOpenTtsModelManager
                        )
                    }
                    if (state.spineCount > 1) {
                        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                IconButton(
                                    onClick = { viewModel.loadSpineChapter(state.currentSpineIndex - 1) },
                                    enabled = state.currentSpineIndex > 0
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.epub_reader_cd_prev_chapter))
                                }
                                Text("${state.currentSpineIndex + 1} / ${state.spineCount}", style = MaterialTheme.typography.labelLarge)
                                IconButton(
                                    onClick = { viewModel.loadSpineChapter(state.currentSpineIndex + 1) },
                                    enabled = state.currentSpineIndex < state.spineCount - 1
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = stringResource(R.string.epub_reader_cd_next_chapter))
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).background(bgColor)
        ) {
            val idleMatch = readAlongState.idleMatchingAudiobook
            if (!audioSession.hasActiveSession && idleMatch != null && folderAudioSessionController != null) {
                IdleMatchingAudiobookBanner(
                    match = idleMatch,
                    onPlayMatching = {
                        val tracks = idleMatch.trackUris.mapIndexed { idx, uriStr ->
                            val name = idleMatch.trackNames.getOrElse(idx) { uriStr.substringAfterLast('/') }
                            val ext = name.substringAfterLast('.', "m4b").lowercase()
                            GalleryMediaItem(
                                id = "ra_match_$idx",
                                mediaStoreId = null,
                                uri = Uri.parse(uriStr),
                                displayName = name,
                                mimeType = if (ext == "mp3") "audio/mpeg" else "audio/mp4",
                                extension = ext,
                                sizeBytes = 0L,
                                width = 0,
                                height = 0,
                                durationMs = idleMatch.trackDurationsMs.getOrElse(idx) { 0L },
                                dateModifiedSec = 0L,
                                dateTakenMs = 0L,
                                bucketId = idleMatch.bucketId.ifBlank { idleMatch.bookKey },
                                bucketName = idleMatch.folderName.ifBlank { idleMatch.displayTitle },
                                relativePath = idleMatch.folderName,
                                isVideo = false,
                                mediaFamily = MediaFamily.AUDIO
                            )
                        }
                        if (tracks.isNotEmpty()) {
                            folderAudioSessionController.playTrack(
                                track = tracks.first(),
                                explicitStartPositionMs = idleMatch.resumeGlobalMs.coerceAtLeast(0L),
                                applySavedResume = idleMatch.resumeGlobalMs <= 0L,
                                folderTracks = tracks,
                                folderNameOverride = idleMatch.displayTitle
                            )
                        }
                    }
                )
            }
            if (audioSession.hasActiveSession && readAlongSyncController != null && !isAloudForThisBook) {
                ReadAlongStatusBanner(
                    state = readAlongState,
                    isPlaying = audioSession.isPlaying,
                    onRecenter = readAlongSyncController::recenterOnAudio,
                    onOpenPreSync = if (readAlongBookSyncManager != null && companionDescriptor != null) {
                        { showPreSyncSheet = true }
                    } else null
                )
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
            when {
                state.isLoading -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.epub_reader_loading), color = fgColor)
                }

                state.errorText != null -> Text(
                    text = state.errorText!!.asString(),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(24.dp)
                )

                state.richBlocks.isEmpty() && state.blocks.isEmpty() -> Text(
                    text = stringResource(R.string.epub_reader_empty),
                    color = mutedColor,
                    modifier = Modifier.padding(24.dp)
                )

                state.richBlocks.isNotEmpty() -> {
                    val accentColor = MaterialTheme.colorScheme.primary
                    val codeBgColor = mutedColor.copy(alpha = 0.14f)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = state.marginDp.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(
                            items = state.richBlocks,
                            key = { idx, _ -> "rb_${state.currentSpineIndex}_$idx" }
                        ) { idx, block ->
                            val isAloudHighlight = activeChunk?.blockIndex == idx
                            val blockReadAlongRange = if (
                                !isAloudForThisBook &&
                                readAlongCharTarget != null &&
                                readAlongCharTarget.chapterIndex == state.currentSpineIndex &&
                                readAlongCharTarget.blockIndex == idx
                            ) {
                                readAlongCharTarget.startChar until readAlongCharTarget.endChar
                            } else null
                            val blockMod = if (isAloudHighlight) {
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(accentColor.copy(alpha = 0.16f))
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                Modifier.fillMaxWidth()
                            }
                            val seekEnabled = audioSession.hasActiveSession && readAlongSyncController != null && !isAloudForThisBook
                            Box(modifier = blockMod) {
                                RichDocumentBlockItem(
                                    block = block,
                                    inlineImages = state.inlineImages,
                                    textColor = fgColor,
                                    accentColor = accentColor,
                                    codeBgColor = codeBgColor,
                                    fontFamily = composeFontFamily,
                                    fontSizeSp = state.fontSizeSp,
                                    lineHeightMultiplier = state.lineHeightMultiplier,
                                    onLinkClick = { href -> viewModel.handleLinkTap(href) },
                                    onWikiLinkClick = {},
                                    onFootnoteClick = { fnId ->
                                        state.chapterFootnotes[fnId]?.let { activeFootnote = it }
                                            ?: state.chapterFootnotes[fnId.removePrefix("fn_")]?.let { activeFootnote = it }
                                    },
                                    onToggleTaskLine = null,
                                    highlightSentence = if (isAloudHighlight) activeChunk?.text else null,
                                    highlightCharRange = blockReadAlongRange,
                                    onCharOffsetTap = if (seekEnabled) {
                                        { offset ->
                                            readAlongSyncController?.seekToBlockCharOffset(state.currentSpineIndex, idx, offset)
                                        }
                                    } else null,
                                    onCharOffsetLongPress = if (seekEnabled) {
                                        { offset ->
                                            readAlongSyncController?.seekToBlockCharOffset(state.currentSpineIndex, idx, offset)
                                        }
                                    } else null
                                )
                            }
                        }
                    }
                }

                else -> {
                    val baseSizeSp = state.fontSizeSp.toFloat()
                    val lineHeightSp = (baseSizeSp * state.lineHeightMultiplier).sp
                    val accentColor = MaterialTheme.colorScheme.primary
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = state.marginDp.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        itemsIndexed(state.blocks) { idx, block ->
                            val isActive = activeChunk?.blockIndex == idx
                            val blockMod = if (isActive) {
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .background(accentColor.copy(alpha = 0.16f)).padding(6.dp)
                            } else Modifier.fillMaxWidth()
                            Box(modifier = blockMod) {
                                LegacyEpubBlockRow(block, state.inlineImages, fgColor, mutedColor, accentColor, composeFontFamily, baseSizeSp, lineHeightSp)
                            }
                        }
                    }
                }
            }
            }
        }
    }

    activeFootnote?.let { fn ->
        RichDocumentFootnoteSheet(
            footnote = fn,
            inlineImages = state.inlineImages,
            fontFamily = composeFontFamily,
            fontSizeSp = state.fontSizeSp,
            lineHeightMultiplier = state.lineHeightMultiplier,
            onLinkClick = { href -> viewModel.handleLinkTap(href) },
            onDismiss = { activeFootnote = null }
        )
    }

    if (showPreSyncSheet && readAlongBookSyncManager != null && companionDescriptor != null && audioSession.hasActiveSession) {
        val timeline = audioSession.activeBookTimeline
        val bookKey = timeline?.bookKey ?: audioSession.currentTrack?.uri?.toString()?.let { "single:$it" } ?: state.documentKey
        val trackUris = timeline?.tracks?.map { it.uri } ?: listOfNotNull(audioSession.currentTrack?.uri?.toString())
        val trackDurs = timeline?.tracks?.map { it.durationMs } ?: listOf(audioSession.durationMs)
        PreSyncEntireBookSheet(
            bookTitle = timeline?.displayTitle ?: state.bookTitle.ifBlank { state.displayName },
            onDismiss = { showPreSyncSheet = false },
            onConfirm = { engine, onlyCharging, transcriptFmt, exportSmil, forceRealign ->
                readAlongBookSyncManager.enqueueFullBookPreSync(
                    ReadAlongBookSyncRequest(
                        bookKey = bookKey,
                        bookTitle = timeline?.displayTitle ?: state.bookTitle.ifBlank { state.displayName },
                        companion = companionDescriptor!!,
                        audioTrackUris = trackUris,
                        audioTrackDurationsMs = trackDurs,
                        engineChoice = engine,
                        onlyWhileCharging = onlyCharging,
                        exportTranscriptFormat = transcriptFmt,
                        exportSmil = exportSmil,
                        forceRealign = forceRealign,
                        bucketId = audioSession.bucketId.orEmpty(),
                        isHiddenNomedia = audioSession.currentTrack?.isHiddenFile == true
                    )
                )
                scope.launch {
                    snackbarHostState.showSnackbar(resources.getString(R.string.read_along_pre_sync_queued_toast))
                }
                onOpenTransfersQueue()
            }
        )
    }

    if (showLinkCompanionSheet && readAlongSyncController != null && audioSession.hasActiveSession) {
        val curTrack = audioSession.currentTrack
        if (curTrack != null) {
            val bookKey = audioSession.activeBookTimeline?.bookKey ?: "single:${curTrack.uri}"
            val bookTitle = audioSession.activeBookTimeline?.displayTitle ?: curTrack.displayName
            val scanner = (context.applicationContext as? com.danielsapps.suite1337.VideoEditorApplication)
                ?.container?.readAlongCompanionScanner
            if (scanner != null) {
                CompanionBookPickerSheet(
                    bookKey = bookKey,
                    bookTitle = bookTitle,
                    primaryAudioUriOrPath = curTrack.uri.toString(),
                    currentCompanion = readAlongState.companion,
                    companionScanner = scanner,
                    onSelectCompanion = { chosen ->
                        scope.launch {
                            readAlongSyncController.linkManualCompanion(bookKey, curTrack.uri.toString(), chosen)
                        }
                    },
                    onUnlinkCompanion = {
                        scope.launch { readAlongSyncController.unlinkManualCompanion(bookKey) }
                    },
                    onDismiss = { showLinkCompanionSheet = false }
                )
            }
        }
    }

    if (showTocSheet) {
        EpubTocAndBookmarksSheet(
            toc = state.toc,
            bookmarks = state.bookmarks,
            currentSpineIndex = state.currentSpineIndex,
            onSelectChapter = { viewModel.loadSpineChapter(it, 0) },
            onJumpToBookmark = viewModel::jumpToBookmark,
            onDeleteBookmark = viewModel::deleteBookmark,
            onDismiss = { showTocSheet = false }
        )
    }
    if (showSearchSheet) {
        EpubSearchSheet(
            searchQuery = state.searchQuery,
            isSearching = state.isSearching,
            searchHits = state.searchHits,
            onQueryChange = viewModel::updateSearchQuery,
            onRunSearch = viewModel::runFullTextSearch,
            onJumpToHit = { hit -> viewModel.loadSpineChapter(hit.spineIndex, hit.blockIndex) },
            onDismiss = { showSearchSheet = false }
        )
    }
    if (showTypographySheet) {
        EpubTypographySheet(
            state = state,
            onSetTheme = viewModel::setTheme,
            onSetFontFamily = viewModel::setFontFamily,
            onSetFontSizeSp = viewModel::setFontSizeSp,
            onSetLineHeightMultiplier = viewModel::setLineHeightMultiplier,
            onSetMarginDp = viewModel::setMarginDp,
            onDismiss = { showTypographySheet = false }
        )
    }
    if (showGenerateM4bSheet && ebookToM4bGenerator != null) {
        GenerateNeuralM4bSheet(
            initialTitle = state.bookTitle.ifBlank { state.displayName },
            initialVoice = aloudState.selectedVoice,
            initialSpeed = aloudState.speed,
            isTtsModelAvailable = isTtsModelAvailable,
            onOpenTtsModelManager = onOpenTtsModelManager,
            onDismiss = { showGenerateM4bSheet = false },
            onConfirm = { options ->
                scope.launch {
                    val uri = viewModel.prepareSourceUriForM4b()
                    if (uri != null) {
                        ebookToM4bGenerator.enqueue(uri, state.displayName.ifBlank { initialName ?: "book.epub" }, options)
                        snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_queued_toast))
                    } else {
                        snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_no_text_error))
                    }
                }
            }
        )
    }
    if (showDocAiSheet && aiTextAssistantEngine != null) {
        com.danielsapps.suite1337.ui.explorer.viewers.DocumentAiAssistantSheet(
            documentTitle = state.bookTitle.ifBlank { state.displayName },
            excerptLoader = {
                viewModel.extractCurrentChapterParagraphs().joinToString("\n\n")
            },
            assistantEngine = aiTextAssistantEngine,
            sourcePathOrUri = state.documentKey.ifBlank { initialUri?.toString() },
            onDismiss = { showDocAiSheet = false }
        )
    }
}
