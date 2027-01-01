package com.danielsapps.suite1337.core.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaExtractor
import androidx.annotation.StringRes
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaMagicSniffer
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class MediaHealthScanConfig(
    val scanExactDuplicates: Boolean = true,
    val scanSimilarPhotos: Boolean = true,
    val scanCorruptFiles: Boolean = true,
    val deepCorruptVideoDecode: Boolean = false,
    val similarHammingThreshold: Int = 5
)

data class DuplicateGroup(
    val groupId: String,
    val isExact: Boolean,
    val items: List<GalleryMediaItem>,
    val reasonText: UiText
)

enum class CorruptionSeverity(@param:StringRes @get:StringRes val labelRes: Int) {
    UNRECOVERABLE_ZERO_BYTE(R.string.health_severity_zero_byte),
    MISMATCHED_EXTENSION(R.string.health_severity_wrong_ext),
    TRUNCATED_OR_CORRUPT_HEADER(R.string.health_severity_corrupt_header),
    DAMAGED_STREAM(R.string.health_severity_damaged_stream)
}

data class CorruptedMediaFinding(
    val item: GalleryMediaItem,
    val severity: CorruptionSeverity,
    val detailText: UiText,
    val canAttemptRepair: Boolean
)

data class MediaHealthScanProgress(
    val stageText: UiText,
    val processed: Int,
    val total: Int
) {
    val fraction: Float
        get() = if (total <= 0) 0f else (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

data class MediaHealthScanResult(
    val exactDuplicateGroups: List<DuplicateGroup>,
    val similarPhotoGroups: List<DuplicateGroup>,
    val corruptedFiles: List<CorruptedMediaFinding>,
    val scannedItemCount: Int
)

/**
 * Pure, JVM-testable selection engine for [DuplicateSelectionStrategy] + Protected Folders.
 */
object DuplicateSelectionEngine {

    private val COPY_NAME_PATTERNS = listOf(
        Regex("\\(\\d+\\)$"),
        Regex("(?i)[_\\- ]copy\\d*$"),
        Regex("(?i)[_\\- ]edited\\d*$"),
        Regex("(?i)^IMG[-_]\\d{8}[-_]WA\\d+"),
        Regex("(?i)^VID[-_]\\d{8}[-_]WA\\d+"),
        Regex("(?i)^received_\\d+")
    )

    private val LOSSLESS_OR_RAW_EXTENSIONS = setOf(
        "dng", "raw", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "srw", "pef",
        "tif", "tiff", "png", "bmp", "psd", "qoi", "flac", "wav"
    )

    /**
     * Given duplicate/similar groups, a [strategy], and optional [protectedBucketIds],
     * returns the set of `GalleryMediaItem.id`s that should be **selected for deletion**.
     *
     * Rules:
     * - Items inside [protectedBucketIds] are **never** selected for deletion.
     * - At least one item per group is always kept (never selects all items in a group).
     */
    fun selectIdsToDelete(
        groups: List<DuplicateGroup>,
        strategy: DuplicateSelectionStrategy,
        protectedBucketIds: Set<String> = emptySet()
    ): Set<String> {
        if (strategy == DuplicateSelectionStrategy.MANUAL_NONE) return emptySet()

        val selected = mutableSetOf<String>()
        for (group in groups) {
            if (group.items.size < 2) continue

            val protectedItems = group.items.filter { it.bucketId in protectedBucketIds }
            val candidateItems = group.items.filter { it.bucketId !in protectedBucketIds }
            if (candidateItems.isEmpty()) continue

            // If at least one item is in a Protected Folder, we keep all protected items and can
            // delete all non-protected duplicates; otherwise we pick exactly one keeper from the group.
            if (protectedItems.isNotEmpty()) {
                candidateItems.forEach { selected.add(it.id) }
            } else {
                val keeper = pickKeeper(group.items, strategy)
                group.items.forEach { item ->
                    if (item.id != keeper.id) {
                        selected.add(item.id)
                    }
                }
            }
        }
        return selected
    }

    fun pickKeeper(
        items: List<GalleryMediaItem>,
        strategy: DuplicateSelectionStrategy
    ): GalleryMediaItem {
        require(items.isNotEmpty())
        val comparator: Comparator<GalleryMediaItem> = when (strategy) {
            DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY ->
                compareByDescending<GalleryMediaItem> { it.width.toLong() * it.height.toLong() }
                    .thenByDescending { it.sizeBytes }
                    .thenBy { effectiveTimestampMs(it) }

            DuplicateSelectionStrategy.KEEP_LOWEST_RESOLUTION ->
                compareBy<GalleryMediaItem> {
                    val px = it.width.toLong() * it.height.toLong()
                    if (px > 0L) px else Long.MAX_VALUE
                }.thenBy { it.sizeBytes }

            DuplicateSelectionStrategy.KEEP_OLDEST ->
                compareBy<GalleryMediaItem> { effectiveTimestampMs(it) }
                    .thenByDescending { it.sizeBytes }

            DuplicateSelectionStrategy.KEEP_NEWEST ->
                compareByDescending<GalleryMediaItem> { effectiveTimestampMs(it) }
                    .thenByDescending { it.sizeBytes }

            DuplicateSelectionStrategy.KEEP_LARGEST_FILE ->
                compareByDescending<GalleryMediaItem> { it.sizeBytes }
                    .thenByDescending { it.width.toLong() * it.height.toLong() }

            DuplicateSelectionStrategy.KEEP_CLEAN_FILENAME ->
                compareBy<GalleryMediaItem> { filenameCopyPenalty(it.displayName) }
                    .thenBy { it.displayName.length }
                    .thenBy { effectiveTimestampMs(it) }

            DuplicateSelectionStrategy.KEEP_RAW_LOSSLESS_MASTER ->
                compareByDescending<GalleryMediaItem> { isLosslessOrRaw(it) }
                    .thenByDescending { it.width.toLong() * it.height.toLong() }
                    .thenByDescending { it.sizeBytes }

            DuplicateSelectionStrategy.MANUAL_NONE ->
                compareBy { it.id }
        }
        return items.sortedWith(comparator).first()
    }

    fun effectiveTimestampMs(item: GalleryMediaItem): Long {
        return when {
            item.dateTakenMs > 0L -> item.dateTakenMs
            item.dateModifiedSec > 0L -> item.dateModifiedSec * 1000L
            else -> Long.MAX_VALUE
        }
    }

    fun filenameCopyPenalty(displayName: String): Int {
        val base = displayName.substringBeforeLast('.')
        var penalty = 0
        for (pattern in COPY_NAME_PATTERNS) {
            if (pattern.containsMatchIn(base)) penalty += 10
        }
        if (base.contains("copy", ignoreCase = true)) penalty += 5
        if (base.contains("whatsapp", ignoreCase = true)) penalty += 3
        return penalty
    }

    fun isLosslessOrRaw(item: GalleryMediaItem): Boolean {
        val ext = item.extension.lowercase(Locale.US)
        return ext in LOSSLESS_OR_RAW_EXTENSIONS || item.isRawOrExotic && ext != "heic" && ext != "heif" && ext != "avif"
    }

    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}

/**
 * Unified offline Duplicate, Similar-Photo, and Corrupted-Media Scanner.
 * Every scan category can be independently toggled ON or OFF via [MediaHealthScanConfig].
 */
class MediaHealthScanner(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val mirroredHashListStoreProvider: () -> com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore? = { null },
    private val mountRegistryProvider: () -> com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = { null },
    private val remoteCoordinatorProvider: () -> com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator? = { null },
    private val settingsProvider: () -> com.danielsapps.suite1337.core.settings.AppSettings = {
        com.danielsapps.suite1337.core.settings.AppSettings()
    },
    private val mediaClipEmbeddingDaoProvider: () -> com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao? = { null },
) {

    suspend fun scan(
        items: List<GalleryMediaItem>,
        config: MediaHealthScanConfig,
        onProgress: (MediaHealthScanProgress) -> Unit = {}
    ): MediaHealthScanResult = withContext(Dispatchers.IO) {
        val exactGroups = if (config.scanExactDuplicates) {
            findExactDuplicates(items, onProgress)
        } else emptyList()

        val exactItemIds = exactGroups.flatMap { g -> g.items.map { it.id } }.toSet()

        val similarGroups = if (config.scanSimilarPhotos) {
            findSimilarPhotos(
                items = items.filter { it.isImage && it.id !in exactItemIds },
                maxHamming = config.similarHammingThreshold,
                onProgress = onProgress
            )
        } else emptyList()

        val corruptFiles = if (config.scanCorruptFiles) {
            findCorruptFiles(
                items = items,
                deepVideoDecode = config.deepCorruptVideoDecode,
                onProgress = onProgress
            )
        } else emptyList()

        MediaHealthScanResult(
            exactDuplicateGroups = exactGroups,
            similarPhotoGroups = similarGroups,
            corruptedFiles = corruptFiles,
            scannedItemCount = items.size
        )
    }

    private suspend fun findExactDuplicates(
        items: List<GalleryMediaItem>,
        onProgress: (MediaHealthScanProgress) -> Unit
    ): List<DuplicateGroup> {
        val settings = settingsProvider()
        val hashStore = mirroredHashListStoreProvider()
        val access = object : TwoTierDuplicateAccess<GalleryMediaItem> {
            override fun sizeBytes(item: GalleryMediaItem): Long = item.sizeBytes
            override fun modifiedMs(item: GalleryMediaItem): Long = item.dateModifiedSec * 1_000L
            override fun fileName(item: GalleryMediaItem): String = item.displayName
            override fun folderSpec(item: GalleryMediaItem) = resolveSpecForMediaItem(item)
            override fun isLocal(item: GalleryMediaItem): Boolean = !item.isLanItem
            override fun isTier1LanRemote(item: GalleryMediaItem): Boolean {
                if (!item.isLanItem) return false
                val req = item.explorerThumbRequest ?: return false
                val host = req.serverLabelOrHost.ifBlank {
                    remoteCoordinatorProvider()?.serverLabelForMountId(req.node.mountId).orEmpty()
                }
                return com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                    .isTier1LanProvider(req.node.providerType, host)
            }

            override suspend fun computeForThreshold(
                item: GalleryMediaItem,
                threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold,
            ): com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? =
                computeMediaItemTwoTierHash(item, threshold, forceFull = false)

            override suspend fun computeFull(
                item: GalleryMediaItem,
            ): com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? =
                computeMediaItemTwoTierHash(
                    item,
                    com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.ALWAYS_FULL_SHA256,
                    forceFull = true,
                )
        }
        val clusters = TwoTierDuplicateFinderEngine.findExactDuplicateClusters(
            items = items,
            access = access,
            hashStore = hashStore,
            threshold = settings.thumbHashFullReadThreshold,
            persistHashes = settings.generateHashesWithThumbnails,
            onStage1Progress = { done, total ->
                onProgress(MediaHealthScanProgress(UiText.StringResource(R.string.health_stage_hashing_quick), done, total))
            },
            onStage2Progress = { done, total ->
                onProgress(MediaHealthScanProgress(UiText.StringResource(R.string.health_stage_verifying_sha256), done, total))
            },
        )
        return clusters.mapIndexed { idx, cluster ->
            DuplicateGroup(
                groupId = "exact_${idx}_${cluster.fullSha256.take(8)}",
                isExact = true,
                items = cluster.items,
                reasonText = UiText.PluralResource(R.plurals.health_exact_copies, cluster.items.size),
            )
        }
    }

    private fun resolveSpecForMediaItem(
        item: GalleryMediaItem,
    ): com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec? {
        item.explorerThumbRequest?.let { req ->
            val parent = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
                .parentPath(req.node.path, "/") ?: "/"
            val serverLabel = req.serverLabelOrHost.ifBlank {
                if (!req.node.providerType.isLocal) {
                    remoteCoordinatorProvider()?.serverLabelForMountId(req.node.mountId).orEmpty()
                } else ""
            }
            return com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                mountId = req.node.mountId,
                providerType = req.node.providerType,
                folderPath = parent,
                serverLabelOrHost = serverLabel,
            )
        }
        if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
            return com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper
                .specForLocalPath(item.uri.path!!)
        }
        if (item.relativePath.isNotBlank()) {
            val cleanRel = item.relativePath.trim('/')
            val dir = File(
                com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore.PRIMARY_INTERNAL_ROOT,
                cleanRel,
            )
            return com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                mountId = com.danielsapps.suite1337.core.explorer.fs.MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                providerType = com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.LOCAL_DIRECT,
                folderPath = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.normalizePath(dir.absolutePath),
            )
        }
        return null
    }

    private suspend fun computeMediaItemTwoTierHash(
        item: GalleryMediaItem,
        threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold,
        forceFull: Boolean,
    ): com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? {
        val req = item.explorerThumbRequest
        if (req != null) {
            val coord = remoteCoordinatorProvider()
            val smbClient = if (req.node.providerType == com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.SMB) {
                coord?.smbClientForMountId(req.node.mountId)
            } else null
            val serverLabel = req.serverLabelOrHost.ifBlank {
                coord?.serverLabelForMountId(req.node.mountId).orEmpty()
            }
            val cfg = com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig(
                enabled = true,
                fullReadThreshold = threshold,
                isLocal = req.node.providerType.isLocal,
                isTier1LanRemote = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                    .isTier1LanProvider(req.node.providerType, serverLabel),
            )
            val sizedNode = req.node.copy(
                sizeBytes = item.sizeBytes,
                lastModifiedMs = item.dateModifiedSec * 1_000L,
            )
            if (smbClient != null) {
                return com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                    .computeSmbFileHash(smbClient, sizedNode, cfg)
            }
            val fs = mountRegistryProvider()?.getFileSystem(req.node.mountId)
                ?: coord?.fileSystemForMountId(req.node.mountId)
            if (fs != null) {
                return com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
                    .computeExplorerFsFileHash(fs, sizedNode, cfg)
            }
        }
        val directFile = if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
            File(item.uri.path!!)
        } else null
        if (directFile != null && directFile.isFile) {
            return if (forceFull) {
                com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher.hashFileSync(directFile)
            } else {
                com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper.computeLocalFileHash(
                    directFile,
                    item.sizeBytes,
                    com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig(
                        enabled = true,
                        fullReadThreshold = threshold,
                        isLocal = true,
                    ),
                )
            }
        }
        val cutoff = threshold.maxFullReadBytes(isLocal = true, isTier1LanRemote = false)
        return if (forceFull || item.sizeBytes <= cutoff) {
            com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher.computeFullFromStream(
                sizeBytes = item.sizeBytes,
                openStream = {
                    storage.openInputStream(item.uri)
                        ?: throw java.io.IOException("Unable to open ${item.displayName}")
                },
            )
        } else {
            storage.openReadPfd(item.uri)?.use { pfd ->
                com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
                    .hashPfdSampleOnlySync(pfd, item.sizeBytes)
            }
        }
    }

    private suspend fun findSimilarPhotos(
        items: List<GalleryMediaItem>,
        maxHamming: Int,
        onProgress: (MediaHealthScanProgress) -> Unit
    ): List<DuplicateGroup> {
        if (items.size < 2) return emptyList()

        val hashed = mutableListOf<Pair<GalleryMediaItem, Long>>()
        items.forEachIndexed { idx, item ->
            coroutineContext.ensureActive()
            if (idx % 5 == 0 || idx == items.lastIndex) {
                onProgress(MediaHealthScanProgress(UiText.StringResource(R.string.health_stage_fingerprinting_photos), idx + 1, items.size))
            }
            val hash = runCatching { computeDHash64(item) }.getOrNull()
            if (hash != null) {
                hashed.add(item to hash)
            }
        }

        // Union-Find clustering for Hamming distance <= maxHamming
        val n = hashed.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        for (i in 0 until n) {
            coroutineContext.ensureActive()
            val h1 = hashed[i].second
            for (j in i + 1 until n) {
                if (DuplicateSelectionEngine.hammingDistance(h1, hashed[j].second) <= maxHamming) {
                    union(i, j)
                }
            }
        }

        // Also union perceptual near-duplicates discovered via stored CLIP vision embeddings.
        val clipDao = mediaClipEmbeddingDaoProvider()
        if (clipDao != null) {
            val uriToIdx = HashMap<String, Int>(n)
            hashed.forEachIndexed { idx, (item, _) -> uriToIdx[item.uri.toString()] = idx }
            val embeddings = runCatching { clipDao.getByUrisChunked(uriToIdx.keys) }.getOrDefault(emptyList())
            val pairs = embeddings.mapNotNull { e ->
                if (e.embeddingDim == com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath.CLIP_EMBEDDING_DIM) {
                    e.uri to e.embeddingFp16
                } else null
            }
            val clipClusters = com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath.clusterNearDuplicates(
                candidates = pairs,
                dim = com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath.CLIP_EMBEDDING_DIM,
                minCosineThreshold = 0.93f
            )
            for (cluster in clipClusters) {
                val anchorIdx = uriToIdx[cluster.first()] ?: continue
                for (u in cluster.drop(1)) {
                    val otherIdx = uriToIdx[u] ?: continue
                    union(anchorIdx, otherIdx)
                }
            }
        }

        val clusters = mutableMapOf<Int, MutableList<GalleryMediaItem>>()
        for (i in 0 until n) {
            clusters.getOrPut(find(i)) { mutableListOf() }.add(hashed[i].first)
        }

        return clusters.values
            .filter { it.size >= 2 }
            .mapIndexed { idx, groupItems ->
                DuplicateGroup(
                    groupId = "similar_$idx",
                    isExact = false,
                    items = groupItems,
                    reasonText = UiText.PluralResource(R.plurals.health_similar_photos, groupItems.size)
                )
            }
            .sortedByDescending { g -> g.items.sumOf { it.sizeBytes } }
    }

    private suspend fun findCorruptFiles(
        items: List<GalleryMediaItem>,
        deepVideoDecode: Boolean,
        onProgress: (MediaHealthScanProgress) -> Unit
    ): List<CorruptedMediaFinding> {
        val findings = mutableListOf<CorruptedMediaFinding>()

        items.forEachIndexed { idx, item ->
            coroutineContext.ensureActive()
            onProgress(MediaHealthScanProgress(UiText.StringResource(R.string.health_stage_checking_integrity), idx + 1, items.size))

            if (item.sizeBytes <= 0L) {
                findings += CorruptedMediaFinding(
                    item = item,
                    severity = CorruptionSeverity.UNRECOVERABLE_ZERO_BYTE,
                    detailText = UiText.StringResource(R.string.health_detail_zero_byte),
                    canAttemptRepair = false
                )
                return@forEachIndexed
            }

            // Magic-byte sniff
            val headerBytes = runCatching {
                storage.openInputStream(item.uri)?.use { stream ->
                    val buf = ByteArray(64)
                    val read = stream.read(buf)
                    if (read > 0) buf.copyOf(read) else ByteArray(0)
                }
            }.getOrNull()

            if (headerBytes == null || headerBytes.size < 4) {
                findings += CorruptedMediaFinding(
                    item = item,
                    severity = CorruptionSeverity.TRUNCATED_OR_CORRUPT_HEADER,
                    detailText = UiText.StringResource(R.string.health_detail_unreadable_header),
                    canAttemptRepair = true
                )
                return@forEachIndexed
            }

            val sniff = MediaMagicSniffer.sniffBytes(headerBytes)
            if (sniff.detectedExtension != null &&
                !MediaMagicSniffer.extensionsCompatible(item.extension, sniff.detectedExtension)
            ) {
                findings += CorruptedMediaFinding(
                    item = item,
                    severity = CorruptionSeverity.MISMATCHED_EXTENSION,
                    detailText = UiText.StringResource(
                        R.string.health_detail_wrong_extension,
                        item.extension,
                        sniff.label
                    ),
                    canAttemptRepair = true
                )
                return@forEachIndexed
            }

            if (item.isImage) {
                // Image integrity check: bounds decode + EOF check for JPEG/PNG
                val decodeOk = runCatching {
                    storage.openInputStream(item.uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeStream(stream, null, opts)
                        opts.outWidth > 0 && opts.outHeight > 0
                    } ?: false
                }.getOrDefault(false)

                val isNativeDecodable = item.extension.lowercase(Locale.US) in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
                if (isNativeDecodable && !decodeOk) {
                    findings += CorruptedMediaFinding(
                        item = item,
                        severity = CorruptionSeverity.TRUNCATED_OR_CORRUPT_HEADER,
                        detailText = UiText.StringResource(R.string.health_detail_decoder_failed),
                        canAttemptRepair = true
                    )
                    return@forEachIndexed
                }

                // Check JPEG FFD9 / PNG IEND trailer when file:// or copy tail quickly
                if (item.extension.lowercase(Locale.US) in setOf("jpg", "jpeg", "png")) {
                    val hasValidTrailer = checkImageEofTrailer(item)
                    if (!hasValidTrailer) {
                        findings += CorruptedMediaFinding(
                            item = item,
                            severity = CorruptionSeverity.TRUNCATED_OR_CORRUPT_HEADER,
                            detailText = UiText.StringResource(
                                R.string.health_detail_truncated_image,
                                if (item.extension.equals("png", true)) "IEND" else "FFD9"
                            ),
                            canAttemptRepair = true
                        )
                    }
                }
            } else if (item.isAudio && !item.isTrackerOrMidi) {
                // Audio integrity check via MediaExtractor first, then FFprobe fallback
                val extractorOk = runCatching {
                    val extractor = MediaExtractor()
                    try {
                        storage.openReadPfd(item.uri)?.use { pfd ->
                            extractor.setDataSource(pfd.fileDescriptor)
                            extractor.trackCount > 0
                        } ?: false
                    } finally {
                        extractor.release()
                    }
                }.getOrDefault(false)

                if (!extractorOk) {
                    val scratch = runCatching {
                        storage.copyUriToScratchFile(item.uri, "aprobe", item.extension)
                    }.getOrNull()
                    if (scratch != null) {
                        try {
                            val probe = FFprobeKit.getMediaInformation(scratch.absolutePath)
                            val hasStreams = probe.mediaInformation?.streams?.isNotEmpty() == true
                            if (!hasStreams) {
                                findings += CorruptedMediaFinding(
                                    item = item,
                                    severity = CorruptionSeverity.TRUNCATED_OR_CORRUPT_HEADER,
                                    detailText = UiText.StringResource(R.string.health_detail_unreadable_audio),
                                    canAttemptRepair = true
                                )
                            }
                        } finally {
                            scratch.delete()
                        }
                    }
                }
            } else if (item.isVideo) {
                // Video integrity check via MediaExtractor first (zero-copy via FD)
                val extractorOk = runCatching {
                    val extractor = MediaExtractor()
                    try {
                        storage.openReadPfd(item.uri)?.use { pfd ->
                            extractor.setDataSource(pfd.fileDescriptor)
                            extractor.trackCount > 0
                        } ?: false
                    } finally {
                        extractor.release()
                    }
                }.getOrDefault(false)

                if (!extractorOk) {
                    // Confirm with FFprobe on scratch copy (handles MKV/AVI/WMV/FLV that MediaExtractor ignores)
                    val scratch = runCatching {
                        storage.copyUriToScratchFile(item.uri, "probe", item.extension)
                    }.getOrNull()
                    if (scratch != null) {
                        try {
                            val probe = FFprobeKit.getMediaInformation(scratch.absolutePath)
                            val info = probe.mediaInformation
                            val hasStreams = info?.streams?.isNotEmpty() == true
                            if (!hasStreams) {
                                findings += CorruptedMediaFinding(
                                    item = item,
                                    severity = CorruptionSeverity.TRUNCATED_OR_CORRUPT_HEADER,
                                    detailText = UiText.StringResource(R.string.health_detail_missing_moov),
                                    canAttemptRepair = true
                                )
                            } else if (deepVideoDecode) {
                                val deep = FFmpegKit.execute("-v error -i \"${scratch.absolutePath}\" -f null -")
                                if (!ReturnCode.isSuccess(deep.returnCode)) {
                                    findings += CorruptedMediaFinding(
                                        item = item,
                                        severity = CorruptionSeverity.DAMAGED_STREAM,
                                        detailText = UiText.StringResource(R.string.health_detail_deep_corrupt_frames),
                                        canAttemptRepair = true
                                    )
                                }
                            }
                        } finally {
                            scratch.delete()
                        }
                    }
                } else if (deepVideoDecode) {
                    val scratch = runCatching {
                        storage.copyUriToScratchFile(item.uri, "deep", item.extension)
                    }.getOrNull()
                    if (scratch != null) {
                        try {
                            val deep = FFmpegKit.execute("-v error -i \"${scratch.absolutePath}\" -f null -")
                            if (!ReturnCode.isSuccess(deep.returnCode) || !deep.output.isNullOrBlank()) {
                                findings += CorruptedMediaFinding(
                                    item = item,
                                    severity = CorruptionSeverity.DAMAGED_STREAM,
                                    detailText = UiText.StringResource(R.string.health_detail_deep_bitstream_errors),
                                    canAttemptRepair = true
                                )
                            }
                        } finally {
                            scratch.delete()
                        }
                    }
                }
            }
        }
        return findings
    }

    private fun checkImageEofTrailer(item: GalleryMediaItem): Boolean {
        if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
            return MediaMagicSniffer.hasValidImageTrailer(File(item.uri.path!!), item.extension)
        }
        // For content:// URIs, skip close to EOF and inspect tail 64 bytes
        return runCatching {
            val size = item.sizeBytes
            if (size < 16L) return@runCatching false
            storage.openReadPfd(item.uri)?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    val tailLen = minOf(size, 64L).toInt()
                    val skipTarget = (size - tailLen).coerceAtLeast(0L)
                    fis.channel.position(skipTarget)
                    val tail = ByteArray(tailLen)
                    var offset = 0
                    while (offset < tailLen) {
                        val r = fis.read(tail, offset, tailLen - offset)
                        if (r <= 0) break
                        offset += r
                    }
                    when (item.extension.lowercase(Locale.US)) {
                        "png" -> String(tail, 0, offset, Charsets.ISO_8859_1).contains("IEND")
                        else -> {
                            var found = false
                            for (i in 0 until offset - 1) {
                                if ((tail[i].toInt() and 0xFF) == 0xFF && (tail[i + 1].toInt() and 0xFF) == 0xD9) {
                                    found = true
                                    break
                                }
                            }
                            // Motion photos have an MP4 tail after FFD9; accept valid ftyp/moov boxes
                            if (!found) {
                                val ascii = String(tail, 0, offset, Charsets.ISO_8859_1)
                                found = ascii.contains("moov") || ascii.contains("udta") || ascii.contains("meta")
                            }
                            found
                        }
                    }
                }
            } ?: true
        }.getOrDefault(true)
    }

    /**
     * Computes a 64-bit difference hash (dHash) from a 9x8 grayscale downsample.
     */
    private fun computeDHash64(item: GalleryMediaItem): Long? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        storage.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 64 && bounds.outHeight / (sample * 2) >= 64) {
            sample *= 2
        }
        val decoded = storage.openInputStream(item.uri)?.use { stream ->
            BitmapFactory.decodeStream(
                stream,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
            )
        } ?: return null

        // Note: Bitmap.createScaledBitmap returns `decoded` itself when decoded is already 9x8!
        // Never recycle `decoded` before hashing if `scaled === decoded`.
        var scaled: Bitmap? = null
        return try {
            scaled = Bitmap.createScaledBitmap(decoded, 9, 8, true)
            computeDHash64From9x8(scaled)
        } finally {
            if (scaled != null && scaled !== decoded && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (!decoded.isRecycled) {
                decoded.recycle()
            }
        }
    }

    internal fun computeDHash64From9x8(scaled: Bitmap): Long {
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val left = luma(scaled.getPixel(x, y))
                val right = luma(scaled.getPixel(x + 1, y))
                if (left > right) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    private fun luma(pixel: Int): Int {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        return (r * 299 + g * 587 + b * 114) / 1000
    }
}
