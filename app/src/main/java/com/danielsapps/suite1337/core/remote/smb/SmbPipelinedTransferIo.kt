package com.danielsapps.suite1337.core.remote.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Positional destination for downloaded SMB chunks. Implementations must write the **entire**
 * `[offset, offset + length)` slice at exactly `fileOffset` (for local files:
 * `FileChannel.write(ByteBuffer, fileOffset)` inside `while (buf.hasRemaining())`).
 */
fun interface SmbPositionalSink {
    fun writeAt(fileOffset: Long, buffer: ByteArray, offset: Int, length: Int)
}

/**
 * High-throughput pipelined SMB3 read-ahead & write-behind engine.
 *
 * Integrity rules (see regression tests in `SmbPipelinedTransferIoIntegrityTest`):
 * - Pipelined chunks are `min(512 KiB, negotiatedMaxRead/WriteSize)` with at most [PIPELINE_WINDOW_DEPTH]
 *   (`3`) in-flight async requests (= 24 SMB3 credits) so `.1337thumbs.pack` v2 and directory
 *   operations keep credit headroom.
 * - Every in-flight chunk owns an isolated `ByteArray`; buffers are never pooled/recycled while a
 *   writer might still reference them.
 * - SMB2 short reads (`0 < actual < requested`) are completed by looping further reads at
 *   `chunkOffset + filled` until the chunk is full; EOF before the expected length throws
 *   [EOFException] (never a silent truncated success).
 * - Chunks are written at their **exact** file offsets via [SmbPositionalSink].
 * - Uploads never pre-size (`setEndOfFile`) the remote file and loop short writes until the server
 *   has acknowledged every byte.
 * - Every transfer opens with a **credit warmup**: the first [WARMUP_CHUNK_COUNT] (`4`) chunks are
 *   single-credit [CREDIT_UNIT_BYTES] (`64 KiB`) sequential reads/writes so the server's SMB2 credit
 *   window opens before the engine ramps up to `3 × 256–512 KiB` pipelining.
 * - On `Not enough credits` / `STATUS_INSUFFICIENT_RESOURCES` / `STATUS_PENDING` the engine steps down
 *   to `64 KiB` sequential chunks with `40..500 ms` backoff (up to [STEP_DOWN_MAX_RETRIES] retries)
 *   from the exact confirmed byte offset instead of failing.
 * - On other credit shortage / transient SMBJ transport failures the engine falls back to sequential
 *   `256 KiB` reads/writes from the exact confirmed offset on the same handle; callers wrap the
 *   whole call in `SmbStorageClient.withShareLease`, which evicts and re-acquires the pooled lease
 *   if the handle itself is dead.
 */
object SmbPipelinedTransferIo {
    /** One SMB2 credit = `64 KiB` of payload; keep every chunk at `<= 64 KiB` (`1` credit). */
    const val CREDIT_UNIT_BYTES = 64 * 1024
    const val MAX_PIPELINE_CHUNK_BYTES = CREDIT_UNIT_BYTES // 64 KiB (1 SMB2 sequence credit)
    const val SEQUENTIAL_FALLBACK_CHUNK_BYTES = CREDIT_UNIT_BYTES // 64 KiB
    const val PIPELINE_WINDOW_DEPTH = 4
    private const val CREDITS_PER_CHUNK = 1
    const val MIN_ASYNC_CREDITS = 3 // <= 2 available credits runs 1 sync 64 KiB request at a time
    private const val MIN_CHUNK_BYTES = 4 * 1024

    const val WARMUP_CHUNK_COUNT = 4
    const val WARMUP_BYTES = WARMUP_CHUNK_COUNT * CREDIT_UNIT_BYTES // 256 KiB
    const val STEP_DOWN_MAX_RETRIES = 8
    const val STEP_DOWN_BACKOFF_MIN_MS = 40L
    const val STEP_DOWN_BACKOFF_MAX_MS = 500L

    /**
     * Unwraps nested [ExecutionException], [CompletionException], and [InvocationTargetException]
     * layers to the root cause (safe against self-referential cause cycles).
     */
    fun unwrapRootCause(t: Throwable): Throwable {
        val seen = HashSet<Throwable>()
        return generateSequence(t) { cur ->
            if (!seen.add(cur)) null
            else when (cur) {
                is InvocationTargetException -> cur.targetException ?: cur.cause
                is ExecutionException -> cur.cause
                is CompletionException -> cur.cause
                else -> cur.cause?.takeIf { it !== cur }
            }
        }.lastOrNull() ?: t
    }

    internal fun dynamicWindowDepth(availableCredits: Int?, maxDepth: Int): Int {
        val clampedMax = maxDepth.coerceIn(1, PIPELINE_WINDOW_DEPTH)
        return if (availableCredits == null) clampedMax else (availableCredits - 1).coerceIn(1, clampedMax)
    }

    /** `40ms, 80ms, 160ms, 320ms, 500ms, 500ms…` */
    fun stepDownBackoffMs(attempt: Int): Long =
        min(STEP_DOWN_BACKOFF_MAX_MS, STEP_DOWN_BACKOFF_MIN_MS shl attempt.coerceIn(0, 8))

    /**
     * True for credit-window pressure that is worth retrying at `64 KiB` single-credit granularity:
     * `Not enough credits`, `STATUS_INSUFFICIENT_RESOURCES`, `STATUS_INSUFF_SERVER_RESOURCES`,
     * `STATUS_PENDING`.
     */
    fun isStepDownError(throwable: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var cur: Throwable? = throwable
        while (cur != null && seen.add(cur)) {
            if (cur is CancellationException) return false
            if (SmbThumbnailPackManager.isTransientSmbCreditShortage(cur)) return true
            if (cur is SMBApiException &&
                (cur.status == NtStatus.STATUS_INSUFFICIENT_RESOURCES ||
                    cur.status == NtStatus.STATUS_INSUFF_SERVER_RESOURCES ||
                    cur.status == NtStatus.STATUS_RETRY ||
                    cur.statusCode == 0x00000103L /* STATUS_PENDING */)
            ) return true
            val msg = cur.message.orEmpty()
            if (msg.contains("not enough credits", ignoreCase = true) ||
                msg.contains("STATUS_INSUFFICIENT_RESOURCES", ignoreCase = true) ||
                msg.contains("STATUS_PENDING", ignoreCase = true)
            ) return true
            cur = (cur as? InvocationTargetException)?.targetException ?: cur.cause
        }
        return false
    }

    /** Retries [block] on [isStepDownError] with bounded backoff; [onStepDown] fires before each retry. */
    private suspend fun <T> retryStepDown(onStepDown: () -> Unit, block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (t: Throwable) {
                if (t is CancellationException || !isStepDownError(t) || attempt >= STEP_DOWN_MAX_RETRIES) throw t
                onStepDown()
                delay(stepDownBackoffMs(attempt))
                attempt++
            }
        }
    }

    private class OwnedChunk(val offset: Long, val data: ByteArray, val length: Int)

    private class PendingReadFuture(
        val offset: Long,
        val requestedLen: Int,
        val future: Future<ByteArray>
    )

    private class PendingWriteFuture(
        val buffer: ByteArray,
        val fileOffset: Long,
        val length: Int,
        val future: Future<Long>
    )

    fun asyncChunkSize(negotiatedMaxSize: Int): Int =
        min(MAX_PIPELINE_CHUNK_BYTES, negotiatedMaxSize.coerceAtLeast(MIN_CHUNK_BYTES))

    fun sequentialChunkSize(negotiatedMaxSize: Int): Int =
        min(SEQUENTIAL_FALLBACK_CHUNK_BYTES, asyncChunkSize(negotiatedMaxSize))

    /**
     * True for failures that justify abandoning async multi-credit batching and continuing with
     * sequential I/O from the confirmed offset: unsupported async, credit shortages, and transient
     * SMBJ transport / runtime failures (but never a definitive server status such as access denied).
     */
    fun isCreditOrAsyncFallbackError(throwable: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var cur: Throwable? = throwable
        while (cur != null && seen.add(cur)) {
            if (cur is CancellationException) return false
            if (cur is UnsupportedOperationException) return true
            if (SmbThumbnailPackManager.isTransientSmbCreditShortage(cur)) return true
            if (cur is SMBApiException) {
                if (cur.status == NtStatus.STATUS_NOT_SUPPORTED ||
                    cur.status == NtStatus.STATUS_INSUFFICIENT_RESOURCES ||
                    cur.status == NtStatus.STATUS_INSUFF_SERVER_RESOURCES ||
                    cur.statusCode == 0xC000009AL ||
                    cur.statusCode == 0xC00000C1L
                ) {
                    return true
                }
            } else if (cur is TransportException || cur is SMBRuntimeException) {
                return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("credit", ignoreCase = true) ||
                msg.contains("sequence number", ignoreCase = true) ||
                msg.contains("readAsync unavailable", ignoreCase = true) ||
                msg.contains("STATUS_TOO_MANY_COMMANDS", ignoreCase = true)
            ) {
                return true
            }
            cur = (cur as? InvocationTargetException)?.targetException ?: cur.cause
        }
        return false
    }

    /** Sequential-order [OutputStream] adapter (legacy callers / `ByteArrayOutputStream` tests). */
    suspend fun downloadPipelined(
        ops: SmbAsyncFileOps,
        totalLengthBytes: Long,
        negotiatedMaxReadSize: Int,
        output: OutputStream,
        startOffsetBytes: Long = 0L,
        windowDepth: Int = PIPELINE_WINDOW_DEPTH,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long {
        var expectedNext = startOffsetBytes
        return downloadPipelinedToSink(
            ops = ops,
            totalLengthBytes = totalLengthBytes,
            negotiatedMaxReadSize = negotiatedMaxReadSize,
            sink = SmbPositionalSink { fileOffset, buffer, offset, length ->
                // Chunks are delivered strictly in order; refuse to silently mis-place bytes.
                check(fileOffset == expectedNext) {
                    "Out-of-order SMB chunk at $fileOffset (expected $expectedNext)"
                }
                output.write(buffer, offset, length)
                expectedNext += length
            },
            startOffsetBytes = startOffsetBytes,
            windowDepth = windowDepth,
            isCancelled = isCancelled,
            flushSink = { output.flush() },
            onProgress = onProgress
        )
    }

    suspend fun downloadPipelinedToSink(
        ops: SmbAsyncFileOps,
        totalLengthBytes: Long,
        negotiatedMaxReadSize: Int,
        sink: SmbPositionalSink,
        startOffsetBytes: Long = 0L,
        windowDepth: Int = PIPELINE_WINDOW_DEPTH,
        sequentialOnly: Boolean = false,
        isCancelled: () -> Boolean = { false },
        flushSink: () -> Unit = {},
        onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long {
        require(startOffsetBytes >= 0L) { "Negative SMB download start offset: $startOffsetBytes" }
        if (totalLengthBytes <= startOffsetBytes) return 0L
        val asyncChunk = asyncChunkSize(negotiatedMaxReadSize)
        val seqChunk = sequentialChunkSize(negotiatedMaxReadSize)
        val depth = windowDepth.coerceIn(1, PIPELINE_WINDOW_DEPTH)
        var bytesWritten = 0L

        coroutineScope {
            val filledChannel = Channel<OwnedChunk>(capacity = depth)

            val readerJob = async(Dispatchers.IO) {
                var confirmed = startOffsetBytes // first byte NOT yet handed to the writer
                var nextSubmit = startOffsetBytes
                var useAsync = !sequentialOnly &&
                    (ops.availableCredits() ?: MIN_ASYNC_CREDITS) >= MIN_ASYNC_CREDITS
                var stepDown = false
                var warmupLeft = WARMUP_CHUNK_COUNT
                val window = ArrayDeque<PendingReadFuture>(depth)

                fun cancelWindow() {
                    window.forEach { runCatching { it.future.cancel(false) } }
                    window.clear()
                }

                suspend fun deliver(offset: Long, data: ByteArray, length: Int) {
                    filledChannel.send(OwnedChunk(offset, data, length))
                    confirmed = offset + length
                }

                try {
                    while (confirmed < totalLengthBytes) {
                        currentCoroutineContext().ensureActive()
                        if (isCancelled()) throw CancellationException("SMB download cancelled")
                        if (warmupLeft > 0) {
                            // Credit warmup: single-credit 64 KiB sequential reads open the server window.
                            warmupLeft--
                            val wantWarm = min(CREDIT_UNIT_BYTES.toLong(), totalLengthBytes - confirmed).toInt()
                            val warmBuf = ByteArray(wantWarm)
                            readFully(ops, warmBuf, confirmed, 0, wantWarm, CREDIT_UNIT_BYTES) { stepDown = true }
                            deliver(confirmed, warmBuf, wantWarm)
                            nextSubmit = confirmed
                            if (warmupLeft == 0 && !sequentialOnly && !stepDown) {
                                useAsync = (ops.availableCredits() ?: MIN_ASYNC_CREDITS) >= MIN_ASYNC_CREDITS
                            }
                            continue
                        }
                        if (useAsync) {
                            val avail = ops.availableCredits()
                            if (avail != null && avail <= 2) {
                                // Drain any open window and run 1 synchronous 64 KiB read while credits are tight.
                                while (window.isNotEmpty()) {
                                    val head = window.first()
                                    val payload = awaitFuture(head.future)
                                    window.removeFirst()
                                    val owned = completeShortRead(ops, head.offset, head.requestedLen, payload, seqChunk)
                                    deliver(head.offset, owned, head.requestedLen)
                                }
                                nextSubmit = confirmed
                            } else {
                                val targetWindow = dynamicWindowDepth(avail, depth)
                                try {
                                    while (window.size < targetWindow && nextSubmit < totalLengthBytes) {
                                        val want = min(asyncChunk.toLong(), totalLengthBytes - nextSubmit).toInt()
                                        window.addLast(PendingReadFuture(nextSubmit, want, ops.submitReadAsync(nextSubmit, want)))
                                        nextSubmit += want
                                    }
                                    val head = window.first()
                                    val payload = awaitFuture(head.future)
                                    window.removeFirst()
                                    val owned = completeShortRead(ops, head.offset, head.requestedLen, payload, seqChunk)
                                    deliver(head.offset, owned, head.requestedLen)
                                    continue
                                } catch (t: Throwable) {
                                    cancelWindow()
                                    val root = unwrapRootCause(t)
                                    if (t is CancellationException || root is CancellationException ||
                                        !isCreditOrAsyncFallbackError(t)
                                    ) throw root
                                    // Restart sequentially from the exact confirmed (delivered) offset.
                                    useAsync = false
                                    if (isStepDownError(t)) stepDown = true
                                    nextSubmit = confirmed
                                }
                            }
                        }
                        val seqStep = if (stepDown) CREDIT_UNIT_BYTES else seqChunk
                        val want = min(seqStep.toLong(), totalLengthBytes - confirmed).toInt()
                        val buf = ByteArray(want)
                        readFully(ops, buf, confirmed, 0, want, seqStep) { stepDown = true }
                        deliver(confirmed, buf, want)
                    }
                } catch (t: Throwable) {
                    cancelWindow()
                    throw t
                } finally {
                    filledChannel.close()
                }
            }

            try {
                for (chunk in filledChannel) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("SMB download cancelled")
                    sink.writeAt(chunk.offset, chunk.data, 0, chunk.length)
                    bytesWritten += chunk.length
                    onProgress(chunk.offset + chunk.length, totalLengthBytes)
                }
                readerJob.await()
                flushSink()
            } catch (ce: CancellationException) {
                readerJob.cancel(ce)
                throw ce
            } catch (t: Throwable) {
                readerJob.cancel()
                throw t
            }
        }
        if (startOffsetBytes + bytesWritten != totalLengthBytes) {
            throw EOFException(
                "SMB download ended at ${startOffsetBytes + bytesWritten} of $totalLengthBytes bytes"
            )
        }
        return bytesWritten
    }

    private fun awaitFuture(future: Future<ByteArray>): ByteArray =
        try {
            future.get()
        } catch (t: Throwable) {
            if (t is ExecutionException || t is CompletionException || t is InvocationTargetException) {
                throw unwrapRootCause(t)
            }
            throw t
        }

    /**
     * Returns a caller-owned array of exactly [expectedLen] bytes for the chunk at [chunkOffset],
     * completing SMB2 short reads (`0 <= payload.size < expectedLen`) with additional sequential
     * reads at `chunkOffset + filled`.
     */
    private suspend fun completeShortRead(
        ops: SmbAsyncFileOps,
        chunkOffset: Long,
        expectedLen: Int,
        payload: ByteArray,
        stepBytes: Int
    ): ByteArray {
        if (payload.size == expectedLen) return payload
        val buf = ByteArray(expectedLen)
        var filled = min(payload.size, expectedLen)
        var curStep = stepBytes
        if (filled > 0) System.arraycopy(payload, 0, buf, 0, filled)
        while (filled < expectedLen) {
            currentCoroutineContext().ensureActive()
            val n = retryStepDown({ curStep = CREDIT_UNIT_BYTES }) {
                ops.readSequential(buf, chunkOffset + filled, filled, min(curStep, expectedLen - filled))
            }
            if (n <= 0) {
                throw EOFException("SMB read ended at ${chunkOffset + filled} before expected chunk end ${chunkOffset + expectedLen}")
            }
            filled += n
        }
        return buf
    }

    private suspend fun readFully(
        ops: SmbAsyncFileOps,
        buf: ByteArray,
        fileOffset: Long,
        bufOffset: Int,
        length: Int,
        stepBytes: Int = SEQUENTIAL_FALLBACK_CHUNK_BYTES,
        onStepDown: () -> Unit = {}
    ) {
        var filled = 0
        var step = stepBytes
        while (filled < length) {
            currentCoroutineContext().ensureActive()
            val n = retryStepDown({ step = CREDIT_UNIT_BYTES; onStepDown() }) {
                ops.readSequential(buf, fileOffset + filled, bufOffset + filled, min(step, length - filled))
            }
            if (n <= 0) {
                throw EOFException("SMB read ended at ${fileOffset + filled} before expected end ${fileOffset + length}")
            }
            filled += n
        }
    }

    suspend fun uploadPipelined(
        ops: SmbAsyncFileOps,
        input: InputStream,
        knownTotalBytes: Long,
        negotiatedMaxWriteSize: Int,
        startOffsetBytes: Long = 0L,
        windowDepth: Int = PIPELINE_WINDOW_DEPTH,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long {
        require(startOffsetBytes >= 0L) { "Negative SMB upload start offset: $startOffsetBytes" }
        val chunkSize = asyncChunkSize(negotiatedMaxWriteSize)
        val depth = windowDepth.coerceIn(1, PIPELINE_WINDOW_DEPTH)
        var confirmedWritten = startOffsetBytes

        coroutineScope {
            // depth + 1 isolated buffers: the reader stages the next chunk while `depth` writes are
            // in flight. A buffer is only handed back after its write has been fully acknowledged.
            val poolBuffers = depth + 1
            val recyclePool = Channel<ByteArray>(poolBuffers)
            repeat(poolBuffers) { recyclePool.trySend(ByteArray(chunkSize)) }
            val readyChannel = Channel<OwnedChunk>(
                capacity = depth,
                onUndeliveredElement = { chunk -> recyclePool.trySend(chunk.data) }
            )

            val readerJob = async(Dispatchers.IO) {
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (isCancelled()) throw CancellationException("SMB upload cancelled")
                        val slot = recyclePool.receive()
                        var filled = 0
                        while (filled < slot.size) {
                            val n = input.read(slot, filled, slot.size - filled)
                            if (n < 0) break
                            if (n == 0) continue
                            filled += n
                        }
                        if (filled <= 0) {
                            recyclePool.trySend(slot)
                            break
                        }
                        readyChannel.send(OwnedChunk(0L, slot, filled))
                    }
                } finally {
                    readyChannel.close()
                }
            }

            try {
                var nextWriteOffset = startOffsetBytes
                var useAsync = (ops.availableCredits() ?: MIN_ASYNC_CREDITS) >= MIN_ASYNC_CREDITS
                var stepDown = false
                var warmupLeft = WARMUP_BYTES
                val window = ArrayDeque<PendingWriteFuture>(depth)

                /** Settles one removed in-flight write; failed/short writes are replayed sequentially. */
                suspend fun settle(pw: PendingWriteFuture) {
                    try {
                        var done = 0
                        try {
                            done = pw.future.get().toInt().coerceIn(0, pw.length)
                        } catch (t: Throwable) {
                            if (t !is ExecutionException && t !is CompletionException && t !is InvocationTargetException) {
                                throw t
                            }
                            val cause = unwrapRootCause(t)
                            if (cause is CancellationException || !isCreditOrAsyncFallbackError(t)) throw cause
                            useAsync = false
                            if (isStepDownError(t)) stepDown = true
                        }
                        while (done < pw.length) {
                            currentCoroutineContext().ensureActive()
                            if (isCancelled()) throw CancellationException("SMB upload cancelled")
                            var replayStep = if (stepDown) CREDIT_UNIT_BYTES else pw.length - done
                            val step = retryStepDown({ stepDown = true; replayStep = CREDIT_UNIT_BYTES }) {
                                ops.writeSequential(pw.buffer, pw.fileOffset + done, done, min(replayStep, pw.length - done))
                            }
                            if (step <= 0) throw IOException("SMB short write ($step) at ${pw.fileOffset + done}")
                            done += step
                        }
                        confirmedWritten = pw.fileOffset + pw.length
                        onProgress(confirmedWritten, knownTotalBytes)
                    } finally {
                        recyclePool.trySend(pw.buffer)
                    }
                }

                suspend fun drainWindow() {
                    while (window.isNotEmpty()) settle(window.removeFirst())
                }

                suspend fun writeSequentialChunk(buffer: ByteArray, fileOffset: Long, length: Int, warmupBytes: Int) {
                    var off = 0
                    try {
                        while (off < length) {
                            currentCoroutineContext().ensureActive()
                            if (isCancelled()) throw CancellationException("SMB upload cancelled")
                            var curStep = when {
                                off < warmupBytes -> min(CREDIT_UNIT_BYTES, min(warmupBytes - off, length - off))
                                stepDown -> min(CREDIT_UNIT_BYTES, length - off)
                                else -> min(SEQUENTIAL_FALLBACK_CHUNK_BYTES, length - off)
                            }
                            val w = retryStepDown({ stepDown = true; curStep = min(curStep, CREDIT_UNIT_BYTES) }) {
                                ops.writeSequential(buffer, fileOffset + off, off, curStep)
                            }
                            if (w <= 0) throw IOException("SMB write returned $w bytes at ${fileOffset + off}")
                            off += w
                        }
                        confirmedWritten = fileOffset + length
                        onProgress(confirmedWritten, knownTotalBytes)
                    } finally {
                        recyclePool.trySend(buffer)
                    }
                }

                for (chunk in readyChannel) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("SMB upload cancelled")
                    var submitted = false
                    if (useAsync && warmupLeft <= 0) {
                        val avail = ops.availableCredits()
                        if (avail != null && avail <= 2) {
                            drainWindow()
                        } else {
                            val targetWindow = dynamicWindowDepth(avail, depth)
                            while (useAsync && window.size >= targetWindow) settle(window.removeFirst())
                            if (useAsync) {
                                try {
                                    val fut = ops.submitWriteAsync(chunk.data, nextWriteOffset, 0, chunk.length)
                                    window.addLast(PendingWriteFuture(chunk.data, nextWriteOffset, chunk.length, fut))
                                    nextWriteOffset += chunk.length
                                    submitted = true
                                } catch (t: Throwable) {
                                    val root = unwrapRootCause(t)
                                    if (t is CancellationException || root is CancellationException ||
                                        !isCreditOrAsyncFallbackError(t)
                                    ) {
                                        recyclePool.trySend(chunk.data)
                                        throw root
                                    }
                                    useAsync = false
                                    if (isStepDownError(t)) stepDown = true
                                }
                            }
                        }
                    }
                    if (!submitted) {
                        drainWindow()
                        val offset = nextWriteOffset
                        nextWriteOffset += chunk.length
                        writeSequentialChunk(chunk.data, offset, chunk.length, warmupLeft.coerceAtLeast(0))
                        val prevWarmup = warmupLeft
                        warmupLeft -= chunk.length
                        if (prevWarmup > 0 && warmupLeft <= 0 && !stepDown) {
                            useAsync = (ops.availableCredits() ?: MIN_ASYNC_CREDITS) >= MIN_ASYNC_CREDITS
                        }
                    }
                }
                drainWindow()
                readerJob.await()
                if (knownTotalBytes > 0L && confirmedWritten != knownTotalBytes) {
                    throw EOFException(
                        "SMB upload source ended at $confirmedWritten of $knownTotalBytes bytes"
                    )
                }
                ops.flush()
            } catch (ce: CancellationException) {
                readerJob.cancel(ce)
                throw ce
            } catch (t: Throwable) {
                readerJob.cancel()
                throw t
            }
        }
        return confirmedWritten
    }
}
