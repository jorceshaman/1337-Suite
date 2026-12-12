package com.danielsapps.suite1337.ui.music.podcasts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.podcasts.GpodderJsonCodec
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PodcastShowDetailSheet(
    show: PodcastShowEntity,
    state: PodcastsUiState,
    viewModel: PodcastsViewModel,
    remoteImageLoader: ImageLoader
) {
    ModalBottomSheet(
        onDismissRequest = viewModel::dismissShowDetail,
        sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(show.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (show.author.isNotBlank()) {
                Text(show.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text = stringResource(
                    R.string.podcast_speed_label,
                    String.format(Locale.US, "%.2f", show.playbackSpeed).trimEnd('0').trimEnd('.')
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f).forEach { speed ->
                    FilterChip(
                        selected = abs(show.playbackSpeed - speed) < 0.04f,
                        onClick = { viewModel.updateShowPlaybackPrefs(show, speed, show.skipSilence) },
                        label = { Text(stringResource(R.string.podcast_speed_chip, speed.toString().trimEnd('0').trimEnd('.'))) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.podcast_skip_silence_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.podcast_skip_silence_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(
                    checked = show.skipSilence,
                    onCheckedChange = { viewModel.updateShowPlaybackPrefs(show, show.playbackSpeed, it) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.podcast_show_auto_download_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.podcast_show_auto_download_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(
                    checked = show.autoDownloadNew,
                    onCheckedChange = { viewModel.updateShowAutoDownload(show, it) }
                )
            }
            HorizontalDivider()
            Text(
                pluralStringResource(R.plurals.podcast_episodes_count, state.selectedShowEpisodes.size, state.selectedShowEpisodes.size),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            state.selectedShowEpisodes.forEach { ep ->
                PodcastEpisodeCard(
                    episode = ep,
                    remoteImageLoader = remoteImageLoader,
                    onPlay = { viewModel.playEpisode(ep) },
                    onDownload = { viewModel.downloadEpisode(ep) },
                    onDeleteDownload = { viewModel.removeEpisodeDownload(ep) },
                    onTogglePlayed = { viewModel.markEpisodePlayed(ep, !ep.isPlayed) },
                    onOpenNotes = { viewModel.openEpisodeNotes(ep) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PodcastEpisodeNotesSheet(
    ep: PodcastEpisodeEntity,
    state: PodcastsUiState,
    viewModel: PodcastsViewModel
) {
    ModalBottomSheet(
        onDismissRequest = viewModel::dismissEpisodeNotes,
        sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(ep.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.podcast_chapters_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (state.detailChapters.isEmpty()) {
                Text(stringResource(R.string.podcast_chapters_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.detailChapters.forEach { ch ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.playEpisode(ep, explicitPositionMs = ch.startMs) }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(ch.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text(formatPodcastDuration(ch.startMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.podcast_show_notes_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(ep.showNotesText.ifBlank { stringResource(R.string.podcast_show_notes_empty) }, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.podcast_transcript_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (ep.transcriptsJson.length > 2) {
                    OutlinedButton(onClick = { viewModel.loadTranscript(ep) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.podcast_transcript_load_btn))
                    }
                }
            }
            if (state.isLoadingTranscript) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
            } else if (state.detailTranscript.isEmpty()) {
                Text(stringResource(R.string.podcast_transcript_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.detailTranscript.take(200).forEach { cue ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { if (cue.startMs > 0L) viewModel.playEpisode(ep, cue.startMs) }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (cue.startMs > 0L) {
                            Text(formatPodcastDuration(cue.startMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            text = if (cue.speaker.isNotBlank()) "${cue.speaker}: ${cue.text}" else cue.text,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PodcastSyncSheet(
    state: PodcastsUiState,
    viewModel: PodcastsViewModel,
    onDismiss: () -> Unit
) {
    val gpo = state.gpodderConfig
    var enabled by remember(gpo) { mutableStateOf(gpo.isEnabled) }
    var provider by remember(gpo) { mutableStateOf(gpo.podcastSyncProvider) }
    var localUrl by remember(gpo) { mutableStateOf(gpo.tier1LocalUrl) }
    var remoteUrl by remember(gpo) { mutableStateOf(gpo.tier2HostedUrl) }
    var username by remember(gpo) { mutableStateOf(gpo.username) }
    var password by remember(gpo) { mutableStateOf(gpo.password) }
    var deviceId by remember(gpo) { mutableStateOf(gpo.gpodderDeviceId) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(stringResource(R.string.podcast_sync_sheet_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.podcast_auto_download_wifi_title), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.podcast_auto_download_wifi_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(checked = state.settings.podcastAutoDownloadOnWifi, onCheckedChange = viewModel::setAutoDownloadOnWifi)
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.podcast_auto_download_charging_title), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                SuiteSwitch(checked = state.settings.podcastAutoDownloadRequiresCharging, onCheckedChange = viewModel::setAutoDownloadRequiresCharging)
            }
            Text(stringResource(R.string.podcast_prune_label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    0 to R.string.podcast_prune_keep,
                    -1 to R.string.podcast_prune_immediately,
                    24 to R.string.podcast_prune_24h,
                    168 to R.string.podcast_prune_7d
                ).forEach { (hours, res) ->
                    FilterChip(
                        selected = state.settings.podcastPrunePlayedAfterHours == hours,
                        onClick = { viewModel.setPrunePlayedAfterHours(hours) },
                        label = { Text(stringResource(res)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            Text(stringResource(R.string.podcast_refresh_interval_label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 1, 3, 6, 12, 24).forEach { hours ->
                    FilterChip(
                        selected = state.settings.podcastRefreshIntervalHours == hours,
                        onClick = { viewModel.setRefreshIntervalHours(hours) },
                        label = {
                            Text(if (hours == 0) stringResource(R.string.podcast_refresh_manual) else stringResource(R.string.podcast_refresh_hours, hours))
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.podcast_gpodder_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (state.pendingSyncCount > 0) {
                Text(
                    pluralStringResource(R.plurals.podcast_pending_sync_count, state.pendingSyncCount, state.pendingSyncCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.podcast_gpodder_enable_title), style = MaterialTheme.typography.bodyMedium)
                SuiteSwitch(checked = enabled, onCheckedChange = { enabled = it })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = provider == GpodderJsonCodec.PROVIDER_GPODDER_V2,
                    onClick = { provider = GpodderJsonCodec.PROVIDER_GPODDER_V2 },
                    label = { Text(stringResource(R.string.podcast_gpodder_provider_v2)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = provider == GpodderJsonCodec.PROVIDER_NEXTCLOUD,
                    onClick = { provider = GpodderJsonCodec.PROVIDER_NEXTCLOUD },
                    label = { Text(stringResource(R.string.podcast_gpodder_provider_nextcloud)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (state.nextcloudConfig.hasSavedCredentials) {
                OutlinedButton(
                    onClick = {
                        viewModel.prefillFromNextcloud()?.let { pre ->
                            enabled = pre.isEnabled
                            provider = pre.podcastSyncProvider
                            localUrl = pre.tier1LocalUrl
                            remoteUrl = pre.tier2HostedUrl
                            username = pre.username
                            password = pre.password
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.podcast_gpodder_use_nextcloud_btn)) }
            }
            OutlinedTextField(value = localUrl, onValueChange = { localUrl = it }, label = { Text(stringResource(R.string.podcast_gpodder_local_url_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = remoteUrl, onValueChange = { remoteUrl = it }, label = { Text(stringResource(R.string.podcast_gpodder_remote_url_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = username, onValueChange = { username = it }, label = { Text(stringResource(R.string.podcast_gpodder_username_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text(stringResource(R.string.podcast_gpodder_password_label)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = deviceId, onValueChange = { deviceId = it }, label = { Text(stringResource(R.string.podcast_gpodder_device_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        viewModel.saveGpodderConfig(
                            SmartEndpointNormalizer.normalizeConfig(
                                gpo.copy(
                                    isEnabled = enabled, podcastSyncProvider = provider,
                                    tier1LocalUrl = localUrl, tier2HostedUrl = remoteUrl,
                                    username = username, password = password, gpodderDeviceId = deviceId
                                )
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.podcast_gpodder_save_btn)) }
                OutlinedButton(onClick = viewModel::syncGpodderNow, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.podcast_gpodder_sync_now_btn))
                }
                if (gpo.hasSavedCredentials) {
                    TextButton(onClick = viewModel::clearGpodderConfig, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.podcast_gpodder_clear_btn))
                    }
                }
            }
        }
    }
}
