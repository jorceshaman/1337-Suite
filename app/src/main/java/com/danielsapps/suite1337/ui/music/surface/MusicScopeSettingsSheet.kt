package com.danielsapps.suite1337.ui.music.surface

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.library.MusicFolderBucketSummary
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.ui.music.stats.ListenBrainzMusicSettingsCard
import com.danielsapps.suite1337.ui.settings.displayNameRes

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MusicScopeSettingsSheet(
    settings: AppSettings,
    discoveredFolders: List<MusicFolderBucketSummary>,
    activeRemoteServices: Set<RemoteServiceId>,
    onSelectSourceFilter: (String) -> Unit,
    onToggleFolderBucket: (String) -> Unit,
    onUnhideArtist: (String) -> Unit,
    onUnhideAlbum: (String) -> Unit,
    onSyncRemoteService: (RemoteServiceId) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
    eligibleFoldersOnly: Boolean = false,
    onSetEligibleFoldersOnly: ((Boolean) -> Unit)? = null,
    onOpenFolderRules: (() -> Unit)? = null,
    listenBrainzConfig: RemoteServiceConfig? = null,
    listenBrainzPendingCount: Int = 0,
    onSaveAndValidateListenBrainz: ((RemoteServiceConfig) -> Unit)? = null,
    onFlushListenBrainzPending: (() -> Unit)? = null,
    onDisconnectListenBrainz: (() -> Unit)? = null
) {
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.music_scope_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.music_scope_sheet_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Source filter: All Music / On Device / configured remote servers
            Text(
                text = stringResource(R.string.music_scope_source_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = settings.musicSourceFilter.equals(AppSettings.DEFAULT_MUSIC_SOURCE_FILTER, true),
                    onClick = { onSelectSourceFilter(AppSettings.DEFAULT_MUSIC_SOURCE_FILTER) },
                    label = { Text(stringResource(R.string.music_source_all)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = settings.musicSourceFilter.equals(MusicTrackEntity.SOURCE_LOCAL, true),
                    onClick = { onSelectSourceFilter(MusicTrackEntity.SOURCE_LOCAL) },
                    label = { Text(stringResource(R.string.music_source_local)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                activeRemoteServices.filter { it.supportsMusicCatalogSync }.sortedBy { it.displayName }.forEach { svc ->
                    FilterChip(
                        selected = settings.musicSourceFilter.equals(svc.id, true),
                        onClick = { onSelectSourceFilter(svc.id) },
                        label = { Text(stringResource(svc.displayNameRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Optional 1-tap catalog sync for configured remote servers
            val syncableRemotes = activeRemoteServices.filter { it.supportsMusicCatalogSync }.sortedBy { it.displayName }
            if (syncableRemotes.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    syncableRemotes.forEach { svc ->
                        OutlinedButton(
                            onClick = { onSyncRemoteService(svc) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Sync, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_scope_sync_remote_btn, stringResource(svc.displayNameRes)),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            // Non-destructive folder indexing whitelist
            Text(
                text = stringResource(R.string.music_scope_folders_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (onSetEligibleFoldersOnly != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.gallery_options_eligible_only),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Checkbox(
                        checked = eligibleFoldersOnly,
                        onCheckedChange = onSetEligibleFoldersOnly
                    )
                }
            }
            if (onOpenFolderRules != null) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenFolderRules()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.folder_rules_action_label))
                }
            }
            Text(
                text = stringResource(R.string.music_scope_folders_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            discoveredFolders.forEach { folder ->
                val checked = folder.bucketId in settings.musicAllowedFolderBuckets
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { onToggleFolderBucket(folder.bucketId) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = folder.bucketName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = pluralStringResource(R.plurals.music_tracks_count, folder.trackCount, folder.trackCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            // Hidden artists & albums with 1-tap restore
            Text(
                text = stringResource(R.string.music_scope_hidden_artists_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (settings.musicHiddenArtists.isEmpty()) {
                Text(
                    text = stringResource(R.string.music_scope_none_hidden),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    settings.musicHiddenArtists.sorted().forEach { artist ->
                        InputChip(
                            selected = true,
                            onClick = { onUnhideArtist(artist) },
                            label = { Text("$artist (${stringResource(R.string.music_unhide)})") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.music_scope_hidden_albums_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (settings.musicHiddenAlbums.isEmpty()) {
                Text(
                    text = stringResource(R.string.music_scope_none_hidden),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    settings.musicHiddenAlbums.sorted().forEach { key ->
                        val (artist, album) = MusicVisibilityScope.parseAlbumKey(key)
                        val label = if (artist.isNotBlank()) "$album — $artist" else album
                        InputChip(
                            selected = true,
                            onClick = { onUnhideAlbum(key) },
                            label = { Text("$label (${stringResource(R.string.music_unhide)})") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            if (listenBrainzConfig != null &&
                onSaveAndValidateListenBrainz != null &&
                settings.isFeatureVisible(AppFeature.LISTENING_STATS)
            ) {
                HorizontalDivider()
                ListenBrainzMusicSettingsCard(
                    config = listenBrainzConfig,
                    pendingScrobbleCount = listenBrainzPendingCount,
                    onSaveAndValidate = onSaveAndValidateListenBrainz,
                    onFlushPending = { onFlushListenBrainzPending?.invoke() },
                    onDisconnect = { onDisconnectListenBrainz?.invoke() }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onResetAll,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null)
                    Text(
                        text = stringResource(R.string.music_scope_reset_all),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.music_scope_done))
                }
            }
        }
    }
}
