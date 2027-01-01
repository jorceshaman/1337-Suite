package com.danielsapps.suite1337.core.system.permissions

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.util.Locale

enum class AppProfileKind(@param:StringRes @get:StringRes val labelRes: Int) {
    ACTIVE_PERSONAL(R.string.perm_pilot_profile_active),
    MANAGED_WORK(R.string.perm_pilot_profile_work),
    CLONED_OR_PRIVATE(R.string.perm_pilot_profile_clone)
}

enum class PermissionInstallSource(@param:StringRes @get:StringRes val labelRes: Int) {
    GOOGLE_PLAY(R.string.perm_pilot_source_play),
    FOSS_STORE(R.string.perm_pilot_source_foss),
    OEM_STORE(R.string.perm_pilot_source_oem),
    SIDELOADED(R.string.perm_pilot_source_sideloaded),
    SYSTEM_PREINSTALLED(R.string.perm_pilot_source_system)
}

enum class PermissionCategory(
    @param:StringRes @get:StringRes val labelRes: Int,
    val isSensitiveBucket: Boolean
) {
    CAMERA(R.string.perm_pilot_cat_camera, true),
    LOCATION(R.string.perm_pilot_cat_location, true),
    MICROPHONE(R.string.perm_pilot_cat_microphone, true),
    CONTACTS(R.string.perm_pilot_cat_contacts, true),
    PHONE_AND_MESSAGING(R.string.perm_pilot_cat_phone_sms, true),
    FILES_MEDIA_AND_ALL_FILES(R.string.perm_pilot_cat_files_media, true),
    NEARBY_AND_LOCAL_NETWORK(R.string.perm_pilot_cat_nearby_lan, true),
    NOTIFICATIONS(R.string.perm_pilot_cat_notifications, true),
    SENSORS_AND_ACTIVITY(R.string.perm_pilot_cat_sensors, true),
    CALENDAR(R.string.perm_pilot_cat_calendar, true),
    NETWORK_CONNECTIVITY(R.string.perm_pilot_cat_network, false),
    OTHER_AND_CUSTOM(R.string.perm_pilot_cat_other, false)
}

enum class SpecialAccessKind(
    @param:StringRes @get:StringRes val labelRes: Int,
    val opStr: String?,
    val cliOpName: String?,
    val manifestPermission: String?,
    val isAppOpsToggleable: Boolean
) {
    MANAGE_EXTERNAL_STORAGE(
        labelRes = R.string.perm_pilot_special_all_files,
        opStr = "android:manage_external_storage",
        cliOpName = "MANAGE_EXTERNAL_STORAGE",
        manifestPermission = "android.permission.MANAGE_EXTERNAL_STORAGE",
        isAppOpsToggleable = true
    ),
    SYSTEM_ALERT_WINDOW(
        labelRes = R.string.perm_pilot_special_overlay,
        opStr = "android:system_alert_window",
        cliOpName = "SYSTEM_ALERT_WINDOW",
        manifestPermission = "android.permission.SYSTEM_ALERT_WINDOW",
        isAppOpsToggleable = true
    ),
    REQUEST_INSTALL_PACKAGES(
        labelRes = R.string.perm_pilot_special_install_pkgs,
        opStr = "android:request_install_packages",
        cliOpName = "REQUEST_INSTALL_PACKAGES",
        manifestPermission = "android.permission.REQUEST_INSTALL_PACKAGES",
        isAppOpsToggleable = true
    ),
    GET_USAGE_STATS(
        labelRes = R.string.perm_pilot_special_usage_stats,
        opStr = "android:get_usage_stats",
        cliOpName = "GET_USAGE_STATS",
        manifestPermission = "android.permission.PACKAGE_USAGE_STATS",
        isAppOpsToggleable = true
    ),
    WRITE_SETTINGS(
        labelRes = R.string.perm_pilot_special_write_settings,
        opStr = "android:write_settings",
        cliOpName = "WRITE_SETTINGS",
        manifestPermission = "android.permission.WRITE_SETTINGS",
        isAppOpsToggleable = true
    ),
    PICTURE_IN_PICTURE(
        labelRes = R.string.perm_pilot_special_pip,
        opStr = "android:picture_in_picture",
        cliOpName = "PICTURE_IN_PICTURE",
        manifestPermission = null,
        isAppOpsToggleable = true
    ),
    SCHEDULE_EXACT_ALARM(
        labelRes = R.string.perm_pilot_special_exact_alarm,
        opStr = "android:schedule_exact_alarm",
        cliOpName = "SCHEDULE_EXACT_ALARM",
        manifestPermission = "android.permission.SCHEDULE_EXACT_ALARM",
        isAppOpsToggleable = true
    ),
    ACCESSIBILITY_SERVICE(
        labelRes = R.string.perm_pilot_special_accessibility,
        opStr = null,
        cliOpName = null,
        manifestPermission = "android.permission.BIND_ACCESSIBILITY_SERVICE",
        isAppOpsToggleable = false
    ),
    NOTIFICATION_LISTENER(
        labelRes = R.string.perm_pilot_special_notif_listener,
        opStr = null,
        cliOpName = null,
        manifestPermission = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
        isAppOpsToggleable = false
    ),
    DEVICE_ADMIN(
        labelRes = R.string.perm_pilot_special_device_admin,
        opStr = null,
        cliOpName = null,
        manifestPermission = "android.permission.BIND_DEVICE_ADMIN",
        isAppOpsToggleable = false
    ),
    BATTERY_UNRESTRICTED(
        labelRes = R.string.perm_pilot_special_battery,
        opStr = null,
        cliOpName = null,
        manifestPermission = "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
        isAppOpsToggleable = false
    )
}

enum class SpecialAccessGrantState {
    GRANTED,
    DENIED,
    DEFAULT_OR_UNKNOWN
}

enum class AppOpsModeChoice(
    val cliValue: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ALLOW("allow", R.string.perm_pilot_op_allow),
    IGNORE("ignore", R.string.perm_pilot_op_ignore),
    DEFAULT("default", R.string.perm_pilot_op_default);

    companion object {
        fun fromCliValue(raw: String?): AppOpsModeChoice = when (raw?.trim()?.lowercase(Locale.US)) {
            "allow", "foreground" -> ALLOW
            "ignore", "deny", "errored" -> IGNORE
            else -> DEFAULT
        }
    }
}

enum class PermissionAppFilter(@param:StringRes @get:StringRes val labelRes: Int) {
    ALL(R.string.perm_pilot_filter_all),
    USER(R.string.perm_pilot_filter_user),
    SYSTEM(R.string.perm_pilot_filter_system),
    WORK_PROFILE(R.string.perm_pilot_filter_work),
    CLONED_OR_PRIVATE(R.string.perm_pilot_filter_clone),
    SIDELOADED(R.string.perm_pilot_filter_sideloaded),
    HAS_INTERNET(R.string.perm_pilot_filter_internet),
    BATTERY_UNRESTRICTED(R.string.perm_pilot_filter_battery),
    HAS_SPECIAL_ACCESS(R.string.perm_pilot_filter_special)
}

enum class PermissionAppSort(@param:StringRes @get:StringRes val labelRes: Int) {
    NAME(R.string.perm_pilot_sort_name),
    GRANTED_SENSITIVE_COUNT(R.string.perm_pilot_sort_sensitive),
    LAST_UPDATED(R.string.perm_pilot_sort_updated),
    INSTALL_DATE(R.string.perm_pilot_sort_installed),
    TARGET_SDK(R.string.perm_pilot_sort_target_sdk)
}

enum class OverviewCardKind(@param:StringRes @get:StringRes val labelRes: Int) {
    CAMERA(R.string.perm_pilot_card_camera),
    LOCATION(R.string.perm_pilot_card_location),
    MICROPHONE(R.string.perm_pilot_card_microphone),
    CONTACTS(R.string.perm_pilot_card_contacts),
    ALL_FILES_ACCESS(R.string.perm_pilot_card_all_files),
    SPECIAL_ACCESS(R.string.perm_pilot_card_special_access),
    SHARED_UID_OR_INTERNET(R.string.perm_pilot_card_shared_net),
    BATTERY_UNRESTRICTED(R.string.perm_pilot_card_battery)
}

data class AppRequestedPermission(
    val name: String,
    val category: PermissionCategory,
    val isGranted: Boolean,
    val isDangerous: Boolean,
    val isCustom: Boolean
)

data class AppSpecialAccessEntry(
    val kind: SpecialAccessKind,
    val state: SpecialAccessGrantState,
    val isRequestedOrBound: Boolean,
    val rawModeLabel: String? = null
)

data class AppPermissionRecord(
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val minSdkVersion: Int,
    val targetSdkVersion: Int,
    val isSystemApp: Boolean,
    val profileKind: AppProfileKind,
    val profileUserId: Int,
    val installerPackageName: String?,
    val installSource: PermissionInstallSource,
    val baseApkPath: String,
    val firstInstallTimeMs: Long,
    val lastUpdateTimeMs: Long,
    val uid: Int,
    val sharedUserId: String?,
    val hasInternetPermission: Boolean,
    val hasLocalNetworkPermission: Boolean,
    val usesCleartextTraffic: Boolean,
    val isBatteryUnrestricted: Boolean,
    val primaryCertSha256: String?,
    val requestedPermissions: List<AppRequestedPermission>,
    val specialAccesses: List<AppSpecialAccessEntry>
) {
    val profileKey: String get() = "${profileUserId}:${packageName}"
    val grantedSensitiveCount: Int
        get() = requestedPermissions.count { it.isGranted && it.category.isSensitiveBucket }
    val grantedSpecialAccessCount: Int
        get() = specialAccesses.count { it.state == SpecialAccessGrantState.GRANTED }
    val grantedSensitiveCategories: Set<PermissionCategory>
        get() = requestedPermissions.filter { it.isGranted && it.category.isSensitiveBucket }
            .mapTo(LinkedHashSet()) { it.category }

    fun hasGrantedCategory(category: PermissionCategory): Boolean =
        requestedPermissions.any { it.isGranted && it.category == category }

    fun hasSpecialAccess(kind: SpecialAccessKind): Boolean =
        specialAccesses.any { it.kind == kind && it.state == SpecialAccessGrantState.GRANTED }
}

data class UserSystemCount(
    val userCount: Int = 0,
    val systemCount: Int = 0
) {
    val total: Int get() = userCount + systemCount
}

data class PermissionOverviewStats(
    val deviceModel: String,
    val androidRelease: String,
    val apiLevel: Int,
    val activeProfileCounts: UserSystemCount,
    val profileCounts: Map<AppProfileKind, Int>,
    val installSourceCounts: Map<PermissionInstallSource, Int>,
    val cardCounts: Map<OverviewCardKind, UserSystemCount>
)

data class PermissionCatalogAppRef(
    val profileKey: String,
    val packageName: String,
    val appLabel: String,
    val isSystemApp: Boolean,
    val profileKind: AppProfileKind,
    val isGranted: Boolean
)

data class PermissionCatalogEntry(
    val permissionName: String,
    val category: PermissionCategory,
    val isDangerous: Boolean,
    val isCustom: Boolean,
    val grantedApps: List<PermissionCatalogAppRef>,
    val deniedApps: List<PermissionCatalogAppRef>
) {
    val grantedUserCount: Int get() = grantedApps.count { !it.isSystemApp }
    val grantedSystemCount: Int get() = grantedApps.count { it.isSystemApp }
    val deniedUserCount: Int get() = deniedApps.count { !it.isSystemApp }
    val deniedSystemCount: Int get() = deniedApps.count { it.isSystemApp }
}

data class PermissionCatalogGroup(
    val category: PermissionCategory,
    val entries: List<PermissionCatalogEntry>
)

object PermissionClassifier {
    private val PLAY_INSTALLERS = setOf("com.android.vending")
    private val FOSS_INSTALLERS = setOf(
        "dev.imranr.obtainium",
        "dev.imranr.obtainium.fdroid",
        "org.fdroid.fdroid",
        "org.fdroid.fdroid.privileged",
        "com.looker.droidify",
        "com.machiav3lli.fdroid",
        "org.izzyondroid.app",
        "app.accrescent.client"
    )
    private val OEM_INSTALLERS = setOf(
        "com.sec.android.app.samsungapps",
        "com.amazon.venezia",
        "com.huawei.appmarket",
        "com.xiaomi.mipicks",
        "com.oppo.market",
        "com.heytap.market",
        "com.vivo.appstore",
        "com.oneplus.store"
    )

    private val DANGEROUS_PERMISSIONS = setOf(
        "android.permission.CAMERA",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.RECORD_AUDIO",
        "android.permission.READ_CONTACTS",
        "android.permission.WRITE_CONTACTS",
        "android.permission.GET_ACCOUNTS",
        "android.permission.READ_PHONE_STATE",
        "android.permission.READ_PHONE_NUMBERS",
        "android.permission.CALL_PHONE",
        "android.permission.ANSWER_PHONE_CALLS",
        "android.permission.ADD_VOICEMAIL",
        "android.permission.USE_SIP",
        "android.permission.READ_CALL_LOG",
        "android.permission.WRITE_CALL_LOG",
        "android.permission.PROCESS_OUTGOING_CALLS",
        "android.permission.SEND_SMS",
        "android.permission.RECEIVE_SMS",
        "android.permission.READ_SMS",
        "android.permission.RECEIVE_WAP_PUSH",
        "android.permission.RECEIVE_MMS",
        "android.permission.READ_EXTERNAL_STORAGE",
        "android.permission.WRITE_EXTERNAL_STORAGE",
        "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO",
        "android.permission.READ_MEDIA_AUDIO",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
        "android.permission.ACCESS_MEDIA_LOCATION",
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.NEARBY_WIFI_DEVICES",
        "android.permission.ACCESS_LOCAL_NETWORK",
        "android.permission.UWB_RANGING",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.BODY_SENSORS",
        "android.permission.BODY_SENSORS_BACKGROUND",
        "android.permission.ACTIVITY_RECOGNITION",
        "android.permission.READ_CALENDAR",
        "android.permission.WRITE_CALENDAR",
        "android.permission.ACCEPT_HANDOVER",
        "android.permission.READ_HEALTH_DATA_HISTORY",
        "android.permission.READ_HEALTH_DATA_IN_BACKGROUND"
    )

    fun classifyInstallSource(installerPackageName: String?, isSystemApp: Boolean): PermissionInstallSource {
        if (isSystemApp) return PermissionInstallSource.SYSTEM_PREINSTALLED
        val clean = installerPackageName?.trim()?.lowercase(Locale.US).orEmpty()
        return when {
            clean in PLAY_INSTALLERS -> PermissionInstallSource.GOOGLE_PLAY
            clean in FOSS_INSTALLERS || "obtainium" in clean || "fdroid" in clean || "accrescent" in clean ->
                PermissionInstallSource.FOSS_STORE
            clean in OEM_INSTALLERS -> PermissionInstallSource.OEM_STORE
            else -> PermissionInstallSource.SIDELOADED
        }
    }

    fun isCustomPermission(permissionName: String): Boolean {
        val clean = permissionName.trim()
        return !clean.startsWith("android.permission.") &&
            !clean.startsWith("com.android.") &&
            !clean.startsWith("com.google.android.gms.permission.") &&
            !clean.startsWith("com.google.android.c2dm.permission.")
    }

    fun isDangerousRuntimePermission(permissionName: String): Boolean =
        permissionName.trim() in DANGEROUS_PERMISSIONS

    fun shortPermissionName(permissionName: String): String =
        permissionName.substringAfterLast('.')

    fun classifyCategory(permissionName: String): PermissionCategory {
        val upper = permissionName.uppercase(Locale.US)
        return when {
            upper == "ANDROID.PERMISSION.CAMERA" || upper.endsWith(".CAMERA") -> PermissionCategory.CAMERA
            "LOCATION" in upper && upper != "ANDROID.PERMISSION.ACCESS_MEDIA_LOCATION" -> PermissionCategory.LOCATION
            upper == "ANDROID.PERMISSION.RECORD_AUDIO" || "MICROPHONE" in upper -> PermissionCategory.MICROPHONE
            "CONTACTS" in upper || upper == "ANDROID.PERMISSION.GET_ACCOUNTS" -> PermissionCategory.CONTACTS
            "CALL_LOG" in upper || "PHONE" in upper || "SMS" in upper || "MMS" in upper ||
                "WAP_PUSH" in upper || "VOICEMAIL" in upper || "USE_SIP" in upper ->
                PermissionCategory.PHONE_AND_MESSAGING
            "EXTERNAL_STORAGE" in upper || "READ_MEDIA_" in upper || "ACCESS_MEDIA_LOCATION" in upper ->
                PermissionCategory.FILES_MEDIA_AND_ALL_FILES
            "NEARBY_WIFI_DEVICES" in upper || "BLUETOOTH_SCAN" in upper || "BLUETOOTH_CONNECT" in upper ||
                "BLUETOOTH_ADVERTISE" in upper || "ACCESS_LOCAL_NETWORK" in upper || "UWB_RANGING" in upper ->
                PermissionCategory.NEARBY_AND_LOCAL_NETWORK
            "POST_NOTIFICATIONS" in upper || "NOTIFICATION_LISTENER" in upper ->
                PermissionCategory.NOTIFICATIONS
            "BODY_SENSORS" in upper || "ACTIVITY_RECOGNITION" in upper || "HEALTH_DATA" in upper ->
                PermissionCategory.SENSORS_AND_ACTIVITY
            "CALENDAR" in upper -> PermissionCategory.CALENDAR
            upper == "ANDROID.PERMISSION.INTERNET" || "NETWORK_STATE" in upper ||
                "WIFI_STATE" in upper || "MULTICAST_STATE" in upper ->
                PermissionCategory.NETWORK_CONNECTIVITY
            else -> PermissionCategory.OTHER_AND_CUSTOM
        }
    }
}

object PermissionOverviewAggregator {
    fun aggregate(
        apps: List<AppPermissionRecord>,
        deviceModel: String,
        androidRelease: String,
        apiLevel: Int
    ): PermissionOverviewStats {
        val activeApps = apps.filter { it.profileKind == AppProfileKind.ACTIVE_PERSONAL }
        val activeCounts = countUserSystem(activeApps)

        val profileCounts = AppProfileKind.entries.associateWith { kind ->
            apps.count { it.profileKind == kind }
        }
        val sourceCounts = PermissionInstallSource.entries.associateWith { source ->
            activeApps.count { it.installSource == source }
        }
        val cardCounts = mapOf(
            OverviewCardKind.CAMERA to countUserSystem(activeApps.filter { it.hasGrantedCategory(PermissionCategory.CAMERA) }),
            OverviewCardKind.LOCATION to countUserSystem(activeApps.filter { it.hasGrantedCategory(PermissionCategory.LOCATION) }),
            OverviewCardKind.MICROPHONE to countUserSystem(activeApps.filter { it.hasGrantedCategory(PermissionCategory.MICROPHONE) }),
            OverviewCardKind.CONTACTS to countUserSystem(activeApps.filter { it.hasGrantedCategory(PermissionCategory.CONTACTS) }),
            OverviewCardKind.ALL_FILES_ACCESS to countUserSystem(activeApps.filter { it.hasSpecialAccess(SpecialAccessKind.MANAGE_EXTERNAL_STORAGE) }),
            OverviewCardKind.SPECIAL_ACCESS to countUserSystem(activeApps.filter { app ->
                app.specialAccesses.any { it.kind != SpecialAccessKind.BATTERY_UNRESTRICTED && it.state == SpecialAccessGrantState.GRANTED }
            }),
            OverviewCardKind.SHARED_UID_OR_INTERNET to countUserSystem(activeApps.filter { !it.sharedUserId.isNullOrBlank() || it.hasInternetPermission }),
            OverviewCardKind.BATTERY_UNRESTRICTED to countUserSystem(activeApps.filter { it.isBatteryUnrestricted })
        )
        return PermissionOverviewStats(
            deviceModel = deviceModel.ifBlank { "Android Device" },
            androidRelease = androidRelease.ifBlank { "Unknown" },
            apiLevel = apiLevel,
            activeProfileCounts = activeCounts,
            profileCounts = profileCounts,
            installSourceCounts = sourceCounts,
            cardCounts = cardCounts
        )
    }

    private fun countUserSystem(apps: List<AppPermissionRecord>): UserSystemCount {
        var user = 0
        var system = 0
        for (app in apps) {
            if (app.isSystemApp) system++ else user++
        }
        return UserSystemCount(userCount = user, systemCount = system)
    }
}

object PermissionCatalogBuilder {
    fun buildCatalog(
        apps: List<AppPermissionRecord>,
        query: String = "",
        onlyDangerous: Boolean = false,
        onlyCustom: Boolean = false
    ): List<PermissionCatalogGroup> {
        val needle = query.trim().lowercase(Locale.US)
        val byName = LinkedHashMap<String, MutableList<PermissionCatalogAppRef>>()
        val metaByName = LinkedHashMap<String, Triple<PermissionCategory, Boolean, Boolean>>()

        for (app in apps) {
            for (perm in app.requestedPermissions) {
                if (onlyDangerous && !perm.isDangerous) continue
                if (onlyCustom && !perm.isCustom) continue
                if (needle.isNotEmpty() && !perm.name.lowercase(Locale.US).contains(needle)) continue
                metaByName.putIfAbsent(perm.name, Triple(perm.category, perm.isDangerous, perm.isCustom))
                val refs = byName.getOrPut(perm.name) { mutableListOf() }
                refs += PermissionCatalogAppRef(
                    profileKey = app.profileKey,
                    packageName = app.packageName,
                    appLabel = app.appLabel,
                    isSystemApp = app.isSystemApp,
                    profileKind = app.profileKind,
                    isGranted = perm.isGranted
                )
            }
        }

        val entries = byName.map { (name, refs) ->
            val (cat, isDangerous, isCustom) = metaByName.getValue(name)
            val sortedRefs = refs.sortedWith(compareBy({ it.isSystemApp }, { it.appLabel.lowercase(Locale.US) }, { it.packageName }))
            PermissionCatalogEntry(
                permissionName = name,
                category = cat,
                isDangerous = isDangerous,
                isCustom = isCustom,
                grantedApps = sortedRefs.filter { it.isGranted },
                deniedApps = sortedRefs.filter { !it.isGranted }
            )
        }

        return PermissionCategory.entries.mapNotNull { category ->
            val catEntries = entries.filter { it.category == category }
                .sortedWith(compareByDescending<PermissionCatalogEntry> { it.grantedApps.size }.thenBy { it.permissionName.lowercase(Locale.US) })
            if (catEntries.isEmpty()) null else PermissionCatalogGroup(category = category, entries = catEntries)
        }
    }
}

object PermissionAppsQueryEngine {
    fun filterAndSort(
        apps: List<AppPermissionRecord>,
        query: String,
        filter: PermissionAppFilter,
        sort: PermissionAppSort,
        cardDrillDown: OverviewCardKind? = null,
        sourceDrillDown: PermissionInstallSource? = null,
        profileDrillDown: AppProfileKind? = null
    ): List<AppPermissionRecord> {
        val needle = query.trim().lowercase(Locale.US)
        val filtered = apps.filter { app ->
            val matchesFilter = when (filter) {
                PermissionAppFilter.ALL -> true
                PermissionAppFilter.USER -> !app.isSystemApp
                PermissionAppFilter.SYSTEM -> app.isSystemApp
                PermissionAppFilter.WORK_PROFILE -> app.profileKind == AppProfileKind.MANAGED_WORK
                PermissionAppFilter.CLONED_OR_PRIVATE -> app.profileKind == AppProfileKind.CLONED_OR_PRIVATE
                PermissionAppFilter.SIDELOADED -> app.installSource == PermissionInstallSource.SIDELOADED ||
                    app.installSource == PermissionInstallSource.FOSS_STORE
                PermissionAppFilter.HAS_INTERNET -> app.hasInternetPermission
                PermissionAppFilter.BATTERY_UNRESTRICTED -> app.isBatteryUnrestricted
                PermissionAppFilter.HAS_SPECIAL_ACCESS -> app.specialAccesses.any {
                    it.kind != SpecialAccessKind.BATTERY_UNRESTRICTED && it.state == SpecialAccessGrantState.GRANTED
                }
            }
            if (!matchesFilter) return@filter false
            if (profileDrillDown != null && app.profileKind != profileDrillDown) return@filter false
            if (sourceDrillDown != null && app.installSource != sourceDrillDown) return@filter false
            if (cardDrillDown != null && !matchesCard(app, cardDrillDown)) return@filter false
            if (needle.isEmpty()) return@filter true
            app.appLabel.lowercase(Locale.US).contains(needle) ||
                app.packageName.lowercase(Locale.US).contains(needle) ||
                app.requestedPermissions.any { it.name.lowercase(Locale.US).contains(needle) }
        }
        val comparator = when (sort) {
            PermissionAppSort.NAME -> compareBy<AppPermissionRecord>({ it.appLabel.lowercase(Locale.US) }, { it.packageName })
            PermissionAppSort.GRANTED_SENSITIVE_COUNT -> compareByDescending<AppPermissionRecord> { it.grantedSensitiveCount }
                .thenByDescending { it.grantedSpecialAccessCount }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            PermissionAppSort.LAST_UPDATED -> compareByDescending<AppPermissionRecord> { it.lastUpdateTimeMs }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            PermissionAppSort.INSTALL_DATE -> compareByDescending<AppPermissionRecord> { it.firstInstallTimeMs }
                .thenBy { it.appLabel.lowercase(Locale.US) }
            PermissionAppSort.TARGET_SDK -> compareBy<AppPermissionRecord> { it.targetSdkVersion }
                .thenBy { it.appLabel.lowercase(Locale.US) }
        }
        return filtered.sortedWith(comparator)
    }

    private fun matchesCard(app: AppPermissionRecord, card: OverviewCardKind): Boolean = when (card) {
        OverviewCardKind.CAMERA -> app.hasGrantedCategory(PermissionCategory.CAMERA)
        OverviewCardKind.LOCATION -> app.hasGrantedCategory(PermissionCategory.LOCATION)
        OverviewCardKind.MICROPHONE -> app.hasGrantedCategory(PermissionCategory.MICROPHONE)
        OverviewCardKind.CONTACTS -> app.hasGrantedCategory(PermissionCategory.CONTACTS)
        OverviewCardKind.ALL_FILES_ACCESS -> app.hasSpecialAccess(SpecialAccessKind.MANAGE_EXTERNAL_STORAGE)
        OverviewCardKind.SPECIAL_ACCESS -> app.specialAccesses.any {
            it.kind != SpecialAccessKind.BATTERY_UNRESTRICTED && it.state == SpecialAccessGrantState.GRANTED
        }
        OverviewCardKind.SHARED_UID_OR_INTERNET -> !app.sharedUserId.isNullOrBlank() || app.hasInternetPermission
        OverviewCardKind.BATTERY_UNRESTRICTED -> app.isBatteryUnrestricted
    }
}
