package com.danielsapps.suite1337.core.remote.streaming

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

interface RemoteRandomAccessSource : Closeable {
    val totalLengthBytes: Long
    fun openStreamAt(offsetBytes: Long): InputStream
}

/**
 * Thread-safe sliding read-ahead ring buffer backed by a background sequential reader over
 * [RemoteRandomAccessSource].
 *
 * Features:
 * - Retains [retainBehindBytes] behind the read cursor so backward demuxer/seek probes within the
 *   window serve immediately from RAM without tearing down or reopening the remote stream.
 * - Maintains an independent [tailCacheCapacityBytes] EOF metadata cache so container tail probes
 *   (e.g., Matroska Cues or trailing MP4 `moov` atoms) never evict the front read-ahead window.
 */
class SlidingRingBuffer(
    private val source: RemoteRandomAccessSource,
    val capacityBytes: Int = DEFAULT_CAPACITY_BYTES,
    val retainBehindBytes: Int = (capacityBytes / 5).coerceAtLeast(16 * 1024).coerceAtMost(capacityBytes / 2),
    val forwardDrainThresholdBytes: Long = DEFAULT_FORWARD_DRAIN_BYTES.coerceAtMost((capacityBytes / 2).toLong()),
    val chunkReadSizeBytes: Int = DEFAULT_CHUNK_READ_BYTES.coerceIn(4096, capacityBytes),
    val tailCacheCapacityBytes: Int = DEFAULT_TAIL_CACHE_BYTES
) : Closeable {

    val totalLengthBytes: Long
        get() = source.totalLengthBytes

    private val ring = ByteArray(capacityBytes)
    private val lock = ReentrantLock()
    private val dataAvailable = lock.newCondition()
    private val spaceAvailable = lock.newCondition()
    private val tailLock = Any()

    private var windowStart: Long = 0L
    private var windowEnd: Long = 0L
    private var readCursor: Long = 0L
    private var streamPosition: Long = 0L
    private var eofReached: Boolean = false
    private var streamGeneration: Long = 0L
    private var producerStarted: Boolean = false
    private var activeStream: InputStream? = null
    private var producerError: IOException? = null
    private var closed: Boolean = false
    private var producerThread: Thread? = null

    @Volatile
    private var tailCacheStartOffset: Long = -1L
    @Volatile
    private var tailCacheLength: Int = 0
    private var tailCacheBytes: ByteArray? = null

    private val streamOpenCounter = AtomicInteger(0)
    private val tailFetchCounter = AtomicInteger(0)

    val streamOpenCountForDiagnostics: Int
        get() = streamOpenCounter.get()

    val tailFetchCountForDiagnostics: Int
        get() = tailFetchCounter.get()

    fun preparePosition(offsetBytes: Long) {
        val pos = offsetBytes.coerceAtLeast(0L)
        if (totalLengthBytes in 0L..pos) return
        if (isPositionInTailCache(pos)) return
        lock.withLock {
            if (closed) return
            if (!producerStarted) {
                startAtLocked(pos)
                return
            }
            if (pos in windowStart until windowEnd) {
                readCursor = pos
                trimBehindCursorLocked()
                spaceAvailable.signalAll()
            }
        }
    }

    fun readAt(
        position: Long,
        dest: ByteArray,
        destOffset: Int,
        maxLength: Int
    ): Int {
        require(position >= 0L) { "Negative read position: $position" }
        require(destOffset >= 0 && maxLength >= 0 && destOffset + maxLength <= dest.size) {
            "Invalid destination range"
        }
        if (maxLength == 0) return 0
        val total = totalLengthBytes
        if (total >= 0L && position >= total) return -1

        // 1. Fast path: already-populated EOF tail metadata cache
        readFromTailCacheIfCovered(position, dest, destOffset, maxLength)?.let { return it }

        // 2. If main stream already started elsewhere and caller probes the EOF tail zone of a larger file,
        // populate the tail cache independently without disturbing the active front ring window.
        if (shouldPopulateTailCache(position, total)) {
            populateTailCache(total)
            readFromTailCacheIfCovered(position, dest, destOffset, maxLength)?.let { return it }
        }

        // 3. Main sliding ring buffer read / seek
        lock.withLock {
            while (true) {
                if (closed) throw IOException("SlidingRingBuffer closed")
                if (total >= 0L && position >= total) return -1

                // Available inside ring buffer?
                if (position in windowStart until windowEnd) {
                    val available = (windowEnd - position).coerceAtMost(maxLength.toLong()).toInt()
                    copyFromRingLocked(position, dest, destOffset, available)
                    readCursor = position + available
                    trimBehindCursorLocked()
                    spaceAvailable.signalAll()
                    return available
                }

                // Slightly ahead of current prefetch head -> drain sequentially without reopening remote stream
                if (producerStarted &&
                    !eofReached &&
                    producerError == null &&
                    position >= windowEnd &&
                    (position - windowEnd) <= forwardDrainThresholdBytes
                ) {
                    readCursor = position
                    trimBehindCursorLocked()
                    spaceAvailable.signalAll()
                    dataAvailable.await(100, TimeUnit.MILLISECONDS)
                    continue
                }

                // Check EOF when positioned exactly at/past stream end
                if (producerStarted && eofReached && position >= windowEnd) {
                    return -1
                }

                // Surface active producer I/O error for this generation
                val err = producerError
                if (err != null && position >= windowEnd) {
                    throw IOException(err.message ?: "Remote stream read failed", err)
                }

                // Out-of-window seek or initial open
                if (!producerStarted ||
                    position < windowStart ||
                    position > windowEnd + forwardDrainThresholdBytes
                ) {
                    val oldStream = activeStream
                    activeStream = null
                    streamGeneration++
                    windowStart = position
                    windowEnd = position
                    readCursor = position
                    streamPosition = position
                    eofReached = false
                    producerError = null
                    ensureProducerStartedLocked()
                    spaceAvailable.signalAll()
                    if (oldStream != null) {
                        lock.unlock()
                        try {
                            runCatching { oldStream.close() }
                        } finally {
                            lock.lock()
                        }
                    }
                }

                dataAvailable.await(100, TimeUnit.MILLISECONDS)
            }
        }
    }

    private fun startAtLocked(position: Long) {
        streamGeneration++
        windowStart = position
        windowEnd = position
        readCursor = position
        streamPosition = position
        eofReached = false
        producerError = null
        ensureProducerStartedLocked()
        spaceAvailable.signalAll()
    }

    private fun ensureProducerStartedLocked() {
        if (producerStarted) return
        producerStarted = true
        val thread = Thread({ producerLoop() }, "Suite1337-RingPrefetch-${hashCode()}").apply {
            isDaemon = true
            start()
        }
        producerThread = thread
    }

    private fun producerLoop() {
        val scratch = ByteArray(chunkReadSizeBytes)
        while (true) {
            var gen = 0L
            var openOffset = 0L
            var currentStream: InputStream? = null
            var bytesToRead = 0

            lock.withLock {
                while (true) {
                    if (closed) return
                    val total = totalLengthBytes
                    if (total in 0L..streamPosition) {
                        eofReached = true
                        dataAvailable.signalAll()
                    }
                    if (eofReached || producerError != null) {
                        spaceAvailable.await(200, TimeUnit.MILLISECONDS)
                        continue
                    }
                    trimBehindCursorLocked()
                    val buffered = (windowEnd - windowStart).toInt().coerceAtLeast(0)
                    val freeSpace = (capacityBytes - buffered).coerceAtLeast(0)
                    if (freeSpace <= 0) {
                        spaceAvailable.await(200, TimeUnit.MILLISECONDS)
                        continue
                    }
                    gen = streamGeneration
                    openOffset = streamPosition
                    currentStream = activeStream
                    bytesToRead = minOf(scratch.size, freeSpace)
                    break
                }
            }

            // Open stream outside lock if needed
            if (currentStream == null) {
                val opened = try {
                    streamOpenCounter.incrementAndGet()
                    source.openStreamAt(openOffset)
                } catch (t: Throwable) {
                    lock.withLock {
                        if (!closed && gen == streamGeneration) {
                            producerError = (t as? IOException) ?: IOException(t.message ?: "Failed to open remote stream", t)
                            dataAvailable.signalAll()
                        }
                    }
                    continue
                }

                var stale = false
                lock.withLock {
                    if (closed || gen != streamGeneration) {
                        stale = true
                    } else {
                        activeStream = opened
                        currentStream = opened
                    }
                }
                if (stale) {
                    runCatching { opened.close() }
                    continue
                }
            }

            // Read chunk outside lock
            val readCount = try {
                currentStream!!.read(scratch, 0, bytesToRead)
            } catch (t: Throwable) {
                var wasStale = false
                lock.withLock {
                    if (closed || gen != streamGeneration) {
                        wasStale = true
                    } else {
                        val toClose = activeStream
                        activeStream = null
                        producerError = (t as? IOException) ?: IOException(t.message ?: "Remote stream interrupted", t)
                        dataAvailable.signalAll()
                        if (toClose != null) {
                            lock.unlock()
                            try {
                                runCatching { toClose.close() }
                            } finally {
                                lock.lock()
                            }
                        }
                    }
                }
                if (wasStale) {
                    runCatching { currentStream?.close() }
                }
                continue
            }

            lock.withLock {
                if (closed || gen != streamGeneration) {
                    return@withLock
                }
                if (readCount < 0) {
                    val toClose = activeStream
                    activeStream = null
                    eofReached = true
                    dataAvailable.signalAll()
                    if (toClose != null) {
                        lock.unlock()
                        try {
                            runCatching { toClose.close() }
                        } finally {
                            lock.lock()
                        }
                    }
                } else if (readCount > 0) {
                    trimBehindCursorLocked()
                    val buffered = (windowEnd - windowStart).toInt().coerceAtLeast(0)
                    val freeSpace = (capacityBytes - buffered).coerceAtLeast(0)
                    val toCommit = minOf(readCount, freeSpace)
                    if (toCommit > 0) {
                        copyIntoRingLocked(windowEnd, scratch, 0, toCommit)
                        windowEnd += toCommit
                        streamPosition += toCommit
                        dataAvailable.signalAll()
                    }
                }
            }
        }
    }

    private fun trimBehindCursorLocked() {
        val targetMin = (readCursor - retainBehindBytes).coerceAtLeast(0L)
        if (targetMin > windowStart) {
            windowStart = targetMin.coerceAtMost(windowEnd)
        }
    }

    private fun copyIntoRingLocked(logicalStart: Long, src: ByteArray, srcOff: Int, len: Int) {
        val ringStart = (logicalStart % capacityBytes).toInt()
        val firstPart = minOf(len, capacityBytes - ringStart)
        System.arraycopy(src, srcOff, ring, ringStart, firstPart)
        if (firstPart < len) {
            System.arraycopy(src, srcOff + firstPart, ring, 0, len - firstPart)
        }
    }

    private fun copyFromRingLocked(logicalStart: Long, dest: ByteArray, destOff: Int, len: Int) {
        val ringStart = (logicalStart % capacityBytes).toInt()
        val firstPart = minOf(len, capacityBytes - ringStart)
        System.arraycopy(ring, ringStart, dest, destOff, firstPart)
        if (firstPart < len) {
            System.arraycopy(ring, 0, dest, destOff + firstPart, len - firstPart)
        }
    }

    private fun isPositionInTailCache(position: Long): Boolean {
        val start = tailCacheStartOffset
        val len = tailCacheLength
        return start >= 0L && position in start until (start + len)
    }

    private fun readFromTailCacheIfCovered(
        position: Long,
        dest: ByteArray,
        destOffset: Int,
        maxLength: Int
    ): Int? {
        synchronized(tailLock) {
            val start = tailCacheStartOffset
            val len = tailCacheLength
            val buf = tailCacheBytes ?: return null
            if (start < 0L || position < start || position >= start + len) return null
            val rel = (position - start).toInt()
            val avail = minOf(maxLength, len - rel)
            if (avail <= 0) return null
            System.arraycopy(buf, rel, dest, destOffset, avail)
            return avail
        }
    }

    private fun shouldPopulateTailCache(position: Long, total: Long): Boolean {
        if (tailCacheCapacityBytes <= 0 || total <= tailCacheCapacityBytes.toLong()) return false
        val tailStart = (total - tailCacheCapacityBytes.toLong()).coerceAtLeast(0L)
        if (position < tailStart) return false
        if (tailCacheStartOffset >= 0L && position in tailCacheStartOffset until (tailCacheStartOffset + tailCacheLength)) {
            return false
        }
        return lock.withLock {
            !producerStarted || position !in windowStart until (windowEnd + forwardDrainThresholdBytes)
        }
    }

    private fun populateTailCache(totalLength: Long) {
        synchronized(tailLock) {
            if (closed) return
            val tailStart = (totalLength - tailCacheCapacityBytes.toLong()).coerceAtLeast(0L)
            if (tailCacheStartOffset == tailStart && tailCacheLength > 0) return
            val expectedLen = (totalLength - tailStart).toInt().coerceIn(1, tailCacheCapacityBytes)
            val buf = ByteArray(expectedLen)
            var offset = 0
            try {
                tailFetchCounter.incrementAndGet()
                source.openStreamAt(tailStart).use { input ->
                    while (offset < expectedLen) {
                        val read = input.read(buf, offset, expectedLen - offset)
                        if (read < 0) break
                        if (read > 0) offset += read
                    }
                }
                if (offset > 0) {
                    tailCacheBytes = buf
                    tailCacheStartOffset = tailStart
                    tailCacheLength = offset
                }
            } catch (_: IOException) {
                // Fall back silently to main ring buffer seek on tail fetch error
            }
        }
    }

    override fun close() {
        val streamToClose: InputStream?
        val threadToJoin: Thread?
        lock.withLock {
            if (closed) return
            closed = true
            streamGeneration++
            streamToClose = activeStream
            activeStream = null
            threadToJoin = producerThread
            dataAvailable.signalAll()
            spaceAvailable.signalAll()
        }
        runCatching { streamToClose?.close() }
        runCatching { source.close() }
        threadToJoin?.let { t ->
            t.interrupt()
            if (t !== Thread.currentThread()) {
                runCatching { t.join(250L) }
            }
        }
    }

    companion object {
        const val DEFAULT_CAPACITY_BYTES = 8 * 1024 * 1024 // 8 MiB
        const val DEFAULT_CHUNK_READ_BYTES = 128 * 1024 // 128 KiB
        const val DEFAULT_FORWARD_DRAIN_BYTES = 256L * 1024L // 256 KiB
        const val DEFAULT_TAIL_CACHE_BYTES = 256 * 1024 // 256 KiB
    }
}
