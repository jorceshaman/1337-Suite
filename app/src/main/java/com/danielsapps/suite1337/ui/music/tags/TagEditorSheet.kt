package com.danielsapps.suite1337.ui.music.tags

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.lyrics.LyricsRepository
import com.danielsapps.suite1337.core.music.tags.AudioTagData
import com.danielsapps.suite1337.core.music.tags.AudioTagRepository
import com.danielsapps.suite1337.core.music.tags.BatchAudioTagPatch
import com.danielsapps.suite1337.core.music.tags.CoverArtCandidate
import com.danielsapps.suite1337.core.music.tags.CoverArtGrabberClient
import com.danielsapps.suite1337.core.music.tags.TagWriteResult
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TagEditorSheet(
    tracks: List<MusicTrackEntity>,
    audioTagRepository: AudioTagRepository,
    coverArtGrabberClient: CoverArtGrabberClient,
    onSaved: (message: String) -> Unit,
    onDismiss: () -> Unit
) {
    if (tracks.isEmpty()) return
    val isBatch = tracks.size > 1
    val primaryTrack = tracks.first()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)

    var title by remember { mutableStateOf(if (isBatch) "" else primaryTrack.title) }
    var artist by remember { mutableStateOf(primaryTrack.artist) }
    var albumArtist by remember { mutableStateOf(primaryTrack.albumArtist) }
    var album by remember { mutableStateOf(primaryTrack.album) }
    var genre by remember { mutableStateOf(primaryTrack.genre) }
    var year by remember { mutableStateOf(if (primaryTrack.year > 0) primaryTrack.year.toString() else "") }
    var trackNum by remember { mutableStateOf(if (!isBatch && primaryTrack.trackNumber > 0) primaryTrack.trackNumber.toString() else "") }
    var discNum by remember { mutableStateOf(if (primaryTrack.discNumber > 0) primaryTrack.discNumber.toString() else "") }
    var lyrics by remember { mutableStateOf("") }
    var ratingStars by remember { mutableIntStateOf(if (isBatch) 0 else primaryTrack.userRating) }
    var coverBytes by remember { mutableStateOf<ByteArray?>(null) }
    var coverMime by remember { mutableStateOf("image/jpeg") }

    var isSaving by remember { mutableStateOf(false) }
    var isSearchingCovers by remember { mutableStateOf(false) }
    var candidates by remember { mutableStateOf<List<CoverArtCandidate>>(emptyList()) }
    var candidatePreviews by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var statusText by remember { mutableStateOf<String?>(null) }

    val anyHidden = remember(tracks) { tracks.any { it.isHiddenNomedia } }
    val canSearchOnline = remember(anyHidden) {
        !anyHidden && LyricsRepository.isDeviceOnline(context)
    }

    LaunchedEffect(primaryTrack.trackUri, isBatch) {
        if (!isBatch) {
            val loaded = audioTagRepository.loadTrackTags(primaryTrack)
            title = loaded.title
            artist = loaded.artist
            albumArtist = loaded.albumArtist
            album = loaded.album
            genre = loaded.genre
            year = loaded.year
            trackNum = loaded.trackNumber
            discNum = loaded.discNumber
            lyrics = loaded.lyrics
            ratingStars = loaded.ratingStars
            coverBytes = loaded.coverBytes
            coverMime = loaded.coverMimeType
        }
    }

    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && bytes.size <= CoverArtGrabberClient.MAX_COVER_BYTES) {
                coverBytes = bytes
                coverMime = context.contentResolver.getType(uri) ?: "image/jpeg"
                statusText = resources.getString(R.string.music_tags_cover_selected)
            }
        }
    }

    fun executeSave() {
        if (isSaving) return
        isSaving = true
        statusText = resources.getString(R.string.music_tags_saving)
        scope.launch {
            val result = if (!isBatch) {
                audioTagRepository.saveSingleTrackTags(
                    primaryTrack,
                    AudioTagData(
                        title = title,
                        artist = artist,
                        albumArtist = albumArtist,
                        album = album,
                        genre = genre,
                        year = year,
                        trackNumber = trackNum,
                        discNumber = discNum,
                        lyrics = lyrics,
                        ratingStars = ratingStars,
                        coverBytes = coverBytes,
                        coverMimeType = coverMime
                    )
                )
            } else {
                audioTagRepository.saveBatchTrackTags(
                    tracks,
                    BatchAudioTagPatch(
                        artist = artist.takeIf { it.isNotBlank() },
                        albumArtist = albumArtist.takeIf { it.isNotBlank() },
                        album = album.takeIf { it.isNotBlank() },
                        genre = genre.takeIf { it.isNotBlank() },
                        year = year.takeIf { it.isNotBlank() },
                        discNumber = discNum.takeIf { it.isNotBlank() },
                        ratingStars = ratingStars.takeIf { it > 0 },
                        coverBytes = coverBytes,
                        coverMimeType = coverMime
                    )
                )
            }
            isSaving = false
            when (result) {
                is TagWriteResult.Success -> {
                    val msg = if (result.failedCount == 0) {
                        resources.getString(
                            R.string.music_tags_saved_ok,
                            if (isBatch) album.ifBlank { primaryTrack.album } else title.ifBlank { primaryTrack.title }
                        )
                    } else {
                        resources.getString(R.string.music_tags_saved_partial, result.updatedCount, result.failedCount)
                    }
                    onSaved(msg)
                }
                is TagWriteResult.RequiresWritePermission -> {
                    statusText = resources.getString(R.string.music_tags_permission_needed)
                }
                is TagWriteResult.Error -> {
                    statusText = resources.getString(R.string.music_tags_write_failed)
                }
            }
        }
    }

    val writePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            executeSave()
        }
    }

    fun executeSaveWithPermissionPrompt() {
        if (isSaving) return
        isSaving = true
        scope.launch {
            val result = if (!isBatch) {
                audioTagRepository.saveSingleTrackTags(
                    primaryTrack,
                    AudioTagData(
                        title = title,
                        artist = artist,
                        albumArtist = albumArtist,
                        album = album,
                        genre = genre,
                        year = year,
                        trackNumber = trackNum,
                        discNumber = discNum,
                        lyrics = lyrics,
                        ratingStars = ratingStars,
                        coverBytes = coverBytes,
                        coverMimeType = coverMime
                    )
                )
            } else {
                audioTagRepository.saveBatchTrackTags(
                    tracks,
                    BatchAudioTagPatch(
                        artist = artist.takeIf { it.isNotBlank() },
                        albumArtist = albumArtist.takeIf { it.isNotBlank() },
                        album = album.takeIf { it.isNotBlank() },
                        genre = genre.takeIf { it.isNotBlank() },
                        year = year.takeIf { it.isNotBlank() },
                        discNumber = discNum.takeIf { it.isNotBlank() },
                        ratingStars = ratingStars.takeIf { it > 0 },
                        coverBytes = coverBytes,
                        coverMimeType = coverMime
                    )
                )
            }
            isSaving = false
            when (result) {
                is TagWriteResult.Success -> {
                    val msg = if (result.failedCount == 0) {
                        resources.getString(
                            R.string.music_tags_saved_ok,
                            if (isBatch) album.ifBlank { primaryTrack.album } else title.ifBlank { primaryTrack.title }
                        )
                    } else {
                        resources.getString(R.string.music_tags_saved_partial, result.updatedCount, result.failedCount)
                    }
                    onSaved(msg)
                }
                is TagWriteResult.RequiresWritePermission -> {
                    writePermissionLauncher.launch(IntentSenderRequest.Builder(result.intentSender).build())
                }
                is TagWriteResult.Error -> {
                    statusText = resources.getString(R.string.music_tags_write_failed)
                }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (isBatch) {
                    stringResource(R.string.music_tags_title_batch, tracks.size)
                } else {
                    stringResource(R.string.music_tags_title_single)
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            if (isBatch) {
                Text(
                    text = stringResource(R.string.music_tags_batch_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Cover Art Preview & Pick / Grab
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.music_tags_cover_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val decodedPreview = remember(coverBytes) {
                            coverBytes?.let { bytes ->
                                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                            }
                        }
                        if (decodedPreview != null) {
                            Image(
                                bitmap = decodedPreview.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.size(72.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Album,
                                    contentDescription = null,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            OutlinedButton(
                                onClick = { coverPicker.launch(arrayOf("image/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Image, contentDescription = null)
                                Text(
                                    text = stringResource(R.string.music_tags_pick_cover),
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                            if (canSearchOnline) {
                                OutlinedButton(
                                    onClick = {
                                        isSearchingCovers = true
                                        statusText = null
                                        scope.launch {
                                            val found = coverArtGrabberClient.searchCandidates(
                                                artist = artist,
                                                album = album,
                                                trackTitle = title,
                                                isHiddenNomedia = anyHidden
                                            )
                                            candidates = found
                                            isSearchingCovers = false
                                            if (found.isEmpty()) {
                                                statusText = resources.getString(R.string.music_tags_grab_empty)
                                            } else {
                                                val previews = LinkedHashMap<String, Bitmap>()
                                                found.forEach { cand ->
                                                    val dl = coverArtGrabberClient.downloadCoverBytes(cand.previewUrl)
                                                    if (dl != null) {
                                                        runCatching {
                                                            BitmapFactory.decodeByteArray(dl.first, 0, dl.first.size)
                                                        }.getOrNull()?.let { bmp -> previews[cand.releaseId] = bmp }
                                                    }
                                                }
                                                candidatePreviews = previews
                                            }
                                        }
                                    },
                                    enabled = !isSearchingCovers,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    if (isSearchingCovers) {
                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                        Text(
                                            text = stringResource(R.string.music_tags_grab_searching),
                                            modifier = Modifier.padding(start = 6.dp)
                                        )
                                    } else {
                                        Icon(Icons.Rounded.CloudDownload, contentDescription = null)
                                        Text(
                                            text = stringResource(R.string.music_tags_grab_cover),
                                            modifier = Modifier.padding(start = 6.dp)
                                        )
                                    }
                                }
                            }
                            if (coverBytes != null) {
                                TextButton(
                                    onClick = { coverBytes = null },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.music_tags_remove_cover))
                                }
                            }
                        }
                    }

                    if (candidates.isNotEmpty()) {
                        HorizontalDivider()
                        candidates.forEach { cand ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable {
                                        scope.launch {
                                            val full = coverArtGrabberClient.downloadCoverBytes(cand.fullArtUrl)
                                                ?: coverArtGrabberClient.downloadCoverBytes(cand.previewUrl)
                                            if (full != null) {
                                                coverBytes = full.first
                                                coverMime = full.second
                                                statusText = resources.getString(R.string.music_tags_grab_applied)
                                                candidates = emptyList()
                                            } else {
                                                statusText = resources.getString(R.string.music_tags_grab_failed)
                                            }
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                val bmp = candidatePreviews[cand.releaseId]
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                                    )
                                } else {
                                    Icon(Icons.Rounded.Album, contentDescription = null, modifier = Modifier.size(36.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cand.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = listOfNotNull(cand.artist.takeIf { it.isNotBlank() }, cand.date.takeIf { it.isNotBlank() }).joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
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

            if (!isBatch) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.music_tags_field_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = artist,
                onValueChange = { artist = it },
                label = { Text(stringResource(R.string.music_tags_field_artist)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = albumArtist,
                onValueChange = { albumArtist = it },
                label = { Text(stringResource(R.string.music_tags_field_album_artist)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = album,
                onValueChange = { album = it },
                label = { Text(stringResource(R.string.music_tags_field_album)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = genre,
                    onValueChange = { genre = it },
                    label = { Text(stringResource(R.string.music_tags_field_genre)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = year,
                    onValueChange = { year = it.filter { ch -> ch.isDigit() }.take(4) },
                    label = { Text(stringResource(R.string.music_tags_field_year)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.6f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (!isBatch) {
                    OutlinedTextField(
                        value = trackNum,
                        onValueChange = { trackNum = it },
                        label = { Text(stringResource(R.string.music_tags_field_track_num)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = discNum,
                    onValueChange = { discNum = it },
                    label = { Text(stringResource(R.string.music_tags_field_disc_num)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }

            // 1–5 Star Rating
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.music_tags_field_rating),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(end = 6.dp)
                )
                (1..5).forEach { star ->
                    IconButton(onClick = { ratingStars = if (ratingStars == star) 0 else star }) {
                        Icon(
                            imageVector = if (ratingStars >= star) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = stringResource(R.string.music_rate_stars_cd, star),
                            tint = if (ratingStars >= star) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (!isBatch) {
                OutlinedTextField(
                    value = lyrics,
                    onValueChange = { lyrics = it },
                    label = { Text(stringResource(R.string.music_tags_field_lyrics)) },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            statusText?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isSaving,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = { executeSaveWithPermissionPrompt() },
                    enabled = !isSaving,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Text(stringResource(R.string.music_tags_save_btn))
                    }
                }
            }
        }
    }
}
