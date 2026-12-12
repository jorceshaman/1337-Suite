package com.danielsapps.suite1337.core.media

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class RecentMediaKind { VIDEO, AUDIO, IMAGE }

data class RecentMediaItem(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val kind: RecentMediaKind,
    val dateModifiedSec: Long
)

/**
 * Lightweight "recent items" source for the file-first Media Studio picker: a single bounded
 * MediaStore query (newest first) on `Dispatchers.IO` — no full-library scan. Only MediaStore-indexed
 * media is returned, so `.nomedia` / hidden folders never leak into this list.
 */
class RecentMediaProvider(private val context: Context) {

    suspend fun load(limit: Int = DEFAULT_LIMIT): List<RecentMediaItem> = withContext(Dispatchers.IO) {
        val results = ArrayList<RecentMediaItem>(limit)
        runCatching {
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            )
            val args = Bundle().apply {
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?, ?) AND ${MediaStore.Files.FileColumns.SIZE} > 0"
                )
                putStringArray(
                    ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    arrayOf(
                        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO.toString(),
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
                    )
                )
                putString(
                    ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                    "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
                )
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit.coerceIn(1, 60))
            }
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                args,
                null
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val modCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val (kind, base) = when (c.getInt(typeCol)) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ->
                            RecentMediaKind.VIDEO to MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ->
                            RecentMediaKind.AUDIO to MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> RecentMediaKind.IMAGE to MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    results += RecentMediaItem(
                        uri = ContentUris.withAppendedId(base, id),
                        displayName = c.getString(nameCol).orEmpty(),
                        mimeType = c.getString(mimeCol).orEmpty(),
                        kind = kind,
                        dateModifiedSec = c.getLong(modCol)
                    )
                }
            }
        }
        results
    }

    companion object {
        const val DEFAULT_LIMIT = 16
    }
}
