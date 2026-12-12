package com.danielsapps.suite1337.core.remote.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2PacketHeader
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mssmb2.messages.SMB2ReadResponse
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.connection.SequenceWindow
import com.hierynomus.smbj.share.File as SmbFile
import java.io.IOException
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import kotlin.math.min

/**
 * Pluggable async multi-credit SMB3 file I/O seam used by [SmbPipelinedTransferIo] so production
 * runs against SMBJ (`readAsync` / `writeAsync`) while pure-JVM unit tests can verify short reads,
 * concurrent sliding-window overlap, mid-file connection drops, and credit-shortage sequential
 * fallback.
 *
 * Contract notes:
 * - [submitReadAsync] futures resolve to a **freshly allocated, caller-owned** array holding only
 *   the bytes the server actually returned (`0 <= size <= length`). A shorter-than-requested array
 *   is a legitimate SMB2 short read, never an error and never padded.
 * - There is intentionally **no** `preallocateLength` / `setEndOfFile` operation: remote files must
 *   only ever grow with bytes that were physically acknowledged by the server.
 */
interface SmbAsyncFileOps {
    fun availableCredits(): Int?
    fun submitReadAsync(offset: Long, length: Int): Future<ByteArray>
    fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int
    fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long>
    fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int
    fun flush()
}

/**
 * Production [SmbAsyncFileOps] backed by SMBJ `0.15.0`.
 * Note: `com.hierynomus.smbj.share.File.readAsync(long, int)` and `Connection.sequenceWindow`
 * are package-private in SMBJ `0.15.0` and kept intact by `-keep class com.hierynomus.** { *; }`.
 */
class SmbjAsyncFileOps(
    private val smbFile: SmbFile
) : SmbAsyncFileOps {

    override fun availableCredits(): Int? = runCatching {
        val conn = smbFile.diskShare?.treeConnect?.session?.connection ?: return@runCatching null
        val field = sequenceWindowField ?: return@runCatching null
        (field.get(conn) as? SequenceWindow)?.available()
    }.getOrNull()

    override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
        val method = readAsyncMethod
            ?: throw UnsupportedOperationException("SMBJ File.readAsync unavailable")
        @Suppress("UNCHECKED_CAST")
        val rawFuture = try {
            method.invoke(smbFile, offset, length) as Future<SMB2ReadResponse>
        } catch (ite: InvocationTargetException) {
            throw (ite.targetException ?: ite)
        }
        return object : Future<ByteArray> {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean = rawFuture.cancel(mayInterruptIfRunning)
            override fun isCancelled(): Boolean = rawFuture.isCancelled
            override fun isDone(): Boolean = rawFuture.isDone
            override fun get(): ByteArray = try {
                unwrapReadResponse(rawFuture.get(), offset, length)
            } catch (t: Throwable) {
                throw SmbPipelinedTransferIo.unwrapRootCause(t)
            }
            override fun get(timeout: Long, unit: java.util.concurrent.TimeUnit): ByteArray = try {
                unwrapReadResponse(rawFuture.get(timeout, unit), offset, length)
            } catch (t: Throwable) {
                throw SmbPipelinedTransferIo.unwrapRootCause(t)
            }
        }
    }

    private fun unwrapReadResponse(resp: SMB2ReadResponse, offset: Long, requestedLen: Int): ByteArray {
        val header = resp.header as? SMB2PacketHeader
            ?: throw IOException("Unexpected SMB2 read response header at offset $offset")
        val statusCode = header.statusCode
        if (statusCode == NtStatus.STATUS_END_OF_FILE.value) {
            return EMPTY_BYTES
        }
        if (statusCode != NtStatus.STATUS_SUCCESS.value) {
            throw SMBApiException(header, "SMB async read failed at offset $offset")
        }
        val data = resp.data ?: return EMPTY_BYTES
        // Honor the server-declared payload length (0 until dataLength) and never the raw buffer size.
        val declared = resp.dataLength.coerceIn(0, data.size)
        val count = min(requestedLen, declared)
        if (count <= 0) return EMPTY_BYTES
        // `resp.data` is allocated per response by SMBJ, so it is already caller-owned.
        return if (count == data.size) data else data.copyOf(count)
    }

    override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
        smbFile.read(buffer, fileOffset, bufferOffset, length)

    override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
        smbFile.writeAsync(buffer, fileOffset, bufferOffset, length)

    override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
        smbFile.write(buffer, fileOffset, bufferOffset, length).toInt()

    override fun flush() {
        smbFile.flush()
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)

        private val readAsyncMethod: Method? by lazy {
            runCatching {
                SmbFile::class.java.getDeclaredMethod(
                    "readAsync",
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                ).apply { isAccessible = true }
            }.getOrNull()
        }

        private val sequenceWindowField: Field? by lazy {
            runCatching {
                Connection::class.java.getDeclaredField("sequenceWindow")
                    .apply { isAccessible = true }
            }.getOrNull()
        }
    }
}
