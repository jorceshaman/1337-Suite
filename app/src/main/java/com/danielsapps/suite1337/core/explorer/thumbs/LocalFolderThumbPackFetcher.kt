package com.danielsapps.suite1337.core.explorer.thumbs

import android.net.Uri
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem

/**
 * Coil 3 [Fetcher] that serves small thumbnail requests (`<= 512px`) for local `File` / `file://`
 * media directly from the parent folder's `.1337thumbs.pack` v2 file (`CachePolicy.DISABLED`, zero
 * app `cacheDir` thumbnail growth). Returns `null` when no matching fresh entry exists so Coil's
 * normal offline decoder takes over seamlessly.
 */
class LocalFolderThumbPackFetcher(
    private val file: File,
    private val store: UniversalFolderThumbPackStore
) : Fetcher {
    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val parent = file.parentFile ?: return@withContext null
        if (!file.isFile || ThumbPackSelfWriteGuard.isPackFileName(file.name)) return@withContext null
        val folderKey = "local::${parent.absolutePath}"
        val backend = LocalFolderThumbPackBackend(parent)
        val bytes = store.lookupBlob(
            folderKey = folderKey,
            backend = backend,
            fileName = file.name,
            expectedSizeBytes = file.length(),
            expectedModifiedMs = file.lastModified()
        ) ?: return@withContext null
        val mime = when {
            FolderThumbPackCodec.isWebpBytes(bytes) -> "image/webp"
            bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0x89 -> "image/png"
            else -> "image/jpeg"
        }
        SourceFetchResult(
            source = ImageSource(source = Buffer().write(bytes), fileSystem = FileSystem.SYSTEM),
            mimeType = mime,
            dataSource = DataSource.DISK
        )
    }

    class Factory(
        private val store: UniversalFolderThumbPackStore
    ) : Fetcher.Factory<Any> {
        override fun create(data: Any, options: Options, imageLoader: ImageLoader): Fetcher? {
            val reqW = options.size.width.pxOrElse { 0 }
            val reqH = options.size.height.pxOrElse { 0 }
            // Full-resolution viewer requests (> 512px) bypass thumbnail packs
            if (maxOf(reqW, reqH) > 512) return null
            val targetFile: File = when (data) {
                is File -> data
                is Uri -> if (data.scheme == "file" && !data.path.isNullOrBlank()) File(data.path!!) else return null
                is coil3.Uri -> if (data.scheme == "file" && !data.path.isNullOrBlank()) File(data.path!!) else return null
                else -> return null
            }
            if (!targetFile.isFile || ThumbPackSelfWriteGuard.isPackFileName(targetFile.name)) return null
            return LocalFolderThumbPackFetcher(targetFile, store)
        }
    }
}
