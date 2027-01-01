package com.danielsapps.suite1337.core.system.appbackup

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.system.appmanager.AppInventoryQueryEngine
import com.danielsapps.suite1337.core.system.appmanager.PackageChangeEventBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Pure-JVM decision policy for auto-archiving installed/updated apps.
 */
object PackageUpdateAutoBackupPolicy {
    fun shouldAutoBackup(
        mode: ApkAutoBackupMode,
        packageName: String,
        installerPackageName: String?,
        isSystemApp: Boolean,
        starredPackages: Set<String>
    ): Boolean {
        val cleanPkg = packageName.trim().lowercase()
        if (cleanPkg.isEmpty()) return false
        return when (mode) {
            ApkAutoBackupMode.OFF -> false
            ApkAutoBackupMode.ALL_USER_APPS -> !isSystemApp
            ApkAutoBackupMode.SIDELOADED_AND_OBTAINIUM -> {
                if (isSystemApp) false
                else AppInventoryQueryEngine.isSideloadedOrObtainium(
                    AppInventoryQueryEngine.classifyInstallSource(installerPackageName, isSystemApp = false)
                )
            }
            ApkAutoBackupMode.STARRED_WATCHLIST ->
                starredPackages.any { it.trim().equals(cleanPkg, ignoreCase = true) }
        }
    }
}

/**
 * Zero-persistent-service receiver reacting to `ACTION_PACKAGE_ADDED`, `ACTION_PACKAGE_REPLACED`,
 * and `ACTION_PACKAGE_REMOVED` (`package` scheme).
 * Emits [PackageChangeEventBus] updates and enqueues a constrained [AppBackupWorker] job when
 * **Auto-Backup Apps on Update** is active.
 */
class PackageUpdateEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pkgName = intent.data?.schemeSpecificPart?.trim().orEmpty()
        if (pkgName.isEmpty()) return

        PackageChangeEventBus.emit(pkgName)

        if (action != Intent.ACTION_PACKAGE_ADDED &&
            action != Intent.ACTION_PACKAGE_REPLACED &&
            action != Intent.ACTION_PACKAGE_REMOVED
        ) return

        val isReplacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        val app = context.applicationContext as? VideoEditorApplication ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val settings = app.container.appSettingsPreferences.awaitLoadedSettings()

                if (settings.isFeatureVisible(AppFeature.PERMISSION_PILOT)) {
                    runCatching {
                        val updatedRecord = if (action == Intent.ACTION_PACKAGE_REMOVED) {
                            null
                        } else {
                            app.container.permissionPilotScanner.scanSingleActivePackage(pkgName)
                        }
                        val event = app.container.permissionWatcherRepository.recordBroadcastChange(
                            action = action,
                            packageName = pkgName,
                            isReplacing = isReplacing,
                            currentRecord = updatedRecord
                        )
                        if (event != null &&
                            event.eventType == com.danielsapps.suite1337.core.system.permissions.PermissionWatcherEventType.UPDATED.name &&
                            event.addedDangerousCount > 0 &&
                            settings.permissionWatcherSilentAlertsEnabled
                        ) {
                            com.danielsapps.suite1337.core.system.permissions.PermissionWatcherSilentAlertNotifier
                                .postDangerousPermissionsAdded(context.applicationContext, event)
                        }
                    }
                }

                if (action == Intent.ACTION_PACKAGE_REMOVED) return@launch
                if (pkgName == context.packageName) return@launch
                if (!settings.isFeatureVisible(AppFeature.APP_MANAGER)) return@launch
                if (settings.apkAutoBackupMode == ApkAutoBackupMode.OFF) return@launch

                val pm = context.packageManager
                val appInfo = runCatching { pm.getApplicationInfo(pkgName, 0) }.getOrNull() ?: return@launch
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val installer = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        pm.getInstallSourceInfo(pkgName).installingPackageName
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstallerPackageName(pkgName)
                    }
                }.getOrNull()

                if (!PackageUpdateAutoBackupPolicy.shouldAutoBackup(
                        mode = settings.apkAutoBackupMode,
                        packageName = pkgName,
                        installerPackageName = installer,
                        isSystemApp = isSystem,
                        starredPackages = settings.apkBackupStarredPackages
                    )
                ) return@launch

                val isRemote = settings.apkBackupMountId != AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID &&
                    !settings.apkBackupMountId.startsWith("local_")
                AppBackupWorkScheduler.enqueueAutoBackupForPackage(
                    context = context.applicationContext,
                    packageName = pkgName,
                    isRemoteDestination = isRemote,
                    requireWifiForRemote = settings.apkBackupRequireWifiForRemote
                )
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        fun syncEnabledState(context: Context, enabled: Boolean) {
            val component = ComponentName(context, PackageUpdateEventReceiver::class.java)
            val newState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    component,
                    newState,
                    PackageManager.DONT_KILL_APP
                )
            }
        }
    }
}
