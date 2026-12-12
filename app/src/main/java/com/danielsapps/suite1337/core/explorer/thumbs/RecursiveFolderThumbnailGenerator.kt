package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import java.util.BitSet
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** User-selected launch options from `RecursiveThumbnailsOptionsSheet`. */
data class RecursiveThumbOptions(
    /** Keep fresh `thumbs.1337db` entries and seed from pre-made caches first; `false` rebuilds everything. */
    val skipExisting: Boolean = true,
    val includeVideos: Boolean = true,
    val includeHiddenSubfolders: Boolean = false,
    val maxDepth: Int = MAX_DEPTH,
    /** When `true`, Cryptomator vault previews may be decoded strictly into RAM (`ThumbWebpMemoryCache`). */
    val allowCryptomatorRamPrewarm: Boolean = false,
    val generateHashes: Boolean = false,
    val hashScopeMode: ThumbHashScopeMode = ThumbHashScopeMode.ALL_READABLE_FILES,
    val hashFullReadThreshold: ThumbHashFullReadThreshold = ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
) {
    companion object {
        const val MAX_DEPTH = 32
    }
}

enum class RecursiveThumbStatus {
    QUEUED,
    RUNNING,

    /** Pause requested; in-flight items are still finishing and flushing. */
    PAUSING,
    PAUSED,
    PAUSED_FOR_TRANSFER,
    WAITING_FOR_NETWORK,
    COMPLETED,
    CANCELLED,
    FAILED;

    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED || this == FAILED
}

/** Live snapshot of a recursive sweep. Totals grow while the streaming BFS discovers folders. */
data class RecursiveThumbProgress(
    val status: RecursiveThumbStatus = RecursiveThumbStatus.QUEUED,
    val currentFolderPath: String = "",
    val foldersCompleted: Int = 0,
    val foldersDiscovered: Int = 0,
    val itemsProcessed: Int = 0,
    val itemsDiscovered: Int = 0,
    val thumbnailsGenerated: Int = 0,
    val seededFromPremade: Int = 0,
    val skippedExisting: Int = 0,
    val failedItems: Int = 0,
    val failedFolders: Int = 0,
    val itemsPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
    val errorDetail: String? = null
) {
    val percent: Int
        get() = if (itemsDiscovered <= 0) 0 else ((itemsProcessed.toLong() * 100L) / itemsDiscovered).toInt().coerceIn(0, 100)

    /** 1-based index of the folder currently being processed (clamped to the discovered total). */
    val currentFolderOrdinal: Int
        get() = (foldersCompleted + 1).coerceAtMost(foldersDiscovered.coerceAtLeast(1))
}

/** Pause / resume gate shared between the crawler and its owner (Tab 2 buttons, notification). */
class RecursiveThumbJobControl {
    private val paused = MutableStateFlow(false)
    val isPaused: Boolean get() = paused.value
    fun pause() { paused.value = true }
    fun resume() { paused.value = false }
    suspend fun awaitResumed() {
        if (paused.value) paused.first { !it }
    }
}

/** Connectivity seam so remote sweeps park cleanly on Wi-Fi drops (`NetworkChangeMonitor` in production). */
class RecursiveThumbNetwork(
    val isAvailable: () -> Boolean = { true },
    val awaitAvailable: suspend () -> Unit = {}
)

/** Mount-specific listing / decode seam (Local, SMB, SFTP, FTPS, WebDAV/Nextcloud, Cloud/S3). */
interface RecursiveThumbBackend {
    val mountId: String
    val providerType: ExplorerProviderType

    /** Non-null for SMB: the `serverId` checked against `SmbTransferActivity` so sweeps yield to transfers. */
    val serverId: String? get() = null

    /** Lists [path] including hidden entries and sidecars (`.nomedia`, `@eaDir`, `Thumbs.db`, ...). */
    suspend fun listDirectory(path: String): List<ExplorerNode>

    /** Cycle-guard key; local backends resolve symlinks to their canonical path. */
    fun canonicalKey(node: ExplorerNode): String = "$mountId::${ExplorerPathUtils.normalizePath(node.path)}"

    fun isTraversableDirectory(node: ExplorerNode): Boolean = node.isDirectory

    /** True for directories that must never be crawled (e.g. inside `<thumbnailsRootFolderPath>`). */
    fun isExcludedPath(node: ExplorerNode): Boolean = false

    fun specFor(folderPath: String): MirroredThumbFolderSpec

    /** Decodes a `256x256` WebP for [node], or `null` when unreadable. */
    suspend fun decodeWebp(node: ExplorerNode, lane: ThumbnailLane): ByteArray?

    fun sidecarReader(folderPath: String): PremadeSidecarReader? = null

    suspend fun importLegacyPack(spec: MirroredThumbFolderSpec, folderPath: String): Int = 0

    suspend fun computeFileHash(
        node: ExplorerNode,
        config: FolderHashSweepConfig,
        onChunkHook: suspend () -> Unit = {},
    ): TwoTierSha256Result? = null

    fun consumeFullStreamHashesForFolder(): Map<String, TwoTierSha256Result> = emptyMap()
}

fun interface RecursiveFolderSeeder {
    /** Seeds [spec]'s `thumbs.1337db` from pre-made sidecars; returns the number of seeded entries. */
    suspend fun seed(
        spec: MirroredThumbFolderSpec,
        folderPath: String,
        nodes: List<ExplorerNode>,
        hints: FolderAuxSidecarHints,
        alreadyIndexedNames: Set<String>
    ): Int
}

/** Shares `SmbThumbnailFolderScheduler.inFlightRequests` so interactive and recursive decodes never overlap. */
fun interface RecursiveSingleFlight {
    suspend fun run(mountId: String, virtualPath: String, block: suspend () -> ByteArray?): ByteArray?

    companion object {
        val Direct = RecursiveSingleFlight { _, _, block -> block() }
    }
}

/** [RecursiveFolderSeeder] backed by `PremadeThumbDbSeeder` writing strictly into local `thumbs.1337db`. */
class PremadeRecursiveFolderSeeder(
    private val store: MirroredThumbDbStore,
    private val premade: PremadeThumbDbSeeder?,
    private val packStore: UniversalFolderThumbPackStore?,
    private val mountId: String,
    private val sidecarReaderFor: (String) -> PremadeSidecarReader?
) : RecursiveFolderSeeder {
    override suspend fun seed(
        spec: MirroredThumbFolderSpec,
        folderPath: String,
        nodes: List<ExplorerNode>,
        hints: FolderAuxSidecarHints,
        alreadyIndexedNames: Set<String>
    ): Int {
        if (!hints.hasAnyThumbSource) return 0
        val dbBackend = store.asStorageBackend(spec) ?: return 0
        val reader = sidecarReaderFor(folderPath) ?: return 0
        return try {
            premade?.seedFolder(
                folderKey = spec.folderKey,
                folderNodes = nodes,
                hints = hints,
                sidecarReader = reader,
                packBackend = dbBackend,
                alreadyIndexedNames = alreadyIndexedNames,
                knownFileIdsHex = hints.smbFileIdsByLowerName.mapValues { java.lang.Long.toHexString(it.value) }
            )?.seededCount ?: 0
        } finally {
            packStore?.invalidateFolder(spec.folderKey)
        }
    }
}

/**
 * Streaming breadth-first recursive thumbnail pre-generator.
 *
 * A lister coroutine walks the selected roots breadth-first (`ArrayDeque`) and streams each listed folder
 * into a bounded channel, so decoding of the root folder starts before the rest of the tree is known. Folders
 * are processed one at a time: load the folder's `thumbs.1337db` index, delta-prune deleted entries, seed from
 * pre-made sidecars, decode the remainder across `6` photo + `2` video workers, flush EOF-appended batches
 * of [flushBatchSize] (and once at folder end), then **evict the folder's index from RAM** so sweeping
 * 50,000+ photos over hundreds of folders keeps the heap flat.
 *
 * Safety: canonical-URI cycle guard ([RecursiveThumbBackend.canonicalKey]), [RecursiveThumbOptions.maxDepth],
 * exclusion of thumbnails-root / trash / NAS sidecar directories, `.nomedia` + dot-folder hiding, cooperative
 * pause / cancel, SMB transfer yielding, network parking, and yielding to interactive viewport demand.
 */
class RecursiveFolderThumbnailGenerator(
    private val store: MirroredThumbDbStore,
    private val backend: RecursiveThumbBackend,
    private val options: RecursiveThumbOptions = RecursiveThumbOptions(),
    private val control: RecursiveThumbJobControl = RecursiveThumbJobControl(),
    private val seeder: RecursiveFolderSeeder? = null,
    private val singleFlight: RecursiveSingleFlight = RecursiveSingleFlight.Direct,
    private val hasInteractiveDemand: () -> Boolean = { false },
    private val isTransferActive: (String) -> Boolean = { SmbTransferActivity.isTransferActive(it) },
    private val network: RecursiveThumbNetwork = RecursiveThumbNetwork(),
    private val isPrivacyLocked: () -> Boolean = { false },
    private val classifyLane: (ExplorerNode) -> ThumbnailLane? = { SmbThumbnailPackManager.classifyThumbnailLane(it) },
    private val photoWorkers: Int = SmbThumbnailPackManager.PHOTO_THUMB_PERMITS,
    private val videoWorkers: Int = SmbThumbnailPackManager.VIDEO_THUMB_PERMITS,
    private val flushBatchSize: Int = FLUSH_BATCH,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onThumbsWritten: (List<ExplorerNode>) -> Unit = {},
    private val locationKeyId: String = BackgroundThumbWork.DEFAULT_LOCATION_KEY,
    private val isLocationTransferActive: (() -> Boolean)? = null
) {
    private class QueuedDir(val node: ExplorerNode, val depth: Int, val isRoot: Boolean)
    private class FolderWork(
        val folderPath: String,
        val spec: MirroredThumbFolderSpec,
        var entries: List<ExplorerNode>?,
        val laneByIndex: ByteArray,
        val eligibleCount: Int,
        val allExistingMediaNames: Set<String>,
        val hints: FolderAuxSidecarHints
    )

    private val _progress = MutableStateFlow(RecursiveThumbProgress())
    val progress: StateFlow<RecursiveThumbProgress> = _progress.asStateFlow()

    private val visitedOrder: MutableList<String> = Collections.synchronizedList(ArrayList())

    /** Folders in the exact order they were listed (breadth-first). */
    val visitedFolderPaths: List<String> get() = synchronized(visitedOrder) { visitedOrder.toList() }

    private val foldersDiscovered = AtomicInteger(0)
    private val foldersCompleted = AtomicInteger(0)
    private val itemsDiscovered = AtomicInteger(0)
    private val itemsProcessed = AtomicInteger(0)
    private val generated = AtomicInteger(0)
    private val seededCount = AtomicInteger(0)
    private val skipped = AtomicInteger(0)
    private val failedItems = AtomicInteger(0)
    private val failedFolders = AtomicInteger(0)
    private val activeItems = AtomicInteger(0)
    private val finishing = AtomicInteger(0)
    private val transferPauses = AtomicInteger(0)
    private val networkWaits = AtomicInteger(0)

    @Volatile private var startMs = 0L
    @Volatile private var currentFolder = ""
    @Volatile private var activeSpec: MirroredThumbFolderSpec? = null
    @Volatile private var lastError: String? = null

    /** When returning `true` (system stop / FGS timeout) cancellation flushes the in-RAM batch instead of dropping it. */
    @Volatile var shouldCheckpointOnCancel: () -> Boolean = { false }

    private val batchMutex = Mutex()
    private val batch = ArrayList<PackWriteItem>()
    private val batchNodes = ArrayList<ExplorerNode>()

    suspend fun run(roots: List<ExplorerNode>): RecursiveThumbProgress = withContext(Dispatchers.IO) {
        startMs = clockMs()
        publish()
        try {
            val folders = Channel<FolderWork>(FOLDER_CHANNEL_CAPACITY)
            coroutineScope {
                launch {
                    try {
                        crawl(roots, folders)
                    } finally {
                        folders.close()
                    }
                }
                for (work in folders) processFolder(work)
            }
            publish(RecursiveThumbStatus.COMPLETED)
        } catch (ce: CancellationException) {
            // Cancel: abort immediately, keep everything already flushed, drop un-flushed RAM + any .tmp.
            withContext(NonCancellable) {
                if (shouldCheckpointOnCancel()) {
                    runCatching { flushPending(force = true) }
                } else {
                    batchMutex.withLock { batch.clear(); batchNodes.clear() }
                }
                activeSpec?.let { spec ->
                    store.deleteStaleTmp(spec)
                    store.releaseFolderIndex(spec)
                }
                activeSpec = null
            }
            publish(RecursiveThumbStatus.CANCELLED)
            throw ce
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            publish(RecursiveThumbStatus.FAILED)
            throw t
        }
        _progress.value
    }

    // ---------------------------------------------------------------------------------------------
    // Streaming BFS lister
    // ---------------------------------------------------------------------------------------------

    private suspend fun crawl(roots: List<ExplorerNode>, out: Channel<FolderWork>) {
        val queue = ArrayDeque<QueuedDir>()
        val visitedCanonicalUris = HashSet<String>()
        roots.forEach { root ->
            if (!isExcludedDirName(root.name) && !backend.isExcludedPath(root) && visitedCanonicalUris.add(backend.canonicalKey(root))) {
                queue.addLast(QueuedDir(root, 0, true))
            }
        }
        while (queue.isNotEmpty()) {
            gate(waitForInteractive = false)
            val includeHidden = options.includeHiddenSubfolders && !isPrivacyLocked()
            val dir = queue.removeFirst()
            var listAttempt = 0
            var listing: List<ExplorerNode>? = null
            while (true) {
                try {
                    listing = backend.listDirectory(dir.node.path)
                    break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (listAttempt++ == 0 && !network.isAvailable()) {
                        parkForNetwork()
                        continue
                    }
                    failedFolders.incrementAndGet()
                    lastError = t.message
                    break
                }
            }
            if (listing == null) continue
            val hasNomedia = listing.any { !it.isDirectory && it.name.equals(".nomedia", ignoreCase = true) }
            if (!dir.isRoot && hasNomedia && !includeHidden) continue

            val observedHints = ExplorerSidecarFilter.collectHintsBuilder().also { b -> listing.forEach { b.observe(it.name) } }.build()
            val recordedHints = FolderAuxSidecarHintsRegistry.get(backend.mountId, dir.node.path)
            val hints = if (recordedHints != null) {
                FolderAuxSidecarHints(
                    hasWindowsThumbsDb = observedHints.hasWindowsThumbsDb || recordedHints.hasWindowsThumbsDb,
                    hasWindowsEhThumbsDb = observedHints.hasWindowsEhThumbsDb || recordedHints.hasWindowsEhThumbsDb,
                    hasWindowsEhThumbsVistaDb = observedHints.hasWindowsEhThumbsVistaDb || recordedHints.hasWindowsEhThumbsVistaDb,
                    hasSynologyEaDir = observedHints.hasSynologyEaDir || recordedHints.hasSynologyEaDir,
                    hasQnapThumbDir = observedHints.hasQnapThumbDir || recordedHints.hasQnapThumbDir,
                    hasThumbnailsDir = observedHints.hasThumbnailsDir || recordedHints.hasThumbnailsDir,
                    hasThumbsDir = observedHints.hasThumbsDir || recordedHints.hasThumbsDir,
                    exactSidecarNames = recordedHints.exactSidecarNames + observedHints.exactSidecarNames,
                    smbFileIdsByLowerName = recordedHints.smbFileIdsByLowerName
                )
            } else observedHints
            FolderAuxSidecarHintsRegistry.record(backend.mountId, dir.node.path, hints)

            for (child in listing) {
                if (child.name == "." || child.name == "..") continue
                if (!backend.isTraversableDirectory(child)) continue
                if (isExcludedDirName(child.name) || backend.isExcludedPath(child)) continue
                if (!includeHidden && (child.isHidden || child.name.startsWith("."))) continue
                if (dir.depth + 1 > options.maxDepth) continue
                if (!visitedCanonicalUris.add(backend.canonicalKey(child))) continue
                queue.addLast(QueuedDir(child, dir.depth + 1, false))
            }

            val laneByIndex = ByteArray(listing.size)
            val allExistingMediaNames = HashSet<String>()
            var eligibleCount = 0
            for (i in listing.indices) {
                val n = listing[i]
                if (n.isDirectory) continue
                val lane = classifyLane(n) ?: continue
                allExistingMediaNames += ThumbCanonicalKeys.entryName(n.name)
                if (!includeHidden && (n.isHidden || n.name.startsWith("."))) continue
                if (!options.includeVideos && lane == ThumbnailLane.VIDEO) continue
                laneByIndex[i] = if (lane == ThumbnailLane.VIDEO) LANE_VIDEO else LANE_PHOTO
                eligibleCount++
            }
            foldersDiscovered.incrementAndGet()
            itemsDiscovered.addAndGet(eligibleCount)
            visitedOrder += dir.node.path
            publish()
            out.send(
                FolderWork(
                    folderPath = dir.node.path,
                    spec = backend.specFor(dir.node.path),
                    entries = listing,
                    laneByIndex = laneByIndex,
                    eligibleCount = eligibleCount,
                    allExistingMediaNames = allExistingMediaNames,
                    hints = hints
                )
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Per-folder processing
    // ---------------------------------------------------------------------------------------------

    private suspend fun processFolder(w: FolderWork) {
        val spec = w.spec
        val entries = w.entries ?: return
        activeSpec = spec
        currentFolder = w.folderPath
        publish()
        try {
            if (!spec.isCryptomator) {
                store.reconcileFolderListing(
                    spec = spec,
                    liveEntries = entries,
                    showHiddenFiles = options.includeHiddenSubfolders && !isPrivacyLocked(),
                    isFilteredOrPartial = false,
                    listingSucceeded = true
                )
            }
            val allowHashOnlyFolder = options.generateHashes &&
                options.hashScopeMode == ThumbHashScopeMode.ALL_READABLE_FILES &&
                !spec.isCryptomator
            if (w.eligibleCount == 0 && !allowHashOnlyFolder) return
            if (spec.isCryptomator && !options.allowCryptomatorRamPrewarm) {
                itemsProcessed.addAndGet(w.eligibleCount)
                skipped.addAndGet(w.eligibleCount)
                return
            }
            if (w.eligibleCount > 0) {
                gate(waitForInteractive = false)
                runCatching { backend.importLegacyPack(spec, w.folderPath) }
                    .onFailure { if (it is CancellationException) throw it }

                var index = store.loadExistingIndexMapSync(spec)

                // BitSet tracks pending indices (~5.6 KB for 45,000 files) without per-file task queues.
                val pendingBits = BitSet(entries.size)
                var pendingCount = 0
                for (i in entries.indices) {
                    if (w.laneByIndex[i] == LANE_SKIP) continue
                    val node = entries[i]
                    if (!options.skipExisting || !isFresh(index, node)) {
                        pendingBits.set(i)
                        pendingCount++
                    }
                }

                if (options.skipExisting && pendingCount > 0 && w.hints.hasAnyThumbSource && seeder != null) {
                    val alreadyIndexed = HashSet<String>()
                    for (i in entries.indices) {
                        if (w.laneByIndex[i] != LANE_SKIP && !pendingBits.get(i)) alreadyIndexed += entries[i].name
                    }
                    val seeded = runCatching { seeder?.seed(spec, w.folderPath, entries, w.hints, alreadyIndexed) ?: 0 }
                        .getOrElse { if (it is CancellationException) throw it else 0 }
                    if (seeded > 0) {
                        seededCount.addAndGet(seeded)
                        index = store.loadExistingIndexMapSync(spec)
                        val seededNodes = ArrayList<ExplorerNode>()
                        var bit = pendingBits.nextSetBit(0)
                        while (bit >= 0) {
                            val node = entries[bit]
                            if (isFresh(index, node)) {
                                pendingBits.clear(bit)
                                pendingCount--
                                seededNodes += node
                            }
                            bit = pendingBits.nextSetBit(bit + 1)
                        }
                        if (seededNodes.isNotEmpty()) onThumbsWritten(seededNodes)
                    }
                }
                val alreadyDone = w.eligibleCount - pendingCount
                if (alreadyDone > 0) {
                    skipped.addAndGet(alreadyDone)
                    itemsProcessed.addAndGet(alreadyDone)
                    publish()
                }
                if (pendingCount > 0) runWorkers(spec, entries, w.laneByIndex, pendingBits)
                flushPending(force = true)
            }
            if (options.generateHashes && !spec.isCryptomator) {
                val hashConfig = FolderHashSweepConfig(
                    enabled = true,
                    scopeMode = options.hashScopeMode,
                    fullReadThreshold = options.hashFullReadThreshold,
                    isLocal = backend.providerType.isLocal,
                    isTier1LanRemote = ExplorerHashSweepHelper.isTier1LanProvider(
                        backend.providerType, spec.serverLabelOrHost
                    ),
                )
                ExplorerHashSweepHelper.sweepFolderHashes(
                    store = store,
                    spec = spec,
                    nodes = entries,
                    config = hashConfig,
                    preComputedByName = backend.consumeFullStreamHashesForFolder(),
                    computeHash = { node, hook -> backend.computeFileHash(node, hashConfig, hook) },
                    onChunkHook = { gate(waitForInteractive = true) },
                )
            }
        } finally {
            w.entries = null
            foldersCompleted.incrementAndGet()
            store.releaseFolderIndex(spec)
            store.hashListStore.releaseFolderCache(spec)
            publish()
        }
    }

    private suspend fun runWorkers(
        spec: MirroredThumbFolderSpec,
        entries: List<ExplorerNode>,
        laneByIndex: ByteArray,
        pendingBits: BitSet
    ) {
        val cursorLock = Any()
        var photoCursor = 0
        var videoCursor = 0
        var hasPhoto = false
        var hasVideo = false
        var bit = pendingBits.nextSetBit(0)
        while (bit >= 0) {
            if (laneByIndex[bit] == LANE_VIDEO) hasVideo = true else if (laneByIndex[bit] == LANE_PHOTO) hasPhoto = true
            if (hasPhoto && hasVideo) break
            bit = pendingBits.nextSetBit(bit + 1)
        }

        fun pollNextIndex(code: Byte): Int {
            synchronized(cursorLock) {
                var cur = if (code == LANE_VIDEO) videoCursor else photoCursor
                val size = entries.size
                while (cur < size) {
                    val next = pendingBits.nextSetBit(cur)
                    if (next < 0 || next >= size) { cur = size; break }
                    cur = next + 1
                    if (laneByIndex[next] == code) {
                        pendingBits.clear(next)
                        if (code == LANE_VIDEO) videoCursor = cur else photoCursor = cur
                        return next
                    }
                }
                if (code == LANE_VIDEO) videoCursor = cur else photoCursor = cur
                return -1
            }
        }

        coroutineScope {
            if (hasPhoto) repeat(photoWorkers.coerceAtLeast(1)) { launch { worker(spec, entries, LANE_PHOTO, ::pollNextIndex) } }
            if (hasVideo) repeat(videoWorkers.coerceAtLeast(1)) { launch { worker(spec, entries, LANE_VIDEO, ::pollNextIndex) } }
        }
    }

    private suspend fun worker(
        spec: MirroredThumbFolderSpec,
        entries: List<ExplorerNode>,
        code: Byte,
        pollNextIndex: (Byte) -> Int
    ) {
        val lane = if (code == LANE_VIDEO) ThumbnailLane.VIDEO else ThumbnailLane.PHOTO
        while (true) {
            gate(waitForInteractive = true)
            activeItems.incrementAndGet()
            val idx = pollNextIndex(code)
            if (idx < 0) {
                releaseActive()
                return
            }
            try {
                processItem(spec, entries[idx], lane)
            } finally {
                releaseActive()
            }
        }
    }

    private suspend fun releaseActive() {
        finishing.incrementAndGet()
        try {
            if (activeItems.decrementAndGet() == 0 && control.isPaused) flushPending(force = true)
        } finally {
            finishing.decrementAndGet()
            publish()
        }
    }

    private suspend fun processItem(spec: MirroredThumbFolderSpec, node: ExplorerNode, lane: ThumbnailLane) {
        try {
            val bytes = decodeWithNetworkRetry(node, lane)
            if (bytes == null) {
                failedItems.incrementAndGet()
            } else if (options.skipExisting && store.hasFreshLocalEntrySync(spec, node.name, node.sizeBytes, node.modifiedMs)) {
                skipped.incrementAndGet()
            } else {
                val dims = FolderThumbPackCodec.parseImageDimensions(bytes) ?: (EDGE_PX to EDGE_PX)
                batchMutex.withLock {
                    batch += PackWriteItem(
                        fileName = ThumbCanonicalKeys.entryName(node.name),
                        sourceSizeBytes = node.sizeBytes,
                        sourceModifiedMs = node.modifiedMs,
                        width = dims.first,
                        height = dims.second,
                        format = ThumbPackFormatCode.WEBP,
                        encodedBytes = bytes
                    )
                    batchNodes += node
                }
                generated.incrementAndGet()
                flushPending(force = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            failedItems.incrementAndGet()
            lastError = t.message
        }
        itemsProcessed.incrementAndGet()
        publish()
    }

    private suspend fun decodeWithNetworkRetry(node: ExplorerNode, lane: ThumbnailLane): ByteArray? {
        var attempt = 0
        while (true) {
            try {
                return withContext(BackgroundThumbWork(locationKeyId)) {
                    singleFlight.run(backend.mountId, node.path) { backend.decodeWebp(node, lane) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (attempt++ == 0 && !network.isAvailable()) {
                    parkForNetwork()
                    continue
                }
                throw t
            }
        }
    }

    private suspend fun flushPending(force: Boolean) {
        val spec = activeSpec ?: return
        val (items, nodes) = batchMutex.withLock {
            if (batch.isEmpty() || (!force && batch.size < flushBatchSize)) return
            val i = batch.toList()
            val n = batchNodes.toList()
            batch.clear()
            batchNodes.clear()
            i to n
        }
        store.upsertEntries(spec, items)
        onThumbsWritten(nodes)
    }

    // ---------------------------------------------------------------------------------------------
    // Gates: pause, SMB transfer yielding, network parking, interactive priority
    // ---------------------------------------------------------------------------------------------

    private suspend fun gate(waitForInteractive: Boolean) {
        while (true) {
            currentCoroutineContext().ensureActive()
            if (control.isPaused) {
                if (activeItems.get() == 0) flushPending(force = true)
                publish()
                control.awaitResumed()
                publish()
                continue
            }
            val transferBusy = isLocationTransferActive?.invoke() ?: (backend.serverId?.let(isTransferActive) == true)
            if (transferBusy) {
                transferPauses.incrementAndGet()
                publish()
                try {
                    while ((isLocationTransferActive?.invoke() ?: (backend.serverId?.let(isTransferActive) == true)) && !control.isPaused) {
                        currentCoroutineContext().ensureActive()
                        delay(SmbTransferActivity.POLL_MS)
                    }
                } finally {
                    transferPauses.decrementAndGet()
                    publish()
                }
                continue
            }
            if (!network.isAvailable()) {
                parkForNetwork()
                continue
            }
            if (waitForInteractive && hasInteractiveDemand()) {
                delay(BackgroundThumbWork.YIELD_POLL_MS)
                continue
            }
            return
        }
    }

    private suspend fun parkForNetwork() {
        networkWaits.incrementAndGet()
        publish()
        try {
            network.awaitAvailable()
        } finally {
            networkWaits.decrementAndGet()
            publish()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------

    private fun isFresh(index: Map<String, PackV2IndexEntry>, node: ExplorerNode): Boolean {
        val rec = index[ThumbCanonicalKeys.entryName(node.name)] ?: return false
        if (node.sizeBytes >= 0L && rec.sourceSizeBytes >= 0L && rec.sourceSizeBytes != node.sizeBytes) return false
        if (node.lastModifiedMs > 0L && rec.sourceModifiedMs > 0L &&
            abs(rec.sourceModifiedMs - node.lastModifiedMs) > TIMESTAMP_TOLERANCE_MS
        ) return false
        return true
    }

    private fun derivedStatus(): RecursiveThumbStatus = when {
        control.isPaused -> if (activeItems.get() == 0 && finishing.get() == 0) RecursiveThumbStatus.PAUSED else RecursiveThumbStatus.PAUSING
        networkWaits.get() > 0 -> RecursiveThumbStatus.WAITING_FOR_NETWORK
        transferPauses.get() > 0 -> RecursiveThumbStatus.PAUSED_FOR_TRANSFER
        else -> RecursiveThumbStatus.RUNNING
    }

    private fun publish(terminal: RecursiveThumbStatus? = null) {
        val elapsedMs = (clockMs() - startMs).coerceAtLeast(1L)
        val processed = itemsProcessed.get()
        val rate = processed * 1000.0 / elapsedMs
        val remaining = (itemsDiscovered.get() - processed).coerceAtLeast(0)
        val eta = if (rate > 0.01 && remaining > 0) (remaining / rate).toLong() else null
        _progress.value = RecursiveThumbProgress(
            status = terminal ?: derivedStatus(),
            currentFolderPath = currentFolder,
            foldersCompleted = foldersCompleted.get(),
            foldersDiscovered = foldersDiscovered.get(),
            itemsProcessed = processed,
            itemsDiscovered = itemsDiscovered.get(),
            thumbnailsGenerated = generated.get(),
            seededFromPremade = seededCount.get(),
            skippedExisting = skipped.get(),
            failedItems = failedItems.get(),
            failedFolders = failedFolders.get(),
            itemsPerSecond = rate,
            etaSeconds = eta,
            errorDetail = lastError.takeIf { terminal == RecursiveThumbStatus.FAILED }
        )
    }

    companion object {
        const val FLUSH_BATCH = 50
        private const val LANE_SKIP: Byte = 0
        private const val LANE_PHOTO: Byte = 1
        private const val LANE_VIDEO: Byte = 2
        private const val EDGE_PX = 256
        private const val FOLDER_CHANNEL_CAPACITY = 2
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L

        /** Directory names never traversed (matched case-insensitively). */
        val EXCLUDED_DIR_NAMES: Set<String> = setOf(
            ".1337trash", "\$recycle.bin", "system volume information",
            "@eadir", ".@__thumb", ".thumbnails", ".thumbs", "lost+found"
        )

        fun isExcludedDirName(name: String): Boolean = name.lowercase(Locale.ROOT) in EXCLUDED_DIR_NAMES
    }
}
