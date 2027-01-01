package com.danielsapps.suite1337.core.system.permissions

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.danielsapps.suite1337.core.explorer.viewers.ApkCertificateFormatter
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Multi-profile package, runtime permission, `AppOpsManager` special-access, network/identity,
 * and signing-cert scanner running strictly on `Dispatchers.IO` with bounded memory.
 */
class PermissionPilotScanner(context: Context) {

    private val appContext = context.applicationContext
    private val pm: PackageManager get() = appContext.packageManager

    suspend fun scanAllProfiles(): List<AppPermissionRecord> = withContext(Dispatchers.IO) {
        val specialContext = snapshotSystemSpecialAccess()
        val myHandle = Process.myUserHandle()
        val myUserId = extractUserId(myHandle)
        val records = mutableListOf<AppPermissionRecord>()
        val seenKeys = HashSet<String>()

        val activePackages = loadActivePackagesSafe()
        for (pkgInfo in activePackages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            val rec = buildRecord(
                pkgInfo = pkgInfo,
                appInfo = appInfo,
                profileKind = AppProfileKind.ACTIVE_PERSONAL,
                profileUserId = myUserId,
                specialContext = specialContext
            )
            if (seenKeys.add(rec.profileKey)) {
                records += rec
            }
        }

        val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
        val launcherApps = appContext.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
        if (userManager != null && launcherApps != null) {
            val profiles = runCatching { userManager.userProfiles }.getOrDefault(emptyList())
            for (handle in profiles) {
                if (handle == myHandle) continue
                val userId = extractUserId(handle)
                val profileKind = classifyProfileKind(userManager, launcherApps, handle)
                val activities = runCatching { launcherApps.getActivityList(null, handle) }.getOrDefault(emptyList())
                for (act in activities) {
                    val appInfo = act.applicationInfo ?: continue
                    val pkgName = appInfo.packageName ?: continue
                    val key = "${userId}:$pkgName"
                    if (!seenKeys.add(key)) continue
                    val archivePkgInfo = readArchivePackageInfoSafe(appInfo.publicSourceDir ?: appInfo.sourceDir)
                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    val label = runCatching { act.label?.toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkgName
                    val requestedNames = archivePkgInfo?.requestedPermissions?.toList().orEmpty()
                    val perms = requestedNames.map { permName ->
                        AppRequestedPermission(
                            name = permName,
                            category = PermissionClassifier.classifyCategory(permName),
                            isGranted = false,
                            isDangerous = PermissionClassifier.isDangerousRuntimePermission(permName),
                            isCustom = PermissionClassifier.isCustomPermission(permName)
                        )
                    }.sortedWith(compareByDescending<AppRequestedPermission> { it.isDangerous }.thenBy { it.name })
                    val permSet = requestedNames.toHashSet()
                    val installer = resolveInstallerPackage(pkgName)
                    val specialEntries = SpecialAccessKind.entries.map { kind ->
                        AppSpecialAccessEntry(
                            kind = kind,
                            state = SpecialAccessGrantState.DEFAULT_OR_UNKNOWN,
                            isRequestedOrBound = kind.manifestPermission != null && kind.manifestPermission in permSet
                        )
                    }
                    records += AppPermissionRecord(
                        packageName = pkgName,
                        appLabel = label,
                        versionName = archivePkgInfo?.versionName.orEmpty().ifBlank { "N/A" },
                        versionCode = archivePkgInfo?.longVersionCode ?: 0L,
                        minSdkVersion = appInfo.minSdkVersion,
                        targetSdkVersion = appInfo.targetSdkVersion,
                        isSystemApp = isSystem,
                        profileKind = profileKind,
                        profileUserId = userId,
                        installerPackageName = installer,
                        installSource = PermissionClassifier.classifyInstallSource(installer, isSystem),
                        baseApkPath = appInfo.publicSourceDir ?: appInfo.sourceDir.orEmpty(),
                        firstInstallTimeMs = archivePkgInfo?.firstInstallTime ?: 0L,
                        lastUpdateTimeMs = archivePkgInfo?.lastUpdateTime ?: 0L,
                        uid = appInfo.uid,
                        sharedUserId = archivePkgInfo?.sharedUserId,
                        hasInternetPermission = INTERNET_PERM in permSet,
                        hasLocalNetworkPermission = LOCAL_NETWORK_PERM in permSet,
                        usesCleartextTraffic = (appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0,
                        isBatteryUnrestricted = false,
                        primaryCertSha256 = archivePkgInfo?.let(::extractPrimaryCertSha256),
                        requestedPermissions = perms,
                        specialAccesses = specialEntries
                    )
                }
            }
        }
        records.sortedWith(compareBy({ it.profileKind.ordinal }, { it.appLabel.lowercase(Locale.US) }, { it.packageName }))
    }

    suspend fun scanSingleActivePackage(packageName: String): AppPermissionRecord? = withContext(Dispatchers.IO) {
        val pkgInfo = querySinglePackageInfo(packageName) ?: return@withContext null
        val appInfo = pkgInfo.applicationInfo ?: return@withContext null
        val specialContext = snapshotSystemSpecialAccess()
        buildRecord(
            pkgInfo = pkgInfo,
            appInfo = appInfo,
            profileKind = AppProfileKind.ACTIVE_PERSONAL,
            profileUserId = extractUserId(Process.myUserHandle()),
            specialContext = specialContext
        )
    }

    fun loadAppIconBitmap(packageName: String, maxSizePx: Int = 96): Bitmap? = runCatching {
        val drawable = pm.getApplicationIcon(packageName)
        drawableToBitmap(drawable, maxSizePx)
    }.getOrNull()

    fun deviceSummary(): Triple<String, String, Int> = Triple(
        "${Build.MANUFACTURER.replaceFirstChar { it.titlecase(Locale.US) }} ${Build.MODEL}".trim(),
        Build.VERSION.RELEASE.orEmpty(),
        Build.VERSION.SDK_INT
    )

    private fun buildRecord(
        pkgInfo: PackageInfo,
        appInfo: ApplicationInfo,
        profileKind: AppProfileKind,
        profileUserId: Int,
        specialContext: SystemSpecialAccessSnapshot
    ): AppPermissionRecord {
        val pkgName = pkgInfo.packageName
        val reqNames = pkgInfo.requestedPermissions.orEmpty()
        val reqFlags = pkgInfo.requestedPermissionsFlags ?: IntArray(0)
        val perms = ArrayList<AppRequestedPermission>(reqNames.size)
        val requestedSet = HashSet<String>(reqNames.size)
        for (i in reqNames.indices) {
            val name = reqNames[i] ?: continue
            requestedSet += name
            val granted = i < reqFlags.size && (reqFlags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
            perms += AppRequestedPermission(
                name = name,
                category = PermissionClassifier.classifyCategory(name),
                isGranted = granted,
                isDangerous = PermissionClassifier.isDangerousRuntimePermission(name),
                isCustom = PermissionClassifier.isCustomPermission(name)
            )
        }
        perms.sortWith(compareByDescending<AppRequestedPermission> { it.isGranted }.thenByDescending { it.isDangerous }.thenBy { it.name })

        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        val installer = resolveInstallerPackage(pkgName)
        val label = runCatching { pm.getApplicationLabel(appInfo).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: pkgName
        val isBatteryIgnored = runCatching {
            specialContext.powerManager?.isIgnoringBatteryOptimizations(pkgName) == true
        }.getOrDefault(false)

        val specialEntries = SpecialAccessKind.entries.map { kind ->
            evaluateSpecialAccess(kind, pkgName, appInfo.uid, requestedSet, isBatteryIgnored, specialContext)
        }
        return AppPermissionRecord(
            packageName = pkgName,
            appLabel = label,
            versionName = pkgInfo.versionName.orEmpty().ifBlank { "N/A" },
            versionCode = pkgInfo.longVersionCode,
            minSdkVersion = appInfo.minSdkVersion,
            targetSdkVersion = appInfo.targetSdkVersion,
            isSystemApp = isSystem,
            profileKind = profileKind,
            profileUserId = profileUserId,
            installerPackageName = installer,
            installSource = PermissionClassifier.classifyInstallSource(installer, isSystem),
            baseApkPath = appInfo.publicSourceDir ?: appInfo.sourceDir.orEmpty(),
            firstInstallTimeMs = pkgInfo.firstInstallTime,
            lastUpdateTimeMs = pkgInfo.lastUpdateTime,
            uid = appInfo.uid,
            sharedUserId = pkgInfo.sharedUserId,
            hasInternetPermission = INTERNET_PERM in requestedSet,
            hasLocalNetworkPermission = LOCAL_NETWORK_PERM in requestedSet,
            usesCleartextTraffic = (appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC) != 0,
            isBatteryUnrestricted = isBatteryIgnored,
            primaryCertSha256 = extractPrimaryCertSha256(pkgInfo),
            requestedPermissions = perms,
            specialAccesses = specialEntries
        )
    }

    private fun evaluateSpecialAccess(
        kind: SpecialAccessKind,
        packageName: String,
        uid: Int,
        requestedSet: Set<String>,
        isBatteryIgnored: Boolean,
        ctx: SystemSpecialAccessSnapshot
    ): AppSpecialAccessEntry {
        val isRequested = kind.manifestPermission == null || kind.manifestPermission in requestedSet
        val (state, rawMode) = when (kind) {
            SpecialAccessKind.BATTERY_UNRESTRICTED ->
                (if (isBatteryIgnored) SpecialAccessGrantState.GRANTED else SpecialAccessGrantState.DENIED) to null
            SpecialAccessKind.ACCESSIBILITY_SERVICE -> {
                val active = packageName in ctx.accessibilityPackages
                (if (active) SpecialAccessGrantState.GRANTED else if (isRequested) SpecialAccessGrantState.DENIED else SpecialAccessGrantState.DEFAULT_OR_UNKNOWN) to null
            }
            SpecialAccessKind.NOTIFICATION_LISTENER -> {
                val active = packageName in ctx.notificationListenerPackages
                (if (active) SpecialAccessGrantState.GRANTED else if (isRequested) SpecialAccessGrantState.DENIED else SpecialAccessGrantState.DEFAULT_OR_UNKNOWN) to null
            }
            SpecialAccessKind.DEVICE_ADMIN -> {
                val active = packageName in ctx.deviceAdminPackages
                (if (active) SpecialAccessGrantState.GRANTED else if (isRequested) SpecialAccessGrantState.DENIED else SpecialAccessGrantState.DEFAULT_OR_UNKNOWN) to null
            }
            else -> checkAppOpSafe(ctx.appOpsManager, kind.opStr, uid, packageName)
        }
        return AppSpecialAccessEntry(kind = kind, state = state, isRequestedOrBound = isRequested, rawModeLabel = rawMode)
    }

    private fun checkAppOpSafe(
        appOps: AppOpsManager?,
        opStr: String?,
        uid: Int,
        packageName: String
    ): Pair<SpecialAccessGrantState, String?> {
        if (appOps == null || opStr.isNullOrBlank()) return SpecialAccessGrantState.DEFAULT_OR_UNKNOWN to null
        return runCatching {
            @Suppress("DEPRECATION")
            val mode = appOps.unsafeCheckOpNoThrow(opStr, uid, packageName)
            when (mode) {
                AppOpsManager.MODE_ALLOWED -> SpecialAccessGrantState.GRANTED to "allow"
                AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> SpecialAccessGrantState.DENIED to "ignore"
                AppOpsManager.MODE_DEFAULT -> SpecialAccessGrantState.DEFAULT_OR_UNKNOWN to "default"
                else -> SpecialAccessGrantState.DEFAULT_OR_UNKNOWN to "mode:$mode"
            }
        }.getOrDefault(SpecialAccessGrantState.DEFAULT_OR_UNKNOWN to null)
    }

    private fun loadActivePackagesSafe(): List<PackageInfo> {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
        val bulk = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(flags)
            }
        }.getOrNull()
        if (!bulk.isNullOrEmpty()) return bulk

        val apps = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())
        return apps.mapNotNull { info -> querySinglePackageInfo(info.packageName) }
    }

    private fun querySinglePackageInfo(packageName: String): PackageInfo? = runCatching {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, flags)
        }
    }.getOrNull()

    private fun readArchivePackageInfoSafe(apkPath: String?): PackageInfo? {
        if (apkPath.isNullOrBlank() || !File(apkPath).isFile) return null
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkPath, flags)
            }
        }.getOrNull()
    }

    private fun resolveInstallerPackage(packageName: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    }.getOrNull()

    private fun extractPrimaryCertSha256(pkgInfo: PackageInfo): String? {
        val signingInfo = pkgInfo.signingInfo ?: return null
        val sig = signingInfo.apkContentsSigners?.firstOrNull()
            ?: signingInfo.signingCertificateHistory?.firstOrNull()
            ?: return null
        return runCatching {
            ApkCertificateFormatter.parseCertificates(sig.toByteArray()).firstOrNull()?.sha256
        }.getOrNull()
    }

    private fun classifyProfileKind(
        userManager: UserManager,
        launcherApps: LauncherApps,
        handle: UserHandle
    ): AppProfileKind {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val type = runCatching { launcherApps.getLauncherUserInfo(handle)?.userType }.getOrNull()
            return when (type) {
                UserManager.USER_TYPE_PROFILE_MANAGED -> AppProfileKind.MANAGED_WORK
                UserManager.USER_TYPE_PROFILE_CLONE, UserManager.USER_TYPE_PROFILE_PRIVATE -> AppProfileKind.CLONED_OR_PRIVATE
                else -> AppProfileKind.CLONED_OR_PRIVATE
            }
        }
        val isManaged = runCatching {
            val m = UserManager::class.java.getMethod("isManagedProfile", Int::class.javaPrimitiveType)
            m.invoke(userManager, extractUserId(handle)) as? Boolean == true
        }.getOrDefault(false)
        return if (isManaged) AppProfileKind.MANAGED_WORK else AppProfileKind.CLONED_OR_PRIVATE
    }

    private fun extractUserId(handle: UserHandle): Int = runCatching {
        val m = UserHandle::class.java.getMethod("getIdentifier")
        (m.invoke(handle) as? Int) ?: 0
    }.getOrDefault(handle.hashCode().coerceAtLeast(0))

    private fun snapshotSystemSpecialAccess(): SystemSpecialAccessSnapshot {
        val appOps = appContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        val power = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val accMgr = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val dpm = appContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

        val accPkgs = runCatching {
            accMgr?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.mapNotNull { it.resolveInfo?.serviceInfo?.packageName }
                ?.toSet().orEmpty()
        }.getOrDefault(emptySet())

        val notifRaw = runCatching {
            Settings.Secure.getString(appContext.contentResolver, "enabled_notification_listeners")
        }.getOrNull().orEmpty()
        val notifPkgs = notifRaw.split(':')
            .mapNotNull { it.substringBefore('/').trim().takeIf { p -> p.isNotEmpty() } }
            .toSet()

        val adminPkgs = runCatching {
            dpm?.activeAdmins?.mapNotNull { it.packageName }?.toSet().orEmpty()
        }.getOrDefault(emptySet())

        return SystemSpecialAccessSnapshot(appOps, power, accPkgs, notifPkgs, adminPkgs)
    }

    private fun drawableToBitmap(drawable: Drawable, maxSizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null &&
            drawable.bitmap.width <= maxSizePx && drawable.bitmap.height <= maxSizePx
        ) {
            return drawable.bitmap
        }
        val w = drawable.intrinsicWidth.coerceIn(48, maxSizePx)
        val h = drawable.intrinsicHeight.coerceIn(48, maxSizePx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp
    }

    private data class SystemSpecialAccessSnapshot(
        val appOpsManager: AppOpsManager?,
        val powerManager: PowerManager?,
        val accessibilityPackages: Set<String>,
        val notificationListenerPackages: Set<String>,
        val deviceAdminPackages: Set<String>
    )

    companion object {
        private const val INTERNET_PERM = "android.permission.INTERNET"
        private const val LOCAL_NETWORK_PERM = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
