package com.danielsapps.suite1337.core.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamResolverRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrityException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID

class ScopedMediaStorage(
    private val context: Context,
    private val exportDestinationManager: ExportDestinationManager = ExportDestinationManager(context)
) {

    private val scratchDir: File
        get() = File(context.cacheDir, "media_scratch").apply { mkdirs() }

    val explorerStagingDir: File
        get() = File(context.cacheDir, "explorer_staging").apply { mkdirs() }

    val smartShareCacheDir: File
        get() = File(context.cacheDir, "smart_share").apply { mkdirs() }

    val incomingShareCacheDir: File
        get() = File(context.cacheDir, "incoming_share").apply { mkdirs() }

    internal fun appContextForExport(): Context = context

    fun createScratchFile(prefix: String = "job", extension: String): File {
        val cleanExt = extension.trimStart('.').ifBlank { "mp4" }
        return File(scratchDir, "${prefix}_${UUID.randomUUID()}.$cleanExt")
    }

    fun createSmartShareFile(baseName: String, extension: String): File {
        val cleanBase = baseName
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .trim()
            .take(40)
            .ifBlank { "share" }
        val cleanExt = extension.trimStart('.').lowercase(Locale.US).ifBlank { "mp4" }
        return File(smartShareCacheDir, "${cleanBase}_${System.currentTimeMillis()}.$cleanExt")
    }

    fun createIncomingShareFile(baseName: String, extension: String): File {
        val cleanBase = baseName
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
            .trim()
            .take(48)
            .ifBlank { "incoming" }
        val cleanExt = extension.trimStart('.').lowercase(Locale.US).ifBlank { "bin" }
        val unique = UUID.randomUUID().toString().take(8)
        return File(incomingShareCacheDir, "${cleanBase}_$unique.$cleanExt")
    }

    fun fileProviderUriFor(file: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    fun cleanupStaleScratchFiles(maxAgeMs: Long = 6 * 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        scratchDir.listFiles()?.forEach { entry ->
            if (entry.lastModified() < cutoff) {
                runCatching { entry.deleteRecursively() }
            }
        }
        listOf("explorer_staging", "enhancer_scratch", "workflow_scratch").forEach { dirName ->
            val dir = File(context.cacheDir, dirName)
            if (dir.exists()) {
                dir.listFiles()?.forEach { entry ->
                    if (entry.lastModified() < cutoff) {
                        runCatching { entry.deleteRecursively() }
                    }
                }
            }
        }
    }

    /**
     * Evicts temporary Smart Share files and staged directories older than 24 hours so
     * `cacheDir/smart_share/` retains remote/APK share copies long enough for background uploads.
     */
    fun cleanupStaleSmartShareFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        smartShareCacheDir.listFiles()?.forEach { entry ->
            if (entry.lastModified() < cutoff) {
                runCatching { entry.deleteRecursively() }
            }
        }
    }

    /**
     * Copies [sourceFile] into `cacheDir/smart_share/<slot>/<originalName>` (24-hour retention)
     * preserving [originalName] for receiving apps such as Google Drive, and returns its
     * `FileProvider` `content://` URI.
     */
    fun stageFileForSmartShare(sourceFile: File, originalName: String): Uri {
        val sanitizedName = originalName
            .replace(Regex("[/\\\\:*?\"<>|]"), "_")
            .trim()
            .take(120)
            .ifBlank { sourceFile.name.ifBlank { "shared_file.bin" } }
        val parentCanonical = runCatching { smartShareCacheDir.canonicalPath }.getOrNull()
        val sourceCanonical = runCatching { sourceFile.canonicalPath }.getOrNull()
        if (parentCanonical != null && sourceCanonical != null &&
            sourceCanonical.startsWith(parentCanonical + File.separator) &&
            sourceFile.name == sanitizedName
        ) {
            sourceFile.setLastModified(System.currentTimeMillis())
            // Never reuse a corrupt/truncated cached archive from smart_share/.
            if (!TransferIntegrity.isCachedFileUsable(sourceFile, 0L)) {
                throw TransferIntegrityException(
                    "Cached smart-share file failed archive verification: $sanitizedName",
                    TransferIntegrityException.Kind.CORRUPT_ARCHIVE
                )
            }
            return fileProviderUriFor(sourceFile)
        }
        val slotDir = File(smartShareCacheDir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
        val dest = File(slotDir, sanitizedName)
        // Copy into `.<name>.1337part` (no upfront setLength), force(true), assert exact byte length and
        // ZIP Central Directory (.zip/.cbz/.epub/.docx/.xlsx/.3mf/.apk...) before the atomic rename.
        val expectedBytes = sourceFile.length()
        val sink = FileChannelPartSink(File(slotDir, ResumableTransferLedger.hiddenPartFileName(sanitizedName)), slotDir)
        try {
            sourceFile.inputStream().use { src ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    if (n > 0) sink.write(buf, 0, n)
                }
            }
            sink.commitAtomic(sanitizedName, expectedBytes)
        } catch (t: Throwable) {
            runCatching { sink.delete() }
            runCatching { slotDir.deleteRecursively() }
            throw t
        }
        val now = System.currentTimeMillis()
        dest.setLastModified(now)
        slotDir.setLastModified(now)
        return fileProviderUriFor(dest)
    }

    /**
     * Ensures [uri] is safely shareable via `content://` with 24-hour retention for files staged
     * in short-lived caches (`explorer_staging/`, `apk_install_staging/`, `incoming_share/`,
     * `media_scratch/`) or raw `file://` URIs.
     */
    fun ensureSmartShareRetentionUri(uri: Uri, displayNameHint: String? = null): Uri {
        if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            if (file.exists() && file.isFile) {
                val name = displayNameHint?.takeIf { it.isNotBlank() } ?: file.name
                val path = file.absolutePath
                val isShortLivedCache = path.contains("explorer_staging") ||
                    path.contains("apk_install_staging") ||
                    path.contains("incoming_share") ||
                    path.contains("media_scratch")
                return if (isShortLivedCache) {
                    stageFileForSmartShare(file, name)
                } else {
                    fileProviderUriFor(file)
                }
            }
        }
        val pathStr = uri.path.orEmpty()
        val isStagedProvider = uri.scheme.equals("content", ignoreCase = true) &&
            uri.authority == "${context.packageName}.fileprovider" &&
            (pathStr.contains("explorer_staging") || pathStr.contains("apk_install_staging"))
        if (isStagedProvider) {
            val safeName = displayNameHint?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "shared_file.bin" }
                ?: "shared_file.bin"
            val sanitized = safeName.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim().take(120).ifBlank { "shared_file.bin" }
            val slotDir = File(smartShareCacheDir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
            val dest = File(slotDir, sanitized)
            val copied = runCatching {
                val ok = context.contentResolver.openInputStream(uri)?.use { src ->
                    dest.outputStream().use { dst -> src.copyTo(dst, 64 * 1024) }
                } != null
                if (ok) TransferIntegrity.verifyOrDelete(dest, sanitized, 0L)
                ok
            }.getOrDefault(false)
            if (copied && dest.exists() && dest.length() > 0L) {
                val now = System.currentTimeMillis()
                dest.setLastModified(now)
                slotDir.setLastModified(now)
                return fileProviderUriFor(dest)
            }
            runCatching { slotDir.deleteRecursively() }
        }
        return uri
    }

    /**
     * Evicts staged incoming share files older than 24 hours from `cacheDir/incoming_share/`.
     */
    fun cleanupStaleIncomingShareFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        incomingShareCacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    /**
     * Evicts staged external-app handoff copies older than 24 hours from `cacheDir/external_handoff/`.
     */
    fun cleanupStaleExternalHandoffFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val handoffDir = File(context.cacheDir, "external_handoff")
        if (!handoffDir.exists()) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        handoffDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    /**
     * Evicts managed Immich editing working-cache copies older than 24 hours from
     * `cacheDir/immich_working_cache/`.
     */
    fun cleanupStaleImmichWorkingCacheFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val workingDir = File(context.cacheDir, "immich_working_cache")
        if (!workingDir.exists()) return
        val cutoff = System.currentTimeMillis() - maxAgeMs
        workingDir.listFiles()?.forEach { entry ->
            if (entry.lastModified() < cutoff) {
                runCatching { entry.deleteRecursively() }
            }
        }
    }

    fun tryTakePersistableReadPermission(uri: Uri) {
        if (!uri.scheme.equals("content", ignoreCase = true)) return
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
            // Non-persistable URI (e.g., MediaStore picker or share intent); safe to ignore.
        }
    }

    /**
     * Unified stream opener supporting `content://`, `.nomedia` `file://`, and remote virtual
     * (`smb://`, `sftp://`, `ftps://`, `webdav://`) URIs.
     */
    fun openInputStream(uri: Uri): InputStream? {
        if (RemoteStreamUri.isRemoteUriString(uri.toString())) {
            return RemoteStreamResolverRegistry.openDirectInputStream(uri.toString(), offsetBytes = 0L)
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            if (!file.exists()) throw FileNotFoundException("File not found: ${file.absolutePath}")
            return file.inputStream()
        }
        return context.contentResolver.openInputStream(uri)
    }

    /**
     * Unified read-only ParcelFileDescriptor opener supporting both `content://` and `file://` URIs
     * (plus seekable proxy file descriptors for remote virtual storage URIs).
     */
    fun openReadPfd(uri: Uri): ParcelFileDescriptor? {
        if (RemoteStreamUri.isRemoteUriString(uri.toString())) {
            return RemoteStreamResolverRegistry.openSeekableProxyPfd(context, uri)
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            if (!file.exists()) throw FileNotFoundException("File not found: ${file.absolutePath}")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        return context.contentResolver.openFileDescriptor(uri, "r")
    }

    /**
     * Direct filesystem path for a MediaStore `content://` URI — only when All-files access
     * (`MANAGE_EXTERNAL_STORAGE`) is granted; otherwise callers must use the SAF protocol.
     */
    fun resolveLocalFileOrNull(uri: Uri): File? {
        if (uri.scheme == "file") return uri.path?.let(::File)?.takeIf { it.exists() }
        if (uri.scheme != "content" || uri.authority != android.provider.MediaStore.AUTHORITY) return null
        if (!com.danielsapps.suite1337.core.gallery.AllFilesAccess.isGranted()) return null
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.MediaStore.MediaColumns.DATA),
                null,
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()?.let(::File)?.takeIf { it.exists() }
    }

    /**
     * Resolves [uri] to an FFmpegKit-safe input path or SAF parameter (`saf:...`) without copying
     * large `content://` files when direct access or SAF descriptors are available.
     * Note: SAF parameters are one-shot per FFmpeg session; acquire a fresh value per execute call.
     */
    fun resolveFfmpegReadParameter(uri: Uri): String? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).takeIf { it.canRead() }?.absolutePath
        }
        resolveLocalFileOrNull(uri)?.takeIf { it.canRead() }?.let { return it.absolutePath }
        if (uri.scheme == "content" && !RemoteStreamUri.isRemoteUriString(uri.toString())) {
            return runCatching { FFmpegKitConfig.getSafParameterForRead(context, uri) }.getOrNull()
        }
        return null
    }

    /**
     * Resolves a writable [uri] (e.g. a pre-created SAF `content://` document or `file://` path)
     * to a writable path or FFmpegKit `saf:...` write parameter.
     */
    fun resolveFfmpegWriteParameter(uri: Uri): String? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).absolutePath
        }
        if (uri.scheme == "content" && !RemoteStreamUri.isRemoteUriString(uri.toString())) {
            return runCatching { FFmpegKitConfig.getSafParameterForWrite(context, uri) }.getOrNull()
        }
        return null
    }

    /**
     * Resolves [uri] directly via [resolveFfmpegReadParameter] (`file://` path or one-shot
     * `FFmpegKitConfig.getSafParameterForRead` descriptor for `content://`), falling back to a
     * scratch file appended to [scratchSink] only when a direct/SAF descriptor is unavailable.
     */
    suspend fun acquireFfmpegInputArg(
        uri: Uri,
        prefix: String,
        fallbackExtension: String,
        scratchSink: MutableList<File>
    ): String {
        resolveFfmpegReadParameter(uri)?.let { return it }
        return copyUriToScratchFile(uri, prefix, fallbackExtension).also { scratchSink += it }.absolutePath
    }

    /**
     * Returns an FFmpegKit-safe direct or `saf:...` write target for [explicitOutputUri] when the
     * output container does not require random-access seeking (e.g., MP4/MOV `+faststart`).
     */
    fun acquireFfmpegOutputArgOrNull(
        explicitOutputUri: Uri?,
        requiresSeekableContainer: Boolean
    ): String? {
        if (explicitOutputUri == null || requiresSeekableContainer) return null
        return resolveFfmpegWriteParameter(explicitOutputUri)
    }

    /**
     * Best-effort deletion for partial direct-write outputs (`file://` or `content://` SAF URI)
     * when an export fails or is cancelled.
     */
    fun deletePartialOutputBestEffort(uri: Uri?) {
        if (uri == null) return
        if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
            runCatching { File(uri.path!!).delete() }
            return
        }
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val deletedViaDoc = runCatching {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            }.getOrDefault(false)
            if (!deletedViaDoc) {
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
        }
    }

    fun resolveDisplayName(uri: Uri): String {
        RemoteStreamUri.parse(uri.toString())?.let { return it.fileName }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).name
        }
        val resolver = context.contentResolver
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "media_${System.currentTimeMillis()}"
    }

    fun resolveFileSizeBytes(uri: Uri): Long? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            return if (file.exists()) file.length() else null
        }
        val resolver = context.contentResolver
        try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        return cursor.getLong(idx)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return runCatching {
            openReadPfd(uri)?.use { it.statSize.takeIf { sz -> sz >= 0L } }
        }.getOrNull()
    }

    fun resolveExtension(uri: Uri, fallback: String = "mp4"): String {
        val displayName = resolveDisplayName(uri)
        val fromName = displayName.substringAfterLast('.', "")
        if (fromName.isNotBlank() && fromName.length <= 6) {
            return fromName.lowercase(Locale.US)
        }
        val mime = context.contentResolver.getType(uri)
        MediaFormatRegistry.fromMimeType(mime)?.let { return it.extension }
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return (fromMime ?: fallback).lowercase(Locale.US)
    }

    suspend fun copyUriToScratchFile(
        uri: Uri,
        prefix: String = "in",
        fallbackExtension: String = "mp4"
    ): File = withContext(Dispatchers.IO) {
        val ext = resolveExtension(uri, fallbackExtension)
        val target = createScratchFile(prefix, ext)
        val inputStream = openInputStream(uri)
            ?: throw IOException("Unable to open input stream for $uri")
        try {
            inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) output.write(buffer, 0, read)
                    }
                }
            }
            target
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw t
        }
    }

    /**
     * Routes permanent studio exports through [ExportDestinationManager], applying the user's
     * configured save directory (`DCIM/1337 Suite`, `Music/1337 Suite`, or custom
     * `OpenDocumentTree`), filename template, and collision rule.
     */
    suspend fun commitScratchFile(
        scratchFile: File,
        explicitTargetUri: Uri?,
        suggestedBaseName: String,
        extension: String,
        mimeType: String,
        subFolderName: String = DEFAULT_STUDIO_SUBFOLDER,
        dateTakenMs: Long? = null,
        resolutionLabel: String? = null,
        codecLabel: String? = null,
        toolLabel: String? = null
    ): Uri = withContext(Dispatchers.IO) {
        val effectiveRelativeOverride = if (subFolderName != DEFAULT_STUDIO_SUBFOLDER && subFolderName.isNotBlank()) {
            val cleanFolder = subFolderName.trim()
                .replace(Regex("[/\\\\:*?\"<>|]"), "_")
                .trim('.')
            if (cleanFolder.isNotBlank()) {
                val baseDir = ExportDestinationManager.defaultRelativePathForMime(mimeType)
                    .substringBefore('/')
                "$baseDir/$cleanFolder"
            } else {
                null
            }
        } else {
            null
        }

        exportDestinationManager.exportFile(
            sourceFile = scratchFile,
            extension = extension,
            mimeType = mimeType,
            filenameContext = ExportFilenameContext(
                originalName = suggestedBaseName,
                resolution = resolutionLabel,
                codec = codecLabel,
                tool = toolLabel
            ),
            explicitTargetUri = explicitTargetUri,
            explicitRelativePath = effectiveRelativeOverride,
            dateTakenMs = dateTakenMs
        )
    }

    suspend fun insertFileIntoMediaStore(
        sourceFile: File,
        displayName: String,
        mimeType: String,
        subFolderName: String = DEFAULT_STUDIO_SUBFOLDER,
        explicitRelativePath: String? = null,
        dateTakenMs: Long? = null
    ): Uri = withContext(Dispatchers.IO) {
        val ext = displayName.substringAfterLast('.', "")
            .ifBlank { MediaFormatRegistry.fromMimeType(mimeType)?.extension ?: "bin" }
        val effectiveRelPath = explicitRelativePath?.takeIf { it.isNotBlank() } ?: run {
            if (subFolderName != DEFAULT_STUDIO_SUBFOLDER && subFolderName.isNotBlank()) {
                val cleanFolder = subFolderName.trim()
                    .replace(Regex("[/\\\\:*?\"<>|]"), "_")
                    .trim('.')
                if (cleanFolder.isNotBlank()) {
                    val root = ExportDestinationManager.defaultRelativePathForMime(mimeType).substringBefore('/')
                    "$root/$cleanFolder"
                } else null
            } else null
        }

        exportDestinationManager.exportFile(
            sourceFile = sourceFile,
            extension = ext,
            mimeType = mimeType,
            filenameContext = ExportFilenameContext(originalName = displayName),
            explicitRelativePath = effectiveRelPath,
            dateTakenMs = dateTakenMs,
            useDirectDisplayName = displayName
        )
    }

    suspend fun saveBitmapToMediaStore(
        bitmap: Bitmap,
        explicitTargetUri: Uri?,
        suggestedBaseName: String,
        format: Bitmap.CompressFormat,
        quality: Int
    ): Uri = withContext(Dispatchers.IO) {
        val (ext, mime) = when (format) {
            Bitmap.CompressFormat.PNG -> "png" to "image/png"
            else -> "jpg" to "image/jpeg"
        }
        val scratch = createScratchFile("frame", ext)
        try {
            scratch.outputStream().use { out ->
                if (!bitmap.compress(format, quality.coerceIn(1, 100), out)) {
                    throw IOException("Failed to encode bitmap frame.")
                }
            }
            commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = explicitTargetUri,
                suggestedBaseName = suggestedBaseName,
                extension = ext,
                mimeType = mime,
                resolutionLabel = "${bitmap.width}x${bitmap.height}",
                codecLabel = ext,
                toolLabel = "frame"
            )
        } finally {
            scratch.delete()
        }
    }

    fun getString(@StringRes resId: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) context.getString(resId) else context.getString(resId, *formatArgs)

    fun getQuantityString(@PluralsRes resId: Int, quantity: Int, vararg formatArgs: Any): String =
        if (formatArgs.isEmpty()) {
            context.resources.getQuantityString(resId, quantity)
        } else {
            context.resources.getQuantityString(resId, quantity, *formatArgs)
        }

    companion object {
        const val DEFAULT_STUDIO_SUBFOLDER = ExportDestinationManager.DEFAULT_APP_EXPORT_FOLDER
    }
}
