package com.danielsapps.suite1337.core.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep
import com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions
import java.util.Locale

internal object AppBackupSettingsKeys {
    val keyMountId = stringPreferencesKey("apk_backup_mount_id")
    val keyFolderPath = stringPreferencesKey("apk_backup_folder_path")
    val keyFolderLabel = stringPreferencesKey("apk_backup_folder_label")
    val keyFolderLayout = stringPreferencesKey("apk_backup_folder_layout")
    val keyAutoBackupMode = stringPreferencesKey("apk_auto_backup_mode")
    val keyVersionsToKeep = stringPreferencesKey("apk_backup_versions_to_keep")
    val keyIncludeObb = booleanPreferencesKey("apk_backup_include_obb")
    val keyIncludeExternalData = booleanPreferencesKey("apk_backup_include_external_data")
    val keyIncludeRootData = booleanPreferencesKey("apk_backup_include_root_data")
    val keyRequireWifiForRemote = booleanPreferencesKey("apk_backup_require_wifi_for_remote")
    val keyStarredPackages = stringSetPreferencesKey("apk_backup_starred_packages")
    val keyPermissionWatcherSilentAlerts = booleanPreferencesKey("permission_watcher_silent_alerts")
}

internal object AppSettingsAppBackupCodec {
    fun applyFromPrefs(prefs: Preferences, settings: AppSettings): AppSettings =
        settings.copy(
            apkBackupMountId = prefs[AppBackupSettingsKeys.keyMountId]
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?: AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID,
            apkBackupFolderPath = prefs[AppBackupSettingsKeys.keyFolderPath]
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?: AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH,
            apkBackupFolderLabel = prefs[AppBackupSettingsKeys.keyFolderLabel].orEmpty().trim(),
            apkBackupFolderLayout = ApkBackupFolderLayout.fromStored(prefs[AppBackupSettingsKeys.keyFolderLayout]),
            apkAutoBackupMode = ApkAutoBackupMode.fromStored(prefs[AppBackupSettingsKeys.keyAutoBackupMode]),
            apkBackupVersionsToKeep = ApkBackupVersionsToKeep.fromStored(prefs[AppBackupSettingsKeys.keyVersionsToKeep]),
            apkBackupIncludeObb = prefs[AppBackupSettingsKeys.keyIncludeObb] ?: false,
            apkBackupIncludeExternalData = prefs[AppBackupSettingsKeys.keyIncludeExternalData] ?: false,
            apkBackupIncludeRootData = prefs[AppBackupSettingsKeys.keyIncludeRootData] ?: false,
            apkBackupRequireWifiForRemote = prefs[AppBackupSettingsKeys.keyRequireWifiForRemote] ?: true,
            apkBackupStarredPackages = prefs[AppBackupSettingsKeys.keyStarredPackages]
                ?.mapNotNull { it.trim().lowercase(Locale.US).takeIf { p -> p.isNotEmpty() } }
                ?.toSet()
                .orEmpty(),
            permissionWatcherSilentAlertsEnabled = prefs[AppBackupSettingsKeys.keyPermissionWatcherSilentAlerts] ?: false
        )

    fun writeToPrefs(
        prefs: MutablePreferences,
        restored: AppSettings,
        existingStarred: Set<String>,
        mergeCollections: Boolean
    ) {
        prefs[AppBackupSettingsKeys.keyMountId] = restored.apkBackupMountId
            .trim().ifBlank { AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID }
        prefs[AppBackupSettingsKeys.keyFolderPath] = restored.apkBackupFolderPath
            .trim().ifBlank { AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH }
        prefs[AppBackupSettingsKeys.keyFolderLabel] = restored.apkBackupFolderLabel.trim()
        prefs[AppBackupSettingsKeys.keyFolderLayout] = restored.apkBackupFolderLayout.name
        prefs[AppBackupSettingsKeys.keyAutoBackupMode] = restored.apkAutoBackupMode.name
        prefs[AppBackupSettingsKeys.keyVersionsToKeep] = restored.apkBackupVersionsToKeep.name
        prefs[AppBackupSettingsKeys.keyIncludeObb] = restored.apkBackupIncludeObb
        prefs[AppBackupSettingsKeys.keyIncludeExternalData] = restored.apkBackupIncludeExternalData
        prefs[AppBackupSettingsKeys.keyIncludeRootData] = restored.apkBackupIncludeRootData
        prefs[AppBackupSettingsKeys.keyRequireWifiForRemote] = restored.apkBackupRequireWifiForRemote
        val cleanIncoming = restored.apkBackupStarredPackages
            .mapNotNull { it.trim().lowercase(Locale.US).takeIf { p -> p.isNotEmpty() } }
            .toSet()
        prefs[AppBackupSettingsKeys.keyStarredPackages] =
            if (mergeCollections) existingStarred + cleanIncoming else cleanIncoming
        prefs[AppBackupSettingsKeys.keyPermissionWatcherSilentAlerts] = restored.permissionWatcherSilentAlertsEnabled
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupDestinationImpl(
    mountId: String,
    folderPath: String,
    folderLabel: String
) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyMountId] = mountId.trim().ifBlank { AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID }
        prefs[AppBackupSettingsKeys.keyFolderPath] = folderPath.trim().ifBlank { AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH }
        prefs[AppBackupSettingsKeys.keyFolderLabel] = folderLabel.trim()
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupFolderLayoutImpl(layout: ApkBackupFolderLayout) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyFolderLayout] = layout.name
    }
}

internal suspend fun AppSettingsPreferences.setApkAutoBackupModeImpl(mode: ApkAutoBackupMode) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyAutoBackupMode] = mode.name
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupVersionsToKeepImpl(keep: ApkBackupVersionsToKeep) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyVersionsToKeep] = keep.name
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupIncludeObbImpl(include: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyIncludeObb] = include
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupIncludeExternalDataImpl(include: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyIncludeExternalData] = include
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupIncludeRootDataImpl(include: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyIncludeRootData] = include
    }
}

internal suspend fun AppSettingsPreferences.setApkBackupRequireWifiForRemoteImpl(requireWifi: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyRequireWifiForRemote] = requireWifi
    }
}

internal suspend fun AppSettingsPreferences.toggleApkBackupStarredPackageImpl(packageName: String) {
    val clean = packageName.trim().lowercase(Locale.US)
    if (clean.isEmpty()) return
    context.appSettingsDataStore.edit { prefs ->
        val current = prefs[AppBackupSettingsKeys.keyStarredPackages].orEmpty()
            .mapTo(LinkedHashSet()) { it.trim().lowercase(Locale.US) }
        if (!current.add(clean)) current.remove(clean)
        prefs[AppBackupSettingsKeys.keyStarredPackages] = current
    }
}

internal suspend fun AppSettingsPreferences.setPermissionWatcherSilentAlertsEnabledImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppBackupSettingsKeys.keyPermissionWatcherSilentAlerts] = enabled
    }
}
