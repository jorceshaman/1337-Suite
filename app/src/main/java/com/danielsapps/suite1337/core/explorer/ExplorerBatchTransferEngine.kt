package com.danielsapps.suite1337.core.explorer

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Shared high-throughput batch transfer helpers:
 * - Adaptive multi-file concurrency: small files (`< 4 MiB`) run up to `4` concurrent workers;
 *   large files (`>= 4 MiB`) cap at `2` concurrent pipelined workers over pooled sessions.
 * - Local same-volume atomic rename / `Files.move` fast-path (`< 1 ms` zero-copy).
 * - Local cross-volume `1 MiB` NIO `FileChannel.transferTo` chunked copy with deterministic
 *   `.part` cleanup on cancellation or error.
 */
object ExplorerBatchTransferEngine {
    const val SMALL_FILE_THRESHOLD_BYTES = 4L * 1024L * 1024L // 4 MiB
    const val SMALL_FILE_MAX_WORKERS = 4
    const val LARGE_FILE_MAX_WORKERS = 2
    const val LOCAL_NIO_TRANSFER_CHUNK_BYTES = 1024L * 1024L // 1 MiB

    /** Runs [block] across [items] using `4` small-file workers / `2` large-file workers. */
    suspend fun <T, R> runAdaptiveBatch(
        items: List<T>,
        sizeOf: (T) -> Long,
        smallWorkers: Int = SMALL_FILE_MAX_WORKERS,
        largeWorkers: Int = LARGE_FILE_MAX_WORKERS,
        block: suspend (index: Int, item: T) -> R
    ): List<R> {
        if (items.isEmpty()) return emptyList()
        if (items.size == 1) {
            return listOf(block(0, items[0]))
        }
        val overallCap = smallWorkers.coerceAtLeast(1)
        val largeCap = largeWorkers.coerceIn(1, overallCap)
        val overallSemaphore = Semaphore(overallCap)
        val largeSemaphore = Semaphore(largeCap)
        return coroutineScope {
            items.mapIndexed { idx, item ->
                async(Dispatchers.IO) {
                    val isLarge = sizeOf(item) >= SMALL_FILE_THRESHOLD_BYTES
                    if (isLarge) {
                        largeSemaphore.withPermit {
                            overallSemaphore.withPermit {
                                currentCoroutineContext().ensureActive()
                                block(idx, item)
                            }
                        }
                    } else {
                        overallSemaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            block(idx, item)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    /** Returns true when [a] and [b] appear to reside on the exact same filesystem / mount volume. */
    fun isSameFileStore(a: File, b: File): Boolean {
        return runCatching {
            val existingA = nearestExistingAncestor(a) ?: return@runCatching false
            val existingB = nearestExistingAncestor(b) ?: return@runCatching false
            Files.getFileStore(existingA.toPath()) == Files.getFileStore(existingB.toPath())
        }.getOrDefault(false)
    }

    private fun nearestExistingAncestor(file: File): File? {
        var cur: File? = file
        var depth = 0
        while (cur != null && depth < 32) {
            if (cur.exists()) return cur
            cur = cur.parentFile
            depth++
        }
        return null
    }

    /**
     * Attempts an instant zero-copy same-volume move via `Files.move` / `File.renameTo`.
     * Returns `false` if source and destination span different volumes or the FS rejected rename,
     * allowing the caller to fall back seamlessly to chunked NIO copy + delete.
     */
    fun tryMoveLocalSameVolume(
        srcFile: File,
        dstFile: File,
        overwrite: Boolean
    ): Boolean {
        val dstParent = dstFile.parentFile ?: return false
        if (!dstParent.exists() || !srcFile.exists()) return false
        if (!isSameFileStore(srcFile, dstParent)) return false

        val srcPath = srcFile.toPath()
        val dstPath = dstFile.toPath()
        if (overwrite && dstFile.exists()) {
            return try {
                Files.move(
                    srcPath,
                    dstPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                true
            } catch (_: AtomicMoveNotSupportedException) {
                runCatching {
                    Files.move(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
                    true
                }.getOrDefault(false)
            } catch (_: IOException) {
                false
            }
        }
        return try {
            Files.move(srcPath, dstPath, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: AtomicMoveNotSupportedException) {
            runCatching {
                Files.move(srcPath, dstPath)
                true
            }.getOrDefault(false)
        } catch (_: IOException) {
            if (!dstFile.exists()) {
                runCatching { srcFile.renameTo(dstFile) }.getOrDefault(false)
            } else {
                false
            }
        }
    }

    /**
     * Copies [srcFile] into [tempPartFile] in `1 MiB` NIO [java.nio.channels.FileChannel.transferTo]
     * chunks with cooperative cancellation checks and deterministic `.part` cleanup on error/cancel.
     */
    fun copyLocalNioChunked(
        srcFile: File,
        tempPartFile: File,
        chunkBytes: Long = LOCAL_NIO_TRANSFER_CHUNK_BYTES,
        checkActive: () -> Unit = {},
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long {
        val safeChunk = chunkBytes.coerceAtLeast(64L * 1024L)
        val total = srcFile.length().coerceAtLeast(0L)
        var position = 0L
        try {
            FileInputStream(srcFile).channel.use { srcChannel ->
                FileOutputStream(tempPartFile).channel.use { dstChannel ->
                    val channelSize = srcChannel.size().coerceAtLeast(total)
                    while (position < channelSize) {
                        checkActive()
                        val want = min(safeChunk, channelSize - position)
                        val transferred = srcChannel.transferTo(position, want, dstChannel)
                        if (transferred <= 0L) {
                            if (srcChannel.position() >= channelSize) break
                            // Fallback single step when transferTo temporarily returns 0 on exotic FS
                            val buf = java.nio.ByteBuffer.allocate(want.toInt())
                            srcChannel.position(position)
                            val read = srcChannel.read(buf)
                            if (read <= 0) break
                            buf.flip()
                            while (buf.hasRemaining()) {
                                dstChannel.write(buf)
                            }
                            position += read.toLong()
                        } else {
                            position += transferred
                        }
                        onProgress(position, channelSize)
                    }
                    runCatching { dstChannel.force(true) }
                }
            }
            if (total > 0L && position != total) {
                throw IOException("NIO copy incomplete for ${srcFile.name}: wrote $position of $total bytes")
            }
            return position
        } catch (ce: CancellationException) {
            runCatching { tempPartFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { tempPartFile.delete() }
            throw t
        }
    }

    /** Copies [src] into [dst] using a `256 KiB` buffer with cooperative cancellation and byte updates. */
    suspend fun copyStreamWithProgress(
        src: java.io.InputStream,
        dst: java.io.OutputStream,
        cancelFlag: java.util.concurrent.atomic.AtomicBoolean,
        onBytes: (Long) -> Unit
    ): Long {
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (cancelFlag.get()) throw CancellationException("Transfer cancelled")
            val n = src.read(buf)
            if (n < 0) break
            if (n == 0) continue
            dst.write(buf, 0, n)
            total += n
            onBytes(total)
        }
        return total
    }
}
