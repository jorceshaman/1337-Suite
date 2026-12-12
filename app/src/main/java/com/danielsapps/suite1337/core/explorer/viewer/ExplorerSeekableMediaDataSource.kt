package com.danielsapps.suite1337.core.explorer.viewer

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.io.IOException
import kotlinx.coroutines.runBlocking

/**
 * Zero-download seekable Media3 [BaseDataSource] streaming directly over any Explorer backend's
 * [ExplorerRandomAccess] (`smb://`, `sftp://`, `ftps://`, `webdav://`, `cloud://`, `s3://`,
 * `cryptomator://` 32 KiB GCM chunk seek, `shizuku://`, `root://`, `archive://`).
 *
 * Closes the active random-access handle immediately on [close] (page swipe or viewer exit).
 */
@OptIn(UnstableApi::class)
class ExplorerSeekableMediaDataSource(
    private val openRandomAccess: (uriString: String) -> ExplorerRandomAccess,
    isNetwork: Boolean = true
) : BaseDataSource(isNetwork) {

    private var activeHandle: ExplorerRandomAccess? = null
    private var currentUri: Uri? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        currentUri = uri
        transferInitializing(dataSpec)
        val handle = try {
            openRandomAccess(uri.toString())
        } catch (t: Throwable) {
            throw IOException("Failed to open seekable Explorer stream: ${t.message}", t)
        }
        activeHandle = handle
        val totalLength = handle.length
        if (dataSpec.position < 0L || (totalLength >= 0L && dataSpec.position > totalLength)) {
            close()
            throw IOException("Seek position ${dataSpec.position} out of bounds (length=$totalLength)")
        }
        try {
            handle.seek(dataSpec.position)
        } catch (t: Throwable) {
            close()
            throw IOException("Seek failed at ${dataSpec.position}: ${t.message}", t)
        }
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            totalLength >= 0L -> (totalLength - dataSpec.position).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val handle = activeHandle ?: return C.RESULT_END_OF_INPUT
        val want = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length
        else minOf(length.toLong(), bytesRemaining).toInt()
        if (want <= 0) return C.RESULT_END_OF_INPUT
        val read = handle.read(buffer, offset, want)
        if (read <= 0) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining = (bytesRemaining - read).coerceAtLeast(0L)
        }
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        val h = activeHandle
        activeHandle = null
        if (h != null) {
            runCatching { h.close() }
        }
        bytesRemaining = C.LENGTH_UNSET.toLong()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(
        private val openRandomAccess: (uriString: String) -> ExplorerRandomAccess
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ExplorerSeekableMediaDataSource(openRandomAccess = openRandomAccess)
    }

    companion object {
        /** ile:// (or bare absolute path) Explorer-session items that live on local storage. */
        fun isLocalFileUri(uriString: String): Boolean =
            uriString.startsWith("file://", ignoreCase = true) || uriString.startsWith("/")

        fun localPathFromUri(uriString: String): String {
            val raw = if (uriString.startsWith("file://", ignoreCase = true)) uriString.substring(7) else uriString
            return raw.split('/').joinToString("/") { SmbUriAndHostResolver.decodeSingleUriSegment(it) }
        }

        fun openFromMountRegistry(
            mountRegistry: MountRegistry?,
            uriString: String
        ): ExplorerRandomAccess {
            if (isLocalFileUri(uriString)) {
                return LocalFileRandomAccess(java.io.File(localPathFromUri(uriString)))
            }
            val (mountId, path) = ExplorerMediaGalleryBridge.parseCustomStreamUri(uriString)
                ?: throw IOException("Unrecognized Explorer stream URI: $uriString")
            val fs = mountRegistry?.getFileSystem(mountId)
                ?: throw IOException("Explorer mount unavailable: $mountId")
            return runBlocking { fs.openRandomAccess(path) }
        }
    }
}

/** Pure-RAM-friendly seekable handle over a local file (no temp copies). */
internal class LocalFileRandomAccess(file: java.io.File) : ExplorerRandomAccess {
    private val raf = java.io.RandomAccessFile(file, "r")
    override val length: Long = raf.length()
    override fun seek(position: Long) = raf.seek(position.coerceIn(0L, length))
    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int = raf.read(buffer, offset, byteCount)
    override fun close() = raf.close()
}