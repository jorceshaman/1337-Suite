package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderMediaTag

@Composable
internal fun FolderMediaTypeFilterBar(
    selectedTag: FolderMediaTag?,
    groupByMediaType: Boolean,
    onSelectTag: (FolderMediaTag?) -> Unit,
    onToggleGroupByType: () -> Unit,
    showHiddenFolders: Boolean = false,
    onToggleShowHidden: (() -> Unit)? = null,
    collapseSystemAudio: Boolean = true,
    onToggleCollapseSystemAudio: (() -> Unit)? = null,
    collapseNestedTrees: Boolean = false,
    onToggleCollapseNestedTrees: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onToggleShowHidden != null) {
            FilterChip(
                selected = showHiddenFolders,
                onClick = onToggleShowHidden,
                label = { Text(stringResource(R.string.gallery_chip_hidden_folders)) },
                leadingIcon = {
                    Icon(
                        imageVector = if (showHiddenFolders) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = stringResource(
                            if (showHiddenFolders) {
                                R.string.gallery_chip_hidden_folders_hide_desc
                            } else {
                                R.string.gallery_chip_hidden_folders_show_desc
                            }
                        ),
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        if (onToggleCollapseSystemAudio != null) {
            FilterChip(
                selected = collapseSystemAudio,
                onClick = onToggleCollapseSystemAudio,
                label = { Text(stringResource(R.string.gallery_chip_rollup_ringtones)) },
                leadingIcon = {
                    Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        if (onToggleCollapseNestedTrees != null) {
            FilterChip(
                selected = collapseNestedTrees,
                onClick = onToggleCollapseNestedTrees,
                label = { Text(stringResource(R.string.gallery_chip_rollup_subfolders)) },
                leadingIcon = {
                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        FilterChip(
            selected = groupByMediaType,
            onClick = onToggleGroupByType,
            label = { Text(stringResource(R.string.gallery_chip_group_by_type)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Category,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            },
            modifier = Modifier.heightIn(min = 48.dp)
        )

        FilterChip(
            selected = selectedTag == null,
            onClick = { onSelectTag(null) },
            label = { Text(stringResource(R.string.gallery_filter_all)) },
            modifier = Modifier.heightIn(min = 48.dp)
        )

        FolderMediaTag.entries.forEach { tag ->
            FilterChip(
                selected = selectedTag == tag,
                onClick = { onSelectTag(if (selectedTag == tag) null else tag) },
                label = { Text(stringResource(tag.labelRes)) },
                leadingIcon = {
                    Icon(
                        imageVector = folderMediaTagIcon(tag),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}
