package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.testing.SyncHarness as Harness
import com.danielsapps.suite1337.testing.baseSyncProfile
import com.danielsapps.suite1337.testing.createSyncHarness
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/**
 * Shared fixture for the split [FolderSyncEngine] suites: a per-test temp folder plus thin
 * wrappers over [createSyncHarness], [baseSyncProfile] and `executeSync` so every suite builds
 * isolated harnesses (safe for parallel JUnit forks).
 */
abstract class FolderSyncTestBase {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    protected fun createHarness(
        serviceId: RemoteServiceId? = null,
        providerDecorator: (SyncStorageProvider) -> SyncStorageProvider = { it },
        endpointResolver: TwoTierEndpointResolver? = null,
        networkMonitor: NetworkChangeMonitor? = null,
        appPrivatePathsToBlock: Set<String> = emptySet(),
        mtimeToleranceMs: Long = 2_000L,
        maxRemoteDirs: Int = 4_096
    ): Harness = createSyncHarness(
        tempRoot = tempFolder.root,
        serviceId = serviceId,
        providerDecorator = providerDecorator,
        endpointResolver = endpointResolver,
        networkMonitor = networkMonitor,
        appPrivatePathsToBlock = appPrivatePathsToBlock,
        mtimeToleranceMs = mtimeToleranceMs,
        maxRemoteDirs = maxRemoteDirs
    )

    protected fun baseProfile(
        harness: Harness,
        mode: FolderSyncMode,
        conflictPolicy: SyncConflictPolicy = SyncConflictPolicy.KEEP_BOTH,
        providerId: String = harness.registry.allProviders().first().providerId
    ): SyncProfile = harness.baseSyncProfile(mode, conflictPolicy, providerId)

    protected suspend fun saveAndRun(
        harness: Harness,
        profile: SyncProfile,
        vaultContext: PrivacyVaultContext = PrivacyVaultContext(),
        approveCircuitBreakerOnce: Boolean = false,
        isStopped: () -> Boolean = { false }
    ): FolderSyncExecutionSummary {
        harness.dao.upsertProfile(profile.toEntity())
        return harness.engine.executeSync(
            profile = profile,
            vaultContext = vaultContext,
            forceCellularOverride = true,
            approveCircuitBreakerOnce = approveCircuitBreakerOnce,
            isStopped = isStopped
        )
    }
}
