package com.danielsapps.suite1337.core.gallery

import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.annotation.StringRes
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class BatchRenameSpec(
    val pattern: String = "{original}",
    val prefix: String = "",
    val suffix: String = "",
    val findText: String = "",
    val replaceText: String = "",
    val startIndex: Int = 1,
    val zeroPadDigits: Int = 3
)

enum class DateFixSourceMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    FROM_EXIF_DATE_TAKEN(
        R.string.batch_rename_date_src_exif_label,
        R.string.batch_rename_date_src_exif_sub
    ),
    FROM_FILENAME_TIMESTAMP(
        R.string.batch_rename_date_src_filename_label,
        R.string.batch_rename_date_src_filename_sub
    ),
    CUSTOM_DATE_TIME(
        R.string.batch_rename_date_src_custom_label,
        R.string.batch_rename_date_src_custom_sub
    )
}

data class BatchRenamePreviewRow(
    val item: GalleryMediaItem,
    val newDisplayName: String,
    val parsedTimestampMs: Long? = null
)

data class BatchRenameExecutionResult(
    val succeededCount: Int,
    val createdUris: List<Uri>,
    val failures: List<Pair<GalleryMediaItem, String>>
)

data class ExplorerBatchRenamePreviewRow(
    val node: ExplorerNode,
    val newName: String
)

data class ExplorerBatchRenameResult(
    val succeededCount: Int,
    val renamedNodes: List<ExplorerNode>,
    val failures: List<Pair<ExplorerNode, String>>
)

/**
 * Offline Batch Rename & EXIF/Filename Date Fixer using Scoped Storage.
 */
class BatchRenameDateFixer(
    private val context: Context,
    private val storage: ScopedMediaStorage
) {

    fun buildRenamePreviews(
        items: List<GalleryMediaItem>,
        spec: BatchRenameSpec
    ): List<BatchRenamePreviewRow> {
        val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val usedNames = mutableSetOf<String>()

        return items.mapIndexed { idx, item ->
            val origBase = item.displayName.substringBeforeLast('.')
            val ext = item.extension.ifBlank { item.displayName.substringAfterLast('.', "") }
            val epochMs = if (item.dateTakenMs > 0L) item.dateTakenMs else item.dateModifiedSec * 1000L
            val dateStr = if (epochMs > 0L) dateFmt.format(Date(epochMs)) else "00000000"
            val indexNum = spec.startIndex + idx
            val indexStr = indexNum.toString().padStart(spec.zeroPadDigits.coerceIn(1, 6), '0')

            var candidateBase = spec.pattern
                .replace("{original}", origBase)
                .replace("{date}", dateStr)
                .replace("{index}", indexStr)
                .replace("{folder}", item.bucketName.replace(Regex("[^a-zA-Z0-9_-]"), "_"))

            if (spec.findText.isNotEmpty()) {
                candidateBase = candidateBase.replace(spec.findText, spec.replaceText)
            }
            candidateBase = (spec.prefix + candidateBase + spec.suffix)
                .replace(Regex("[/\\\\:*?\"<>|]"), "_")
                .trim()
                .ifBlank { "media_$indexStr" }

            var finalName = if (ext.isNotBlank()) "$candidateBase.$ext" else candidateBase
            var collisionCounter = 1
            while (!usedNames.add(finalName.lowercase(Locale.US))) {
                finalName = if (ext.isNotBlank()) {
                    "${candidateBase}_$collisionCounter.$ext"
                } else {
                    "${candidateBase}_$collisionCounter"
                }
                collisionCounter++
            }
            BatchRenamePreviewRow(item = item, newDisplayName = finalName)
        }
    }

    /**
     * On API 30+, requests Scoped Storage write access for MediaStore `content://` URIs so
     * in-place `DISPLAY_NAME` / `DATE_TAKEN` updates succeed without duplicating files.
     */
    fun createWriteRequestIfNeeded(items: List<GalleryMediaItem>): IntentSender? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val mediaStoreUris = items
            .map { it.uri }
            .filter { it.scheme == "content" && it.authority == MediaStore.AUTHORITY }
            .distinct()
        if (mediaStoreUris.isEmpty()) return null
        return runCatching {
            MediaStore.createWriteRequest(context.contentResolver, mediaStoreUris).intentSender
        }.getOrNull()
    }

    suspend fun applyBatchRename(
        previews: List<BatchRenamePreviewRow>
    ): BatchRenameExecutionResult = withContext(Dispatchers.IO) {
        val created = mutableListOf<Uri>()
        val failures = mutableListOf<Pair<GalleryMediaItem, String>>()
        var ok = 0

        for (row in previews) {
            val item = row.item
            if (row.newDisplayName == item.displayName) {
                ok++
                continue
            }
            try {
                if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
                    val src = File(item.uri.path!!)
                    val dst = renameLocalFileSafely(src, row.newDisplayName)
                    created += Uri.fromFile(dst)
                    ok++
                } else if (DocumentsContract.isDocumentUri(context, item.uri)) {
                    val doc = DocumentFile.fromSingleUri(context, item.uri)
                    if (doc != null && doc.renameTo(row.newDisplayName)) {
                        created += doc.uri
                        ok++
                    } else {
                        failures += item to "SAF document provider declined rename."
                    }
                } else {
                    // Attempt in-place DISPLAY_NAME update (succeeds on app-owned entries or after
                    // MediaStore.createWriteRequest); otherwise fall back to non-destructive copy.
                    val directUpdated = runCatching {
                        val cv = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, row.newDisplayName)
                        }
                        context.contentResolver.update(item.uri, cv, null, null) > 0
                    }.getOrDefault(false)

                    if (directUpdated) {
                        created += item.uri
                        ok++
                    } else {
                        val scratch = storage.copyUriToScratchFile(item.uri, "ren", item.extension)
                        try {
                            val newUri = storage.insertFileIntoMediaStore(
                                sourceFile = scratch,
                                displayName = row.newDisplayName,
                                mimeType = item.mimeType,
                                explicitRelativePath = item.relativePath.takeIf { it.isNotBlank() },
                                dateTakenMs = item.dateTakenMs.takeIf { it > 0L }
                            )
                            created += newUri
                            ok++
                        } finally {
                            scratch.delete()
                        }
                    }
                }
            } catch (t: Throwable) {
                failures += item to (t.message ?: t.javaClass.simpleName)
            }
        }
        BatchRenameExecutionResult(ok, created, failures)
    }

    fun buildExplorerRenamePreviews(
        nodes: List<ExplorerNode>,
        spec: BatchRenameSpec,
        folderName: String
    ): List<ExplorerBatchRenamePreviewRow> {
        val dateFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val usedNames = mutableSetOf<String>()
        val cleanFolder = folderName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "Folder" }

        return nodes.mapIndexed { idx, node ->
            val (origBase, ext) = ExplorerPathUtils.splitStemAndExtension(node.name, node.isDirectory)
            val dateStr = if (node.lastModifiedMs > 0L) dateFmt.format(Date(node.lastModifiedMs)) else "00000000"
            val indexNum = spec.startIndex + idx
            val indexStr = indexNum.toString().padStart(spec.zeroPadDigits.coerceIn(1, 6), '0')

            var candidateBase = spec.pattern
                .replace("{original}", origBase)
                .replace("{date}", dateStr)
                .replace("{index}", indexStr)
                .replace("{folder}", cleanFolder)

            if (spec.findText.isNotEmpty()) {
                candidateBase = candidateBase.replace(spec.findText, spec.replaceText)
            }
            candidateBase = (spec.prefix + candidateBase + spec.suffix)
                .replace(Regex("[/\\\\:*?\"<>|]"), "_")
                .trim()
                .ifBlank { "item_$indexStr" }

            var finalName = if (ext.isNotBlank()) "$candidateBase.$ext" else candidateBase
            var collisionCounter = 1
            while (!usedNames.add(finalName.lowercase(Locale.US))) {
                finalName = if (ext.isNotBlank()) {
                    "${candidateBase}_$collisionCounter.$ext"
                } else {
                    "${candidateBase}_$collisionCounter"
                }
                collisionCounter++
            }
            ExplorerBatchRenamePreviewRow(node = node, newName = finalName)
        }
    }

    suspend fun applyExplorerBatchRename(
        fs: ExplorerFileSystem,
        previews: List<ExplorerBatchRenamePreviewRow>
    ): ExplorerBatchRenameResult = withContext(Dispatchers.IO) {
        val renamed = mutableListOf<ExplorerNode>()
        val failures = mutableListOf<Pair<ExplorerNode, String>>()
        var ok = 0

        for (row in previews) {
            if (row.newName == row.node.name) {
                renamed += row.node
                ok++
                continue
            }
            runCatching {
                fs.rename(row.node.path, row.newName)
            }.onSuccess { updated ->
                renamed += updated
                ok++
            }.onFailure { err ->
                failures += row.node to (err.message ?: err.javaClass.simpleName)
            }
        }
        ExplorerBatchRenameResult(ok, renamed, failures)
    }

    suspend fun previewDateFixes(
        items: List<GalleryMediaItem>,
        mode: DateFixSourceMode,
        customTimestampMs: Long
    ): List<BatchRenamePreviewRow> = withContext(Dispatchers.IO) {
        items.mapIndexed { idx, item ->
            val resolvedMs = when (mode) {
                DateFixSourceMode.FROM_EXIF_DATE_TAKEN -> readExifDateMs(item.uri)
                DateFixSourceMode.FROM_FILENAME_TIMESTAMP -> parseTimestampFromFilename(item.displayName)
                DateFixSourceMode.CUSTOM_DATE_TIME -> customTimestampMs + (idx * 1000L)
            }
            BatchRenamePreviewRow(
                item = item,
                newDisplayName = item.displayName,
                parsedTimestampMs = resolvedMs
            )
        }
    }

    suspend fun applyDateFixes(
        rows: List<BatchRenamePreviewRow>,
        writeExifDateForJpeg: Boolean = true
    ): BatchRenameExecutionResult = withContext(Dispatchers.IO) {
        val created = mutableListOf<Uri>()
        val failures = mutableListOf<Pair<GalleryMediaItem, String>>()
        val exifDateFmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
        var ok = 0

        for (row in rows) {
            val targetMs = row.parsedTimestampMs ?: continue
            val item = row.item
            try {
                if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
                    val file = File(item.uri.path!!)
                    if (writeExifDateForJpeg && !item.isVideo && item.extension.lowercase(Locale.US) in setOf("jpg", "jpeg")) {
                        runCatching {
                            val exif = ExifInterface(file.absolutePath)
                            val formatted = exifDateFmt.format(Date(targetMs))
                            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formatted)
                            exif.setAttribute(ExifInterface.TAG_DATETIME, formatted)
                            exif.saveAttributes()
                        }
                    }
                    file.setLastModified(targetMs)
                    created += item.uri
                    ok++
                } else {
                    val directUpdated = runCatching {
                        val cv = ContentValues().apply {
                            put(MediaStore.MediaColumns.DATE_TAKEN, targetMs)
                            put(MediaStore.MediaColumns.DATE_MODIFIED, targetMs / 1000L)
                        }
                        context.contentResolver.update(item.uri, cv, null, null) > 0
                    }.getOrDefault(false)

                    if (directUpdated) {
                        created += item.uri
                        ok++
                    } else {
                        val scratch = storage.copyUriToScratchFile(item.uri, "dtfix", item.extension)
                        try {
                            if (writeExifDateForJpeg && !item.isVideo && item.extension.lowercase(Locale.US) in setOf("jpg", "jpeg")) {
                                runCatching {
                                    val exif = ExifInterface(scratch.absolutePath)
                                    val formatted = exifDateFmt.format(Date(targetMs))
                                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formatted)
                                    exif.setAttribute(ExifInterface.TAG_DATETIME, formatted)
                                    exif.saveAttributes()
                                }
                            }
                            val base = item.displayName.substringBeforeLast('.')
                            val ext = item.extension.ifBlank { "jpg" }
                            val savedUri = storage.insertFileIntoMediaStore(
                                sourceFile = scratch,
                                displayName = "${base}_dated.$ext",
                                mimeType = item.mimeType,
                                explicitRelativePath = item.relativePath.takeIf { it.isNotBlank() },
                                dateTakenMs = targetMs
                            )
                            created += savedUri
                            ok++
                        } finally {
                            scratch.delete()
                        }
                    }
                }
            } catch (t: Throwable) {
                failures += item to (t.message ?: t.javaClass.simpleName)
            }
        }
        BatchRenameExecutionResult(ok, created, failures)
    }

    private fun readExifDateMs(uri: Uri): Long? {
        return runCatching {
            storage.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                    ?: return@use null
                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time
            }
        }.getOrNull()
    }

    companion object {
        private val FULL_TS_REGEX = Regex("(20\\d{2}|19\\d{2})[_\\-]?([01]\\d)[_\\-]?([0-3]\\d)[_\\-T ]([0-2]\\d)[_\\-:]?([0-5]\\d)[_\\-:]?([0-5]\\d)")
        private val DATE_ONLY_REGEX = Regex("(20\\d{2}|19\\d{2})[_\\-]?([01]\\d)[_\\-]?([0-3]\\d)")

        /**
         * Safely renames a local `file://` item without ever calling `File.renameTo()` and
         * without truncating the source on case-insensitive Android/FUSE/VFAT filesystems.
         *
         * Copies to a unique sibling temporary file first, verifies exact byte length, removes the
         * source, and atomically moves the temporary file to the final target via `Files.move`.
         */
        internal fun renameLocalFileSafely(src: File, newDisplayName: String): File {
            if (!src.exists() || !src.isFile) {
                throw IllegalStateException("Source file does not exist: ${src.name}")
            }
            val parent = src.parentFile
                ?: throw IllegalStateException("Source file has no parent directory: ${src.name}")
            val dst = File(parent, newDisplayName)
            if (src.name == dst.name) return src

            val isCaseOnlyRename = src.name.equals(dst.name, ignoreCase = true)
            if (!isCaseOnlyRename && dst.exists()) {
                throw IllegalStateException("Target file already exists: ${dst.name}")
            }

            val srcLength = src.length()
            val srcModified = src.lastModified()
            val tempSibling = File(parent, ".ren_${UUID.randomUUID().toString().take(8)}_${dst.name}")
            try {
                var bytesCopied = 0L
                src.inputStream().use { input ->
                    tempSibling.outputStream().use { output ->
                        bytesCopied = input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                if (!tempSibling.exists() || bytesCopied != srcLength || tempSibling.length() != srcLength) {
                    throw IllegalStateException("Verified copy failed for ${src.name}")
                }
                tempSibling.setLastModified(srcModified)

                if (!src.delete()) {
                    throw IllegalStateException("Could not remove original file ${src.name}")
                }
                Files.move(
                    tempSibling.toPath(),
                    dst.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                dst.setLastModified(srcModified)
                return dst
            } catch (t: Throwable) {
                // Only clean up tempSibling; never delete dst if it wasn't created by us.
                if (tempSibling.exists()) {
                    runCatching { tempSibling.delete() }
                }
                throw t
            }
        }

        fun parseTimestampFromFilename(fileName: String): Long? {
            FULL_TS_REGEX.find(fileName)?.let { m ->
                val raw = "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]} ${m.groupValues[4]}:${m.groupValues[5]}:${m.groupValues[6]}"
                return runCatching {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }.parse(raw)?.time
                }.getOrNull()
            }
            DATE_ONLY_REGEX.find(fileName)?.let { m ->
                val raw = "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]} 12:00:00"
                return runCatching {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }.parse(raw)?.time
                }.getOrNull()
            }
            return null
        }
    }
}
