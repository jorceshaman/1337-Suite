package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

/** Result of a single-handle photo/RAW `64 KiB` header probe with optional bounded fallback read. */
sealed class PhotoProbeResult {
    class EncodedEntry(val entry: ThumbEntry) : PhotoProbeResult()
    class RawSourceBytes(
        val bytes: ByteArray,
        val sourceSizeBytes: Long = -1L,
        val sourceLastModifiedMs: Long = 0L,
        val isCompleteFileStream: Boolean = false
    ) : PhotoProbeResult()
}

/**
 * Pluggable folder thumbnail I/O seam used by [SmbThumbnailFolderScheduler] so production SMB2/3
 * uses [SmbClientThumbIoAdapter] while pure-JVM unit tests can inject deterministic latches.
 */
interface FolderThumbIoAdapter {
    suspend fun readPackBytes(
        folderPath: String,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit
    ): ByteArray?

    suspend fun readPhotoOrPreview(
        node: ExplorerNode,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit
    ): PhotoProbeResult?

    suspend fun <T> withVideoSeekableSource(
        node: ExplorerNode,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit,
        checkActive: () -> Unit,
        block: suspend (SeekableThumbSource) -> T
    ): T?

    suspend fun writePackAtomic(
        folderPath: String,
        packBytes: ByteArray,
        onBeforeCommitCheck: suspend () -> Unit,
        onAccessDenied: () -> Unit
    ): Boolean

    fun mirrorPackLocally(folderPath: String, pack: SmbThumbnailPackCache.ParsedPack) = Unit
}

/** Result returned when [SmbThumbnailFolderScheduler.awaitOrPromoteInFlight] joins or misses a sweep task. */
data class InFlightJoinResult(
    val found: Boolean,
    val bytes: ByteArray?
)

internal object SmbThumbnailMirroredSeedHelper {

    /**
     * Imports any legacy remote `.1337thumbs.pack` read-only into local mirrored `thumbs.1337db`,
     * seeds pre-made sidecar caches (`Thumbs.db`, `@eaDir`, `.@__thumb`, `.thumbnails`), and
     * returns the set of file names already fresh in the index (skipping remote re-decodes).
     */
    suspend fun seedAndCollectIndexedNames(
        packManager: SmbThumbnailPackManager,
        localMirroredStore: MirroredThumbDbStore?,
        mirroredSpec: MirroredThumbFolderSpec?,
        ioAdapter: FolderThumbIoAdapter,
        mountId: String,
        normFolder: String,
        canonicalFolderKey: String,
        nodes: List<ExplorerNode>,
        laneByIndex: ByteArray,
        claimedOrDoneBits: java.util.BitSet,
        mode: ExplorerRemoteThumbMode,
        timestampToleranceMs: Long,
        onThumbCached: (ExplorerNode) -> Unit
    ): Int {
        val useUniversalStore = packManager.universalThumbPackStore
        val smbClient = (ioAdapter as? SmbClientThumbIoAdapter)?.smbClient
        var indexedCount = 0

        if (localMirroredStore != null && mirroredSpec != null) {
            if (smbClient != null) {
                val localDbFile = localMirroredStore.resolveDbFile(mirroredSpec)
                if (localDbFile?.isFile != true) {
                    val legacyRemoteBytes = runCatching {
                        smbClient.readSmallShareFile(
                            ExplorerPathUtils.joinPath(normFolder, SmbThumbnailPackCache.PACK_FILE_NAME)
                        )
                    }.getOrElse { if (it is CancellationException) throw it else null }
                    if (legacyRemoteBytes != null && legacyRemoteBytes.isNotEmpty()) {
                        runCatching { localMirroredStore.importPackBytesReadOnly(mirroredSpec, legacyRemoteBytes) }
                    }
                }
                val localDbBackend = localMirroredStore.asStorageBackend(mirroredSpec)
                if (useUniversalStore != null && packManager.premadeThumbDbSeeder != null && localDbBackend != null) {
                    val seedReader = SmbFolderThumbPackCoordinator.smbSidecarReader(smbClient, normFolder)
                    val seededCount = SmbFolderThumbPackCoordinator.seedFolderIfHinted(
                        seeder = packManager.premadeThumbDbSeeder,
                        packStore = useUniversalStore,
                        mountId = mountId,
                        normFolder = normFolder,
                        nodes = nodes,
                        alreadyIndexedNames = localMirroredStore.loadExistingIndexMapSync(mirroredSpec).keys,
                        packBackend = localDbBackend,
                        sidecarReader = seedReader
                    )
                    if (seededCount > 0) {
                        val seededIdx = localMirroredStore.loadExistingIndexMapSync(mirroredSpec)
                        for (i in nodes.indices) {
                            if (laneByIndex[i] == FolderViewportTaskQueue.LANE_SKIP) continue
                            val node = nodes[i]
                            if (node.name in seededIdx) {
                                onThumbCached(node)
                                packManager.notifyThumbReady(mountId, normFolder, node.path)
                            }
                        }
                    }
                }
            }
            val mirroredIndex = localMirroredStore.loadExistingIndexMapSync(mirroredSpec)
            if (mirroredIndex.isNotEmpty()) {
                for (i in nodes.indices) {
                    if (laneByIndex[i] == FolderViewportTaskQueue.LANE_SKIP) continue
                    val node = nodes[i]
                    val rec = mirroredIndex[node.name] ?: continue
                    if (rec.sourceSizeBytes == node.sizeBytes &&
                        abs(rec.sourceModifiedMs - node.modifiedMs) <= timestampToleranceMs
                    ) {
                        claimedOrDoneBits.set(i)
                        indexedCount++
                        onThumbCached(node)
                    }
                }
            }
            return indexedCount
        }

        if (useUniversalStore != null && packManager.premadeThumbDbSeeder != null && smbClient != null) {
            val seedBackend = SmbFolderThumbPackCoordinator.smbBackendFor(smbClient, normFolder)
            val seedReader = SmbFolderThumbPackCoordinator.smbSidecarReader(smbClient, normFolder)
            val seededCount = SmbFolderThumbPackCoordinator.seedFolderIfHinted(
                seeder = packManager.premadeThumbDbSeeder,
                packStore = useUniversalStore,
                mountId = mountId,
                normFolder = normFolder,
                nodes = nodes,
                alreadyIndexedNames = emptySet(),
                packBackend = seedBackend,
                sidecarReader = seedReader
            )
            if (seededCount > 0) {
                val idx = useUniversalStore.loadIndexOnly("$mountId::$normFolder", seedBackend)?.entries
                if (!idx.isNullOrEmpty()) {
                    for (i in nodes.indices) {
                        if (laneByIndex[i] == FolderViewportTaskQueue.LANE_SKIP) continue
                        val node = nodes[i]
                        if (node.name in idx) {
                            onThumbCached(node)
                            packManager.notifyThumbReady(mountId, normFolder, node.path)
                        }
                    }
                }
            }
        }

        if (useUniversalStore != null && mode == ExplorerRemoteThumbMode.SHARED_PACK && smbClient != null) {
            val v2Index = runCatching {
                useUniversalStore.loadIndexOnly(
                    canonicalFolderKey,
                    SmbFolderThumbPackCoordinator.smbBackendFor(smbClient, normFolder)
                )
            }.getOrElse { if (it is CancellationException) throw it else null }
            val entries = v2Index?.entries
            if (!entries.isNullOrEmpty()) {
                for (i in nodes.indices) {
                    if (laneByIndex[i] == FolderViewportTaskQueue.LANE_SKIP) continue
                    val node = nodes[i]
                    val rec = entries[node.name] ?: continue
                    if (rec.sourceSizeBytes == node.sizeBytes &&
                        abs(rec.sourceModifiedMs - node.modifiedMs) <= timestampToleranceMs
                    ) {
                        claimedOrDoneBits.set(i)
                        indexedCount++
                        onThumbCached(node)
                    }
                }
            }
        }
        return indexedCount
    }

    fun smbMirroredSpec(
        localMirroredStore: MirroredThumbDbStore?,
        mountId: String,
        normFolder: String,
        serverLabelProvider: (String) -> String
    ): MirroredThumbFolderSpec? = localMirroredStore?.let {
        MirroredThumbFolderSpec(
            mountId = mountId,
            providerType = ExplorerProviderType.SMB,
            folderPath = normFolder,
            serverLabelOrHost = serverLabelProvider(mountId)
        )
    }
}
