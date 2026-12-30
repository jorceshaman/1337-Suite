package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter
import com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionRequiredException
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.share.File as SmbFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * SMB2/SMB3 network client built on `smbj` with pooled persistent sessions ([SmbSessionPool]),
 * 2-tier host resolution, streaming `Directory.iterator` pagination for 20,000+ file folders,
 * and delegated copy/move/stream/thumbnail helpers ([SmbServerCopyMoveOps], [SmbStreamAndThumbIoOps]).
 */
class SmbStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    val sessionPool: SmbSessionPool = SmbSessionPool(),
    val thumbPackCache: SmbThumbnailPackCache = SmbThumbnailPackCache(context = null),
    val mountId: String = DEFAULT_MOUNT_ID,
    private val shareEnumerator: SmbSrvsvcShareEnumerator? = null,
    private val configProvider: (suspend () -> RemoteServiceConfig?)? = null
) {
    private val activeConfigSessionKey: String get() = mountId
    internal val quotaCacheInternal = ConcurrentHashMap<String, Pair<Long, ExplorerStorageQuota>>()
    internal val clockMsInternal: () -> Long = { System.currentTimeMillis() }
    internal val thumbPackCacheInternal: SmbThumbnailPackCache get() = thumbPackCache
    internal val endpointResolverInternal: TwoTierEndpointResolver get() = endpointResolver
    internal val transferPolicyInternal: ServiceTransferPolicy get() = transferPolicy
    internal val quotaMonitorInternal: ServiceQuotaMonitor get() = quotaMonitor
    private val quotaCache get() = quotaCacheInternal
    private val clockMs get() = clockMsInternal

    val listDirectoryCallCount = AtomicInteger(0)
    val statCallCount = AtomicInteger(0)
    val thumbOpenFileCallCount = AtomicInteger(0)
    val openThumbHandleCount = AtomicInteger(0)
    val closedThumbHandleCount = AtomicInteger(0)
    val serverMoveCallCount = AtomicInteger(0)
    val serverCopyCallCount = AtomicInteger(0)
    val serverTrashCallCount = AtomicInteger(0)

    private val openThumbHandlesByPath = ConcurrentHashMap<String, MutableSet<java.io.Closeable>>()

    internal fun registerOpenThumbHandle(virtualPath: String, handle: java.io.Closeable) {
        val norm = canonicalVirtualPathInternal(virtualPath)
        openThumbHandlesByPath.computeIfAbsent(norm) {
            java.util.Collections.newSetFromMap(ConcurrentHashMap<java.io.Closeable, Boolean>())
        }.add(handle)
    }

    internal fun unregisterOpenThumbHandle(virtualPath: String, handle: java.io.Closeable) {
        val norm = canonicalVirtualPathInternal(virtualPath)
        openThumbHandlesByPath[norm]?.let { set ->
            set.remove(handle)
            if (set.isEmpty()) openThumbHandlesByPath.remove(norm, set)
        }
    }

    fun closeOpenThumbnailHandlesUnder(sourcePaths: Collection<String>): Int {
        if (sourcePaths.isEmpty()) return 0
        val normSources = sourcePaths.map { canonicalVirtualPathInternal(it) }
        var closedCount = 0
        openThumbHandlesByPath.keys.toList().forEach { openPath ->
            val matches = normSources.any { src ->
                ExplorerPathUtils.isSameOrDescendantPath(src, openPath)
            }
            if (!matches) return@forEach
            val handles = openThumbHandlesByPath.remove(openPath) ?: return@forEach
            handles.forEach { handle ->
                runCatching { handle.close() }
                closedCount++
            }
        }
        return closedCount
    }

    @Volatile
    internal var mirroredThumbDbStoreProvider: (() -> com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore?)? = null

    @Volatile
    internal var serverLabelProvider: (() -> String)? = null

    internal fun serverLabelForThumbs(): String =
        serverLabelProvider?.invoke()?.takeIf { it.isNotBlank() } ?: mountId

    @Volatile
    var testEventListener: ((event: String, path: String) -> Unit)? = null

    fun resetDiagnosticCountersForTest() {
        listDirectoryCallCount.set(0); statCallCount.set(0); thumbOpenFileCallCount.set(0)
        openThumbHandleCount.set(0); closedThumbHandleCount.set(0)
        serverMoveCallCount.set(0); serverCopyCallCount.set(0); serverTrashCallCount.set(0)
    }

    internal fun canonicalVirtualPathInternal(rawVirtualPath: String): String =
        ExplorerPathUtils.normalizeVirtualPath(
            SmbUriAndHostResolver.extractVirtualPathFromSmbInput(rawVirtualPath).ifBlank { "/" }
        )

    internal fun isSameSmbServerInternal(
        aSpec: SmbEndpointSpec,
        aCfg: RemoteServiceConfig,
        bSpec: SmbEndpointSpec,
        bCfg: RemoteServiceConfig
    ): Boolean {
        val aHost = SmbUriAndHostResolver.extractCleanHost(aSpec.host).lowercase(Locale.ROOT)
        val bHost = SmbUriAndHostResolver.extractCleanHost(bSpec.host).lowercase(Locale.ROOT)
        val hostAliasesA = buildSet {
            add(aHost)
            SmbNetBiosHostResolver.lookupCachedAlias(aHost)?.lowercase(Locale.ROOT)?.let(::add)
            SmbUriAndHostResolver.extractCleanHost(aCfg.tier1LocalUrl).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
            SmbUriAndHostResolver.extractCleanHost(aCfg.tier2HostedUrl).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
            SmbUriAndHostResolver.sanitizeNdrString(aCfg.displayLabel).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
        }
        val hostAliasesB = buildSet {
            add(bHost)
            SmbNetBiosHostResolver.lookupCachedAlias(bHost)?.lowercase(Locale.ROOT)?.let(::add)
            SmbUriAndHostResolver.extractCleanHost(bCfg.tier1LocalUrl).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
            SmbUriAndHostResolver.extractCleanHost(bCfg.tier2HostedUrl).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
            SmbUriAndHostResolver.sanitizeNdrString(bCfg.displayLabel).lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }?.let(::add)
        }
        val sameHost = hostAliasesA.any { it in hostAliasesB }
        return sameHost && aSpec.port == bSpec.port &&
            aCfg.username.trim().equals(bCfg.username.trim(), ignoreCase = true) &&
            aCfg.smbDomain.trim().equals(bCfg.smbDomain.trim(), ignoreCase = true) &&
            (aCfg.username.isBlank() && aCfg.allowKeylessLocalAuth) ==
            (bCfg.username.isBlank() && bCfg.allowKeylessLocalAuth)
    }

    internal fun resolveTargetSpecAndPathInternal(rootSpec: SmbEndpointSpec, virtualPath: String): Pair<SmbEndpointSpec, String> {
        val target = SmbUriAndHostResolver.resolveShareTarget(rootSpec, virtualPath)
        if (rootSpec.isWholeServerRoot) {
            if (target.shareName.isEmpty()) return rootSpec to "/"
            return SmbEndpointSpec(rootSpec.host, rootSpec.port, target.shareName, "") to target.virtualSubPath
        }
        return rootSpec to target.virtualSubPath
    }

    internal fun resolveShareRelativePathInternal(rootSpec: SmbEndpointSpec, virtualPath: String): String =
        SmbUriAndHostResolver.resolveShareTarget(rootSpec, virtualPath).diskShareRelativePath

    suspend fun currentConfigOrThrow(): RemoteServiceConfig = withContext(Dispatchers.IO) {
        val cfg = (if (configProvider != null) configProvider()
            else serverConfigRepository.awaitLoadedConfigs()[RemoteServiceId.SMB])
            ?: throw IOException("SMB server is not configured.")
        if (!cfg.isEnabled || !cfg.hasAnyEndpoint) {
            throw IOException("SMB server is disabled or missing an endpoint.")
        }
        cfg
    }

    suspend fun resolveSpecAndTier(forceRefresh: Boolean = false): Triple<SmbEndpointSpec, Boolean, RemoteServiceConfig> =
        withContext(Dispatchers.IO) {
            val cfg = try { currentConfigOrThrow() } catch (t: Throwable) {
                if (t is CancellationException) throw t
                throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "resolveEndpoint")
            }
            val snapshot = try {
                endpointResolver.resolveForServer(
                    serverId = mountId, serviceId = RemoteServiceId.SMB, config = cfg,
                    forceRefresh = forceRefresh, persistState = (configProvider == null)
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "resolveEndpoint")
            }
            if (!snapshot.state.isReachable && snapshot.requiresLocalNetworkPermission) {
                throw UserFriendlyErrorMapper.attachStageIfAbsent(LocalNetworkPermissionRequiredException(), "resolveEndpoint")
            }
            val endpointUrl = snapshot.activeBaseUrl
                ?: cfg.tier1LocalUrl.takeIf { it.isNotBlank() }
                ?: cfg.effectiveTier2Url.takeIf { it.isNotBlank() }
                ?: throw UserFriendlyErrorMapper.attachStageIfAbsent(
                    IOException(snapshot.statusMessage ?: "SMB endpoint unreachable."), "resolveEndpoint"
                )
            val isLocalTier = snapshot.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
                (cfg.tier1LocalUrl.isNotBlank() &&
                    endpointUrl.trimEnd('/').equals(cfg.tier1LocalUrl.trimEnd('/'), ignoreCase = true))
            val spec = try { SmbEndpointSpec.parse(endpointUrl, cfg) } catch (t: Throwable) {
                throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "resolveEndpoint")
            }
            if (isLocalTier) {
                try { LocalNetworkPermissionCoordinator.ensureLanPermissionForHostOrThrow(spec.host) }
                catch (permErr: LocalNetworkPermissionRequiredException) {
                    throw UserFriendlyErrorMapper.attachStageIfAbsent(permErr, "resolveEndpoint")
                }
            }
            Triple(spec, isLocalTier, cfg)
        }

    suspend fun <T> withShareLease(
        direction: TransferDirection? = null,
        transferSizeBytes: Long = 0L,
        forceRefreshEndpoint: Boolean = false,
        virtualPathForShare: String = "/",
        lane: SmbSessionLane = if (direction != null) SmbSessionLane.TRANSFER else SmbSessionLane.INTERACTIVE,
        block: suspend (lease: SmbSessionPool.ShareLease, spec: SmbEndpointSpec, cfg: RemoteServiceConfig) -> T
    ): T = withContext(Dispatchers.IO) {
        val executeBlock: suspend () -> T = {
            withContext(Dispatchers.IO) {
                val cleanVirtualPath = canonicalVirtualPathInternal(virtualPathForShare)
                val (rootSpec, isLocalTier, cfg) = resolveSpecAndTier(forceRefresh = forceRefreshEndpoint)
                val (spec, _) = resolveTargetSpecAndPathInternal(rootSpec, cleanVirtualPath)
                if (spec.isWholeServerRoot) {
                    throw UserFriendlyErrorMapper.attachStageIfAbsent(
                        IOException("Select an SMB share before accessing files."), "connectShare"
                    )
                }
                var activeSpec = spec; var activeIsLocal = isLocalTier; var activeCfg = cfg
                var lease = try {
                    sessionPool.acquire(activeSpec, activeCfg, activeIsLocal, sessionPool.isDfsRequiredFor(activeSpec), mountId, lane)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (!LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(t) && isRecoverableTransportError(t, null)) {
                        endpointResolver.invalidateServer(mountId)
                        sessionPool.evictHostAsync(activeSpec.host, activeSpec.port)
                        val (retryRoot, retryLocal, retryCfg) = resolveSpecAndTier(forceRefresh = true)
                        val (retrySpec, _) = resolveTargetSpecAndPathInternal(retryRoot, cleanVirtualPath)
                        activeSpec = retrySpec; activeIsLocal = retryLocal; activeCfg = retryCfg
                        try {
                            sessionPool.acquire(activeSpec, activeCfg, activeIsLocal, sessionPool.isDfsRequiredFor(activeSpec), mountId, lane)
                        } catch (acqErr: Throwable) {
                            if (acqErr is CancellationException) throw acqErr
                            throw UserFriendlyErrorMapper.attachStageIfAbsent(acqErr, "connectShare")
                        }
                    } else throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "connectShare")
                }
                try {
                    block(lease, activeSpec, activeCfg)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    val dfsRetryNeeded = !sessionPool.isDfsRequiredFor(activeSpec) && SmbClientConfigFactory.isDfsReferralRequiredError(t)
                    if (dfsRetryNeeded) {
                        sessionPool.markDfsRequired(activeSpec); lease.invalidate(); lease.close()
                        lease = try {
                            sessionPool.acquire(activeSpec, activeCfg, activeIsLocal, dfsEnabled = true, serverId = mountId, lane = lane)
                        } catch (acqErr: Throwable) {
                            if (acqErr is CancellationException) throw acqErr
                            throw UserFriendlyErrorMapper.attachStageIfAbsent(acqErr, "connectShare")
                        }
                        block(lease, activeSpec, activeCfg)
                    } else if (isRecoverableTransportError(t, lease)) {
                        lease.invalidate(); lease.close()
                        endpointResolver.invalidateServer(mountId)
                        sessionPool.evictHostAsync(activeSpec.host, activeSpec.port)
                        val (retryRoot, retryLocal, retryCfg) = resolveSpecAndTier(forceRefresh = true)
                        val (retrySpec, _) = resolveTargetSpecAndPathInternal(retryRoot, cleanVirtualPath)
                        lease = try {
                            sessionPool.acquire(retrySpec, retryCfg, retryLocal, sessionPool.isDfsRequiredFor(retrySpec), mountId, lane)
                        } catch (acqErr: Throwable) {
                            if (acqErr is CancellationException) throw acqErr
                            throw UserFriendlyErrorMapper.attachStageIfAbsent(acqErr, "connectShare")
                        }
                        block(lease, retrySpec, retryCfg)
                    } else throw t
                } finally { runCatching { lease.close() } }
            }
        }
        if (direction != null) {
            // Suspending (never fail-fast) transfer slot; re-entrant via SmbTransferSlotHeldToken.
            transferPolicy.withSmbTransferSlot(activeConfigSessionKey, direction, transferSizeBytes) {
                executeBlock()
            }
        } else executeBlock()
    }

    suspend fun listDirectory(
        virtualPath: String,
        includeHidden: Boolean = true,
        onScanProgress: ((foundCount: Int) -> Unit)? = null,
        lane: SmbSessionLane = SmbSessionLane.INTERACTIVE
    ): List<ExplorerNode> =
        listDirectoryStreaming(virtualPath, includeHidden, onProgressiveBatch = null, onScanProgress = onScanProgress, lane = lane)

    suspend fun listDirectoryStreaming(
        virtualPath: String,
        includeHidden: Boolean = true,
        onProgressiveBatch: (suspend (partialNodes: List<ExplorerNode>, scannedCount: Int) -> Unit)? = null,
        onScanProgress: ((foundCount: Int) -> Unit)? = null,
        lane: SmbSessionLane = SmbSessionLane.INTERACTIVE
    ): List<ExplorerNode> = withContext(Dispatchers.IO) {
        val normPath = canonicalVirtualPathInternal(virtualPath)
        listDirectoryCallCount.incrementAndGet()
        testEventListener?.invoke("listDirectory", normPath)
        val (rootSpec, isLocalTier, cfg) = resolveSpecAndTier()
        if (rootSpec.isWholeServerRoot && normPath == "/") {
            return@withContext enumerateServerRootShares(rootSpec, isLocalTier, cfg, includeHidden)
        }
        val sharePrefix = if (rootSpec.isWholeServerRoot) {
            val firstSeg = SmbUriAndHostResolver.sanitizeNdrString(normPath.trim('/').substringBefore('/'))
            if (firstSeg.isNotEmpty()) "/$firstSeg" else ""
        } else ""

        // Retry once on a fresh INTERACTIVE lease if DiskShare closed / TransportException occurred mid-scan.
        var lastError: Throwable? = null
        for (scanAttempt in 0..1) {
            var enteredDirectoryScan = false
            val resultNodes = try {
                withShareLease(
                    virtualPathForShare = normPath,
                    lane = lane
                ) { lease, _, _ ->
                    val (_, subPath) = resolveTargetSpecAndPathInternal(rootSpec, normPath)
                    val smbDirPath = resolveShareRelativePathInternal(rootSpec, normPath)
                    val startMs = System.currentTimeMillis()
                    val throttler = com.danielsapps.suite1337.core.explorer.fs.ExplorerScanProgressThrottler(onScanProgress)
                    val hintsBuilder = ExplorerSidecarFilter.collectHintsBuilder()
                    val nodes = ArrayList<ExplorerNode>(256)
                    val sharedParentPath = if (sharePrefix.isNotEmpty()) {
                        ExplorerPathUtils.normalizeVirtualPath("$sharePrefix/${subPath.trimStart('/')}")
                    } else subPath
                    val sharedParentUri = ExplorerEntry.buildParentUri(
                        ExplorerProviderType.SMB, mountId, sharedParentPath
                    )
                    var hasNomedia = false
                    var iterCount = 0

                    enteredDirectoryScan = true
                    try {
                        lease.share.openDirectory(
                            smbDirPath,
                            EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
                            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE)
                        ).use { dir ->
                            val iter = dir.iterator(FileIdBothDirectoryInformation::class.java, null)
                            while (iter.hasNext()) {
                                iterCount++
                                if ((iterCount and 0xFF) == 0) {
                                    currentCoroutineContext().ensureActive()
                                }
                                val entry = iter.next() ?: continue
                                val name = SmbUriAndHostResolver.sanitizeNdrString(entry.fileName)
                                if (name.isEmpty() || ExplorerSidecarFilter.isAlwaysExcludedPackFile(name)) continue
                                if (name.equals(".nomedia", ignoreCase = true)) hasNomedia = true
                                val fileIdVal = runCatching { entry.fileId }.getOrDefault(0L)
                                hintsBuilder.observe(name, fileIdVal)
                                val attrs = entry.fileAttributes
                                val isDir = (attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                                val isHiddenAttr = (attrs and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value) != 0L
                                val isHidden = isHiddenAttr || name.startsWith(".") || ExplorerSidecarFilter.isAuxHiddenSidecar(name)
                                if (ExplorerSidecarFilter.shouldHideFromListing(name, includeHidden, isHiddenAttr || name.startsWith("."))) continue

                                val lastModMs = runCatching { entry.lastWriteTime?.toEpochMillis() }.getOrNull()?.coerceAtLeast(0L) ?: 0L
                                val sizeBytes = if (isDir) 0L else entry.endOfFile.coerceAtLeast(0L)
                                nodes.add(
                                    ExplorerEntry.createListed(
                                        parentUri = sharedParentUri,
                                        parentPath = sharedParentPath,
                                        mountId = mountId,
                                        providerType = ExplorerProviderType.SMB,
                                        name = name,
                                        sizeBytes = sizeBytes,
                                        modifiedMs = lastModMs,
                                        isDirectory = isDir,
                                        isHidden = isHidden
                                    )
                                )
                                throttler.onItemDiscovered(nodes.size)
                            }
                        }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        if (scanAttempt == 0 && SmbStreamAndThumbIoOps.isClosedOrTransportScanError(t, lease)) {
                            lease.invalidate()
                        }
                        throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "listDirectory")
                    }

                    FolderAuxSidecarHintsRegistry.record(mountId, normPath, hintsBuilder.build())
                    throttler.flushFinal(nodes.size)
                    if (hasNomedia) {
                        for (i in nodes.indices) {
                            val n = nodes[i]
                            if (!n.isDirectory) nodes[i] = n.withNomediaSentinel(true)
                        }
                    }
                    nodes
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                if (scanAttempt == 0 && enteredDirectoryScan && currentCoroutineContext().isActive &&
                    SmbStreamAndThumbIoOps.isClosedOrTransportScanError(t, null)
                ) {
                    continue
                }
                throw t
            }
            return@withContext resultNodes
        }
        throw lastError ?: IOException("Failed to list SMB directory: $normPath")
    }

    private suspend fun enumerateServerRootShares(
        rootSpec: SmbEndpointSpec,
        isLocalTier: Boolean,
        cfg: RemoteServiceConfig,
        includeHidden: Boolean
    ): List<ExplorerNode> {
        val enumClient = shareEnumerator ?: SmbSrvsvcShareEnumerator(sessionPool.securityProvider)
        val shares = try {
            enumClient.enumerateDiskSharesAsync(rootSpec.host, rootSpec.port, cfg, isLocalTier, includeHidden)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (!LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(t) && isRecoverableTransportError(t, null)) {
                endpointResolver.invalidateServer(mountId)
                sessionPool.evictHostAsync(rootSpec.host, rootSpec.port)
                val (retrySpec, retryLocal, retryCfg) = resolveSpecAndTier(forceRefresh = true)
                try {
                    enumClient.enumerateDiskSharesAsync(retrySpec.host, retrySpec.port, retryCfg, retryLocal, includeHidden)
                } catch (retryErr: Throwable) {
                    if (retryErr is CancellationException) throw retryErr
                    throw UserFriendlyErrorMapper.attachStageIfAbsent(retryErr, "enumerateShares")
                }
            } else throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "enumerateShares")
        }
        return shares.mapNotNull { share ->
            val cleanName = SmbUriAndHostResolver.sanitizeNdrString(share.name)
            if (cleanName.isEmpty()) return@mapNotNull null
            val sharePath = "/$cleanName"
            ExplorerNode(
                mountId = mountId, providerType = ExplorerProviderType.SMB, path = sharePath, name = cleanName,
                kind = ExplorerNodeKind.DIRECTORY, sizeBytes = 0L, lastModifiedMs = 0L,
                mimeType = "inode/directory", extension = "",
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, sharePath),
                isHidden = share.isAdminOrHidden, isReadable = true, isWritable = true
            )
        }
    }

    suspend fun exists(virtualPath: String): Boolean = withContext(Dispatchers.IO) { stat(virtualPath) != null }

    suspend fun stat(virtualPath: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val normPath = canonicalVirtualPathInternal(virtualPath)
        statCallCount.incrementAndGet()
        testEventListener?.invoke("stat", normPath)
        val (rootSpec, _, _) = resolveSpecAndTier()
        if (rootSpec.isWholeServerRoot && normPath == "/") {
            return@withContext ExplorerNode(
                mountId = mountId, providerType = ExplorerProviderType.SMB, path = "/", name = rootSpec.host,
                kind = ExplorerNodeKind.DIRECTORY, sizeBytes = 0L, lastModifiedMs = 0L,
                mimeType = "inode/directory", extension = "",
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, "/"), isHidden = false
            )
        }
        withShareLease(virtualPathForShare = normPath) { lease, spec, _ ->
            val smbRelPath = resolveShareRelativePathInternal(rootSpec, normPath)
            if (smbRelPath.isEmpty()) {
                return@withShareLease ExplorerNode(
                    mountId = mountId, providerType = ExplorerProviderType.SMB, path = normPath, name = spec.shareName,
                    kind = ExplorerNodeKind.DIRECTORY, sizeBytes = 0L, lastModifiedMs = 0L,
                    mimeType = "inode/directory", extension = "",
                    uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, normPath), isHidden = false
                )
            }
            val info: FileAllInformation = try {
                lease.share.getFileInformation(smbRelPath)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status)) return@withShareLease null
                throw e
            }
            val isDir = info.standardInformation.isDirectory ||
                (info.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val name = normPath.substringAfterLast('/').ifBlank { spec.shareName }
            val (_, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDir)
            val isHiddenAttr = (info.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value) != 0L
            val attrs = info.basicInformation.fileAttributes
            val createdMs = runCatching { info.basicInformation.creationTime?.toEpochMillis() }.getOrNull()?.coerceAtLeast(0L) ?: 0L
            val accessedMs = runCatching { info.basicInformation.lastAccessTime?.toEpochMillis() }.getOrNull()?.coerceAtLeast(0L) ?: 0L
            val allocBytes = if (isDir) -1L else runCatching { info.standardInformation.allocationSize }.getOrDefault(-1L)
            ExplorerNode(
                mountId = mountId, providerType = ExplorerProviderType.SMB, path = normPath, name = name,
                kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                sizeBytes = if (isDir) 0L else info.standardInformation.endOfFile.coerceAtLeast(0L),
                lastModifiedMs = info.basicInformation.lastWriteTime?.toEpochMillis()?.coerceAtLeast(0L) ?: 0L,
                mimeType = ExplorerPathUtils.guessMimeType(name, isDir), extension = ext,
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, normPath),
                isHidden = isHiddenAttr || name.startsWith("."), isReadable = true, isWritable = true,
                createdAtMs = createdMs, lastAccessedMs = accessedMs,
                allocatedBytes = allocBytes, smbAttributesMask = attrs
            )
        }
    }

    suspend fun openInputStream(virtualPath: String, offsetBytes: Long = 0L): InputStream =
        SmbStreamOpeners.openInputStream(this, virtualPath, offsetBytes)

    suspend fun openOutputStream(virtualPath: String, append: Boolean = false): OutputStream =
        SmbStreamOpeners.openOutputStream(this, virtualPath, append)

    suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess =
        SmbStreamOpeners.openExplorerRandomAccess(this, virtualPath)

    suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource =
        SmbStreamOpeners.openRemoteRandomAccessSource(this, virtualPath)

    suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode = withContext(Dispatchers.IO) {
        val targetVirtualPath = ExplorerPathUtils.joinPath(parentVirtualPath, name)
        val (rootSpec, _, _) = resolveSpecAndTier()
        withShareLease(virtualPathForShare = targetVirtualPath) { lease, _, _ ->
            val smbRelPath = resolveShareRelativePathInternal(rootSpec, targetVirtualPath)
            if (smbRelPath.isNotEmpty() && !lease.share.folderExists(smbRelPath)) {
                SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, smbRelPath)
                lease.share.mkdir(smbRelPath)
            }
            val (_, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDirectory = true)
            ExplorerNode(
                mountId = mountId, providerType = ExplorerProviderType.SMB, path = targetVirtualPath, name = name,
                kind = ExplorerNodeKind.DIRECTORY, sizeBytes = 0L, lastModifiedMs = System.currentTimeMillis(),
                mimeType = "inode/directory", extension = ext,
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, targetVirtualPath), isHidden = name.startsWith(".")
            )
        }
    }

    suspend fun rename(virtualPath: String, newName: String): ExplorerNode = withContext(Dispatchers.IO) {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val targetVirtualPath = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
        val (rootSpec, _, _) = resolveSpecAndTier()
        withShareLease(virtualPathForShare = normPath) { lease, _, _ ->
            val srcRel = resolveShareRelativePathInternal(rootSpec, normPath)
            val dstRel = resolveShareRelativePathInternal(rootSpec, targetVirtualPath)
            val existing = lease.share.getFileInformation(srcRel)
            val isDir = existing.standardInformation.isDirectory ||
                (existing.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            SmbServerCopyMoveOps.openDiskEntryForRename(lease.share, srcRel, isDir).use { it.rename(dstRel, false) }
            thumbPackCache.invalidateFolder(mountId, parentVirtual)
            stat(targetVirtualPath) ?: ExplorerNode(
                mountId = mountId, providerType = ExplorerProviderType.SMB, path = targetVirtualPath, name = cleanName,
                kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                sizeBytes = if (isDir) 0L else existing.standardInformation.endOfFile,
                lastModifiedMs = System.currentTimeMillis(),
                mimeType = ExplorerPathUtils.guessMimeType(cleanName, isDir),
                extension = ExplorerPathUtils.splitStemAndExtension(cleanName, isDir).second,
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, targetVirtualPath), isHidden = cleanName.startsWith(".")
            )
        }
    }

    suspend fun delete(virtualPath: String, recursive: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val (rootSpec, _, _) = resolveSpecAndTier()
        withShareLease(virtualPathForShare = normPath) { lease, _, _ ->
            val smbRelPath = resolveShareRelativePathInternal(rootSpec, normPath)
            if (smbRelPath.isEmpty()) return@withShareLease false
            val info = try { lease.share.getFileInformation(smbRelPath) } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status)) return@withShareLease false
                throw e
            }
            val isDir = info.standardInformation.isDirectory ||
                (info.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            if (isDir) SmbServerCopyMoveOps.deleteDirectoryRecursive(lease.share, smbRelPath, recursive)
            else lease.share.rm(smbRelPath)
            thumbPackCache.invalidateFolder(mountId, ExplorerPathUtils.parentPath(normPath, "/") ?: "/")
            thumbPackCache.invalidateFolder(mountId, normPath)
            true
        }
    }

    suspend fun moveToServerTrash(virtualPath: String, epochMs: Long = System.currentTimeMillis()): ExplorerNode? =
        SmbServerCopyMoveOps.moveToServerTrash(this, virtualPath, epochMs)

    suspend fun moveOnServer(
        sourceClient: SmbStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String? = null, overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null
    ): ExplorerNode? = SmbServerCopyMoveOps.moveOnServer(
        this, sourceClient, sourcePath, targetParentPath, targetName, overwrite, sourceIsDirectory
    )

    suspend fun moveOnServer(
        sourceUri: String,
        targetUri: String,
        overwrite: Boolean = false,
        sourceClient: SmbStorageClient = this,
        sourceIsDirectory: Boolean? = null
    ): ExplorerNode? = SmbServerCopyMoveOps.moveOnServer(
        targetClient = this,
        sourceClient = sourceClient,
        sourcePath = sourceUri,
        targetParentPath = targetUri,
        targetName = null,
        overwrite = overwrite,
        sourceIsDirectory = sourceIsDirectory,
        targetUriIsFullCandidate = true
    )

    suspend fun moveOnServerWithStats(
        sourceClient: SmbStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String? = null, overwrite: Boolean = false, sourceIsDirectory: Boolean? = null,
        sourceSizeBytesHint: Long = 0L,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback? = null
    ) = SmbServerCopyMoveOps.moveOnServerWithStats(
        this, sourceClient, sourcePath, targetParentPath, targetName, overwrite,
        sourceIsDirectory, targetUriIsFullCandidate = false, sourceSizeBytesHint = sourceSizeBytesHint, onProgress = onProgress
    )

    suspend fun copyOnServer(
        sourceClient: SmbStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String? = null, overwrite: Boolean = false, unlinkSourceAfterVerify: Boolean = false,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExplorerNode? = SmbServerCopyMoveOps.copyOnServer(
        this, sourceClient, sourcePath, targetParentPath, targetName, overwrite, unlinkSourceAfterVerify, onProgress
    )

    suspend fun copyOnServerWithStats(
        sourceClient: SmbStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String? = null, overwrite: Boolean = false, unlinkSourceAfterVerify: Boolean = false,
        sourceSizeBytesHint: Long = 0L,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback? = null
    ) = SmbServerCopyMoveOps.copyOnServerWithStats(
        this, sourceClient, sourcePath, targetParentPath, targetName, overwrite,
        unlinkSourceAfterVerify, sourceSizeBytesHint = sourceSizeBytesHint, onProgress = onProgress
    )

    suspend fun downloadPipelinedToStream(
        virtualPath: String, output: OutputStream, offsetBytes: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long = withContext(Dispatchers.IO) {
        val cleanVirtual = canonicalVirtualPathInternal(virtualPath)
        // `withShareLease` may re-run the block once after evicting/re-acquiring a dead lease; the
        // sequential `output` already holds every confirmed byte, so resume from that exact offset
        // (in sequential 256 KiB mode) instead of re-appending the range from the start.
        var confirmedAbs = offsetBytes
        var attempts = 0
        var totalDelivered = 0L
        withShareLease(TransferDirection.DOWNLOAD, 0L, virtualPathForShare = cleanVirtual) { lease, spec, _ ->
            val retryAttempt = attempts++ > 0
            val downloaded = SmbStreamAndThumbIoOps.openSmbFileForRead(lease.share, resolveShareRelativePathInternal(spec, cleanVirtual)).use { file ->
                val totalLength = file.getFileInformation(FileAllInformation::class.java).standardInformation.endOfFile.coerceAtLeast(0L)
                var next = (if (retryAttempt) confirmedAbs else offsetBytes).coerceIn(0L, totalLength)
                SmbPipelinedTransferIo.downloadPipelinedToSink(
                    ops = SmbjAsyncFileOps(file), totalLengthBytes = totalLength,
                    negotiatedMaxReadSize = lease.clampedReadBufferSize(),
                    sink = SmbPositionalSink { fileOffset, buf, off, len ->
                        check(fileOffset == next) { "Out-of-order SMB chunk at $fileOffset (expected $next)" }
                        output.write(buf, off, len)
                        next += len
                    },
                    startOffsetBytes = next, sequentialOnly = retryAttempt, isCancelled = isCancelled,
                    flushSink = { output.flush() },
                    onProgress = { abs, tot -> confirmedAbs = abs; onProgress(abs, tot) }
                )
            }
            totalDelivered += downloaded
            downloaded
        }
        if (totalDelivered > 0L) quotaMonitor.recordTransferCompleted(RemoteServiceId.SMB, downloadedBytes = totalDelivered)
        totalDelivered
    }

    suspend fun uploadAtomicFromStream(
        targetParentVirtualPath: String, fileName: String, input: InputStream,
        totalBytesHint: Long, overwriteExisting: Boolean, isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): Pair<ExplorerNode, String?> = SmbStreamAndThumbIoOps.uploadAtomicFromStream(
        this, targetParentVirtualPath, fileName, input, totalBytesHint, overwriteExisting, isCancelled, onProgress
    )

    suspend fun getStorageQuota(forceRefresh: Boolean = false): ExplorerStorageQuota? =
        SmbStreamAndThumbIoOps.getStorageQuota(this, forceRefresh)

    suspend fun isFolderThumbPackEnabled(folderVirtualPath: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val globalDefault = serverConfigRepository.awaitLoadedConfigs()[RemoteServiceId.SMB]?.smbThumbPackEnabled ?: true
            thumbPackCache.isFolderOptedInAsync(mountId, folderVirtualPath, globalDefault)
        } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { false }
    }

    suspend fun setFolderThumbPackEnabled(folderVirtualPath: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        thumbPackCache.setFolderOptedInAsync(mountId, folderVirtualPath, enabled)
    }

    suspend fun lookupCachedThumbnail(
        folderVirtualPath: String, fileName: String, expectedSizeBytes: Long, expectedLastModifiedMs: Long
    ): SmbThumbnailPackCache.LookupResult? = withContext(Dispatchers.IO) {
        try {
            if (!isFolderThumbPackEnabled(folderVirtualPath)) return@withContext null
            thumbPackCache.lookupThumbnail(mountId, folderVirtualPath, fileName, expectedSizeBytes, expectedLastModifiedMs) { p ->
                runCatching { readSmallShareFile(p) }.getOrElse { if (it is CancellationException) throw it else null }
            }
        } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { null }
    }

    suspend fun persistThumbnailPackEntries(
        folderVirtualPath: String, entries: List<SmbThumbnailPackCache.ThumbEntry>
    ): SmbThumbnailPackCache.PackSource = withContext(Dispatchers.IO) {
        try {
            val cfg = serverConfigRepository.awaitLoadedConfigs()[RemoteServiceId.SMB]
            val writeToShare = cfg?.smbWriteThumbPackToShare ?: true
            thumbPackCache.upsertAndPersistEntries(
                mountId, folderVirtualPath, entries, writeToShare,
                shareReader = { p -> runCatching { readSmallShareFile(p) }.getOrElse { if (it is CancellationException) throw it else null } },
                shareWriter = { p, b -> runCatching { writeSmallShareFile(p, b) }.getOrElse { if (it is CancellationException) throw it else false } }
            )
        } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { SmbThumbnailPackCache.PackSource.LOCAL_FALLBACK }
    }

    suspend fun getFileLengthOrNull(virtualPath: String): Long? = SmbStreamAndThumbIoOps.getFileLengthOrNull(this, virtualPath)

    suspend fun readRangeBytes(virtualPath: String, offsetBytes: Long, length: Int, isThumbnailRead: Boolean = true): ByteArray? =
        SmbStreamAndThumbIoOps.readRangeBytes(this, virtualPath, offsetBytes, length, isThumbnailRead)

    suspend fun writeAtOffsetAndTruncate(
        virtualPath: String, offsetBytes: Long, bytes: ByteArray, truncateToEnd: Boolean = true, onAccessDenied: (() -> Unit)? = null
    ): Boolean = SmbStreamAndThumbIoOps.writeAtOffsetAndTruncate(this, virtualPath, offsetBytes, bytes, truncateToEnd, onAccessDenied)

    suspend fun readBoundedBytesCancellable(
        virtualPath: String, maxBytes: Int = SmbThumbnailPackCache.MAX_PACK_SIZE_BYTES,
        chunkBytes: Int = SmbThumbnailPackManager.DEFAULT_CHUNK_SIZE_BYTES,
        onBeforeOpen: suspend () -> Unit = {}, onChunkCheck: suspend () -> Unit = {}, isThumbnailRead: Boolean = false
    ): ByteArray? = SmbStreamAndThumbIoOps.readBoundedBytesCancellable(this, virtualPath, maxBytes, chunkBytes, onBeforeOpen, onChunkCheck, isThumbnailRead)

    internal suspend fun <T> withThumbnailSmbFile(
        virtualPath: String, onBeforeOpen: suspend () -> Unit = {},
        block: suspend (smbFile: SmbFile, fileLength: Long, maxReadStepBytes: Int) -> T
    ): T? = SmbStreamAndThumbIoOps.withThumbnailSmbFile(this, virtualPath, onBeforeOpen, block)

    suspend fun writeThumbPackAtomic(
        folderVirtualPath: String, packBytes: ByteArray,
        onBeforeCommitCheck: suspend () -> Unit = {}, onAccessDenied: (() -> Unit)? = null
    ): Boolean = SmbStreamAndThumbIoOps.writeThumbPackAtomic(this, folderVirtualPath, packBytes, onBeforeCommitCheck, onAccessDenied)

    suspend fun readSmallShareFile(virtualPath: String, maxBytes: Int = SmbThumbnailPackCache.MAX_PACK_SIZE_BYTES): ByteArray? =
        SmbStreamAndThumbIoOps.readSmallShareFile(this, virtualPath, maxBytes)

    suspend fun writeSmallShareFile(virtualPath: String, bytes: ByteArray): Boolean =
        SmbStreamAndThumbIoOps.writeSmallShareFile(this, virtualPath, bytes)

    private fun isRecoverableTransportError(t: Throwable, lease: SmbSessionPool.ShareLease? = null): Boolean =
        SmbStreamAndThumbIoOps.isRecoverableTransportError(t, lease)

    companion object {
        const val DEFAULT_MOUNT_ID = "smb_primary"
        const val QUOTA_CACHE_TTL_MS = 60_000L
        const val PROGRESSIVE_BATCH_THRESHOLD = 2_500
        const val PROGRESSIVE_EMIT_ELAPSED_MS = 350L
    }
}
