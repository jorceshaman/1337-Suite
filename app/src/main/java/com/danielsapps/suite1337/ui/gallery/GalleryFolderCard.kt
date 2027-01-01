package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.gallery.resolveAllTagsLabel
import com.danielsapps.suite1337.ui.components.onSecondaryClick

/**
 * Pure-Kotlin inset split policy ensuring `Scaffold` top padding is consumed strictly once on the
 * outer body container and never duplicated inside inner grid `contentPadding`.
 */
data class GalleryContentInsetSpec(
    val outerTopPaddingDp: Float,
    val gridTopContentPaddingDp: Float,
    val gridBottomContentPaddingDp: Float
)

object GalleryScaffoldInsetPolicy {
    const val DEFAULT_GRID_TOP_DP = 8f
    const val DEFAULT_GRID_BOTTOM_DP = 12f

    fun compute(
        scaffoldTopDp: Float,
        scaffoldBottomDp: Float,
        baseGridTopDp: Float = DEFAULT_GRID_TOP_DP,
        baseGridBottomDp: Float = DEFAULT_GRID_BOTTOM_DP
    ): GalleryContentInsetSpec = GalleryContentInsetSpec(
        outerTopPaddingDp = scaffoldTopDp.coerceAtLeast(0f),
        gridTopContentPaddingDp = baseGridTopDp.coerceAtLeast(0f),
        gridBottomContentPaddingDp = scaffoldBottomDp.coerceAtLeast(0f) + baseGridBottomDp.coerceAtLeast(0f)
    )
}

@Composable
internal fun NomediaBadge() {
    Surface(
        color = MaterialTheme.colorScheme.tertiary,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = stringResource(R.string.gallery_badge_hidden),
            color = MaterialTheme.colorScheme.onTertiary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderCard(
    folder: GalleryFolder,
    isSelected: Boolean = false,
    selectionMode: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    targetThumbnailPx: Int = 448,
    compactMode: Boolean = false,
    onSecondaryClick: (() -> Unit)? = null,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    val context = LocalContext.current
    val isAudioTag = folder.mediaTag == FolderMediaTag.MUSIC ||
        folder.mediaTag == FolderMediaTag.KEYGEN_TRACKERS ||
        folder.mediaTag == FolderMediaTag.AUDIOBOOKS
    val isNoCrop = thumbnailFitMode == ThumbnailFitMode.NO_CROP
    val useExplorerLoader = folder.explorerThumbRequest != null && explorerThumbnailImageLoader != null
    val coverRequest = remember(folder.coverUri, folder.latestModifiedSec, folder.explorerThumbRequest, targetThumbnailPx, useExplorerLoader) {
        if (useExplorerLoader) {
            ImageRequest.Builder(context)
                .data(folder.explorerThumbRequest)
                .size(targetThumbnailPx, targetThumbnailPx)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
        } else {
            ImageRequest.Builder(context)
                .data(folder.coverCoilModel)
                .size(targetThumbnailPx, targetThumbnailPx)
                .build()
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .let { base ->
                if (onSecondaryClick != null) base.onSecondaryClick(onRightClick = onSecondaryClick) else base
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        shape = RoundedCornerShape(14.dp),
        border = if (isSelected) BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.15f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            ) {
                if (isAudioTag && !folder.coverIsVideo && !folder.hasCustomCover && folder.coverUri.scheme != null) {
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
                            modifier = Modifier.size(44.dp)
                        )
                    }
                } else if (folder.isLanFolder && folder.explorerThumbRequest == null) {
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
                            modifier = Modifier.size(44.dp)
                        )
                    }
                } else if (useExplorerLoader) {
                    AsyncImage(
                        model = coverRequest,
                        imageLoader = explorerThumbnailImageLoader,
                        contentDescription = folder.displayName,
                        contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    AsyncImage(
                        model = coverRequest,
                        contentDescription = folder.displayName,
                        contentScale = if (isNoCrop) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                            )
                        )
                )

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectionMode && !folder.isVirtualFavorites) {
                        Surface(
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.55f),
                            shape = CircleShape,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = stringResource(R.string.gallery_action_selected_desc),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (folder.isVirtualFavorites) {
                        Surface(
                            color = Color(0xFFD32F2F),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Favorite,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = stringResource(R.string.gallery_favorites_album_name),
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else if (folder.lanMeta != null) {
                        LanFolderTopOverlayBadges(meta = folder.lanMeta)
                        if (folder.groupedSubfolderCount > 0) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondary,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.gallery_grouped_subfolders_badge, folder.groupedSubfolderCount),
                                    color = MaterialTheme.colorScheme.onSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                    } else if (folder.isRollupParent) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondary,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondary,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = if (folder.groupedSubfolderCount > 0) {
                                        stringResource(R.string.gallery_grouped_subfolders_badge, folder.groupedSubfolderCount)
                                    } else {
                                        "${folder.memberBucketIds.size + if (folder.ownsDirectMedia) 1 else 0}"
                                    },
                                    color = MaterialTheme.colorScheme.onSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                        if (folder.hasNomedia || folder.isHiddenFolder) {
                            NomediaBadge()
                        }
                    } else if (folder.isHiddenFolder || folder.hasNomedia) {
                        NomediaBadge()
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (folder.isPinned && !folder.isVirtualFavorites) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.62f),
                            shape = CircleShape
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = stringResource(R.string.gallery_pin_desc),
                                tint = Color(0xFFFFD54F),
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(13.dp)
                            )
                        }
                    }
                    if (folder.isProtected) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.62f),
                            shape = CircleShape
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = stringResource(R.string.gallery_protected_dup_desc),
                                tint = Color(0xFF81C784),
                                modifier = Modifier
                                    .padding(4.dp)
                                    .size(13.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = if (folder.isManualTag) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)
                        else Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Text(
                            text = folder.resolveAllTagsLabel(),
                            color = if (folder.isManualTag) MaterialTheme.colorScheme.onPrimaryContainer else Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    val lanMeta = folder.lanMeta
                    val showSubfolderCount = lanMeta != null && folder.itemCount == 0 && lanMeta.childSubfolderCount > 0
                    val hideEmptyErrorBadge = lanMeta != null && lanMeta.hasSyncError && folder.itemCount == 0 && !showSubfolderCount
                    if (!hideEmptyErrorBadge) {
                        Spacer(Modifier.size(6.dp))
                        Surface(
                            color = Color.Black.copy(alpha = 0.70f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = if (showSubfolderCount) {
                                    pluralStringResource(
                                        R.plurals.gallery_subfolders_count,
                                        lanMeta.childSubfolderCount,
                                        lanMeta.childSubfolderCount
                                    )
                                } else {
                                    "${folder.itemCount}"
                                },
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.padding(
                    horizontal = if (compactMode) 6.dp else 12.dp,
                    vertical = if (compactMode) 6.dp else 10.dp
                )
            ) {
                Text(
                    text = folder.displayName,
                    style = if (compactMode) MaterialTheme.typography.labelSmall else MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!compactMode) {
                    val lanMeta = folder.lanMeta
                    when {
                        lanMeta?.hasSyncError == true && folder.itemCount == 0 -> {
                            Spacer(modifier = Modifier.height(4.dp))
                            LanOfflineRetryBadge()
                        }
                        lanMeta?.isOfflineCached == true -> {
                            Spacer(modifier = Modifier.height(4.dp))
                            LanOfflineCachedBadge()
                        }
                        else -> {
                            Text(
                                text = folder.relativePath.trimEnd('/').ifBlank { stringResource(R.string.gallery_device_storage_fallback) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
