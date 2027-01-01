package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.explorer.diff.FolderVisualDiffEngine
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderActionExecutor
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderCoordinator
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderLoopGuard
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRuleRepository
import com.danielsapps.suite1337.core.remote.ssh.SshCommandMacroRepository
import com.danielsapps.suite1337.core.remote.ssh.SshKeygenAndVaultManager
import com.danielsapps.suite1337.core.sync.p2p.P2pPeerRepository
import com.danielsapps.suite1337.core.sync.p2p.P2pSyncController
import java.io.File

/**
 * Lazy DI module for Milestone v1.2.0 networking & local automation components:
 * - On-device SSH keygen & saved SSH command macros
 * - Serverless mutual-TLS P2P Folder Sync peers & controller
 * - 2-Folder / Archive Visual Diff engine
 * - Local Watch-Folder automation rules, loop guard, executor & coordinator
 */
internal class AppContainerNetworkAndAutomationWiring(
    private val appContext: Context,
    private val host: AppContainer
) {
    val sshKeygenAndVaultManager: SshKeygenAndVaultManager by lazy {
        SshKeygenAndVaultManager(
            metaFile = File(appContext.filesDir, "ssh_keygen_vault_meta.json"),
            secretVault = host.secretVault
        )
    }

    val sshCommandMacroRepository: SshCommandMacroRepository by lazy {
        SshCommandMacroRepository(
            macrosFile = File(appContext.filesDir, "ssh_command_macros.json")
        )
    }

    val p2pPeerRepository: P2pPeerRepository by lazy {
        P2pPeerRepository(
            peersFile = File(appContext.filesDir, "p2p_sync_peers.json")
        )
    }

    private val p2pSyncControllerLazy = lazy {
        P2pSyncController(
            context = appContext,
            peerRepository = p2pPeerRepository,
            secretVault = host.secretVault,
            providerRegistry = host.syncStorageProviderRegistry
        )
    }
    val p2pSyncController: P2pSyncController get() = p2pSyncControllerLazy.value
    val isP2pSyncControllerInitialized: Boolean get() = p2pSyncControllerLazy.isInitialized()

    val folderVisualDiffEngine: FolderVisualDiffEngine by lazy {
        FolderVisualDiffEngine(
            context = appContext,
            mountRegistry = host.mountRegistry,
            archiveManager = host.archiveManager,
            hashListStore = host.mirroredThumbDbStore.hashListStore
        )
    }

    val watchFolderLoopGuard: WatchFolderLoopGuard by lazy {
        WatchFolderLoopGuard()
    }

    val watchFolderRuleRepository: WatchFolderRuleRepository by lazy {
        WatchFolderRuleRepository(
            storeFile = File(appContext.filesDir, "watch_folder_rules.json")
        )
    }

    val watchFolderActionExecutor: WatchFolderActionExecutor by lazy {
        WatchFolderActionExecutor(
            loopGuard = watchFolderLoopGuard,
            ruleRepository = watchFolderRuleRepository,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }

    private val watchFolderCoordinatorLazy = lazy {
        WatchFolderCoordinator(
            context = appContext,
            ruleRepository = watchFolderRuleRepository,
            loopGuard = watchFolderLoopGuard
        )
    }
    val watchFolderCoordinator: WatchFolderCoordinator get() = watchFolderCoordinatorLazy.value
    val isWatchFolderCoordinatorInitialized: Boolean get() = watchFolderCoordinatorLazy.isInitialized()

    fun hasWatchFolderRulesFile(): Boolean = File(appContext.filesDir, "watch_folder_rules.json").isFile
}
