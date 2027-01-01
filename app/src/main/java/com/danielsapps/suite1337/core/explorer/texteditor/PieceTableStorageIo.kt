package com.danielsapps.suite1337.core.explorer.texteditor

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSpaceChecker
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.viewers.ChunkedTextBuffer
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetEncoder
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Streaming `.1337part` atomic write-back and large-file threshold loader helpers backing
 * [PieceTableTextBuffer] across Local, SD/OTG, SMB, SFTP, FTPS, WebDAV/Nextcloud, Shizuku, and Root.
 */
internal object PieceTableStorageIo {

    fun writeToOutputStream(
        buffer: PieceTableTextBuffer,
        out: OutputStream,
        trimTrailingWhitespace: Boolean
    ) {
        val buffered = if (out is BufferedOutputStream) out else BufferedOutputStream(out, STREAM_BUFFER_BYTES)
        val enc = buffer.encoding
        val leToken = buffer.lineEnding.token
        if (enc.writeBom && enc.bomBytes.isNotEmpty()) buffered.write(enc.bomBytes)
        val charsetEncoder: CharsetEncoder = enc.charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val outBuf = ByteBuffer.allocate(STREAM_BUFFER_BYTES)

        fun flushChars(str: String) {
            if (str.isEmpty()) return
            val cb = CharBuffer.wrap(str)
            while (cb.hasRemaining()) {
                outBuf.clear()
                val res = charsetEncoder.encode(cb, outBuf, false)
                outBuf.flip()
                if (outBuf.hasRemaining()) buffered.write(outBuf.array(), outBuf.position(), outBuf.remaining())
                if (res.isError) break
            }
        }

        if (trimTrailingWhitespace) {
            val totalLines = buffer.lineCount
            for (i in 0 until totalLines) {
                flushChars(buffer.getLine(i).trimEnd(' ', '\t'))
                if (i < totalLines - 1) flushChars(leToken)
            }
        } else {
            val chunkSb = StringBuilder(STREAM_CHAR_FLUSH)
            buffer.forEachRawChar { ch ->
                if (ch == '\n') chunkSb.append(leToken) else chunkSb.append(ch)
                if (chunkSb.length >= STREAM_CHAR_FLUSH) {
                    flushChars(chunkSb.toString())
                    chunkSb.setLength(0)
                }
            }
            if (chunkSb.isNotEmpty()) flushChars(chunkSb.toString())
        }
        val emptyCb = CharBuffer.allocate(0)
        outBuf.clear()
        charsetEncoder.encode(emptyCb, outBuf, true)
        charsetEncoder.flush(outBuf)
        outBuf.flip()
        if (outBuf.hasRemaining()) buffered.write(outBuf.array(), outBuf.position(), outBuf.remaining())
        buffered.flush()
    }

    private const val STREAM_BUFFER_BYTES = 32 * 1024
    private const val STREAM_CHAR_FLUSH = 16 * 1024

    suspend fun saveAtomically(
        buffer: PieceTableTextBuffer,
        targetFs: ExplorerFileSystem,
        targetPath: String,
        mimeType: String,
        trimTrailingWhitespace: Boolean,
        lockToken: String?,
        ifMatchEtag: String?,
        spaceChecker: ArchiveSpaceChecker
    ) = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val delegate = buffer.getChunkedDelegate()
        if (delegate != null) {
            if (lockToken != null || ifMatchEtag != null) {
                delegate.saveWithRemoteLockAndEtag(targetFs, targetPath, mimeType, lockToken, ifMatchEtag)
            } else {
                delegate.saveAtomically(targetFs, targetPath, mimeType, spaceChecker)
            }
            buffer.markSaved(delegate.fileLengthBytes)
            return@withContext
        }
        val estimatedBytes = buffer.charLength.toLong().coerceAtLeast(64L) * 2L + 16L
        spaceChecker.ensureSufficientSpace(targetFs, targetPath, estimatedBytes)

        if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val destFile = File(ExplorerPathUtils.normalizePath(targetPath))
            val parent = destFile.parentFile ?: throw IOException("Missing parent directory for $targetPath")
            if (!parent.exists()) parent.mkdirs()
            val partFile = File(parent, ".${destFile.name}.${UUID.randomUUID().toString().take(8)}.1337part")
            try {
                FileOutputStream(partFile).use { fos ->
                    buffer.writeToOutputStream(fos, trimTrailingWhitespace)
                    runCatching { fos.fd.sync() }
                }
                Files.move(partFile.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                buffer.markSaved(destFile.length())
            } catch (t: Throwable) {
                runCatching { partFile.delete() }
                throw t
            }
            return@withContext
        }

        val staged = File.createTempFile("notepad_save_", ".1337part")
        try {
            FileOutputStream(staged).use { fos -> buffer.writeToOutputStream(fos, trimTrailingWhitespace) }
            val totalBytes = staged.length()
            val isDav = targetFs.providerType == ExplorerProviderType.WEBDAV ||
                targetFs.providerType == ExplorerProviderType.NEXTCLOUD
            if (isDav && (!lockToken.isNullOrBlank() || !ifMatchEtag.isNullOrBlank())) {
                staged.inputStream().buffered().use { inp ->
                    targetFs.saveWithLockAndEtag(targetPath, mimeType, totalBytes, inp, lockToken, ifMatchEtag)
                }
                buffer.markSaved(totalBytes)
                return@withContext
            }

            val parentDir = ExplorerPathUtils.parentPath(targetPath, targetFs.rootPath) ?: targetFs.rootPath
            val destName = targetPath.trimEnd('/').substringAfterLast('/').ifBlank { "document.txt" }
            val partName = ".$destName.${UUID.randomUUID().toString().take(8)}.1337part"
            val partPath = ExplorerPathUtils.joinPath(parentDir, partName)
            var committed = false
            try {
                targetFs.openOutputStream(partPath, mimeType = mimeType, append = false).use { out ->
                    staged.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
                    out.flush()
                }
                commitPartAtomically(targetFs, partPath, targetPath, destName, parentDir)
                committed = true
                buffer.markSaved(totalBytes)
            } finally {
                if (!committed) {
                    withContext(NonCancellable) { runCatching { targetFs.delete(partPath, recursive = false) } }
                }
            }
        } finally {
            runCatching { staged.delete() }
        }
    }

    suspend fun saveAtomicallyToUri(
        buffer: PieceTableTextBuffer,
        context: Context,
        targetUri: Uri,
        trimTrailingWhitespace: Boolean
    ) = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val delegate = buffer.getChunkedDelegate()
        if (delegate != null) {
            delegate.saveAtomicallyToUri(context, targetUri)
            return@withContext
        }
        if (targetUri.scheme == "file" && !targetUri.path.isNullOrBlank()) {
            val dest = File(targetUri.path!!)
            val parent = dest.parentFile ?: throw IOException("Missing parent directory")
            if (!parent.exists()) parent.mkdirs()
            val part = File(parent, ".${dest.name}.${UUID.randomUUID().toString().take(8)}.1337part")
            try {
                FileOutputStream(part).use { fos ->
                    buffer.writeToOutputStream(fos, trimTrailingWhitespace)
                    runCatching { fos.fd.sync() }
                }
                Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
                buffer.markSaved(dest.length())
            } catch (t: Throwable) {
                runCatching { part.delete() }
                throw t
            }
        } else {
            val staged = File.createTempFile("notepad_uri_", ".1337part")
            try {
                FileOutputStream(staged).use { fos -> buffer.writeToOutputStream(fos, trimTrailingWhitespace) }
                val out = context.contentResolver.openOutputStream(targetUri, "wt")
                    ?: context.contentResolver.openOutputStream(targetUri)
                    ?: throw IOException("Unable to open output stream for $targetUri")
                out.use { stream ->
                    staged.inputStream().use { inp -> inp.copyTo(stream, 64 * 1024) }
                    stream.flush()
                }
                buffer.markSaved(staged.length())
            } finally {
                runCatching { staged.delete() }
            }
        }
    }

    suspend fun openFromFileSystem(
        fs: ExplorerFileSystem,
        path: String,
        stagingDir: File,
        largeFileThresholdBytes: Long
    ): PieceTableTextBuffer = withContext(Dispatchers.IO) {
        stagingDir.mkdirs()
        val size = runCatching { fs.stat(path)?.sizeBytes ?: 0L }.getOrDefault(0L)
        if (size > largeFileThresholdBytes) {
            return@withContext PieceTableTextBuffer.wrapLargeChunked(ChunkedTextBuffer.open(fs, path, stagingDir))
        }
        val bytes = fs.openInputStream(path).use { inp -> readBoundedBytes(inp, largeFileThresholdBytes + 1) }
            ?: return@withContext PieceTableTextBuffer.wrapLargeChunked(ChunkedTextBuffer.open(fs, path, stagingDir))
        PieceTableTextBuffer.fromBytes(bytes).also { buf ->
            if (bytes.size > PieceTableTextBuffer.MAX_RETAINED_RAW_BYTES) {
                val tmp = File.createTempFile("notepad_raw_", ".bin", stagingDir)
                tmp.writeBytes(bytes)
                buf.attachRetainedRawTempFile(tmp)
            }
        }
    }

    suspend fun openFromUri(
        context: Context,
        uri: Uri,
        stagingDir: File,
        largeFileThresholdBytes: Long
    ): PieceTableTextBuffer = withContext(Dispatchers.IO) {
        stagingDir.mkdirs()
        val bytes = context.contentResolver.openInputStream(uri)?.use { inp ->
            readBoundedBytes(inp, largeFileThresholdBytes + 1)
        } ?: ByteArray(0)
        if (bytes.isEmpty() && uri.scheme == "content") {
            return@withContext PieceTableTextBuffer.wrapLargeChunked(ChunkedTextBuffer.openUri(context, uri, stagingDir))
        }
        PieceTableTextBuffer.fromBytes(bytes).also { buf ->
            if (bytes.size > PieceTableTextBuffer.MAX_RETAINED_RAW_BYTES) {
                val tmp = File.createTempFile("notepad_raw_", ".bin", stagingDir)
                tmp.writeBytes(bytes)
                buf.attachRetainedRawTempFile(tmp)
            }
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val tmp = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(tmp)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(tmp, 0, n)
        }
        return out.toByteArray()
    }

    private suspend fun commitPartAtomically(
        targetFs: ExplorerFileSystem,
        partPath: String,
        destPath: String,
        destName: String,
        parentDir: String
    ) {
        val existing = runCatching { targetFs.stat(destPath) }.getOrNull()
        if (existing == null) {
            targetFs.rename(partPath, destName)
            return
        }
        val bakName = ".bak_${UUID.randomUUID().toString().take(8)}_$destName"
        val bakPath = ExplorerPathUtils.joinPath(parentDir, bakName)
        val backedUp = runCatching { targetFs.rename(destPath, bakName); true }.getOrDefault(false)
        if (backedUp) {
            try {
                targetFs.rename(partPath, destName)
                withContext(NonCancellable) { runCatching { targetFs.delete(bakPath, recursive = false) } }
            } catch (t: Throwable) {
                withContext(NonCancellable) { runCatching { targetFs.rename(bakPath, destName) } }
                throw t
            }
            return
        }
        val directOk = runCatching { targetFs.rename(partPath, destName); true }.getOrDefault(false)
        if (!directOk) {
            targetFs.delete(destPath, recursive = false)
            targetFs.rename(partPath, destName)
        }
    }

    internal val EMPTY_INT_ARRAY = IntArray(0)

    internal fun splitIntoSlabs(text: String, slabChars: Int): List<CharArray> {
        if (text.isEmpty()) return emptyList()
        val slabs = ArrayList<CharArray>((text.length / slabChars) + 1)
        var pos = 0
        while (pos < text.length) {
            val end = (pos + slabChars).coerceAtMost(text.length)
            val arr = CharArray(end - pos)
            text.toCharArray(arr, 0, pos, end)
            slabs.add(arr)
            pos = end
        }
        return slabs
    }

    internal fun scanNewlineOffsets(chars: CharArray, start: Int, length: Int): IntArray {
        var count = 0
        val end = start + length
        for (i in start until end) if (chars[i] == '\n') count++
        if (count == 0) return EMPTY_INT_ARRAY
        val offsets = IntArray(count)
        var k = 0
        for (i in start until end) if (chars[i] == '\n') offsets[k++] = i - start
        return offsets
    }

    internal fun countLessThan(sorted: IntArray, value: Int): Int {
        var low = 0
        var high = sorted.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sorted[mid] < value) low = mid + 1 else high = mid
        }
        return low
    }
}
