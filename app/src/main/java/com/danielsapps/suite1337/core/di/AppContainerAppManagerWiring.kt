package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupCatalogScanner
import com.danielsapps.suite1337.core.system.appbackup.ApkBatchRestoreInstaller
import com.danielsapps.suite1337.core.system.appbackup.AppBackupCoordinator
import com.danielsapps.suite1337.core.system.appbackup.AppBackupDestinationWriter
import com.danielsapps.suite1337.core.system.appmanager.AppPrivilegedActionsController
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppInventoryRepository
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditExporter
import com.danielsapps.suite1337.core.system.permissions.PermissionPilotScanner
import com.danielsapps.suite1337.core.system.permissions.PermissionPrivilegedController
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherRepository
import com.danielsapps.suite1337.core.system.permissions.RoomPermissionWatcherStore
import com.danielsapps.suite1337.core.system.openwith.SmartOpenAliasController
import com.danielsapps.suite1337.core.system.openwith.SmartOpenRulesRepository
import com.danielsapps.suite1337.core.system.openwith.VerifiedAppLinksController
import com.danielsapps.suite1337.core.system.maid.AndroidApkArchiveVersionInspector
import com.danielsapps.suite1337.core.system.maid.AndroidInstalledPackageProvider
import com.danielsapps.suite1337.core.system.maid.AppCacheCleanerEngine
import com.danielsapps.suite1337.core.system.maid.CorpseFinderScanner
import com.danielsapps.suite1337.core.system.maid.SqliteVacuumOptimizer
import com.danielsapps.suite1337.core.system.maid.SystemFilterCleanerEngine
import com.danielsapps.suite1337.core.system.maid.SystemMaidConfigRepository

/** Lazy DI wiring for App Manager, Installed-App APK/APKS/XAPK Backup, Catalog & Batch Restore. */
internal class AppContainerAppManagerWiring(
    private val appContext: Context,
    private val host: AppContainer
) {
    val installedAppInventoryRepository: InstalledAppInventoryRepository by lazy {
        InstalledAppInventoryRepository(appContext)
    }

    val appPrivilegedActionsController: AppPrivilegedActionsController by lazy {
        AppPrivilegedActionsController(
            context = appContext,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val appBackupDestinationWriter: AppBackupDestinationWriter by lazy {
        AppBackupDestinationWriter(
            mountRegistry = host.mountRegistry,
            hashListStoreProvider = {
                if (host.isRemoteStorageCoordinatorInitialized) {
                    host.remoteStorageCoordinator.mirroredThumbDbStore.hashListStore
                } else {
                    null
                }
            }
        )
    }

    val apkBackupCatalogScanner: ApkBackupCatalogScanner by lazy {
        ApkBackupCatalogScanner(destinationWriter = appBackupDestinationWriter)
    }

    val appBackupCoordinator: AppBackupCoordinator by lazy {
        AppBackupCoordinator(
            context = appContext,
            inventoryRepository = installedAppInventoryRepository,
            destinationWriter = appBackupDestinationWriter,
            catalogScanner = apkBackupCatalogScanner,
            settingsPreferences = host.appSettingsPreferences,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            notificationController = host.editConversionNotificationController,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val apkBatchRestoreInstaller: ApkBatchRestoreInstaller by lazy {
        ApkBatchRestoreInstaller(
            context = appContext,
            destinationWriter = appBackupDestinationWriter,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val permissionPilotScanner: PermissionPilotScanner by lazy {
        PermissionPilotScanner(appContext)
    }

    val permissionPrivilegedController: PermissionPrivilegedController by lazy {
        PermissionPrivilegedController(
            context = appContext,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val permissionWatcherRepository: PermissionWatcherRepository by lazy {
        PermissionWatcherRepository(
            store = RoomPermissionWatcherStore(host.appDatabase.permissionWatcherDao())
        )
    }

    val permissionAuditExporter: PermissionAuditExporter by lazy {
        PermissionAuditExporter(
            context = appContext,
            exportDestinationManager = host.exportDestinationManager
        )
    }

    private val smartOpenRulesRepositoryLazy = lazy {
        SmartOpenRulesRepository(appContext)
    }
    val smartOpenRulesRepository: SmartOpenRulesRepository get() = smartOpenRulesRepositoryLazy.value
    val isSmartOpenRulesRepositoryInitialized: Boolean get() = smartOpenRulesRepositoryLazy.isInitialized()

    val smartOpenAliasController: SmartOpenAliasController by lazy {
        SmartOpenAliasController(appContext)
    }

    val verifiedAppLinksController: VerifiedAppLinksController by lazy {
        VerifiedAppLinksController(
            context = appContext,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val systemMaidConfigRepository: SystemMaidConfigRepository by lazy {
        SystemMaidConfigRepository(appContext)
    }

    val corpseFinderScanner: CorpseFinderScanner by lazy {
        CorpseFinderScanner(
            packageProvider = AndroidInstalledPackageProvider(appContext),
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val appCacheCleanerEngine: AppCacheCleanerEngine by lazy {
        AppCacheCleanerEngine(
            context = appContext,
            shizukuProvider = { if (host.aiAndSync.isShizukuPrivilegeManagerInitialized) host.shizukuPrivilegeManager else null },
            isShizukuInitialized = { host.aiAndSync.isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    val systemFilterCleanerEngine: SystemFilterCleanerEngine by lazy {
        SystemFilterCleanerEngine(apkInspector = AndroidApkArchiveVersionInspector(appContext))
    }

    val sqliteVacuumOptimizer: SqliteVacuumOptimizer by lazy {
        SqliteVacuumOptimizer(
            context = appContext,
            rootProvider = { if (host.aiAndSync.isRootPrivilegeManagerInitialized) host.rootPrivilegeManager else null },
            isRootInitialized = { host.aiAndSync.isRootPrivilegeManagerInitialized }
        )
    }

    private val notepadSessionManagerLazy = lazy {
        com.danielsapps.suite1337.core.explorer.texteditor.NotepadSessionManager(
            sessionsDir = java.io.File(appContext.filesDir, "notepad_sessions"),
            secretVault = host.secretVault
        )
    }
    val notepadSessionManager: com.danielsapps.suite1337.core.explorer.texteditor.NotepadSessionManager
        get() = notepadSessionManagerLazy.value
    val isNotepadSessionManagerInitialized: Boolean get() = notepadSessionManagerLazy.isInitialized()
}
