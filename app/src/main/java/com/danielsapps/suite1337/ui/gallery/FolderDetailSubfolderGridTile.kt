package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFastScrollFormatter
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.ui.components.onSecondaryClick
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Single-column subfolder grid cell rendered inside `FolderDetailScreen`'s exact same
 * `LazyVerticalGrid` / `LazyVerticalStaggeredGrid` as media tiles when
 * `FolderDetailSubfolderLayout.TOP_GRID_TILES` is active.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderDetailSubfolderGridTile(
    folder: GalleryFolder,
    thumbnailFitMode: ThumbnailFitMode,
    targetThumbnailPx: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    val context = LocalContext.current
    val isNoCrop = thumbnailFitMode == ThumbnailFitMode.NO_CROP
    val isAudioTag = folder.mediaTag == FolderMediaTag.MUSIC ||
        folder.mediaTag == FolderMediaTag.KEYGEN_TRACKERS ||
        folder.mediaTag == FolderMediaTag.AUDIOBOOKS
    val useExplorerLoader = folder.explorerThumbRequest != null && explorerThumbnailImageLoader != null
    val hasLocalCover = !folder.isLanFolder && folder.coverUri != Uri.EMPTY && folder.coverUri.scheme != null

    val coverRequest = remember(
        folder.coverUri,
        folder.latestModifiedSec,
        folder.explorerThumbRequest,
        targetThumbnailPx,
        useExplorerLoader,
        hasLocalCover
    ) {
        when {
            useExplorerLoader -> ImageRequest.Builder(context)
                .data(folder.explorerThumbRequest)
                .size(targetThumbnailPx, targetThumbnailPx)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            hasLocalCover -> ImageRequest.Builder(context)
                .data(folder.coverCoilModel)
                .size(targetThumbnailPx, targetThumbnailPx)
                .build()
            else -> null
        }
    }

    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .onSecondaryClick(onRightClick = onLongClick)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        when {
            isAudioTag && !folder.coverIsVideo && !folder.hasCustomCover && hasLocalCover -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (folder.mediaTag == FolderMediaTag.KEYGEN_TRACKERS) {
                            Icons.Default.MusicNote
                        } else {
                            Icons.Default.AudioFile
                        },
                        contentDescription = folder.displayName,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(36.dp)
                    )
                }
            }
            useExplorerLoader && coverRequest != null -> {
                AsyncImage(
                    model = coverRequest,
                    imageLoader = explorerThumbnailImageLoader,
                    contentDescription = folder.displayName,
                    contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            coverRequest != null -> {
                AsyncImage(
                    model = coverRequest,
                    contentDescription = folder.displayName,
                    contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Folder,
                        contentDescription = folder.displayName,
                        tint = Color(0xFF29B6F6),
                        modifier = Modifier.size(40.dp)
                    )
                }
            }
        }

        // Top-left folder badge + optional hidden/LAN indicator
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = null,
                    tint = Color(0xFF29B6F6),
                    modifier = Modifier
                        .padding(3.dp)
                        .size(13.dp)
                )
            }
            if (folder.isHiddenFolder || folder.hasNomedia) {
                NomediaBadge()
            }
        }

        // Top-right count pill (media count or folded subfolder count)
        val lanMeta = folder.lanMeta
        val showSubfolderCount = folder.itemCount == 0 && (lanMeta?.childSubfolderCount ?: 0) > 0
        if (folder.itemCount > 0 || showSubfolderCount) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
            ) {
                Text(
                    text = if (showSubfolderCount) {
                        pluralStringResource(
                            R.plurals.gallery_subfolders_count,
                            lanMeta!!.childSubfolderCount,
                            lanMeta.childSubfolderCount
                        )
                    } else {
                        "${folder.itemCount}"
                    },
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }

        // Bottom scrim + title (maxLines = 2)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                    )
                )
                .padding(horizontal = 6.dp, vertical = 5.dp)
        ) {
            Text(
                text = folder.displayName,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalSubfolderActionsSheet(
    folder: GalleryFolder,
    onOpen: () -> Unit,
    onTogglePin: (() -> Unit)?,
    onRevealInExplorer: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            SubfolderSheetActionRow(
                icon = Icons.Default.Folder,
                label = stringResource(R.string.gallery_subfolder_action_open),
                onClick = { onDismiss(); onOpen() }
            )
            if (onTogglePin != null) {
                SubfolderSheetActionRow(
                    icon = Icons.Default.PushPin,
                    label = stringResource(
                        if (folder.isPinned) R.string.folder_action_unpin_folder
                        else R.string.folder_action_pin_to_top
                    ),
                    onClick = { onDismiss(); onTogglePin() }
                )
            }
            if (onRevealInExplorer != null) {
                SubfolderSheetActionRow(
                    icon = Icons.Default.FolderOpen,
                    label = stringResource(R.string.gallery_options_reveal_explorer),
                    onClick = { onDismiss(); onRevealInExplorer() }
                )
            }
        }
    }
}

@Composable
private fun SubfolderSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun MediaTileWithFavoriteOverlay(
    item: GalleryMediaItem,
    isSelected: Boolean,
    isFavorite: Boolean,
    selectionMode: Boolean,
    thumbnailFitMode: ThumbnailFitMode,
    targetThumbnailPx: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    Box {
        GalleryMediaTile(
            item = item,
            isSelected = isSelected,
            selectionMode = selectionMode,
            thumbnailFitMode = thumbnailFitMode,
            targetThumbnailPx = targetThumbnailPx,
            onClick = onClick,
            onLongClick = onLongClick,
            explorerThumbnailImageLoader = explorerThumbnailImageLoader
        )
        if (isFavorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    .padding(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = stringResource(R.string.gallery_action_favorite),
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

internal fun formatFastScrollPillLabel(
    context: Context,
    item: GalleryMediaItem,
    sortOption: GallerySortOption
): String = GalleryFastScrollFormatter.formatMediaPillLabel(
    item = item,
    option = sortOption,
    unknownLabel = context.getString(R.string.common_unknown)
)

internal fun formatMediaDayHeader(
    context: Context,
    item: GalleryMediaItem,
    sortOption: GallerySortOption = GallerySortOption.DATE_TAKEN_DESC
): String {
    val epochMs = GallerySortComparators.effectiveDateMsForSort(item, sortOption)
    if (epochMs <= 0L) return context.getString(R.string.gallery_date_unknown)

    val todayCal = Calendar.getInstance()
    val itemCal = Calendar.getInstance().apply { timeInMillis = epochMs }

    val sameYear = todayCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)
    val dayDiff = todayCal.get(Calendar.DAY_OF_YEAR) - itemCal.get(Calendar.DAY_OF_YEAR)

    return when {
        sameYear && dayDiff == 0 -> context.getString(R.string.gallery_date_today)
        sameYear && dayDiff == 1 -> context.getString(R.string.gallery_date_yesterday)
        sameYear -> SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(epochMs))
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(epochMs))
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MediaThumbnailGridPreview() {
    val nowSec = System.currentTimeMillis() / 1000L
    val sampleItems = listOf(
        GalleryMediaItem(
            id = "v1",
            mediaStoreId = 1L,
            uri = Uri.EMPTY,
            displayName = "vacation_4k.mp4",
            mimeType = "video/mp4",
            extension = "mp4",
            sizeBytes = 64_200_000L,
            width = 3840,
            height = 2160,
            durationMs = 95_000L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b1",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            isVideo = true,
            isHiddenFile = false,
            mediaFamily = MediaFamily.VIDEO
        ),
        GalleryMediaItem(
            id = "p1",
            mediaStoreId = 2L,
            uri = Uri.EMPTY,
            displayName = "raw_shot.dng",
            mimeType = "image/x-adobe-dng",
            extension = "dng",
            sizeBytes = 24_000_000L,
            width = 4000,
            height = 3000,
            durationMs = 0L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b1",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.IMAGE
        ),
        GalleryMediaItem(
            id = "a1",
            mediaStoreId = 3L,
            uri = Uri.EMPTY,
            displayName = "keygen.xm",
            mimeType = "audio/x-xm",
            extension = "xm",
            sizeBytes = 240_000L,
            width = 0,
            height = 0,
            durationMs = 180_000L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b2",
            bucketName = "Trackers",
            relativePath = "Music/Trackers/",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.TRACKER
        )
    )
    _1337VideoEditorTheme {
        MediaThumbnailGrid(
            items = sampleItems,
            gridColumns = 3,
            selectedIds = setOf("v1"),
            selectionMode = true,
            groupedByDay = true,
            onPinchColumns = {},
            onItemClick = {},
            onItemLongClick = {}
        )
    }
}
