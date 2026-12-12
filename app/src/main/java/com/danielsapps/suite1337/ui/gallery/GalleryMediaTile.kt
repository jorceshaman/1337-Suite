package com.danielsapps.suite1337.ui.gallery

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryMediaTile(
    item: GalleryMediaItem,
    isSelected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    targetThumbnailPx: Int = 360,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    val context = LocalContext.current
    val useExplorerLoader = item.explorerThumbRequest != null && explorerThumbnailImageLoader != null
    val request = remember(item.uri, item.dateModifiedSec, item.explorerThumbRequest, targetThumbnailPx, useExplorerLoader) {
        if (useExplorerLoader) {
            ImageRequest.Builder(context)
                .data(item.explorerThumbRequest)
                .size(targetThumbnailPx, targetThumbnailPx)
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                .crossfade(true)
                .build()
        } else {
            ImageRequest.Builder(context)
                .data(item.coilModel)
                .size(targetThumbnailPx, targetThumbnailPx)
                .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                .crossfade(true)
                .build()
        }
    }
    val isNoCrop = thumbnailFitMode == ThumbnailFitMode.NO_CROP
    val tileAspectRatio = if (isNoCrop && !item.isAudio) {
        GalleryGridSizing.resolveNoCropAspectRatio(item.width, item.height)
    } else {
        1f
    }
    val containerColor = if (isNoCrop) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .aspectRatio(tileAspectRatio)
            .clip(shape)
            .background(containerColor)
            .then(
                if (isSelected) {
                    Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape)
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        if (item.isAudio) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = if (item.isTrackerOrMidi) Icons.Default.MusicNote else Icons.Default.AudioFile,
                    contentDescription = item.displayName,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(30.dp)
                )
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        } else if (useExplorerLoader) {
            AsyncImage(
                model = request,
                imageLoader = explorerThumbnailImageLoader,
                contentDescription = item.displayName,
                contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            AsyncImage(
                model = request,
                contentDescription = item.displayName,
                contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
            )
        }

        // Top-Left is strictly reserved for the selection indicator (free in normal browsing)
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary
                        else Color.Black.copy(alpha = 0.50f)
                    )
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = stringResource(
                        if (isSelected) {
                            R.string.gallery_action_selected_desc
                        } else {
                            R.string.gallery_action_not_selected_desc
                        }
                    ),
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        val density = LocalDensity.current
        // Scale micro-overlay badges up gently for accessibility without letting 2.0x text collide across a 1:1 thumbnail
        val badgeFontSize = (9f * density.fontScale.coerceAtMost(1.25f) / density.fontScale.coerceAtLeast(1f)).sp
        val badgeLineHeight = (11f * density.fontScale.coerceAtMost(1.25f) / density.fontScale.coerceAtLeast(1f)).sp

        // Top-Right badge:
        // - For videos: short-edge resolution badge (16K, 8K, 4K, 2K, 1080p, 720p, 480p, 360p)
        //   falling back to container format badge if resolution is unavailable
        // - For images & audio: exotic/RAW/container format badge (RAW, DNG, JXL, PSD, QOI, XM, MID...)
        val topRightBadge = remember(item.isVideo, item.width, item.height, item.formatBadge) {
            if (item.isVideo) {
                formatVideoResolutionBadge(item.width, item.height) ?: item.formatBadge
            } else {
                item.formatBadge
            }
        }
        if (topRightBadge != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
            ) {
                Text(
                    text = topRightBadge,
                    color = Color.White,
                    fontSize = badgeFontSize,
                    lineHeight = badgeLineHeight,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }

        // Bottom corner badges in a shared Row so Bottom-Left (file size) and Bottom-Right (duration)
        // can never overlap horizontally even on compact grids or large accessibility font scales.
        val showSizeBadge = (item.isVideo || item.isAudio) && item.sizeBytes > 0L
        val showDurationBadge = item.isVideo || (item.isAudio && item.durationMs > 0L)
        if (showSizeBadge || showDurationBadge) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showSizeBadge) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(4.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Text(
                            text = formatCompactFileSize(item.sizeBytes),
                            color = Color.White,
                            fontSize = badgeFontSize,
                            lineHeight = badgeLineHeight,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }

                if (showSizeBadge && showDurationBadge) {
                    Spacer(Modifier.width(4.dp))
                }

                if (showDurationBadge) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            if (item.isVideo) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                            if (item.durationMs > 0L) {
                                Text(
                                    text = formatShortDuration(item.durationMs),
                                    color = Color.White,
                                    fontSize = badgeFontSize,
                                    lineHeight = badgeLineHeight,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Classifies a video's short-edge resolution into a crisp corner badge:
 * `>= 8640` -> `16K`, `>= 4320` -> `8K`, `>= 2160` -> `4K`, `>= 1440` -> `2K`,
 * `>= 1080` -> `1080p`, `>= 720` -> `720p`, `>= 480` -> `480p`, `> 0` -> `360p`.
 */
fun formatVideoResolutionBadge(width: Int, height: Int): String? {
    val shortEdge = when {
        width > 0 && height > 0 -> minOf(width, height)
        width > 0 -> width
        height > 0 -> height
        else -> return null
    }
    return when {
        shortEdge >= 8640 -> "16K"
        shortEdge >= 4320 -> "8K"
        shortEdge >= 2160 -> "4K"
        shortEdge >= 1440 -> "2K"
        shortEdge >= 1080 -> "1080p"
        shortEdge >= 720 -> "720p"
        shortEdge >= 480 -> "480p"
        shortEdge > 0 -> "360p"
        else -> null
    }
}

fun formatCompactFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
    val mb = kb / 1024.0
    if (mb < 1024.0) {
        return if (mb >= 100.0) String.format(Locale.US, "%.0f MB", mb)
        else String.format(Locale.US, "%.1f MB", mb)
    }
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.1f GB", gb)
}

fun formatShortDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun GalleryMediaTilePreview() {
    _1337VideoEditorTheme {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(8.dp)
        ) {
            GalleryMediaTile(
                item = GalleryMediaItem(
                    id = "vid_1",
                    mediaStoreId = 1L,
                    uri = Uri.EMPTY,
                    displayName = "clip_4k.mp4",
                    mimeType = "video/mp4",
                    extension = "mp4",
                    sizeBytes = 148_900_000L,
                    width = 3840,
                    height = 2160,
                    durationMs = 125_000L,
                    dateModifiedSec = 1_700_000_000L,
                    dateTakenMs = 1_700_000_000_000L,
                    bucketId = "camera",
                    bucketName = "Camera",
                    relativePath = "DCIM/Camera/",
                    isVideo = true,
                    isHiddenFile = false,
                    mediaFamily = MediaFamily.VIDEO
                ),
                isSelected = true,
                selectionMode = true,
                onClick = {},
                onLongClick = {},
                modifier = Modifier.width(110.dp)
            )
            GalleryMediaTile(
                item = GalleryMediaItem(
                    id = "trk_1",
                    mediaStoreId = null,
                    uri = Uri.EMPTY,
                    displayName = "razor1911.xm",
                    mimeType = "audio/x-xm",
                    extension = "xm",
                    sizeBytes = 512_000L,
                    width = 0,
                    height = 0,
                    durationMs = 192_000L,
                    dateModifiedSec = 1_700_000_000L,
                    dateTakenMs = 1_700_000_000_000L,
                    bucketId = "mods",
                    bucketName = "Keygens",
                    relativePath = "Music/Keygens/",
                    isVideo = false,
                    isHiddenFile = false,
                    mediaFamily = MediaFamily.TRACKER
                ),
                isSelected = false,
                selectionMode = false,
                onClick = {},
                onLongClick = {},
                modifier = Modifier.width(110.dp)
            )
        }
    }
}
