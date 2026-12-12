package com.danielsapps.suite1337.testing

import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.sync.ExplorerFileSystemLocalSyncEndpoint
import com.danielsapps.suite1337.core.remote.sync.FolderSyncEngine
import com.danielsapps.suite1337.core.remote.sync.FolderSyncMode
import com.danielsapps.suite1337.core.remote.sync.LocalDeleteOutcome
import com.danielsapps.suite1337.core.remote.sync.LocalSyncEndpoint
import com.danielsapps.suite1337.core.remote.sync.LocalSyncDeleteHandler
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.remote.sync.SyncProfile
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.InMemoryActivityHistoryDao
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import java.io.File
import java.nio.file.Files
import java.util.Collections

/**
 * Shared two-sided sync fixture: a local directory, a [LocalStorageSyncProvider]-backed "remote"
 * directory, in-memory Room DAOs and a fully wired [FolderSyncEngine]. Every harness gets its own
 * unique temp directories under [createSyncHarness]'s `tempRoot`, so instances are safe to use from
 * parallel forks and parallel threads.
 */
class SyncHarness(
    val localDir: File,
    val remoteDir: File,
    val scratchDir: File,
    val dao: InMemoryFolderSyncDao,
    val historyDao: InMemoryActivityHistoryDao,
    val registry: SyncStorageProviderRegistry,
    val recycledPaths: MutableList<String>,
    val engine: FolderSyncEngine,
    val clockRef: LongArray
) {
    fun localFile(relPath: String): File = File(localDir, relPath)
    fun remoteFile(relPath: String): File = File(remoteDir, relPath)

    fun writeLocal(relPath: String, content: String, mtimeMs: Long = clockRef[0]): File =
        writeTextFileTo(localFile(relPath), content, mtimeMs)

    fun writeRemote(relPath: String, content: String, mtimeMs: Long = clockRef[0]): File =
        writeTextFileTo(remoteFile(relPath), content, mtimeMs)

    private fun writeTextFileTo(file: File, content: String, mtimeMs: Long): File {
        file.parentFile?.mkdirs()
        file.writeText(content)
        file.setLastModified(mtimeMs)
        return file
    }
}

fun createSyncHarness(
    tempRoot: File,
    serviceId: RemoteServiceId? = null,
    providerDecorator: (SyncStorageProvider) -> SyncStorageProvider = { it },
    endpointResolver: TwoTierEndpointResolver? = null,
    networkMonitor: NetworkChangeMonitor? = null,
    appPrivatePathsToBlock: Set<String> = emptySet(),
    mtimeToleranceMs: Long = 2_000L,
    maxRemoteDirs: Int = 4_096,
    localEndpointFactoryOverride: ((SyncProfile) -> LocalSyncEndpoint)? = null
): SyncHarness {
    val localDir = Files.createTempDirectory(tempRoot.toPath(), "local_").toFile()
    val remoteDir = Files.createTempDirectory(tempRoot.toPath(), "remote_").toFile()
    val scratchDir = Files.createTempDirectory(tempRoot.toPath(), "scratch_").toFile()
    val clockRef = longArrayOf(1_760_000_000_000L)
    val dao = InMemoryFolderSyncDao()
    val historyDao = InMemoryActivityHistoryDao()
    val historyRepo = ActivityHistoryRepository(historyDao) { clockRef[0] }
    val baseProvider = object : SyncStorageProvider by LocalStorageSyncProvider(
        rootDir = remoteDir,
        providerId = serviceId?.let { "${it.id}_primary" } ?: "local_remote_test",
        displayName = serviceId?.displayName ?: "Test Remote"
    ) {
        override val remoteServiceId: RemoteServiceId? = serviceId
    }
    val wrappedProvider = providerDecorator(baseProvider)
    val registry = SyncStorageProviderRegistry().apply { register(wrappedProvider) }
    val localFs = LocalDirectFileSystem(
        mountId = "local_primary",
        displayName = "Internal Storage",
        rootDir = localDir,
        enforceRootBoundary = true
    )
    val recycledPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val deleteHandler = LocalSyncDeleteHandler { fs, node, useRecycleBin ->
        val deleted = fs.delete(node.path, recursive = false)
        if (deleted && useRecycleBin) {
            recycledPaths += node.path
        }
        LocalDeleteOutcome(
            deleted = deleted,
            movedToRecycleBin = deleted && useRecycleBin
        )
    }
    val engine = FolderSyncEngine(
        folderSyncDao = dao,
        providerRegistry = registry,
        localEndpointFactory = localEndpointFactoryOverride ?: { profile ->
            ExplorerFileSystemLocalSyncEndpoint(
                fileSystem = localFs,
                rootPath = profile.localPath,
                deleteHandler = deleteHandler
            )
        },
        endpointResolver = endpointResolver,
        networkMonitor = networkMonitor,
        transferPolicy = ServiceTransferPolicy { clockRef[0] },
        privacyGuard = CloudAiPrivacyGuard(),
        activityHistoryRepository = historyRepo,
        tempScratchRoot = scratchDir,
        appPrivatePathsToBlock = appPrivatePathsToBlock,
        mtimeToleranceMs = mtimeToleranceMs,
        clockMs = { clockRef[0] },
        maxRemoteDirs = maxRemoteDirs
    )
    return SyncHarness(
        localDir = localDir,
        remoteDir = remoteDir,
        scratchDir = scratchDir,
        dao = dao,
        historyDao = historyDao,
        registry = registry,
        recycledPaths = recycledPaths,
        engine = engine,
        clockRef = clockRef
    )
}

fun SyncHarness.baseSyncProfile(
    mode: FolderSyncMode,
    conflictPolicy: SyncConflictPolicy = SyncConflictPolicy.KEEP_BOTH,
    providerId: String = registry.allProviders().first().providerId,
    profileId: String = "profile_${mode.name.lowercase()}"
): SyncProfile = SyncProfile(
    profileId = profileId,
    name = "Test ${mode.label}",
    localPath = localDir.absolutePath,
    remoteProviderId = providerId,
    remoteServiceId = registry.getById(providerId)?.remoteServiceId,
    remotePath = "/",
    syncMode = mode,
    conflictPolicy = conflictPolicy,
    useRecycleBinForLocalDeletes = true,
    circuitBreakerEnabled = false
)
