package com.danielsapps.suite1337.core.music.smartplaylist

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Pure-Kotlin `.m3u8` formatter and non-destructive exporter routed through [ExportDestinationManager].
 */
object M3u8PlaylistExporter {

    fun formatM3u8(
        playlistName: String,
        tracks: List<MusicTrackEntity>
    ): String = buildString {
        appendLine("#EXTM3U")
        val cleanName = playlistName.replace('\n', ' ').replace('\r', ' ').trim()
        if (cleanName.isNotEmpty()) {
            appendLine("#PLAYLIST:$cleanName")
        }
        for (track in tracks) {
            val durSec = if (track.durationMs > 0L) (track.durationMs / 1000L) else -1L
            val artist = track.artist.replace('\n', ' ').replace('\r', ' ').trim()
            val title = track.title.replace('\n', ' ').replace('\r', ' ').trim()
            val label = if (artist.isNotEmpty()) "$artist - $title" else title
            appendLine("#EXTINF:$durSec,$label")
            appendLine(track.trackUri)
        }
    }

    suspend fun exportToDestination(
        context: Context,
        exportDestinationManager: ExportDestinationManager,
        playlistName: String,
        tracks: List<MusicTrackEntity>,
        explicitTargetUri: Uri? = null
    ): Uri = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "playlist_exports").apply { mkdirs() }
        val safeStem = playlistName.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "smart_playlist" }
        val tempFile = File(tempDir, "${safeStem}_${UUID.randomUUID()}.m3u8")
        try {
            val content = formatM3u8(playlistName, tracks)
            tempFile.writeText(content, StandardCharsets.UTF_8)
            exportDestinationManager.exportFile(
                sourceFile = tempFile,
                extension = "m3u8",
                mimeType = "audio/x-mpegurl",
                filenameContext = ExportFilenameContext(
                    originalName = safeStem,
                    tool = "smart_playlist"
                ),
                explicitTargetUri = explicitTargetUri,
                useDirectDisplayName = "$safeStem.m3u8",
                notifyCompletionHooks = false
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }
}
