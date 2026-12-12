package com.danielsapps.suite1337.ui.gallery

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.danielsapps.suite1337.ui.components.onSecondaryClick
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.gallery.resolveAllTagsLabel
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme

@Composable
internal fun FoldersGridContent(
    folders: List<GalleryFolder>,
    folderGridColumns: Int,
    thumbnailFitMode: ThumbnailFitMode,
    onPinchColumns: (Int) -> Unit,
    groupByMediaType: Boolean,
    selectedFolderIds: Set<String>,
    folderSelectionMode: Boolean,
    showHiddenEnabled: Boolean,
    hiddenLockedByPrivacy: Boolean,
    onUnlockHidden: () -> Unit,
    onOpenFolder: (bucketId: String, folderName: String) -> Unit,
    onLongPressFolder: (GalleryFolder) -> Unit,
    onOpenManageFolders: () -> Unit,
    sectionPartition: com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition? = null,
    collapsedSections: Set<com.danielsapps.suite1337.core.gallery.lan.GallerySection> = emptySet(),
    onSelectSectionFilter: (com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter) -> Unit = {},
    onToggleSectionCollapsed: (com.danielsapps.suite1337.core.gallery.lan.GallerySection) -> Unit = {},
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onLanFolderContextAction: (GalleryFolder) -> Unit = onLongPressFolder
) {
    if (folders.isEmpty() && !hiddenLockedByPrivacy) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.FolderOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.gallery_empty_folders_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.gallery_empty_folders_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextButton(onClick = onOpenManageFolders) {
                Text(stringResource(R.string.gallery_manage_folders_button))
            }
        }
        return
    }

    val groupedSections = remember(folders, groupByMediaType) {
        if (!groupByMediaType) {
            emptyList()
        } else {
            val pinned = folders.filter { it.isVirtualFavorites || it.isPinned }
            val unpinned = folders.filterNot { it.isVirtualFavorites || it.isPinned }
            buildList {
                if (pinned.isNotEmpty()) {
                    add(R.string.gallery_section_favorites_pinned to pinned)
                }
                FolderMediaTag.entries.forEach { tag ->
                    val matching = unpinned.filter { it.mediaTag == tag }
                    if (matching.isNotEmpty()) {
                        add(tag.labelRes to matching)
                    }
                }
            }
        }
    }

    val clampedCols = GalleryGridSizing.clampFolderColumns(folderGridColumns)
    val density = LocalDensity.current
    val spacingDp = if (clampedCols >= 4) 6.dp else 12.dp
    val compactMode = clampedCols >= 4
    val foldersScopeKey = "gallery:folders"
    val foldersGridState = rememberViewerReturnLazyGridState(foldersScopeKey, folders.size)
    val openFolderWithScrollSave: (GalleryFolder) -> Unit = { folder ->
        if (!folderSelectionMode) foldersGridState.recordGalleryViewerOpen(foldersScopeKey, folder.bucketId)
        onOpenFolder(folder.bucketId, folder.displayName)
    }

    val activePartition = sectionPartition ?: com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartitioner.partition(
        localFolders = folders,
        visibleLanFolders = emptyList(),
        effectiveHiddenUnlocked = showHiddenEnabled && !hiddenLockedByPrivacy,
        activeFilter = com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL
    )

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        if (activePartition.showSectionSelectorBar) {
            GallerySectionSelectorBar(
                partition = activePartition,
                onSelectFilter = onSelectSectionFilter
            )
        }
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val spacingPx = with(density) { spacingDp.roundToPx() }
            val paddingPx = with(density) { 24.dp.roundToPx() }
            val containerWidthPx = with(density) { maxWidth.roundToPx() } - paddingPx
            val targetThumbnailPx = remember(containerWidthPx, clampedCols, spacingPx, thumbnailFitMode) {
                GalleryGridSizing.computeTargetThumbnailPx(containerWidthPx, clampedCols, spacingPx, thumbnailFitMode)
            }
            LazyVerticalGrid(
                state = foldersGridState,
                columns = GridCells.Fixed(clampedCols),
                modifier = Modifier.fillMaxSize().pinchToZoomGridColumns(clampedCols, GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS, GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS, onPinchColumns),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(spacingDp),
                verticalArrangement = Arrangement.spacedBy(spacingDp)
            ) {
            if (hiddenLockedByPrivacy) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        onClick = onUnlockHidden,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.gallery_hidden_locked_banner),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            } else if (showHiddenEnabled) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.gallery_hidden_unlocked_banner),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            if (activePartition.effectiveFilter != com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL) {
                val filteredList = activePartition.filteredFolders
                items(filteredList, key = { "flt_${it.bucketId}" }) { folder ->
                    FolderCard(
                        folder = folder,
                        isSelected = folder.bucketId in selectedFolderIds,
                        selectionMode = folderSelectionMode,
                        thumbnailFitMode = thumbnailFitMode,
                        targetThumbnailPx = targetThumbnailPx,
                        compactMode = compactMode,
                        onClick = { openFolderWithScrollSave(folder) },
                        onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                        onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                        explorerThumbnailImageLoader = explorerThumbnailImageLoader
                    )
                }
            } else if (activePartition.visibleSections.size >= 2) {
                activePartition.visibleSections.forEach { section ->
                    val sectionFolders = activePartition.foldersFor(section)
                    val isCollapsed = section in collapsedSections
                    item(
                        key = "gsec_${section.name}",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        GalleryCollapsibleSectionHeader(
                            section = section,
                            count = sectionFolders.size,
                            isCollapsed = isCollapsed,
                            onToggleCollapse = { onToggleSectionCollapsed(section) }
                        )
                    }
                    if (!isCollapsed) {
                        items(sectionFolders, key = { "card:${section.name}:${it.bucketId}" }) { folder ->
                            FolderCard(
                                folder = folder,
                                isSelected = folder.bucketId in selectedFolderIds,
                                selectionMode = folderSelectionMode,
                                thumbnailFitMode = thumbnailFitMode,
                                targetThumbnailPx = targetThumbnailPx,
                                compactMode = compactMode,
                                onClick = { openFolderWithScrollSave(folder) },
                                onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader
                            )
                        }
                    }
                }
            } else if (groupByMediaType) {
                groupedSections.forEach { (sectionLabelRes, sectionFolders) ->
                    item(
                        key = "sec_$sectionLabelRes",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        Text(
                            text = stringResource(
                                R.string.gallery_section_header_count,
                                stringResource(sectionLabelRes),
                                sectionFolders.size
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                        )
                    }
                    items(sectionFolders, key = { it.bucketId }) { folder ->
                        FolderCard(
                            folder = folder,
                            isSelected = folder.bucketId in selectedFolderIds,
                            selectionMode = folderSelectionMode,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            compactMode = compactMode,
                            onClick = { openFolderWithScrollSave(folder) },
                            onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
            } else {
                items(activePartition.mainFolders.ifEmpty { folders }, key = { it.bucketId }) { folder ->
                    FolderCard(
                        folder = folder,
                        isSelected = folder.bucketId in selectedFolderIds,
                        selectionMode = folderSelectionMode,
                        thumbnailFitMode = thumbnailFitMode,
                        targetThumbnailPx = targetThumbnailPx,
                        compactMode = compactMode,
                        onClick = { openFolderWithScrollSave(folder) },
                        onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                        onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                        explorerThumbnailImageLoader = explorerThumbnailImageLoader
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun NomediaBadge() {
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
                                    text = "${folder.memberBucketIds.size + if (folder.ownsDirectMedia) 1 else 0}",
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
                    } else if (folder.lanMeta != null) {
                        LanFolderTopOverlayBadges(meta = folder.lanMeta)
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
                            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    Spacer(Modifier.size(6.dp))

                    Surface(
                        color = Color.Black.copy(alpha = 0.70f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "${folder.itemCount}",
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
                    if (folder.lanMeta?.isOfflineCached == true) {
                        Spacer(modifier = Modifier.height(4.dp))
                        LanOfflineCachedBadge()
                    } else {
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

@Composable
internal fun AllMediaTimelineContent(
    items: List<GalleryMediaItem>,
    activeFilter: GalleryMediaFilter,
    gridColumns: Int,
    thumbnailFitMode: ThumbnailFitMode,
    sortOption: GallerySortOption,
    favoriteUris: Set<String>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    onSelectFilter: (GalleryMediaFilter) -> Unit,
    onCycleColumns: () -> Unit,
    onPinchColumns: (Int) -> Unit,
    onItemClick: (GalleryMediaItem) -> Unit,
    onItemLongClick: (GalleryMediaItem) -> Unit,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GalleryMediaFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = { Text(stringResource(filter.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        MediaThumbnailGrid(
            items = items,
            gridColumns = gridColumns,
            selectedIds = selectedIds,
            selectionMode = selectionMode,
            groupedByDay = true,
            sortOption = sortOption,
            favoriteUris = favoriteUris,
            thumbnailFitMode = thumbnailFitMode,
            emptyMessage = stringResource(R.string.gallery_empty_media_files),
            onPinchColumns = onPinchColumns,
            onItemClick = onItemClick,
            onItemLongClick = onItemLongClick,
            modifier = Modifier.weight(1f),
            scrollScopeKey = "gallery:all_media",
            explorerThumbnailImageLoader = explorerThumbnailImageLoader
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun FolderFilterBarAndCardPreviewLargeFont() {
    val sampleFolder = GalleryFolder(
        bucketId = "b1",
        displayName = "Keygen Chiptune Archive",
        relativePath = "Music/Trackers/",
        coverUri = Uri.EMPTY,
        coverIsVideo = false,
        itemCount = 42,
        latestModifiedSec = 1_760_000_000L,
        mediaTag = FolderMediaTag.KEYGEN_TRACKERS,
        isManualTag = true,
        mediaTags = setOf(FolderMediaTag.KEYGEN_TRACKERS, FolderMediaTag.MUSIC),
        isPinned = true,
        isProtected = true
    )
    _1337VideoEditorTheme {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FolderMediaTypeFilterBar(
                selectedTag = FolderMediaTag.KEYGEN_TRACKERS,
                groupByMediaType = true,
                onSelectTag = {},
                onToggleGroupByType = {}
            )
            FolderCard(
                folder = sampleFolder,
                isSelected = true,
                selectionMode = true,
                onClick = {},
                onLongClick = {}
            )
        }
    }
}
