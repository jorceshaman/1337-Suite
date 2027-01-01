package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import java.util.Base64
import java.util.Locale

/**
 * Bucket ids for hidden folders that were discovered through a SAF tree grant (the fallback used
 * when All-files access is unavailable). Always begins with `"hidden:"` so every guard that keys on
 * [MediaStoreRepository.HIDDEN_BUCKET_PREFIX] keeps working, and is never numeric.
 */
object SafBucketId {
    private const val PREFIX = MediaStoreRepository.HIDDEN_BUCKET_PREFIX + "saf:"
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encode(treeUri: String, documentId: String): String =
        PREFIX + enc.encodeToString(treeUri.toByteArray(Charsets.UTF_8)) + ":" +
            enc.encodeToString(documentId.toByteArray(Charsets.UTF_8))

    /** `(treeUri, documentId)` or `null` when [bucketId] is not a SAF hidden-folder id. */
    fun decode(bucketId: String): Pair<String, String>? {
        if (!bucketId.startsWith(PREFIX)) return null
        val parts = bucketId.removePrefix(PREFIX).split(':')
        if (parts.size != 2) return null
        return runCatching {
            String(dec.decode(parts[0]), Charsets.UTF_8) to String(dec.decode(parts[1]), Charsets.UTF_8)
        }.getOrNull()
    }
}

/**
 * Storage Access Framework counterpart of [NomediaCrawler]: walks user-granted tree roots with
 * `DocumentsContract` and surfaces only `.nomedia`-hidden folders (the same ancestor-inheritance
 * rule as the file crawler), using `content://` document URIs.
 */
internal class SafNomediaScanner(private val context: Context) {

    private data class Child(
        val documentId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val modifiedMs: Long
    ) {
        val isDirectory: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    fun scanHiddenFolders(treeUriStrings: Set<String>, maxDepth: Int = 12): List<GalleryMediaItem> {
        val out = mutableListOf<GalleryMediaItem>()
        treeUriStrings.forEach { raw ->
            val tree = runCatching { Uri.parse(raw) }.getOrNull() ?: return@forEach
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
                ?: return@forEach
            walk(
                tree = tree,
                dirDocId = rootDocId,
                dirName = rootDocId.substringAfterLast(':').substringAfterLast('/').ifBlank {
                    context.getString(R.string.gallery_fallback_storage)
                },
                relPath = "",
                ancestorHasNomedia = false,
                depth = 0,
                maxDepth = maxDepth,
                out = out
            )
        }
        return out
    }

    /** Direct media files of one hidden SAF folder (used by Folder Detail). */
    fun listHiddenDirectory(bucketId: String): List<GalleryMediaItem> {
        val (treeRaw, docId) = SafBucketId.decode(bucketId) ?: return emptyList()
        val tree = runCatching { Uri.parse(treeRaw) }.getOrNull() ?: return emptyList()
        val name = docId.substringAfterLast('/').substringAfterLast(':').ifBlank {
            context.getString(R.string.gallery_fallback_hidden)
        }
        return children(tree, docId)
            .filter { !it.isDirectory }
            .mapNotNull { toItem(tree, bucketId, name, "$name/", it) }
    }

    private fun walk(
        tree: Uri,
        dirDocId: String,
        dirName: String,
        relPath: String,
        ancestorHasNomedia: Boolean,
        depth: Int,
        maxDepth: Int,
        out: MutableList<GalleryMediaItem>
    ) {
        if (depth > maxDepth || NomediaCrawler.isSkippedDirectory(relPath)) return
        val kids = children(tree, dirDocId)
        val direct = kids.any { !it.isDirectory && it.name.equals(NomediaCrawler.NOMEDIA_FILE, ignoreCase = true) }
        val dot = depth > 0 && dirName.startsWith(".")
        val hidden = NomediaCrawler.inheritedHidden(ancestorHasNomedia, direct, dot)
        if (hidden) {
            val bucketId = SafBucketId.encode(tree.toString(), dirDocId)
            val displayRel = if (relPath.isEmpty()) "$dirName/" else "$relPath/"
            kids.filter { !it.isDirectory }.forEach { child ->
                toItem(
                    tree,
                    bucketId,
                    dirName.ifBlank { context.getString(R.string.gallery_fallback_hidden) },
                    displayRel,
                    child
                )?.let(out::add)
            }
        }
        kids.filter { it.isDirectory }.forEach { child ->
            val childRel = if (relPath.isEmpty()) child.name else "$relPath/${child.name}"
            if (NomediaCrawler.isSkippedDirectory(childRel)) return@forEach
            walk(
                tree = tree,
                dirDocId = child.documentId,
                dirName = child.name,
                relPath = childRel,
                ancestorHasNomedia = hidden,
                depth = depth + 1,
                maxDepth = maxDepth,
                out = out
            )
        }
    }

    private fun toItem(
        tree: Uri,
        bucketId: String,
        bucketName: String,
        relPath: String,
        child: Child
    ): GalleryMediaItem? {
        if (child.name.startsWith(".") || child.size <= 0L) return null
        val ext = child.name.substringAfterLast('.', "").lowercase(Locale.US)
        val spec = MediaFormatRegistry.fromExtension(ext) ?: return null
        val modMs = GallerySortComparators.normalizeEpochMs(child.modifiedMs)
        return GalleryMediaItem(
            id = "hidden:saf:$tree:${child.documentId}",
            mediaStoreId = null,
            uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.documentId),
            displayName = child.name,
            mimeType = spec.canonicalMime,
            extension = ext,
            sizeBytes = child.size,
            width = 0,
            height = 0,
            durationMs = 0L,
            dateModifiedSec = modMs / 1_000L,
            dateTakenMs = modMs,
            bucketId = bucketId,
            bucketName = bucketName,
            relativePath = relPath,
            isVideo = spec.family == MediaFamily.VIDEO,
            isHiddenFile = true,
            mediaFamily = spec.family,
            dateModifiedMs = modMs
        )
    }

    private fun children(tree: Uri, parentDocId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val result = mutableListOf<Child>()
        runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    result += Child(
                        documentId = c.getString(0) ?: continue,
                        name = c.getString(1) ?: continue,
                        mimeType = c.getString(2).orEmpty(),
                        size = if (c.isNull(3)) 0L else c.getLong(3),
                        modifiedMs = if (c.isNull(4)) 0L else c.getLong(4)
                    )
                }
            }
        }
        return result
    }
}

/** True for Storage Access Framework document URIs (never MediaStore rows, which use `createDeleteRequest`). */
internal fun isSafDocumentUri(context: Context, uri: Uri): Boolean =
    uri.scheme == "content" &&
        uri.authority != android.provider.MediaStore.AUTHORITY &&
        runCatching { DocumentsContract.isDocumentUri(context, uri) }.getOrDefault(false)
