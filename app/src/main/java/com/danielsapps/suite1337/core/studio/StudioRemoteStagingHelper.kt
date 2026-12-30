package com.danielsapps.suite1337.core.studio

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Tracks a remote (`smb://`, `sftp://`, `ftps://`, `webdav://`, `cloud://`, `s3://`,
 * `cryptomator://`) source staged into `cacheDir/incoming_share/` for `MediaStudioScreen`.
 */
data class RemoteStudioOrigin(
    val originalUri: Uri,
    val mountId: String,
    val providerType: ExplorerProviderType,
    val remoteParentPath: String,
    val remoteFileName: String,
    val serverLabel: String
)

object StudioRemoteStagingHelper {

    suspend fun stageRemoteUriToIncomingShare(
        uri: Uri,
        storage: ScopedMediaStorage,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?,
        onProgress: (bytesCopied: Long, totalBytes: Long, percent: Int) -> Unit
    ): Pair<File, RemoteStudioOrigin> = withContext(Dispatchers.IO) {
        val remote = UniversalPhotoStreamResolver.resolveRemoteLocation(
            uriString = uri.toString(),
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        ) ?: throw IOException("Remote storage mount unavailable for $uri")
        val statNode = runCatching { remote.fileSystem.stat(remote.normalizedPath) }.getOrNull()
        val totalBytes = statNode?.sizeBytes?.coerceAtLeast(0L) ?: 0L
        val ext = remote.fileName.substringAfterLast('.', "bin").ifBlank { "bin" }
        val baseName = remote.fileName.substringBeforeLast('.', remote.fileName).ifBlank { "remote_media" }
        val stagedFile = storage.createIncomingShareFile(baseName, ext)
        try {
            val input = remote.fileSystem.openInputStream(remote.normalizedPath)
            var copied = 0L
            var lastEmitMs = 0L
            input.use { src ->
                FileOutputStream(stagedFile).use { dst ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = src.read(buf)
                        if (n <= 0) break
                        dst.write(buf, 0, n)
                        copied += n
                        val nowMs = System.nanoTime() / 1_000_000L
                        if (nowMs - lastEmitMs >= 100L) {
                            lastEmitMs = nowMs
                            val pct = if (totalBytes > 0L) ((copied * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                            onProgress(copied, totalBytes, pct)
                        }
                    }
                    dst.flush()
                }
            }
            onProgress(copied, maxOf(totalBytes, copied), 100)
            val origin = RemoteStudioOrigin(
                originalUri = uri,
                mountId = remote.mountId,
                providerType = remote.fileSystem.providerType,
                remoteParentPath = remote.parentPath,
                remoteFileName = remote.fileName,
                serverLabel = remote.serverLabel
            )
            stagedFile to origin
        } catch (t: Throwable) {
            runCatching { stagedFile.delete() }
            throw t
        }
    }

    suspend fun uploadExportBackToRemoteFolder(
        context: Context,
        exportedUri: Uri,
        origin: RemoteStudioOrigin,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val fs = mountRegistry?.getFileSystem(origin.mountId)
                ?: remoteStorageCoordinator?.fileSystemForMountId(origin.mountId)
                ?: throw IOException("Remote mount unavailable: ${origin.serverLabel}")
            val desiredName = if (exportedUri.scheme == "file" && !exportedUri.path.isNullOrBlank()) {
                File(exportedUri.path!!).name
            } else {
                ScopedMediaStorage(context).resolveDisplayName(exportedUri).ifBlank {
                    "edited_${origin.remoteFileName}"
                }
            }
            val mimeType = ExplorerPathUtils.guessMimeType(desiredName, isDirectory = false)
            val tempFile = File.createTempFile("studio_up_", ".tmp", context.cacheDir)
            try {
                val copiedOk = if (exportedUri.scheme == "file" && !exportedUri.path.isNullOrBlank()) {
                    val f = File(exportedUri.path!!)
                    if (f.isFile) {
                        FileInputStream(f).use { inp -> FileOutputStream(tempFile).use { inp.copyTo(it, 64 * 1024) } }
                        true
                    } else false
                } else {
                    context.contentResolver.openInputStream(exportedUri)?.use { inp ->
                        FileOutputStream(tempFile).use { inp.copyTo(it, 64 * 1024) }
                        true
                    } ?: false
                }
                if (!copiedOk) throw IOException("Could not read exported file for remote upload.")
                val commit = UniversalPhotoStreamResolver.saveCroppedBytesToExplorerFs(
                    fs = fs,
                    parentPath = origin.remoteParentPath,
                    targetFileName = desiredName,
                    mimeType = mimeType,
                    overwrite = false,
                    outputFile = tempFile,
                    mirroredThumbDbStore = remoteStorageCoordinator?.mirroredThumbDbStore,
                    serverLabel = origin.serverLabel
                )
                commit.savedName
            } finally {
                runCatching { tempFile.delete() }
            }
        }
    }
}
