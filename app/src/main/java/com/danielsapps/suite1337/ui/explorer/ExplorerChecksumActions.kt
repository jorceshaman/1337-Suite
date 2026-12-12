package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.explorer.ExplorerChecksumEngine
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Properties sheet: folder stats, cached 2-tier SHA-256 lookup/upgrade, and streaming checksums. */
internal class ExplorerChecksumActions(
    private val scope: CoroutineScope,
    private val host: ExplorerActionHost,
    private val mountRegistry: MountRegistry,
    private val propertiesStateFlow: MutableStateFlow<ExplorerPropertiesState?>,
    private val remoteStorageCoordinatorProvider: () -> RemoteStorageCoordinator? = { null },
    private val settingsProvider: () -> AppSettings = { AppSettings() },
) {
    private var propertiesJob: Job? = null

    private fun specFor(node: ExplorerNode): MirroredThumbFolderSpec {
        val parentPath = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
        val serverLabel = if (!node.providerType.isLocal) {
            remoteStorageCoordinatorProvider()?.serverLabelForMountId(node.mountId).orEmpty()
        } else ""
        return MirroredThumbFolderSpec(
            mountId = node.mountId,
            providerType = node.providerType,
            folderPath = parentPath,
            serverLabelOrHost = serverLabel,
        )
    }

    fun openPropertiesSheet(node: ExplorerNode) {
        propertiesJob?.cancel()
        val fs = mountRegistry.getFileSystem(node.mountId)
        if (node.isDirectory) {
            propertiesStateFlow.value = ExplorerPropertiesState(
                node = node,
                isComputingFolderStats = fs != null,
            )
            if (fs != null) {
                propertiesJob = scope.launch {
                    val freshNode = withContext(Dispatchers.IO) { runCatching { fs.stat(node.path) }.getOrNull() }
                    if (freshNode != null) {
                        propertiesStateFlow.value = propertiesStateFlow.value?.copy(node = freshNode)
                    }
                    val stats = computeDirectoryStats(fs, node.path)
                    propertiesStateFlow.value = propertiesStateFlow.value?.copy(
                        folderFileCount = stats.first,
                        folderSubdirCount = stats.second,
                        folderTotalBytes = stats.third,
                        isComputingFolderStats = false,
                    )
                }
            }
        } else {
            propertiesStateFlow.value = ExplorerPropertiesState(
                node = node,
                isComputingChecksums = false,
            )
            if (fs != null) {
                propertiesJob = scope.launch {
                    val freshNode = withContext(Dispatchers.IO) { runCatching { fs.stat(node.path) }.getOrNull() } ?: node
                    propertiesStateFlow.value = propertiesStateFlow.value?.copy(node = freshNode)
                    val hashStore = remoteStorageCoordinatorProvider()?.mirroredThumbDbStore?.hashListStore
                    val spec = specFor(freshNode)
                    val cached = withContext(Dispatchers.IO) {
                        hashStore?.lookupFreshEntry(spec, freshNode.name, freshNode.sizeBytes, freshNode.modifiedMs)
                    }
                    if (cached != null) {
                        propertiesStateFlow.value = propertiesStateFlow.value?.copy(
                            cachedSampleSha256 = cached.sampleSha256,
                            cachedFullSha256 = cached.fullSha256,
                        )
                    }
                    val settings = settingsProvider()
                    val isTier1 = ExplorerHashSweepHelper.isTier1LanProvider(
                        freshNode.providerType, spec.serverLabelOrHost
                    )
                    val cutoff = settings.thumbHashFullReadThreshold.maxFullReadBytes(
                        isLocal = freshNode.providerType.isLocal,
                        isTier1LanRemote = isTier1,
                    )
                    // Avoid unexpectedly streaming huge remote files in full on sheet open.
                    if (freshNode.sizeBytes in 0L..cutoff) {
                        runFullChecksums(fs, freshNode, spec)
                    }
                }
            }
        }
    }

    fun computeFullChecksumsNow() {
        val current = propertiesStateFlow.value ?: return
        val fs = mountRegistry.getFileSystem(current.node.mountId) ?: return
        propertiesJob?.cancel()
        propertiesJob = scope.launch {
            runFullChecksums(fs, current.node, specFor(current.node))
        }
    }

    fun upgradeCachedFullSha256() {
        val current = propertiesStateFlow.value ?: return
        val node = current.node
        if (node.isDirectory || current.isUpgradingFullSha256) return
        val fs = mountRegistry.getFileSystem(node.mountId) ?: return
        propertiesStateFlow.value = current.copy(isUpgradingFullSha256 = true, checksumError = null)
        propertiesJob?.cancel()
        propertiesJob = scope.launch {
            runCatching {
                val res = withContext(Dispatchers.IO) {
                    TwoTierFileSha256Hasher.computeFullFromStream(
                        sizeBytes = node.sizeBytes,
                        openStream = { fs.openInputStream(node.path) },
                    )
                }
                val hashStore = remoteStorageCoordinatorProvider()?.mirroredThumbDbStore?.hashListStore
                val full = res.fullSha256
                if (hashStore != null && full != null) {
                    hashStore.upgradeFullSha256(
                        spec = specFor(node),
                        fileName = node.name,
                        sizeBytes = res.sizeBytes,
                        modifiedMs = node.modifiedMs,
                        sampleSha256 = res.sampleSha256,
                        fullSha256 = full,
                    )
                }
                res
            }.onSuccess { res ->
                propertiesStateFlow.value = propertiesStateFlow.value?.copy(
                    isUpgradingFullSha256 = false,
                    cachedSampleSha256 = res.sampleSha256,
                    cachedFullSha256 = res.fullSha256,
                )
            }.onFailure { err ->
                if (err !is CancellationException) {
                    propertiesStateFlow.value = propertiesStateFlow.value?.copy(
                        isUpgradingFullSha256 = false,
                        checksumError = UserFriendlyErrorMapper.map(err),
                    )
                }
            }
        }
    }

    private suspend fun runFullChecksums(
        fs: ExplorerFileSystem,
        node: ExplorerNode,
        spec: MirroredThumbFolderSpec,
    ) {
        propertiesStateFlow.value = propertiesStateFlow.value?.copy(
            isComputingChecksums = true,
            checksumProgress = 0f,
            checksumError = null,
        )
        runCatching {
            withContext(Dispatchers.IO) {
                ExplorerChecksumEngine.computeChecksums(
                    fs = fs,
                    path = node.path,
                    expectedTotalBytes = node.sizeBytes,
                    onProgress = { read, total ->
                        val frac = if (total > 0L) {
                            (read.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                        } else 0f
                        propertiesStateFlow.value = propertiesStateFlow.value?.copy(checksumProgress = frac)
                    },
                )
            }
        }.onSuccess { result ->
            val currentState = propertiesStateFlow.value
            val currentInput = currentState?.comparisonInput.orEmpty()
            val comparison = if (currentInput.isNotBlank()) {
                ExplorerChecksumEngine.compareHash(result, currentInput)
            } else null
            propertiesStateFlow.value = currentState?.copy(
                isComputingChecksums = false,
                checksumProgress = 1f,
                checksums = result,
                cachedFullSha256 = result.sha256.takeIf { TwoTierFileSha256Hasher.isValidSha256Hex(it) }
                    ?: currentState.cachedFullSha256,
                checksumError = null,
                comparisonResult = comparison,
            )
            val hashStore = remoteStorageCoordinatorProvider()?.mirroredThumbDbStore?.hashListStore
            val sample = currentState?.cachedSampleSha256
            if (hashStore != null && TwoTierFileSha256Hasher.isValidSha256Hex(result.sha256) &&
                (sample != null || settingsProvider().generateHashesWithThumbnails)
            ) {
                withContext(Dispatchers.IO) {
                    val effectiveSample = sample ?: if (node.sizeBytes <= TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES) {
                        result.sha256
                    } else {
                        runCatching {
                            TwoTierFileSha256Hasher.computeSampleOnlyFromWindows(
                                sizeBytes = node.sizeBytes,
                                readWindow = { off, len ->
                                    fs.openRandomAccess(node.path).use { ra ->
                                        ra.seek(off)
                                        val buf = ByteArray(len)
                                        var got = 0
                                        while (got < len) {
                                            val n = ra.read(buf, got, len - got)
                                            if (n <= 0) break
                                            got += n
                                        }
                                        if (got == buf.size) buf else buf.copyOf(got)
                                    }
                                },
                            ).sampleSha256
                        }.getOrNull()
                    }
                    if (effectiveSample != null) {
                        hashStore.upsertEntry(
                            spec,
                            HashListEntry(
                                fileName = node.name,
                                sampleSha256 = effectiveSample,
                                fullSha256 = result.sha256,
                                sizeBytes = node.sizeBytes,
                                modifiedMs = node.modifiedMs.coerceAtLeast(0L),
                            ),
                        )
                    }
                }
            }
        }.onFailure { err ->
            if (err !is CancellationException) {
                propertiesStateFlow.value = propertiesStateFlow.value?.copy(
                    isComputingChecksums = false,
                    checksumError = UserFriendlyErrorMapper.map(err),
                )
            }
        }
    }

    fun updateHashComparisonInput(rawInput: String) {
        val current = propertiesStateFlow.value ?: return
        val result = current.checksums?.let { checksums ->
            if (rawInput.isBlank()) null else ExplorerChecksumEngine.compareHash(checksums, rawInput)
        }
        propertiesStateFlow.value = current.copy(
            comparisonInput = rawInput,
            comparisonResult = result,
        )
    }

    fun dismissPropertiesSheet() {
        propertiesJob?.cancel()
        propertiesJob = null
        propertiesStateFlow.value = null
    }

    suspend fun computeDirectoryStats(
        fs: ExplorerFileSystem,
        rootDirPath: String,
    ): Triple<Int, Int, Long> = withContext(Dispatchers.IO) {
        var fileCount = 0
        var dirCount = 0
        var totalBytes = 0L
        val stack = ArrayDeque<String>()
        stack.addLast(rootDirPath)
        var visited = 0
        while (stack.isNotEmpty() && visited < 4096) {
            coroutineContext.ensureActive()
            val dir = stack.removeLast()
            visited++
            val children = runCatching { fs.listDirectory(dir, includeHidden = true) }.getOrDefault(emptyList())
            for (child in children) {
                if (child.isDirectory) {
                    dirCount++
                    stack.addLast(child.path)
                } else {
                    fileCount++
                    totalBytes += child.sizeBytes.coerceAtLeast(0L)
                }
            }
        }
        Triple(fileCount, dirCount, totalBytes)
    }

    fun cancelJobs() {
        propertiesJob?.cancel()
    }
}
