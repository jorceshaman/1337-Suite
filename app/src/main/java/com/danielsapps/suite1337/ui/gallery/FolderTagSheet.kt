package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Style
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme

/**
 * Reusable modal bottom sheet for assigning, overriding, or combining one or more
 * [FolderMediaTag]s on a single folder or a multi-selected batch of folders.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderTagSheet(
    title: String,
    subtitle: String,
    initialTags: Set<FolderMediaTag>,
    isManualInitially: Boolean,
    onApplyTags: (Set<FolderMediaTag>) -> Unit,
    onResetToAuto: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        FolderTagSheetContent(
            title = title,
            subtitle = subtitle,
            initialTags = initialTags,
            isManualInitially = isManualInitially,
            onApplyTags = onApplyTags,
            onResetToAuto = onResetToAuto,
            onDismiss = onDismiss
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FolderTagSheetContent(
    title: String,
    subtitle: String,
    initialTags: Set<FolderMediaTag>,
    isManualInitially: Boolean,
    onApplyTags: (Set<FolderMediaTag>) -> Unit,
    onResetToAuto: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTags by remember(initialTags) {
        mutableStateOf(initialTags.toSet())
    }
    val previewMode = remember(selectedTags) {
        if (selectedTags.isEmpty()) {
            FolderLaunchMode.STANDARD
        } else {
            FolderMediaClassifier.resolveLaunchMode(selectedTags)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = stringResource(R.string.folder_tag_sheet_prompt),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FolderMediaTag.entries.forEach { tag ->
                val selected = tag in selectedTags
                FilterChip(
                    selected = selected,
                    onClick = {
                        selectedTags = if (selected) {
                            selectedTags - tag
                        } else {
                            selectedTags + tag
                        }
                    },
                    label = {
                        Text(text = stringResource(tag.labelRes))
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (selected) Icons.Default.Check else folderMediaTagIcon(tag),
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Launch behavior preview banner so users understand Audiobook Resume vs Music Playlist behavior
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = when (previewMode) {
                        FolderLaunchMode.AUDIOBOOK_RESUME -> Icons.Default.Headphones
                        FolderLaunchMode.MUSIC_PLAYLIST -> Icons.AutoMirrored.Filled.QueueMusic
                        FolderLaunchMode.STANDARD -> Icons.Default.AutoAwesome
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (selectedTags.isEmpty()) {
                            stringResource(R.string.folder_tag_sheet_auto_title)
                        } else {
                            stringResource(
                                R.string.folder_tag_sheet_launches_mode,
                                stringResource(previewMode.labelRes)
                            )
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = stringResource(
                            when {
                                selectedTags.isEmpty() -> R.string.folder_tag_sheet_auto_desc
                                previewMode == FolderLaunchMode.AUDIOBOOK_RESUME ->
                                    R.string.folder_tag_sheet_audiobook_desc
                                previewMode == FolderLaunchMode.MUSIC_PLAYLIST ->
                                    R.string.folder_tag_sheet_music_desc
                                else -> R.string.folder_tag_sheet_standard_desc
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    onResetToAuto()
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text(
                    stringResource(
                        if (isManualInitially) {
                            R.string.folder_tag_sheet_reset_auto
                        } else {
                            R.string.folder_tag_sheet_use_auto
                        }
                    )
                )
            }

            Button(
                onClick = {
                    if (selectedTags.isEmpty()) {
                        onResetToAuto()
                    } else {
                        onApplyTags(selectedTags)
                    }
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.Check, contentDescription = null)
                Spacer(Modifier.padding(horizontal = 4.dp))
                Text(stringResource(R.string.folder_tag_sheet_save))
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

fun folderMediaTagIcon(tag: FolderMediaTag): ImageVector = when (tag) {
    FolderMediaTag.PHOTOS -> Icons.Default.PhotoLibrary
    FolderMediaTag.VIDEOS -> Icons.Default.Movie
    FolderMediaTag.MUSIC -> Icons.Default.LibraryMusic
    FolderMediaTag.KEYGEN_TRACKERS -> Icons.AutoMirrored.Filled.QueueMusic
    FolderMediaTag.AUDIOBOOKS -> Icons.Default.Headphones
    FolderMediaTag.MIXED -> Icons.Default.Style
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun FolderTagSheetPreviewLargeFont() {
    _1337VideoEditorTheme {
        FolderTagSheetContent(
            title = stringResource(R.string.folder_tag_sheet_title),
            subtitle = stringResource(R.string.folder_subtitle_named, "Sci-Fi Audiobooks & Soundtrack"),
            initialTags = setOf(FolderMediaTag.AUDIOBOOKS, FolderMediaTag.MUSIC),
            isManualInitially = true,
            onApplyTags = {},
            onResetToAuto = {},
            onDismiss = {}
        )
    }
}
