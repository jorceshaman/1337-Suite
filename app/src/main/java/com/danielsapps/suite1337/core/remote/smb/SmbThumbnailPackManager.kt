package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.thumbs.BackgroundThumbWork
import com.danielsapps.suite1337.core.explorer.thumbs.FairLocationThumbPermitPool
import com.danielsapps.suite1337.core.explorer.thumbs.PremadeThumbDbSeeder
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import java.io.Closeable
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/**
 * Remote thumbnail strategy for Explorer remote mounts (`smb://`, `sftp://`, `ftps://`, `webdav://`, etc.).
 */
enum class ExplorerRemoteThumbMode {
    OFF,
    LOCAL_CACHE,
    SHARED_PACK;

    companion object {
        fun fromStored(raw: String?, smbThumbPackFallback: Boolean): ExplorerRemoteThumbMode =
            when (raw?.trim()?.uppercase()) {
                "OFF" -> OFF
                "LOCAL_CACHE" -> LOCAL_CACHE
                "SHARED_PACK" -> SHARED_PACK
                else -> if (smbThumbPackFallback) SHARED_PACK else LOCAL_CACHE
            }
    }
}

/** Independent worker lanes so slow 4K video extractions never head-of-line-block photos/RAWs. */
enum class ThumbnailLane {
    PHOTO,
    VIDEO
}

/** Seekable random-access byte source backed by `256 KiB` remote reads (never full-file downloads). */
interface SeekableThumbSource : Closeable {
    val sizeBytes: Long
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/**
 * Pluggable `256×256` WebP encoder seam so Android uses [BitmapFactory] while pure-JVM unit tests
 * can verify chunked cancellation, incremental disk persistence, and `.1337thumbs.pack.tmp` cleanup.
 */
fun interface ThumbnailWebpEncoder {
    fun encode(
        sourceBytes: ByteArray,
        fileName: String,
        sourceSizeBytes: Long,
        sourceLastModifiedMs: Long,
        maxEdgePx: Int
    ): ThumbEntry?
}

/** Pluggable video frame extractor seam backed by [MediaMetadataRetriever] + [MediaDataSource] on Android. */
fun interface VideoThumbnailWebpExtractor {
    fun extract(
        source: SeekableThumbSource,
        fileName: String,
        sourceSizeBytes: Long,
        sourceLastModifiedMs: Long,
        maxEdgePx: Int,
        checkActive: () -> Unit
    ): ThumbEntry?
}

/**
 * Manages two-phase remote thumbnail loading & generation with dual independent concurrency lanes:
 * 1. Atomic monotonic [folderEpoch] + per-tab active-folder gate shared between `ExplorerViewModel`,
 *    [SmbThumbnailFolderScheduler], and `RemoteExplorerCoilFetcher`.
 * 2. Incremental local disk cache under `cacheDir/smb_thumb_cache/` (WebP files keyed by SHA-256 of
 *    `mountId|normPath|size|mtime`).
 * 3. Independent low-priority semaphores: `Semaphore(6)` ([PHOTO_THUMB_PERMITS]) for photos/RAWs/vectors
 *    and `Semaphore(2)` ([VIDEO_THUMB_PERMITS]) for videos (`8` max total), isolated from interactive
 *    `Directory.list()` and media playback.
 * 4. Strict cooperative cancellation checks before semaphore acquisition / `openFile`, between
 *    every `256 KiB` SMB/remote stream chunk read, and before `Bitmap` decode / `256×256` WebP encode.
 * 5. Proactive whole-folder 3-tier priority sweep and single-flight coalescing via [folderScheduler].
 */
class SmbThumbnailPackManager(
    val localThumbCacheDir: File,
    internal val encoder: ThumbnailWebpEncoder = ThumbnailWebpEncoder { bytes, name, size, mtime, edge ->
        SmbThumbnailPackCache.encodeImageThumbnailBytes(bytes, name, size, mtime, edge)
    },
    internal val videoExtractor: VideoThumbnailWebpExtractor = VideoThumbnailWebpExtractor { src, name, size, mtime, edge, checkActive ->
        extractVideoThumbnailBytes(src, name, size, mtime, edge, checkActive)
    },
    maxConcurrentJobs: Int? = null,
    val photoThumbPermits: Int = PHOTO_THUMB_PERMITS,
    val videoThumbPermits: Int = VIDEO_THUMB_PERMITS,
    val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES,
    val maxSourceBytes: Int = DEFAULT_MAX_SOURCE_BYTES,
    val headerProbeSizeBytes: Int = HEADER_PROBE_SIZE_BYTES,
    val creditRetryBackoffMs: Long = DEFAULT_CREDIT_RETRY_BACKOFF_MS,
    val enableLegacyAppCacheWrites: Boolean = true,
    val universalThumbPackStore: UniversalFolderThumbPackStore? = null,
    val premadeThumbDbSeeder: PremadeThumbDbSeeder? = null,
    val videoExtractTimeoutMs: Long = DEFAULT_VIDEO_EXTRACT_TIMEOUT_MS
) {
    data class ActiveFolderGate(
        val tabId: String,
        val mountId: String,
        val normalizedFolderPath: String,
        val epoch: Long
    )

    val photoThumbSemaphore = Semaphore((maxConcurrentJobs ?: photoThumbPermits).coerceAtLeast(1))
    val videoThumbSemaphore = Semaphore(videoThumbPermits.coerceAtLeast(1))
    val thumbnailSemaphore: Semaphore get() = photoThumbSemaphore
    val effectivePhotoWorkerCount: Int = (maxConcurrentJobs ?: photoThumbPermits).coerceAtLeast(1)
    val effectiveVideoWorkerCount: Int = videoThumbPermits.coerceAtLeast(1)
    private val globalEpoch = AtomicLong(1L)
    private val tabGates = ConcurrentHashMap<String, ActiveFolderGate>()
    private val folderLatestEpoch = ConcurrentHashMap<String, Long>()
    private val failedVideoThumbCache: MutableMap<String, Boolean> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
                size > MAX_FAILED_VIDEO_THUMB_ENTRIES
        }
    )
    val cacheHitCount = AtomicInteger(0); val packHitCount = AtomicInteger(0); val generatedCount = AtomicInteger(0)
    val cancelledCount = AtomicInteger(0); val chunkChecksPassed = AtomicInteger(0); val headerProbeHitCount = AtomicInteger(0)
    val creditRetryCount = AtomicInteger(0); val packCommitCount = AtomicInteger(0)
    val maxActiveConcurrency = AtomicInteger(0); val maxActivePhotoConcurrency = AtomicInteger(0); val maxActiveVideoConcurrency = AtomicInteger(0)
    private val currentActiveConcurrency = AtomicInteger(0); private val currentActivePhotoConcurrency = AtomicInteger(0); private val currentActiveVideoConcurrency = AtomicInteger(0)
    private val interactivePhotoWaiters = AtomicInteger(0); private val interactiveVideoWaiters = AtomicInteger(0)
    val folderScheduler: SmbThumbnailFolderScheduler = SmbThumbnailFolderScheduler(this)
    private val fairBackgroundPool = FairLocationThumbPermitPool(photoThumbSemaphore, videoThumbSemaphore) { lane ->
        folderScheduler.hasInteractiveDemand() || hasInteractiveWaiters(lane)
    }

    private val thumbReadyMutable = kotlinx.coroutines.flow.MutableSharedFlow<ThumbReadyEvent>(
        extraBufferCapacity = 512,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    private val thumbReadyTokenMutable = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /** Per-thumbnail ready events: rows that showed a fallback icon rebind without a folder re-entry. */
    val thumbReady: kotlinx.coroutines.flow.SharedFlow<ThumbReadyEvent> = thumbReadyMutable

    /** Monotonic ready token; bumps whenever any thumbnail becomes servable from RAM. */
    val thumbReadyToken: kotlinx.coroutines.flow.StateFlow<Long> = thumbReadyTokenMutable

    fun notifyThumbReady(mountId: String, folderPath: String, virtualPath: String) {
        thumbReadyTokenMutable.value = thumbReadyTokenMutable.value + 1L
        thumbReadyMutable.tryEmit(ThumbReadyEvent(mountId, SmbThumbnailPackCache.normalizeFolderPath(folderPath), virtualPath))
    }

    fun isVideoThumbNegativeCached(
        mountId: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long
    ): Boolean = failedVideoThumbCache.containsKey(videoFailureKey(mountId, virtualPath, sizeBytes, lastModifiedMs))

    fun clearFailedVideoThumbCache() {
        failedVideoThumbCache.clear()
    }

    private fun videoFailureKey(mountId: String, virtualPath: String, sizeBytes: Long, lastModifiedMs: Long): String =
        "$mountId|${ExplorerPathUtils.normalizePath(virtualPath)}|$sizeBytes|$lastModifiedMs"

    fun resetMetricsForTest() {
        cacheHitCount.set(0); packHitCount.set(0); generatedCount.set(0); cancelledCount.set(0)
        chunkChecksPassed.set(0); headerProbeHitCount.set(0); creditRetryCount.set(0); packCommitCount.set(0)
        maxActiveConcurrency.set(0); maxActivePhotoConcurrency.set(0); maxActiveVideoConcurrency.set(0)
        currentActiveConcurrency.set(0); currentActivePhotoConcurrency.set(0); currentActiveVideoConcurrency.set(0)
        interactivePhotoWaiters.set(0); interactiveVideoWaiters.set(0)
    }

    fun currentGlobalEpoch(): Long = globalEpoch.get()

    /**
     * Immediately advances the monotonic folder epoch, notifies [folderScheduler] to cancel
     * queued single-flight deferreds for superseded folders, and updates the active folder gate for
     * [tabId] (or clears all active tab gates when [tabId] is `null`, e.g., `ON_STOP` / `onCleared`).
     */
    fun cancelAndAdvanceEpoch(
        tabId: String? = null,
        nextMountId: String? = null,
        nextFolderPath: String? = null
    ): Long {
        val epoch = globalEpoch.incrementAndGet()
        if (tabId == null) {
            tabGates.clear()
        } else if (nextMountId != null && nextFolderPath != null) {
            val normFolder = SmbThumbnailPackCache.normalizeFolderPath(nextFolderPath)
            val gate = ActiveFolderGate(tabId, nextMountId, normFolder, epoch)
            tabGates[tabId] = gate
            folderLatestEpoch[folderKey(nextMountId, normFolder)] = epoch
        } else {
            tabGates.remove(tabId)
        }
        folderScheduler.onEpochChanged(tabId, nextMountId, nextFolderPath, epoch)
        return epoch
    }

    fun updateVisibleViewportRange(
        tabId: String,
        mountId: String,
        folderPath: String,
        visibleRange: IntRange
    ) = folderScheduler.updateVisibleRange(tabId, mountId, folderPath, visibleRange)

    fun updateVisibleViewport(
        tabId: String,
        mountId: String,
        folderPath: String,
        visibleRange: IntRange,
        visiblePaths: Set<String> = emptySet(),
        generation: Long? = null
    ) = folderScheduler.updateViewport(tabId, mountId, folderPath, visibleRange, visiblePaths, generation)

    fun currentEpochForFolder(mountId: String, folderPath: String): Long? {
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        val tabMatch = tabGates.values.firstOrNull {
            it.mountId == mountId && it.normalizedFolderPath == normFolder
        }
        if (tabMatch != null) return tabMatch.epoch
        return folderLatestEpoch[folderKey(mountId, normFolder)]
    }

    fun isRequestStillActive(
        requestEpoch: Long,
        mountId: String,
        folderPath: String
    ): Boolean {
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        val activeTabGate = tabGates.values.firstOrNull {
            it.mountId == mountId && it.normalizedFolderPath == normFolder
        } ?: return false
        return activeTabGate.epoch == requestEpoch
    }

    fun localThumbFileFor(
        mountId: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long
    ): File {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$mountId|$norm|$sizeBytes|$lastModifiedMs".toByteArray(StandardCharsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            digest.forEach { b ->
                append(((b.toInt() shr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
        return File(localThumbCacheDir, "$hex.webp")
    }

    fun getValidLocalThumbFile(
        mountId: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long
    ): File? {
        val file = localThumbFileFor(mountId, virtualPath, sizeBytes, lastModifiedMs)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    fun readLocalCachedThumb(
        mountId: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long
    ): ByteArray? {
        val file = getValidLocalThumbFile(mountId, virtualPath, sizeBytes, lastModifiedMs) ?: return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.isNotEmpty()) cacheHitCount.incrementAndGet()
            bytes.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun writeLocalCachedThumb(
        mountId: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        encodedBytes: ByteArray
    ) {
        if (!enableLegacyAppCacheWrites || encodedBytes.isEmpty()) return
        runCatching {
            if (!localThumbCacheDir.exists()) localThumbCacheDir.mkdirs()
            val target = localThumbFileFor(mountId, virtualPath, sizeBytes, lastModifiedMs)
            val tmp = File(localThumbCacheDir, "${target.name}.tmp")
            tmp.writeBytes(encodedBytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(encodedBytes)
                tmp.delete()
            }
        }
    }

    suspend fun ensureActiveOrCancel(
        requestEpoch: Long,
        mountId: String,
        folderPath: String
    ) {
        currentCoroutineContext().ensureActive()
        if (!isRequestStillActive(requestEpoch, mountId, folderPath)) {
            cancelledCount.incrementAndGet()
            throw CancellationException("Thumbnail request superseded for $folderPath (epoch $requestEpoch)")
        }
    }

    suspend fun <T> withSmbCreditRetry(
        backoffMs: Long = creditRetryBackoffMs,
        block: suspend () -> T
    ): T {
        return try {
            block()
        } catch (t: Throwable) {
            if (t is CancellationException || !isTransientSmbCreditShortage(t)) throw t
            creditRetryCount.incrementAndGet()
            delay(backoffMs.coerceAtLeast(1L))
            currentCoroutineContext().ensureActive()
            block()
        }
    }

    fun hasInteractiveWaiters(lane: ThumbnailLane? = null): Boolean = when (lane) {
        ThumbnailLane.PHOTO -> interactivePhotoWaiters.get() > 0
        ThumbnailLane.VIDEO -> interactiveVideoWaiters.get() > 0
        null -> interactivePhotoWaiters.get() > 0 || interactiveVideoWaiters.get() > 0
    }

    /**
     * Cooperatively suspends while the user's open folder has Tier -1 / 0 / 1 thumbnails pending or
     * interactive workers waiting on a permit so background recursive work never competes with interactive
     * viewport decodes.
     */
    suspend fun awaitInteractiveIdle(lane: ThumbnailLane? = null) {
        while (folderScheduler.hasInteractiveDemand() || hasInteractiveWaiters(lane)) {
            currentCoroutineContext().ensureActive()
            delay(BackgroundThumbWork.YIELD_POLL_MS)
        }
    }

    /** Executes [block] while holding the permit for [lane] and updating concurrency telemetry. */
    internal suspend fun <T> withLanePermit(
        lane: ThumbnailLane,
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        requireActiveFolderGate: Boolean = true,
        block: suspend () -> T
    ): T {
        if (requireActiveFolderGate) {
            ensureActiveOrCancel(requestEpoch, mountId, folderPath)
        } else {
            currentCoroutineContext().ensureActive()
        }
        val sem = if (lane == ThumbnailLane.VIDEO) videoThumbSemaphore else photoThumbSemaphore
        val laneCounter = if (lane == ThumbnailLane.VIDEO) currentActiveVideoConcurrency else currentActivePhotoConcurrency
        val laneMax = if (lane == ThumbnailLane.VIDEO) maxActiveVideoConcurrency else maxActivePhotoConcurrency
        val bgWork = currentCoroutineContext()[BackgroundThumbWork]
        val isBackground = bgWork != null
        val waiterCounter = if (lane == ThumbnailLane.VIDEO) interactiveVideoWaiters else interactivePhotoWaiters
        if (isBackground) {
            fairBackgroundPool.acquire(lane, bgWork.locationKeyId)
        } else {
            waiterCounter.incrementAndGet()
            try {
                sem.acquire()
            } finally {
                waiterCounter.decrementAndGet()
            }
        }
        var countersIncremented = false
        try {
            val total = currentActiveConcurrency.incrementAndGet()
            val laneNow = laneCounter.incrementAndGet()
            countersIncremented = true
            maxActiveConcurrency.accumulateAndGet(total) { prev, next -> maxOf(prev, next) }
            laneMax.accumulateAndGet(laneNow) { prev, next -> maxOf(prev, next) }
            if (requireActiveFolderGate) {
                ensureActiveOrCancel(requestEpoch, mountId, folderPath)
            } else {
                currentCoroutineContext().ensureActive()
            }
            return block()
        } catch (ce: CancellationException) {
            if (ce !is PreemptOffScreenThumbException) cancelledCount.incrementAndGet()
            throw ce
        } finally {
            if (countersIncremented) {
                laneCounter.decrementAndGet()
                currentActiveConcurrency.decrementAndGet()
            }
            if (isBackground) {
                fairBackgroundPool.release(lane)
            } else {
                sem.release()
                fairBackgroundPool.onExternalPermitReleased(lane)
            }
        }
    }

    /** Backward-compatible photo thumbnail entry point on the [PHOTO_THUMB_PERMITS] (`6`) lane. */
    suspend fun fetchOrGenerateThumbnail(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        fileName: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        readSourceCancellable: suspend (
            onBeforeOpen: suspend () -> Unit,
            onChunkCheck: suspend () -> Unit
        ) -> ByteArray?
    ): ThumbEntry? = fetchOrGeneratePhotoThumbnail(
        requestEpoch = requestEpoch,
        mountId = mountId,
        folderPath = folderPath,
        fileName = fileName,
        virtualPath = virtualPath,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        readSourceCancellable = readSourceCancellable
    )

    suspend fun fetchOrGeneratePhotoThumbnail(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        fileName: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        readSourceCancellable: suspend (
            onBeforeOpen: suspend () -> Unit,
            onChunkCheck: suspend () -> Unit
        ) -> ByteArray?
    ): ThumbEntry? = fetchOrGeneratePhotoProbeThumbnail(
        requestEpoch = requestEpoch,
        mountId = mountId,
        folderPath = folderPath,
        fileName = fileName,
        virtualPath = virtualPath,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        readProbeCancellable = { onBeforeOpen, onChunkCheck ->
            readSourceCancellable(onBeforeOpen, onChunkCheck)?.let { PhotoProbeResult.RawSourceBytes(it) }
        }
    )

    internal suspend fun fetchOrGeneratePhotoProbeThumbnail(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        fileName: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        onBeforeDecode: () -> Unit = {},
        requireActiveFolderGate: Boolean = true,
        onFullStreamHashed: ((com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result) -> Unit)? = null,
        readProbeCancellable: suspend (
            onBeforeOpen: suspend () -> Unit,
            onChunkCheck: suspend () -> Unit
        ) -> PhotoProbeResult?
    ): ThumbEntry? = withContext(Dispatchers.IO) {
        val guard: suspend () -> Unit = {
            if (requireActiveFolderGate) ensureActiveOrCancel(requestEpoch, mountId, folderPath)
            else currentCoroutineContext().ensureActive()
        }
        readLocalCachedThumb(mountId, virtualPath, sizeBytes, lastModifiedMs)?.let { cached ->
            return@withContext ThumbEntry(fileName, sizeBytes, lastModifiedMs, TARGET_EDGE_PX, TARGET_EDGE_PX, ThumbFormat.WEBP, cached)
        }
        withLanePermit(ThumbnailLane.PHOTO, requestEpoch, mountId, folderPath, requireActiveFolderGate) {
            readLocalCachedThumb(mountId, virtualPath, sizeBytes, lastModifiedMs)?.let { cached ->
                return@withLanePermit ThumbEntry(fileName, sizeBytes, lastModifiedMs, TARGET_EDGE_PX, TARGET_EDGE_PX, ThumbFormat.WEBP, cached)
            }
            val probeResult = readProbeCancellable(
                { guard() },
                {
                    chunkChecksPassed.incrementAndGet()
                    guard()
                }
            ) ?: return@withLanePermit null

            guard()
            onBeforeDecode()
            if (onFullStreamHashed != null && probeResult is PhotoProbeResult.RawSourceBytes && probeResult.isCompleteFileStream) {
                runCatching { com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher.hashCompleteByteArray(probeResult.bytes) }.getOrNull()?.let(onFullStreamHashed)
            }
            val entry = when (probeResult) {
                is PhotoProbeResult.EncodedEntry -> probeResult.entry
                is PhotoProbeResult.RawSourceBytes -> encoder.encode(
                    sourceBytes = probeResult.bytes,
                    fileName = fileName,
                    sourceSizeBytes = if (probeResult.sourceSizeBytes >= 0L) probeResult.sourceSizeBytes else sizeBytes,
                    sourceLastModifiedMs = if (probeResult.sourceLastModifiedMs > 0L) probeResult.sourceLastModifiedMs else lastModifiedMs,
                    maxEdgePx = TARGET_EDGE_PX
                )
            } ?: return@withLanePermit null

            guard()
            writeLocalCachedThumb(mountId, virtualPath, entry.sourceSizeBytes, entry.sourceLastModifiedMs, entry.encodedBytes)
            generatedCount.incrementAndGet()
            entry
        }
    }

    suspend fun fetchOrGenerateVideoThumbnail(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        fileName: String,
        virtualPath: String,
        sizeBytes: Long,
        lastModifiedMs: Long,
        checkTaskActive: () -> Unit = {},
        requireActiveFolderGate: Boolean = true,
        withSeekableSource: suspend (
            onBeforeOpen: suspend () -> Unit,
            onChunkCheck: suspend () -> Unit,
            block: suspend (SeekableThumbSource) -> ThumbEntry?
        ) -> ThumbEntry?
    ): ThumbEntry? = withContext(Dispatchers.IO) {
        val guard: suspend () -> Unit = {
            if (requireActiveFolderGate) ensureActiveOrCancel(requestEpoch, mountId, folderPath)
            else currentCoroutineContext().ensureActive()
        }
        val failKey = videoFailureKey(mountId, virtualPath, sizeBytes, lastModifiedMs)
        if (failedVideoThumbCache.containsKey(failKey)) return@withContext null
        readLocalCachedThumb(mountId, virtualPath, sizeBytes, lastModifiedMs)?.let { cached ->
            return@withContext ThumbEntry(fileName, sizeBytes, lastModifiedMs, TARGET_EDGE_PX, TARGET_EDGE_PX, ThumbFormat.WEBP, cached)
        }
        withLanePermit(ThumbnailLane.VIDEO, requestEpoch, mountId, folderPath, requireActiveFolderGate) {
            if (failedVideoThumbCache.containsKey(failKey)) return@withLanePermit null
            readLocalCachedThumb(mountId, virtualPath, sizeBytes, lastModifiedMs)?.let { cached ->
                return@withLanePermit ThumbEntry(fileName, sizeBytes, lastModifiedMs, TARGET_EDGE_PX, TARGET_EDGE_PX, ThumbFormat.WEBP, cached)
            }
            var timedOutFlag = false
            val entry = withSeekableSource(
                { guard() },
                {
                    chunkChecksPassed.incrementAndGet()
                    guard()
                }
            ) { seekableSource ->
                guard()
                seekableSource.use { src ->
                    val activeFlag = AtomicBoolean(true)
                    val timedOut = AtomicBoolean(false)
                    val workerDone = CompletableDeferred<ThumbEntry?>()
                    val futureRef = AtomicReference<Future<*>?>(null)
                    val cancelAndClose = {
                        if (activeFlag.compareAndSet(true, false)) {
                            runCatching { src.close() }
                            futureRef.get()?.cancel(true)
                        }
                    }
                    val checkCombined: () -> Unit = {
                        if (!activeFlag.get() || timedOut.get()) {
                            throw CancellationException("Video thumbnail timed out or cancelled for $folderPath")
                        }
                        checkTaskActive()
                        if (requireActiveFolderGate && !isRequestStillActive(requestEpoch, mountId, folderPath)) {
                            throw CancellationException("Video thumbnail superseded for $folderPath")
                        }
                    }
                    val timeoutTask = if (videoExtractTimeoutMs > 0L) {
                        videoWatchdogScheduler.schedule({
                            timedOut.set(true)
                            workerDone.complete(null)
                            cancelAndClose()
                        }, videoExtractTimeoutMs, TimeUnit.MILLISECONDS)
                    } else null
                    val submitted = try {
                        videoExtractExecutor.submit {
                            try {
                                val res = videoExtractor.extract(src, fileName, sizeBytes, lastModifiedMs, TARGET_EDGE_PX, checkCombined)
                                workerDone.complete(if (timedOut.get()) null else res)
                            } catch (ce: CancellationException) {
                                if (timedOut.get()) workerDone.complete(null) else workerDone.completeExceptionally(ce)
                            } catch (_: Throwable) {
                                workerDone.complete(null)
                            }
                        }.also { futureRef.set(it) }
                    } catch (_: Throwable) {
                        null
                    }
                    try {
                        if (submitted == null) null else workerDone.await()
                    } catch (ce: CancellationException) {
                        cancelAndClose()
                        throw ce
                    } finally {
                        timeoutTask?.cancel(false)
                        if (timedOut.get()) timedOutFlag = true
                        cancelAndClose()
                    }
                }
            }
            if (entry == null) {
                if (timedOutFlag || !requireActiveFolderGate || isRequestStillActive(requestEpoch, mountId, folderPath)) {
                    failedVideoThumbCache[failKey] = true
                }
                return@withLanePermit null
            }

            guard()
            writeLocalCachedThumb(mountId, virtualPath, sizeBytes, lastModifiedMs, entry.encodedBytes)
            generatedCount.incrementAndGet()
            entry
        }
    }

    /**
     * Phase-2 proactive whole-folder sweep delegated to [folderScheduler] strictly after
     * `uiState` emits directory rows and the tab remains settled for `120 ms`.
     */
    suspend fun warmFolderThumbnails(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        nodes: List<ExplorerNode>,
        mode: ExplorerRemoteThumbMode,
        visibleRange: IntRange,
        smbClient: SmbStorageClient?,
        onThumbCached: (ExplorerNode) -> Unit = {},
        tabId: String? = null,
        ioAdapter: FolderThumbIoAdapter? = null,
        initialVisiblePaths: Set<String> = emptySet(),
        initialViewportGeneration: Long = 1L,
        progress: com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressSink? = null,
        hashSweepConfig: com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig =
            com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig()
    ) {
        if (mode == ExplorerRemoteThumbMode.OFF && !hashSweepConfig.enabled) return
        val adapter = ioAdapter ?: smbClient?.let { SmbClientThumbIoAdapter(it, this) } ?: return
        folderScheduler.warmFolder(
            requestEpoch = requestEpoch,
            mountId = mountId,
            folderPath = folderPath,
            nodes = nodes,
            mode = mode,
            initialVisibleRange = visibleRange,
            ioAdapter = adapter,
            onThumbCached = onThumbCached,
            tabId = tabId,
            initialVisiblePaths = initialVisiblePaths,
            initialViewportGeneration = initialViewportGeneration,
            progress = progress,
            hashSweepConfig = hashSweepConfig
        )
    }

    private fun folderKey(mountId: String, normFolder: String): String = "$mountId::$normFolder"

    companion object {
        const val PHOTO_THUMB_PERMITS = 6
        const val VIDEO_THUMB_PERMITS = 2
        const val MAX_TOTAL_THUMB_WORKERS = PHOTO_THUMB_PERMITS + VIDEO_THUMB_PERMITS
        const val HEADER_PROBE_SIZE_BYTES = 64 * 1024 // 64 KiB EXIF/RAW preview probe
        const val DEFAULT_CHUNK_SIZE_BYTES = 256 * 1024 // 256 KiB cooperative cancel chunk
        const val DEFAULT_MAX_SOURCE_BYTES = 24 * 1024 * 1024
        const val TARGET_EDGE_PX = 256
        const val DEFAULT_CREDIT_RETRY_BACKOFF_MS = 45L
        const val DEFAULT_VIDEO_EXTRACT_TIMEOUT_MS = 6_000L
        const val MAX_FAILED_VIDEO_THUMB_ENTRIES = 2_048
        private val videoWatchdogSeq = AtomicInteger(0)
        private val videoWatchdogScheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "suite1337-vthumb-wd").apply { isDaemon = true }
        }
        private val videoExtractExecutor = ThreadPoolExecutor(
            0, 12, 30L, TimeUnit.SECONDS, SynchronousQueue()
        ) { r ->
            Thread(r, "suite1337-vthumb-${videoWatchdogSeq.incrementAndGet()}").apply { isDaemon = true }
        }

        fun classifyThumbnailLane(
            fileName: String,
            extension: String? = null,
            mimeType: String? = null
        ): ThumbnailLane? {
            val lowerName = fileName.lowercase()
            if (lowerName == SmbThumbnailPackCache.PACK_FILE_NAME ||
                lowerName == "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp" ||
                lowerName == ".nomedia"
            ) {
                return null
            }
            if (lowerName.endsWith(".1337layers")) return ThumbnailLane.PHOTO
            val spec = MediaFormatRegistry.resolve(
                fileName = fileName,
                extension = extension,
                mimeType = mimeType
            )
            if (spec != null) {
                return when {
                    spec.isVideo -> ThumbnailLane.VIDEO
                    spec.isImage -> ThumbnailLane.PHOTO
                    else -> null
                }
            }
            val mime = mimeType?.lowercase().orEmpty()
            return when {
                mime.startsWith("video/") -> ThumbnailLane.VIDEO
                mime.startsWith("image/") -> ThumbnailLane.PHOTO
                else -> null
            }
        }

        fun classifyThumbnailLane(node: ExplorerNode): ThumbnailLane? {
            if (node.isDirectory) return null
            if (node.isVisualMedia) return if (node.isVideo) ThumbnailLane.VIDEO else ThumbnailLane.PHOTO
            return null
        }

        fun isThumbnailCandidate(node: ExplorerNode): Boolean = classifyThumbnailLane(node) != null

        fun isTransientSmbCreditShortage(t: Throwable): Boolean = SmbThumbnailExtractors.isTransientSmbCreditShortage(t)
        fun extractEmbeddedJpegPreview(headerBytes: ByteArray): ByteArray? = SmbThumbnailExtractors.extractEmbeddedJpegPreview(headerBytes)
        fun extractVideoThumbnailBytes(
            source: SeekableThumbSource, fileName: String, sourceSizeBytes: Long, sourceLastModifiedMs: Long, maxEdgePx: Int, checkActive: () -> Unit
        ): ThumbEntry? = SmbThumbnailExtractors.extractVideoThumbnailBytes(source, fileName, sourceSizeBytes, sourceLastModifiedMs, maxEdgePx, checkActive)
    }
}
