package com.danielsapps.suite1337.ui.audiobook

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongCompanionScanner
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.util.Locale

/**
 * Material 3 modal sheet for **"Link Companion Book / Transcript"**, listing same-folder
 * candidates across `ExplorerFileSystem` plus a system document picker fallback for manual pairing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompanionBookPickerSheet(
    bookKey: String,
    bookTitle: String,
    primaryAudioUriOrPath: String,
    currentCompanion: CompanionDescriptor?,
    companionScanner: ReadAlongCompanionScanner,
    onSelectCompanion: (CompanionDescriptor) -> Unit,
    onUnlinkCompanion: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var candidates by remember(bookKey, primaryAudioUriOrPath) { mutableStateOf<List<CompanionDescriptor>>(emptyList()) }
    var invalidFormatNotice by remember { mutableStateOf(false) }

    LaunchedEffect(bookKey, primaryAudioUriOrPath) {
        candidates = runCatching {
            companionScanner.listCompanionsInAudiobookFolder(
                bookKey = bookKey,
                displayTitle = bookTitle,
                primaryAudioUriOrPath = primaryAudioUriOrPath
            )
        }.getOrDefault(emptyList())
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val displayName = queryOpenableDisplayName(context, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "companion.epub"
        if (!ReadAlongFormats.isCompanionFileName(displayName)) {
            invalidFormatNotice = true
            return@rememberLauncherForActivityResult
        }
        invalidFormatNotice = false
        val ext = ReadAlongFormats.extractExtension(displayName)
        onSelectCompanion(
            CompanionDescriptor(
                companionId = uri.toString(),
                bookKey = bookKey,
                displayName = displayName,
                formatExtension = ext,
                uriOrPath = uri.toString(),
                isPreTimed = ReadAlongFormats.isPreTimedExtension(ext),
                isManualOverride = true,
                matchScore = 1f,
                matchReason = CompanionDescriptor.MatchReason.MANUAL_LINK
            )
        )
        onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.read_along_link_companion_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = bookTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            OutlinedButton(
                onClick = { openDocumentLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.read_along_browse_companion_btn))
            }

            if (invalidFormatNotice) {
                Text(
                    text = stringResource(R.string.read_along_unsupported_format_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (currentCompanion?.isManualOverride == true) {
                TextButton(
                    onClick = {
                        onUnlinkCompanion()
                        onDismiss()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.LinkOff, contentDescription = null)
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.read_along_unlink_companion_btn))
                }
            }

            HorizontalDivider()

            if (candidates.isEmpty()) {
                Text(
                    text = stringResource(R.string.read_along_no_folder_companions),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(candidates, key = { it.companionId }) { candidate ->
                        val isCurrent = currentCompanion?.companionId == candidate.companionId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable {
                                    onSelectCompanion(
                                        candidate.copy(
                                            isManualOverride = true,
                                            matchReason = CompanionDescriptor.MatchReason.MANUAL_LINK
                                        )
                                    )
                                    onDismiss()
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Description, contentDescription = null)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = candidate.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = candidate.formatExtension.uppercase(Locale.US),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isCurrent) {
                                StatusBadgeChip(text = stringResource(R.string.read_along_linked_badge))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.heightIn(min = 8.dp))
        }
    }
}

private fun queryOpenableDisplayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
