package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.lan.GallerySection
import com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter
import com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryFolderMeta
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GallerySectionSelectorBar(
    partition: GallerySectionPartition,
    onSelectFilter: (GallerySectionFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!partition.showSectionSelectorBar) return
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = partition.effectiveFilter == GallerySectionFilter.ALL,
            onClick = { onSelectFilter(GallerySectionFilter.ALL) },
            label = {
                Text(
                    text = stringResource(R.string.gallery_section_all),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            modifier = Modifier.heightIn(min = 48.dp)
        )
        if (GallerySection.MAIN in partition.visibleSections) {
            FilterChip(
                selected = partition.effectiveFilter == GallerySectionFilter.MAIN,
                onClick = { onSelectFilter(GallerySectionFilter.MAIN) },
                label = {
                    Text(
                        text = stringResource(R.string.gallery_section_chip_main_count, partition.mainFolders.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        if (GallerySection.HIDDEN in partition.visibleSections) {
            FilterChip(
                selected = partition.effectiveFilter == GallerySectionFilter.HIDDEN,
                onClick = { onSelectFilter(GallerySectionFilter.HIDDEN) },
                label = {
                    Text(
                        text = stringResource(R.string.gallery_section_chip_hidden_count, partition.hiddenFolders.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        if (GallerySection.LAN in partition.visibleSections) {
            FilterChip(
                selected = partition.effectiveFilter == GallerySectionFilter.LAN,
                onClick = { onSelectFilter(GallerySectionFilter.LAN) },
                label = {
                    Text(
                        text = stringResource(R.string.gallery_section_chip_lan_count, partition.lanFolders.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}

@Composable
internal fun GalleryCollapsibleSectionHeader(
    section: GallerySection,
    count: Int,
    isCollapsed: Boolean,
    onToggleCollapse: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sectionTitle = stringResource(section.titleRes)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onToggleCollapse)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = sectionTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        StatusBadgeChip(
            text = pluralStringResource(R.plurals.gallery_section_folder_count, count, count)
        )
        Spacer(modifier = Modifier.weight(1f))
        Icon(
            imageVector = if (isCollapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
            contentDescription = stringResource(
                if (isCollapsed) R.string.gallery_section_expand_cd else R.string.gallery_section_collapse_cd,
                sectionTitle
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun LanFolderTopOverlayBadges(
    meta: LanGalleryFolderMeta,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = Color.Black.copy(alpha = 0.72f),
            shape = RoundedCornerShape(6.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lan,
                    contentDescription = null,
                    tint = Color(0xFF4FC3F7),
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = meta.serverBadgeText,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (meta.tieToHiddenToggle) {
            Surface(
                color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.92f),
                shape = CircleShape
            ) {
                Icon(
                    imageVector = Icons.Rounded.VisibilityOff,
                    contentDescription = stringResource(R.string.lan_gallery_badge_tied_hidden_cd),
                    tint = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier
                        .padding(4.dp)
                        .size(12.dp)
                )
            }
        }
    }
}

@Composable
internal fun LanOfflineCachedBadge(modifier: Modifier = Modifier) {
    StatusBadgeChip(
        text = stringResource(R.string.lan_gallery_badge_offline_cached),
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
        },
        modifier = modifier
    )
}

@Composable
internal fun LanOfflineRetryBadge(modifier: Modifier = Modifier) {
    StatusBadgeChip(
        text = stringResource(R.string.lan_gallery_badge_offline_retry),
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
        },
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LanFolderContextSheet(
    folder: GalleryFolder,
    onOpen: () -> Unit,
    onRevealInExplorer: () -> Unit,
    onToggleTieToHidden: (Boolean) -> Unit,
    onEditSettings: () -> Unit,
    onGenerateThumbnails: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    val meta = folder.lanMeta ?: return
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = folder.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusBadgeChip(
                    text = meta.serverBadgeText,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Lan,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                )
                if (meta.isOfflineCached) {
                    LanOfflineCachedBadge()
                }
            }
            Text(
                text = meta.albumRemotePath,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            HorizontalDivider()

            LanContextActionRow(Icons.Rounded.PhotoLibrary, stringResource(R.string.lan_gallery_card_action_open)) {
                onDismiss(); onOpen()
            }
            LanContextActionRow(Icons.Rounded.FolderOpen, stringResource(R.string.lan_gallery_card_action_reveal_explorer)) {
                onDismiss(); onRevealInExplorer()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onToggleTieToHidden(!meta.tieToHiddenToggle) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_tie_hidden_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.lan_gallery_sheet_tie_hidden_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(
                    checked = meta.tieToHiddenToggle,
                    onCheckedChange = onToggleTieToHidden
                )
            }
            LanContextActionRow(Icons.Rounded.Settings, stringResource(R.string.lan_gallery_card_action_edit_settings)) {
                onDismiss(); onEditSettings()
            }
            LanContextActionRow(Icons.Rounded.PhotoLibrary, stringResource(R.string.lan_gallery_card_action_generate_thumbs)) {
                onDismiss(); onGenerateThumbnails()
            }
            LanContextActionRow(Icons.Rounded.Refresh, stringResource(R.string.lan_gallery_card_action_refresh)) {
                onDismiss(); onRefresh()
            }
            HorizontalDivider()
            LanContextActionRow(
                icon = Icons.Rounded.DeleteOutline,
                label = stringResource(R.string.lan_gallery_card_action_remove),
                tint = MaterialTheme.colorScheme.error
            ) {
                onDismiss(); onRemove()
            }
            Spacer(modifier = Modifier.heightIn(min = 8.dp))
        }
    }
}

@Composable
private fun LanContextActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
