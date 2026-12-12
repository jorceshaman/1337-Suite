package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/** `true` when [node] lives inside a Cryptomator vault (previews stay strictly in RAM, never on disk). */
internal fun ExplorerNode.isInsideCryptomatorVault(): Boolean =
    providerType == ExplorerProviderType.CRYPTOMATOR || mountId.startsWith("cryptomator:", ignoreCase = true)

/** Providers that can host a recursive `thumbs.1337db` sweep (everything except virtual archives). */
internal fun ExplorerNode.supportsRecursiveThumbnails(): Boolean =
    isDirectory && name != ".." && name != "." && providerType != ExplorerProviderType.ARCHIVE

/**
 * Compact launch sheet for **Generate Thumbnails (Subfolders)**: root folder summary, destination, and three
 * `48 dp` toggle rows. Safe at `200%` font scale (scrollable column, wrapping text, no fixed heights).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RecursiveThumbnailsOptionsSheet(
    roots: List<ExplorerNode>,
    thumbnailsRootFolderPath: String,
    defaultIncludeHidden: Boolean,
    isPrivacyLocked: Boolean,
    onStart: (RecursiveThumbOptions) -> Unit,
    onDismiss: () -> Unit,
    defaultGenerateHashes: Boolean = false,
    defaultHashScopeMode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode.ALL_READABLE_FILES,
    defaultHashFullReadThreshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var skipExisting by remember { mutableStateOf(true) }
    var includeVideos by remember { mutableStateOf(true) }
    var includeHidden by remember { mutableStateOf(defaultIncludeHidden && !isPrivacyLocked) }
    var generateHashes by remember { mutableStateOf(defaultGenerateHashes) }
    var hashScopeMode by remember { mutableStateOf(defaultHashScopeMode) }
    var hashFullReadThreshold by remember { mutableStateOf(defaultHashFullReadThreshold) }
    val vaultBlocked = roots.any { it.isInsideCryptomatorVault() }
    val rootSummary = if (roots.size == 1) {
        stringResource(R.string.recursive_thumbs_sheet_root_single, roots.first().name)
    } else {
        pluralStringResource(
            R.plurals.recursive_thumbs_sheet_roots_many, roots.size,
            roots.size, roots.take(3).joinToString { it.name }
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = stringResource(R.string.recursive_thumbs_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                text = rootSummary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.recursive_thumbs_sheet_destination, thumbnailsRootFolderPath),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.StartEllipsis
            )
            if (vaultBlocked) {
                Text(
                    text = stringResource(R.string.recursive_thumbs_vault_notice),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            OptionSwitchRow(
                title = stringResource(R.string.recursive_thumbs_opt_skip_existing),
                subtitle = stringResource(R.string.recursive_thumbs_opt_skip_existing_desc),
                checked = skipExisting,
                enabled = !vaultBlocked,
                onCheckedChange = { skipExisting = it }
            )
            OptionSwitchRow(
                title = stringResource(R.string.recursive_thumbs_opt_include_videos),
                subtitle = stringResource(R.string.recursive_thumbs_opt_include_videos_desc),
                checked = includeVideos,
                enabled = !vaultBlocked,
                onCheckedChange = { includeVideos = it }
            )
            OptionSwitchRow(
                title = stringResource(R.string.recursive_thumbs_opt_include_hidden),
                subtitle = stringResource(R.string.recursive_thumbs_opt_include_hidden_desc),
                checked = includeHidden && !isPrivacyLocked,
                enabled = !vaultBlocked && !isPrivacyLocked,
                onCheckedChange = { includeHidden = it }
            )
            com.danielsapps.suite1337.ui.settings.components.ThumbHashSettingsControls(
                enabled = generateHashes && !vaultBlocked,
                scopeMode = hashScopeMode,
                fullReadThreshold = hashFullReadThreshold,
                onSetEnabled = { generateHashes = it },
                onSetScopeMode = { hashScopeMode = it },
                onSetFullReadThreshold = { hashFullReadThreshold = it },
                switchEnabled = !vaultBlocked,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = {
                        onStart(
                            RecursiveThumbOptions(
                                skipExisting = skipExisting,
                                includeVideos = includeVideos,
                                includeHiddenSubfolders = includeHidden && !isPrivacyLocked,
                                generateHashes = generateHashes && !vaultBlocked,
                                hashScopeMode = hashScopeMode,
                                hashFullReadThreshold = hashFullReadThreshold,
                            )
                        )
                    },
                    enabled = !vaultBlocked,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(text = stringResource(R.string.recursive_thumbs_start), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun OptionSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SuiteSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
