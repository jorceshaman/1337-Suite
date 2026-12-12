package com.danielsapps.suite1337.ui.explorer.viewers.comic

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleClusterer
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.explorer.viewers.epub.IdleMatchingAudiobookBanner
import com.danielsapps.suite1337.ui.explorer.viewers.epub.ReadAlongStatusBanner
import com.danielsapps.suite1337.ui.explorer.viewers.pdf.PdfReadAlongVisibilityEffect
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ComicReaderScreen(
    viewModel: ComicReaderViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    readAlongSyncController: ReadAlongSyncController? = null,
    folderAudioSessionController: FolderAudioSessionController? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val bubbleAdapter by viewModel.bubbleAdapter.collectAsStateWithLifecycle()
    val companionDescriptor by viewModel.companionDescriptor.collectAsStateWithLifecycle()
    val readAlongState by (readAlongSyncController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(ReadAlongUiState()) })
    val audioSession by (folderAudioSessionController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(FolderAudioSessionState()) })
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    PdfReadAlongVisibilityEffect(
        context = context,
        lifecycleOwner = lifecycleOwner,
        readAlongSyncController = if (state.bubbleFollowAlongEnabled) readAlongSyncController else null
    )

    LaunchedEffect(readAlongSyncController) {
        viewModel.setBubbleFollowAlongCallback {
            readAlongSyncController?.notifyAdapterSegmentsUpdated()
        }
    }
    LaunchedEffect(state.bubbleFollowAlongEnabled, bubbleAdapter, companionDescriptor, readAlongSyncController) {
        if (!state.bubbleFollowAlongEnabled) return@LaunchedEffect
        val adapter = bubbleAdapter ?: return@LaunchedEffect
        val comp = companionDescriptor ?: return@LaunchedEffect
        readAlongSyncController?.startObservingAudio()
        readAlongSyncController?.bindOpenedReaderDocument(comp, adapter)
    }
    LaunchedEffect(state.bubbleFollowAlongEnabled, audioSession.hasActiveSession, companionDescriptor, readAlongSyncController) {
        if (!state.bubbleFollowAlongEnabled) return@LaunchedEffect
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
    LaunchedEffect(
        state.bubbleFollowAlongEnabled,
        readAlongState.activeHighlight,
        audioSession.isPlaying,
        readAlongState.autoScrollPausedByUser,
        state.currentPageIndex
    ) {
        if (!state.bubbleFollowAlongEnabled || !audioSession.isPlaying || readAlongState.autoScrollPausedByUser) {
            return@LaunchedEffect
        }
        val quad = readAlongState.activeHighlight?.target as? HighlightTarget.ComicBubbleQuad ?: return@LaunchedEffect
        val matched = state.currentPageBubbles.getOrNull(readAlongState.activeHighlight?.segmentIndex ?: -1)
        if (quad.pageIndex != state.currentPageIndex &&
            quad.pageIndex in 0 until state.pageCount &&
            (readAlongState.activeHighlight?.isApproximate == false)
        ) {
            viewModel.goToPage(quad.pageIndex)
        } else if (matched != null && state.currentPageBubbles.isNotEmpty() && matched.bubbleIndex == state.currentPageBubbles.lastIndex) {
            // Stay on final matched bubble until controller advances to the next page's bubble.
        }
    }

    var showOptionsSheet by remember { mutableStateOf(false) }
    var showInfoSheet by remember { mutableStateOf(false) }
    var passwordDraft by remember { mutableStateOf("") }
    var zoomScale by remember(state.currentPageIndex) { mutableFloatStateOf(1f) }
    var panOffset by remember(state.currentPageIndex) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(initialMountId, initialPath, initialUri, initialName) {
        viewModel.openComic(initialMountId, initialPath, initialUri, initialName)
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    val isRtl = state.readingMode == ComicReadingMode.MANGA_RTL
    val counterLabel = if (state.secondaryPageBitmap != null && state.currentPageIndex + 1 < state.pageCount) {
        stringResource(
            R.string.comic_reader_spread_counter,
            state.currentPageIndex + 1,
            state.currentPageIndex + 2,
            state.pageCount
        )
    } else {
        stringResource(R.string.comic_reader_page_counter, state.currentPageIndex + 1, state.pageCount)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color.Black,
        topBar = {
            AppTopBar(
                title = state.displayName.ifBlank { stringResource(R.string.comic_reader_title) },
                subtitle = if (state.pageCount > 0) counterLabel else null,
                onBack = onBack,
                actions = {
                    if (state.pageCount > 0) {
                        IconButton(onClick = { showInfoSheet = true }) {
                            Icon(Icons.Rounded.Info, contentDescription = stringResource(R.string.comic_reader_cd_info))
                        }
                    }
                    IconButton(onClick = { showOptionsSheet = true }) {
                        Icon(Icons.Rounded.Tune, contentDescription = stringResource(R.string.comic_reader_cd_settings))
                    }
                    val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                    val appSettings = com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot.current
                    val comicRef = remember(initialMountId, initialPath, initialUri, state.displayName) {
                        val effectiveName = state.displayName.ifBlank { initialName ?: "comic.cbz" }
                        com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                            mountId = initialMountId,
                            path = initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" },
                            uriString = initialUri?.toString().orEmpty(),
                            displayName = effectiveName,
                            mimeType = if (effectiveName.endsWith(".cbr", ignoreCase = true)) {
                                "application/vnd.comicbook-rar"
                            } else {
                                "application/x-cbz"
                            }
                        )
                    }
                    if (conversionLauncher != null &&
                        (comicRef.path != null || comicRef.uriString.isNotBlank()) &&
                        com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(comicRef), appSettings)
                    ) {
                        var showOverflow by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.viewer_cd_more_options))
                            }
                            DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                    text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                    onClick = {
                                        showOverflow = false
                                        conversionLauncher(listOf(comicRef))
                                    }
                                )
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (state.pageCount > 0 && state.readingMode != ComicReadingMode.WEBTOON_VERTICAL && !state.needsPassword) {
                Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { viewModel.stepPage(forward = isRtl) },
                            enabled = if (isRtl) state.currentPageIndex < state.pageCount - 1 else state.currentPageIndex > 0
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.comic_reader_cd_prev)
                            )
                        }
                        if (state.pageCount > 1) {
                            SuiteSlider(
                                value = if (isRtl) (state.pageCount - 1 - state.currentPageIndex).toFloat()
                                else state.currentPageIndex.toFloat(),
                                onValueChange = { v ->
                                    val idx = if (isRtl) state.pageCount - 1 - v.roundToInt() else v.roundToInt()
                                    viewModel.goToPage(idx)
                                },
                                valueRange = 0f..(state.pageCount - 1).toFloat(),
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                        IconButton(
                            onClick = { viewModel.stepPage(forward = !isRtl) },
                            enabled = if (isRtl) state.currentPageIndex > 0 else state.currentPageIndex < state.pageCount - 1
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = stringResource(R.string.comic_reader_cd_next)
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (state.bubbleFollowAlongEnabled && readAlongSyncController != null) {
                Column(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
                    if (!audioSession.hasActiveSession && readAlongState.idleMatchingAudiobook != null) {
                        IdleMatchingAudiobookBanner(
                            match = readAlongState.idleMatchingAudiobook!!,
                            onPlayMatching = {
                                val m = readAlongState.idleMatchingAudiobook ?: return@IdleMatchingAudiobookBanner
                                com.danielsapps.suite1337.ui.explorer.viewers.epub.playIdleReadAlongMatch(
                                    folderAudioSessionController,
                                    m
                                )
                            }
                        )
                    } else if (audioSession.hasActiveSession) {
                        ReadAlongStatusBanner(
                            state = readAlongState,
                            isPlaying = audioSession.isPlaying,
                            onRecenter = readAlongSyncController::recenterOnAudio
                        )
                    }
                }
            }
            when {
                state.isLoading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.comic_reader_loading), color = Color.White)
                    }
                }

                state.needsPassword -> {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth().padding(24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                stringResource(R.string.comic_reader_password_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(stringResource(R.string.comic_reader_password_body, state.displayName))
                            OutlinedTextField(
                                value = passwordDraft,
                                onValueChange = { passwordDraft = it },
                                label = { Text(stringResource(R.string.pdf_viewer_password_label)) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = { viewModel.submitPassword(passwordDraft) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.pdf_viewer_password_unlock))
                            }
                        }
                    }
                }

                state.errorText != null -> {
                    Text(
                        text = state.errorText!!.asString(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(24.dp)
                    )
                }

                state.pageCount == 0 -> {
                    Text(
                        text = stringResource(R.string.comic_reader_empty_pages),
                        color = Color.White,
                        modifier = Modifier.padding(24.dp)
                    )
                }

                state.readingMode == ComicReadingMode.WEBTOON_VERTICAL -> {
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.currentPageIndex)
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(count = state.pageCount, key = { it }) { pageIdx ->
                            LaunchedEffect(pageIdx, state.trimWhitespace) {
                                viewModel.ensureWebtoonPageLoaded(pageIdx)
                            }
                            val bmp = state.webtoonBitmaps[pageIdx]
                            if (bmp != null && !bmp.isRecycled) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = stringResource(
                                        R.string.comic_reader_page_counter,
                                        pageIdx + 1,
                                        state.pageCount
                                    ),
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                Box(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                }
                            }
                        }
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(state.currentPageIndex, state.readingMode) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val next = (zoomScale * zoom).coerceIn(1f, 4f)
                                    zoomScale = next
                                    panOffset = if (next > 1.05f) {
                                        Offset(
                                            x = (panOffset.x + pan.x).coerceIn(-1600f, 1600f),
                                            y = (panOffset.y + pan.y).coerceIn(-2200f, 2200f)
                                        )
                                    } else Offset.Zero
                                    if (state.bubbleFollowAlongEnabled && audioSession.isPlaying && zoom != 1f) {
                                        readAlongSyncController?.onUserScrolledManually()
                                    }
                                }
                            }
                            .pointerInput(state.currentPageIndex, state.readingMode, state.bubbleFollowAlongEnabled, state.currentPageBubbles) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        val next = com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine.nextDoubleTapScale(zoomScale)
                                        zoomScale = next
                                        if (next <= 1.01f) {
                                            panOffset = Offset.Zero
                                        }
                                    },
                                    onLongPress = { tap ->
                                        if (state.bubbleFollowAlongEnabled && readAlongSyncController != null) {
                                            val nx = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (tap.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val bubble = ComicBubbleClusterer.findBubbleAtNormalizedPoint(
                                                state.currentPageBubbles, nx, ny
                                            )
                                            if (bubble != null) {
                                                readAlongSyncController.seekToSegmentOrEstimate(
                                                    chapterIndex = bubble.pageIndex,
                                                    segmentIndex = bubble.bubbleIndex,
                                                    previewText = bubble.text
                                                )
                                            }
                                        }
                                    },
                                    onTap = { tap ->
                                        if (zoomScale > 1.15f) return@detectTapGestures
                                        val frac = tap.x / size.width.coerceAtLeast(1)
                                        when {
                                            frac < 0.30f -> {
                                                if (state.bubbleFollowAlongEnabled) readAlongSyncController?.onUserScrolledManually()
                                                viewModel.stepPage(forward = isRtl)
                                            }
                                            frac > 0.70f -> {
                                                if (state.bubbleFollowAlongEnabled) readAlongSyncController?.onUserScrolledManually()
                                                viewModel.stepPage(forward = !isRtl)
                                            }
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        val primary = state.primaryPageBitmap
                        val secondary = state.secondaryPageBitmap
                        if (primary != null && !primary.isRecycled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        scaleX = zoomScale
                                        scaleY = zoomScale
                                        translationX = panOffset.x
                                        translationY = panOffset.y
                                    },
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (secondary != null && !secondary.isRecycled) {
                                    Image(
                                        bitmap = primary.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                    Image(
                                        bitmap = secondary.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                } else {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        Image(
                                            bitmap = primary.asImageBitmap(),
                                            contentDescription = counterLabel,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        if (state.bubbleFollowAlongEnabled) {
                                            ComicBubbleHighlightOverlay(
                                                highlight = readAlongState.activeHighlight,
                                                bubbles = state.currentPageBubbles,
                                                currentPageIndex = state.currentPageIndex,
                                                isPlaying = audioSession.isPlaying,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }

    if (showOptionsSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showOptionsSheet = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.comic_reader_settings_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        ComicReadingMode.LEFT_TO_RIGHT to R.string.comic_reader_mode_ltr,
                        ComicReadingMode.MANGA_RTL to R.string.comic_reader_mode_rtl,
                        ComicReadingMode.DOUBLE_PAGE_SPREAD to R.string.comic_reader_mode_double,
                        ComicReadingMode.WEBTOON_VERTICAL to R.string.comic_reader_mode_webtoon
                    ).forEach { (mode, labelRes) ->
                        FilterChip(
                            selected = state.readingMode == mode,
                            onClick = { viewModel.setReadingMode(mode) },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.comic_reader_crop_title), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.comic_reader_crop_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = state.trimWhitespace,
                        onCheckedChange = viewModel::setTrimWhitespace
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.comic_bubble_follow_along_title), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.comic_bubble_follow_along_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = state.bubbleFollowAlongEnabled,
                        onCheckedChange = viewModel::setBubbleFollowAlongEnabled
                    )
                }
                if (state.bubbleFollowAlongEnabled) {
                    SettingsDropdownRow(
                        title = stringResource(R.string.pdf_ocr_script_label),
                        options = OcrScript.entries.toList(),
                        selectedOption = state.bubbleOcrScript,
                        optionLabel = { it.displayLabel },
                        onOptionSelected = viewModel::setBubbleOcrScript
                    )
                }
            }
        }
    }

    if (showInfoSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        val meta = state.metadata
        ModalBottomSheet(onDismissRequest = { showInfoSheet = false }, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.comic_reader_info_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                if (!meta.hasAnyField) {
                    Text(
                        stringResource(R.string.comic_reader_info_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    if (meta.series.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_series, meta.series)
                    if (meta.number.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_number, meta.number)
                    if (meta.writer.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_writer, meta.writer)
                    if (meta.penciller.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_artist, meta.penciller)
                    if (meta.publisher.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_publisher, meta.publisher)
                    if (meta.year.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_year, meta.year)
                    if (meta.summary.isNotBlank()) ComicMetaRow(R.string.comic_reader_info_summary, meta.summary)
                }
            }
        }
    }
}

@Composable
private fun ComicMetaRow(labelRes: Int, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}
