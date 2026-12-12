package com.danielsapps.suite1337.core.remote.smb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Pipelined SMB3 read-ahead [InputStream] keeping up to `3` async read chunks (`512 KiB` each) in
 * flight over the open SMB file handle, falling back seamlessly to sequential `256 KiB` reads if
 * the server grants too few credits or rejects async batching.
 *
 * Every chunk is a caller-owned array; short SMB2 reads are completed with follow-up reads and a
 * premature EOF before [totalLengthBytes] surfaces as [EOFException] instead of a silent truncation.
 */
class SmbPipelinedReadAheadInputStream(
    private val ops: SmbAsyncFileOps,
    private val totalLengthBytes: Long,
    initialOffsetBytes: Long,
    maxChunkSizeBytes: Int,
    private val onCloseResources: () -> Unit,
    private val onClosedBytes: (Long) -> Unit,
    windowDepth: Int = SmbPipelinedTransferIo.PIPELINE_WINDOW_DEPTH
) : InputStream() {
    private val chunkSize = SmbPipelinedTransferIo.asyncChunkSize(maxChunkSizeBytes)
    private val seqChunkSize = SmbPipelinedTransferIo.sequentialChunkSize(maxChunkSizeBytes)
    private val depth = windowDepth.coerceIn(1, SmbPipelinedTransferIo.PIPELINE_WINDOW_DEPTH)
    private var useAsync =
        (ops.availableCredits() ?: SmbPipelinedTransferIo.MIN_ASYNC_CREDITS) >= SmbPipelinedTransferIo.MIN_ASYNC_CREDITS
    private var warmupLeft = SmbPipelinedTransferIo.WARMUP_CHUNK_COUNT
    private var stepDown = false
    private var logicalOffset = initialOffsetBytes
    private var nextSubmitOffset = initialOffsetBytes
    private val bytesReadTotal = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    private class InFlightChunk(val offset: Long, val requestedLen: Int, val future: Future<ByteArray>)

    private val window = ArrayDeque<InFlightChunk>(depth)
    private var activeBuf: ByteArray = ByteArray(0)
    private var activePos: Int = 0
    private var activeLen: Int = 0

    override fun read(): Int {
        val single = ByteArray(1)
        val n = read(single, 0, 1)
        return if (n <= 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed.get()) throw IOException("SMB input stream closed")
        if (activePos >= activeLen) {
            if (!refillNextChunk()) return -1
        }
        val count = min(len, activeLen - activePos)
        System.arraycopy(activeBuf, activePos, b, off, count)
        activePos += count
        logicalOffset += count
        bytesReadTotal.addAndGet(count.toLong())
        return count
    }

    private fun refillNextChunk(): Boolean {
        if (logicalOffset >= totalLengthBytes) return false
        if (warmupLeft > 0) {
            val isWarmup = true
            warmupLeft--
            val n = readSequentialWithStepDown(isWarmup)
            nextSubmitOffset = logicalOffset + n
            if (warmupLeft == 0 && !stepDown) {
                useAsync = (ops.availableCredits() ?: SmbPipelinedTransferIo.MIN_ASYNC_CREDITS) >=
                    SmbPipelinedTransferIo.MIN_ASYNC_CREDITS
            }
            return true
        }
        if (useAsync) {
            val avail = ops.availableCredits()
            if (avail != null && avail <= 2) {
                window.forEach { runCatching { it.future.cancel(false) } }
                window.clear()
                nextSubmitOffset = logicalOffset
            } else {
                val targetWindow = SmbPipelinedTransferIo.dynamicWindowDepth(avail, depth)
                try {
                    while (window.size < targetWindow && nextSubmitOffset < totalLengthBytes) {
                        val want = min(chunkSize.toLong(), totalLengthBytes - nextSubmitOffset).toInt()
                        window.addLast(InFlightChunk(nextSubmitOffset, want, ops.submitReadAsync(nextSubmitOffset, want)))
                        nextSubmitOffset += want
                    }
                    if (window.isEmpty()) return false
                    val head = window.first()
                    val data = try {
                        head.future.get()
                    } catch (t: Throwable) {
                        if (t is ExecutionException || t is CompletionException || t is InvocationTargetException) {
                            throw SmbPipelinedTransferIo.unwrapRootCause(t)
                        }
                        throw t
                    }
                    window.removeFirst()
                    if (data.isEmpty()) {
                        throw EOFException("SMB stream ended at ${head.offset} before expected length $totalLengthBytes")
                    }
                    // A short chunk is returned as-is (the following chunks are re-requested sequentially
                    // from the exact logical offset), never padded.
                    activeBuf = data
                    activePos = 0
                    activeLen = data.size
                    if (data.size < head.requestedLen) {
                        window.forEach { runCatching { it.future.cancel(false) } }
                        window.clear()
                        useAsync = false
                        nextSubmitOffset = logicalOffset + data.size
                    }
                    return true
                } catch (t: Throwable) {
                    window.forEach { runCatching { it.future.cancel(false) } }
                    window.clear()
                    val root = SmbPipelinedTransferIo.unwrapRootCause(t)
                    if (root is EOFException) throw root
                    if (!SmbPipelinedTransferIo.isCreditOrAsyncFallbackError(t)) {
                        throw IOException("SMB async read failed at offset $logicalOffset", root)
                    }
                    if (SmbPipelinedTransferIo.isStepDownError(t)) {
                        stepDown = true
                    }
                    useAsync = false
                    nextSubmitOffset = logicalOffset
                }
            }
        }
        readSequentialWithStepDown(warmupInProgress = false)
        return true
    }

    private fun readSequentialWithStepDown(warmupInProgress: Boolean): Int {
        val baseStep = if (stepDown || warmupInProgress) SmbPipelinedTransferIo.CREDIT_UNIT_BYTES else seqChunkSize
        var curStep = baseStep
        val target = ByteArray(min(baseStep.toLong(), totalLengthBytes - logicalOffset).toInt())
        var attempt = 0
        val n = run {
            while (true) {
                val want = min(curStep.toLong(), totalLengthBytes - logicalOffset).toInt()
                try {
                    return@run ops.readSequential(target, logicalOffset, 0, want)
                } catch (t: Throwable) {
                    if (!SmbPipelinedTransferIo.isStepDownError(t) || attempt >= SmbPipelinedTransferIo.STEP_DOWN_MAX_RETRIES) {
                        throw IOException("SMB read failed at offset $logicalOffset", t)
                    }
                    stepDown = true
                    curStep = min(curStep, SmbPipelinedTransferIo.CREDIT_UNIT_BYTES)
                    try {
                        Thread.sleep(SmbPipelinedTransferIo.stepDownBackoffMs(attempt))
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("SMB read interrupted during credit backoff at $logicalOffset", ie)
                    }
                    attempt++
                }
            }
            @Suppress("UNREACHABLE_CODE")
            -1
        }
        if (n <= 0) {
            throw EOFException("SMB stream ended at $logicalOffset before expected length $totalLengthBytes")
        }
        activeBuf = target
        activePos = 0
        activeLen = n
        return n
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        window.forEach { runCatching { it.future.cancel(false) } }
        window.clear()
        val readBytes = bytesReadTotal.get()
        onCloseResources()
        if (readBytes > 0L) onClosedBytes(readBytes)
    }
}
