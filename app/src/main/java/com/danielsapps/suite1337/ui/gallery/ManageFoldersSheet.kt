package com.danielsapps.suite1337.ui.gallery

import com.danielsapps.suite1337.ui.components.StatusChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryPreferencesState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageFoldersSheet(
    allFolders: List<GalleryFolder>,
    preferences: GalleryPreferencesState,
    onSetFilterMode: (FolderFilterMode) -> Unit,
    onSetShowHiddenFolders: (Boolean) -> Unit,
    onToggleFolderVisible: (bucketId: String, visible: Boolean) -> Unit,
    onResetFilters: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.55f).dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.folder_manage_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                TextButton(
                    onClick = onResetFilters,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.folder_manage_reset_all))
                }
            }

            // Filter Mode: Exclude Mode vs Include-Only Mode
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FolderFilterMode.entries.forEach { mode ->
                    FilterChip(
                        selected = preferences.filterMode == mode,
                        onClick = { onSetFilterMode(mode) },
                        label = {
                            Text(
                                text = stringResource(mode.labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    )
                }
            }

            Text(
                text = stringResource(
                    when (preferences.filterMode) {
                        FolderFilterMode.EXCLUDE_MODE -> R.string.folder_manage_exclude_hint
                        FolderFilterMode.INCLUDE_ONLY_MODE -> R.string.folder_manage_include_hint
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Hidden (.nomedia) folders toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.folder_manage_show_hidden_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.folder_manage_show_hidden_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                SuiteSwitch(
                    checked = preferences.showHiddenFolders,
                    onCheckedChange = onSetShowHiddenFolders
                )
            }

            HorizontalDivider()

            if (allFolders.isEmpty()) {
                Text(
                    text = stringResource(R.string.folder_manage_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxListHeight),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(allFolders, key = { it.bucketId }) { folder ->
                        val isEnabled = when (preferences.filterMode) {
                            FolderFilterMode.EXCLUDE_MODE -> folder.bucketId !in preferences.excludedBucketIds
                            FolderFilterMode.INCLUDE_ONLY_MODE -> folder.bucketId in preferences.includedBucketIds
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AsyncImage(
                                model = folder.coverUri,
                                contentDescription = folder.displayName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = folder.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (folder.isHiddenFolder) {
                                        StatusChip(
                                            label = {
                                                Text(
                                                    stringResource(R.string.gallery_badge_hidden),
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(
                                        R.string.folder_manage_row_sub,
                                        pluralStringResource(R.plurals.gallery_items_count, folder.itemCount, folder.itemCount),
                                        folder.relativePath.ifBlank {
                                            stringResource(R.string.gallery_shared_storage_fallback)
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            SuiteSwitch(
                                checked = isEnabled,
                                onCheckedChange = { checked ->
                                    onToggleFolderVisible(folder.bucketId, checked)
                                }
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
