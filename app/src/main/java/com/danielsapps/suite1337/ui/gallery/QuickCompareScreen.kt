package com.danielsapps.suite1337.ui.gallery

import android.app.Activity
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Side-by-Side Quick Compare Inspector for 2–4 selected photos.
 *
 * - Synchronized pan & zoom (`1x`..`6x`, double-tap `1x` -> `2.5x` -> `5x` -> `1x`) across all panes
 *   using normalized pan offsets so every pane inspects the exact same detail region.
 * - 1-tap delete button on each pane (routed through [RecycleBinManager] when enabled, or
 *   [FileTransferManager] with Scoped Storage confirmation).
 */
@Composable
fun QuickCompareScreen(
    initialUris: List<Uri>,
    repository: MediaStoreRepository,
    fileTransferManager: FileTransferManager,
    recycleBinManager: RecycleBinManager,
    settings: AppSettings,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    var items by remember { mutableStateOf<List<GalleryMediaItem>>(emptyList()) }
    var pendingDeleteSender by remember { mutableStateOf<IntentSender?>(null) }
    var pendingDeletedItemId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialUris) {
        val snapshot = repository.loadAllVisibleMediaSnapshot()
        val byUri = snapshot.associateBy { it.uri }
        items = initialUris.take(4).mapIndexed { idx, uri ->
            byUri[uri] ?: GalleryMediaItem(
                id = "compare_$idx",
                mediaStoreId = null,
                uri = uri,
                displayName = uri.lastPathSegment?.substringAfterLast('/')
                    ?: resources.getString(R.string.compare_fallback_photo_numbered, idx + 1),
                mimeType = "image/*",
                extension = uri.lastPathSegment?.substringAfterLast('.', "jpg") ?: "jpg",
                bucketId = "compare",
                bucketName = "",
                relativePath = "",
                sizeBytes = 0L,
                dateModifiedSec = 0L,
                dateTakenMs = 0L,
                width = 0,
                height = 0,
                durationMs = 0L,
                isVideo = false
            )
        }
    }

    var pendingTrashRollbackIds by remember { mutableStateOf<List<String>>(emptyList()) }

    val deleteSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        pendingDeleteSender = null
        val confirmed = result.resultCode == Activity.RESULT_OK
        val rollbackIds = pendingTrashRollbackIds
        pendingTrashRollbackIds = emptyList()
        if (confirmed) {
            pendingDeletedItemId?.let { id ->
                items = items.filterNot { it.id == id }
            }
            repository.refresh()
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.compare_removed_from_compare)) }
        } else if (rollbackIds.isNotEmpty()) {
            scope.launch {
                recycleBinManager.rollbackPendingTrash(rollbackIds)
                snackbarHostState.showSnackbar(resources.getString(R.string.folder_status_deletion_cancelled))
            }
        }
        pendingDeletedItemId = null
    }

    LaunchedEffect(pendingDeleteSender) {
        val sender = pendingDeleteSender ?: return@LaunchedEffect
        deleteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    QuickCompareContent(
        items = items,
        isRecycleBinActive = settings.isRecycleBinActive,
        snackbarHostState = snackbarHostState,
        onDeleteItem = { target ->
            scope.launch {
                if (settings.isRecycleBinActive) {
                    val res = recycleBinManager.moveToTrash(listOf(target), settings.recycleBinRetentionDays)
                    if (res.pendingDeleteIntentSender != null) {
                        pendingDeletedItemId = target.id
                        pendingTrashRollbackIds = res.pendingRollbackEntryIds
                        pendingDeleteSender = res.pendingDeleteIntentSender
                    } else if (res.backedUpCount > 0) {
                        items = items.filterNot { it.id == target.id }
                        repository.refresh()
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.compare_moved_to_bin, target.displayName)
                        )
                    } else {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.compare_could_not_trash, target.displayName)
                        )
                    }
                } else {
                    pendingTrashRollbackIds = emptyList()
                    val res = fileTransferManager.deleteItems(listOf(target))
                    if (res.pendingDeleteIntentSender != null) {
                        pendingDeletedItemId = target.id
                        pendingDeleteSender = res.pendingDeleteIntentSender
                    } else if (res.deletedDirectlyCount > 0) {
                        items = items.filterNot { it.id == target.id }
                        repository.refresh()
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.compare_deleted_item, target.displayName)
                        )
                    } else {
                        snackbarHostState.showSnackbar(
                            resources.getString(R.string.compare_could_not_delete, target.displayName)
                        )
                    }
                }
            }
        },
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCompareContent(
    items: List<GalleryMediaItem>,
    isRecycleBinActive: Boolean,
    snackbarHostState: SnackbarHostState,
    onDeleteItem: (GalleryMediaItem) -> Unit,
    onBack: () -> Unit
) {
    // Shared synchronized pan-and-zoom state across all comparison panes
    var sharedScale by remember { mutableFloatStateOf(1f) }
    var sharedNormOffset by remember { mutableStateOf(Offset.Zero) } // normalized in [-1f, 1f] of max pan
    var stackTwoVertically by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = Color.Black,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.compare_title_count, items.size),
                subtitle = stringResource(R.string.compare_synced_zoom_sub, sharedScale),
                onBack = onBack,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black.copy(alpha = 0.88f),
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                actions = {
                    if (items.size == 2) {
                        IconButton(onClick = { stackTwoVertically = !stackTwoVertically }) {
                            Icon(
                                imageVector = if (stackTwoVertically) Icons.Default.ViewColumn else Icons.Default.ViewAgenda,
                                contentDescription = stringResource(
                                    if (stackTwoVertically) {
                                        R.string.compare_layout_side_by_side
                                    } else {
                                        R.string.compare_layout_stack_vertically
                                    }
                                )
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            sharedScale = 1f
                            sharedNormOffset = Offset.Zero
                        },
                        enabled = sharedScale > 1.01f
                    ) {
                        Icon(
                            Icons.Default.RestartAlt,
                            contentDescription = stringResource(R.string.compare_reset_zoom_desc)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            when {
                items.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(R.string.compare_empty_message),
                            color = Color.White
                        )
                    }
                }
                items.size == 1 -> {
                    ComparePhotoPane(
                        item = items[0],
                        indexLabel = stringResource(R.string.compare_index_badge, 1),
                        scale = sharedScale,
                        normalizedOffset = sharedNormOffset,
                        isRecycleBinActive = isRecycleBinActive,
                        onTransform = { s, off ->
                            sharedScale = s
                            sharedNormOffset = off
                        },
                        onDelete = { onDeleteItem(items[0]) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
                items.size == 2 && !stackTwoVertically -> {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items.forEachIndexed { idx, item ->
                            ComparePhotoPane(
                                item = item,
                                indexLabel = stringResource(R.string.compare_index_badge, idx + 1),
                                scale = sharedScale,
                                normalizedOffset = sharedNormOffset,
                                isRecycleBinActive = isRecycleBinActive,
                                onTransform = { s, off ->
                                    sharedScale = s
                                    sharedNormOffset = off
                                },
                                onDelete = { onDeleteItem(item) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )
                        }
                    }
                }
                items.size == 2 && stackTwoVertically -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        items.forEachIndexed { idx, item ->
                            ComparePhotoPane(
                                item = item,
                                indexLabel = stringResource(R.string.compare_index_badge, idx + 1),
                                scale = sharedScale,
                                normalizedOffset = sharedNormOffset,
                                isRecycleBinActive = isRecycleBinActive,
                                onTransform = { s, off ->
                                    sharedScale = s
                                    sharedNormOffset = off
                                },
                                onDelete = { onDeleteItem(item) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }
                else -> {
                    // 3 or 4 photos -> 2x2 synchronized split inspector
                    val topRow = items.take(2)
                    val bottomRow = items.drop(2)
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            topRow.forEachIndexed { idx, item ->
                                ComparePhotoPane(
                                    item = item,
                                    indexLabel = stringResource(R.string.compare_index_badge, idx + 1),
                                    scale = sharedScale,
                                    normalizedOffset = sharedNormOffset,
                                    isRecycleBinActive = isRecycleBinActive,
                                    onTransform = { s, off ->
                                        sharedScale = s
                                        sharedNormOffset = off
                                    },
                                    onDelete = { onDeleteItem(item) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            bottomRow.forEachIndexed { idx, item ->
                                ComparePhotoPane(
                                    item = item,
                                    indexLabel = stringResource(R.string.compare_index_badge, idx + 3),
                                    scale = sharedScale,
                                    normalizedOffset = sharedNormOffset,
                                    isRecycleBinActive = isRecycleBinActive,
                                    onTransform = { s, off ->
                                        sharedScale = s
                                        sharedNormOffset = off
                                    },
                                    onDelete = { onDeleteItem(item) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparePhotoPane(
    item: GalleryMediaItem,
    indexLabel: String,
    scale: Float,
    normalizedOffset: Offset,
    isRecycleBinActive: Boolean,
    onTransform: (Float, Offset) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var paneSize by remember { mutableStateOf(IntSize.Zero) }
    val request = remember(item.uri, item.dateModifiedSec) {
        ImageRequest.Builder(context).data(item.uri).build()
    }

    val maxPanX = (paneSize.width * (scale - 1f) / 2f).coerceAtLeast(0f)
    val maxPanY = (paneSize.height * (scale - 1f) / 2f).coerceAtLeast(0f)
    val tx = normalizedOffset.x * maxPanX
    val ty = normalizedOffset.y * maxPanY

    Box(
        modifier = modifier
            .background(Color(0xFF101010))
            .border(0.5.dp, Color.White.copy(alpha = 0.22f))
            .clipToBounds()
            .onSizeChanged { paneSize = it }
            .pointerInput(item.id, scale, normalizedOffset) {
                detectTapGestures(
                    onDoubleTap = {
                        val next = com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine.nextDoubleTapScale(scale)
                        onTransform(next, if (next <= 1.01f) Offset.Zero else normalizedOffset)
                    }
                )
            }
            .pointerInput(item.id, paneSize) {
                var curScale = scale
                var curNorm = normalizedOffset
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    curScale = scale
                    curNorm = normalizedOffset
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val pointerCount = event.changes.count { it.pressed }
                        if (pointerCount >= 2 || curScale > 1.01f) {
                            val newScale = (curScale * zoomChange).coerceIn(1f, 6f)
                            val newMaxX = (paneSize.width * (newScale - 1f) / 2f).coerceAtLeast(1f)
                            val newMaxY = (paneSize.height * (newScale - 1f) / 2f).coerceAtLeast(1f)
                            val nextNorm = if (newScale <= 1.01f) {
                                Offset.Zero
                            } else {
                                val nextPxX = (curNorm.x * newMaxX) + panChange.x
                                val nextPxY = (curNorm.y * newMaxY) + panChange.y
                                Offset(
                                    x = (nextPxX / newMaxX).coerceIn(-1f, 1f),
                                    y = (nextPxY / newMaxY).coerceIn(-1f, 1f)
                                )
                            }
                            curScale = newScale
                            curNorm = nextNorm
                            onTransform(newScale, nextNorm)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        AsyncImage(
            model = request,
            contentDescription = item.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = tx
                    translationY = ty
                }
        )

        // Index badge (top-left)
        Surface(
            color = Color.Black.copy(alpha = 0.72f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
        ) {
            Text(
                text = indexLabel,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        // 1-Tap Delete / Trash button (top-right, 48.dp touch target)
        IconButton(
            onClick = onDelete,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(48.dp)
        ) {
            Surface(
                color = Color(0xFFD32F2F).copy(alpha = 0.88f),
                shape = CircleShape,
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = stringResource(
                            if (isRecycleBinActive) {
                                R.string.compare_trash_item_desc
                            } else {
                                R.string.compare_delete_item_desc
                            },
                            item.displayName
                        ),
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Compact metadata footer strip
        Surface(
            color = Color.Black.copy(alpha = 0.74f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = item.displayName,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaParts = buildList {
                    if (item.width > 0 && item.height > 0) add("${item.width}×${item.height}")
                    if (item.sizeBytes > 0L) add(MediaMetadataInfo.formatBytes(item.sizeBytes))
                    if (item.extension.isNotBlank()) add(item.extension.uppercase(Locale.US))
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" • "),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun QuickComparePreview() {
    _1337VideoEditorTheme {
        val sample = listOf(
            GalleryMediaItem(
                id = "1",
                mediaStoreId = 1L,
                uri = Uri.parse("content://media/external/images/media/1"),
                displayName = "IMG_BURST_001.jpg",
                mimeType = "image/jpeg",
                extension = "jpg",
                bucketId = "cam",
                bucketName = "Camera",
                relativePath = "DCIM/Camera",
                sizeBytes = 4_200_000L,
                dateModifiedSec = 1_760_000_000L,
                dateTakenMs = 1_760_000_000_000L,
                width = 4032,
                height = 3024,
                durationMs = 0L,
                isVideo = false
            ),
            GalleryMediaItem(
                id = "2",
                mediaStoreId = 2L,
                uri = Uri.parse("content://media/external/images/media/2"),
                displayName = "IMG_BURST_002.dng",
                mimeType = "image/x-adobe-dng",
                extension = "dng",
                bucketId = "cam",
                bucketName = "Camera",
                relativePath = "DCIM/Camera",
                sizeBytes = 24_500_000L,
                dateModifiedSec = 1_760_000_005L,
                dateTakenMs = 1_760_000_005_000L,
                width = 4032,
                height = 3024,
                durationMs = 0L,
                isVideo = false
            )
        )
        QuickCompareContent(
            items = sample,
            isRecycleBinActive = true,
            snackbarHostState = remember { SnackbarHostState() },
            onDeleteItem = {},
            onBack = {}
        )
    }
}
