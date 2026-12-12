package com.danielsapps.suite1337.core.gallery

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.DocumentsContract
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

data class CopyTransferResult(
    val copiedUris: List<Uri>,
    val succeededItems: List<GalleryMediaItem>,
    val failures: List<Pair<GalleryMediaItem, String>>
)

data class MoveTransferResult(
    val copiedCount: Int,
    val deletedCount: Int,
    val pendingDeleteIntentSender: IntentSender? = null,
    val pendingDeleteCount: Int = 0,
    val failures: List<Pair<GalleryMediaItem, String>> = emptyList()
)

data class DeleteItemsResult(
    val deletedDirectlyCount: Int,
    val pendingDeleteIntentSender: IntentSender? = null,
    val pendingDeleteCount: Int = 0,
    val failedHiddenFiles: List<String> = emptyList()
)

/**
 * Scoped-Storage-compliant Copy, Move, and Delete engine.
 *
 * - Copy inserts a new MediaStore row in `Pictures/<Album>` or `Movies/<Album>` with `IS_PENDING = 1`,
 *   stream-copies bytes from `content://` or `file://` preserving filename & `DATE_TAKEN`, then clears `IS_PENDING = 0`.
 * - Move executes the verified Copy step first, then deletes `file://` originals via `File.delete()` and
 *   `content://` originals via `ContentResolver.delete()` (app-owned) or `MediaStore.createDeleteRequest()` (API 30+ external files).
 *   Never uses `File.renameTo()`.
 */
class GalleryFileOperations(private val context: Context) {

    suspend fun copyItemsToAlbum(
        items: List<GalleryMediaItem>,
        albumName: String
    ): CopyTransferResult = withContext(Dispatchers.IO) {
        val sanitizedAlbum = sanitizeAlbumName(albumName)
        val copiedUris = mutableListOf<Uri>()
        val succeededItems = mutableListOf<GalleryMediaItem>()
        val failures = mutableListOf<Pair<GalleryMediaItem, String>>()

        for (item in items) {
            try {
                val created = copySingleItemToAlbum(item, sanitizedAlbum)
                copiedUris.add(created)
                succeededItems.add(item)
            } catch (t: Throwable) {
                failures.add(item to (t.message ?: t.javaClass.simpleName))
            }
        }

        CopyTransferResult(
            copiedUris = copiedUris,
            succeededItems = succeededItems,
            failures = failures
        )
    }

    suspend fun moveItemsToAlbum(
        items: List<GalleryMediaItem>,
        albumName: String
    ): MoveTransferResult = withContext(Dispatchers.IO) {
        // Step 1: Verified Copy into target album first (no data loss if delete is cancelled)
        val copyResult = copyItemsToAlbum(items, albumName)
        if (copyResult.succeededItems.isEmpty()) {
            return@withContext MoveTransferResult(
                copiedCount = 0,
                deletedCount = 0,
                failures = copyResult.failures
            )
        }

        // Step 2: Remove originals for items that copied successfully
        val deleteResult = deleteItems(copyResult.succeededItems)
        MoveTransferResult(
            copiedCount = copyResult.succeededItems.size,
            deletedCount = deleteResult.deletedDirectlyCount,
            pendingDeleteIntentSender = deleteResult.pendingDeleteIntentSender,
            pendingDeleteCount = deleteResult.pendingDeleteCount,
            failures = copyResult.failures
        )
    }

    suspend fun deleteItems(
        items: List<GalleryMediaItem>
    ): DeleteItemsResult = withContext(Dispatchers.IO) {
        var deletedDirectly = 0
        val needsSystemConfirmationUris = mutableListOf<Uri>()
        val failedHidden = mutableListOf<String>()
        var api29FallbackSender: IntentSender? = null

        for (item in items) {
            if (item.uri.scheme == "file") {
                val path = item.uri.path
                val deleted = path != null && runCatching { File(path).delete() }.getOrDefault(false)
                if (deleted) {
                    deletedDirectly++
                } else {
                    failedHidden.add(item.displayName)
                }
            } else if (isSafDocumentUri(context, item.uri)) {
                val removed = runCatching { DocumentsContract.deleteDocument(context.contentResolver, item.uri) }.getOrDefault(false)
                if (removed) deletedDirectly++ else failedHidden.add(item.displayName)
            } else {
                // On API 30+, attempt direct delete first (works cleanly for app-owned files);
                // collect non-owned files for a single batched MediaStore.createDeleteRequest().
                try {
                    val rows = context.contentResolver.delete(item.uri, null, null)
                    if (rows > 0) {
                        deletedDirectly++
                    } else {
                        needsSystemConfirmationUris.add(item.uri)
                    }
                } catch (sec: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        needsSystemConfirmationUris.add(item.uri)
                    } else if (sec is RecoverableSecurityException) {
                        api29FallbackSender = sec.userAction.actionIntent.intentSender
                        needsSystemConfirmationUris.add(item.uri)
                    } else {
                        failedHidden.add(item.displayName)
                    }
                }
            }
        }

        val batchedConfirmUris = needsSystemConfirmationUris.take(500)
        val intentSender = when {
            batchedConfirmUris.isEmpty() -> null
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                MediaStore.createDeleteRequest(
                    context.contentResolver,
                    batchedConfirmUris
                ).intentSender
            }
            else -> api29FallbackSender
        }

        DeleteItemsResult(
            deletedDirectlyCount = deletedDirectly,
            pendingDeleteIntentSender = intentSender,
            pendingDeleteCount = if (intentSender != null) batchedConfirmUris.size else 0,
            failedHiddenFiles = failedHidden
        )
    }

    private fun copySingleItemToAlbum(
        item: GalleryMediaItem,
        sanitizedAlbum: String
    ): Uri {
        val resolver = context.contentResolver
        val (collectionUri, relativePath) = if (item.isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                "${Environment.DIRECTORY_MOVIES}/$sanitizedAlbum"
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                "${Environment.DIRECTORY_PICTURES}/$sanitizedAlbum"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            if (item.dateTakenMs > 0L) {
                put(MediaStore.MediaColumns.DATE_TAKEN, item.dateTakenMs)
            }
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val insertedUri = resolver.insert(collectionUri, values)
            ?: throw IOException("Could not create MediaStore entry in $relativePath")

        try {
            val input = openInputStream(item.uri)
                ?: throw IOException("Cannot read source file: ${item.displayName}")
            val output = resolver.openOutputStream(insertedUri)
                ?: throw IOException("Cannot open destination stream for ${item.displayName}")

            var bytesCopied: Long
            input.use { src ->
                output.use { dst ->
                    bytesCopied = src.copyTo(dst, bufferSize = 64 * 1024)
                }
            }

            if (bytesCopied <= 0L && item.sizeBytes > 0L) {
                throw IOException("Zero bytes copied for ${item.displayName}")
            }

            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)
            return insertedUri
        } catch (t: Throwable) {
            runCatching { resolver.delete(insertedUri, null, null) }
            throw t
        }
    }

    private fun openInputStream(uri: Uri): InputStream? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).inputStream()
        }
        return context.contentResolver.openInputStream(uri)
    }

    internal fun sanitizeAlbumName(raw: String): String {
        return raw.trim()
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .trim('.')
            .ifBlank { "1337VideoEditor" }
    }
}
