package com.danielsapps.suite1337.core.system.permissions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.system.appmanager.AppPrivilegedActionsController
import com.danielsapps.suite1337.core.system.appmanager.PackageChangeEventBus
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface PermissionActionOutcome {
    data class Succeeded(val message: UiText) : PermissionActionOutcome
    data class Failed(val error: UiText) : PermissionActionOutcome
}

/**
 * Shizuku / Root runtime permission (`pm grant` / `pm revoke`) and `appops set` controller
 * with strict regex/allowlist validation and System Settings fallback intents on stock devices.
 */
class PermissionPrivilegedController(
    context: Context,
    private val shizukuProvider: () -> ShizukuPrivilegeManager?,
    private val isShizukuInitialized: () -> Boolean,
    private val rootProvider: () -> RootPrivilegeManager?,
    private val isRootInitialized: () -> Boolean
) {
    private val appContext = context.applicationContext

    fun detectBackend(): PrivilegedControlBackend {
        if (isRootInitialized() && rootProvider()?.status?.value == RootStatus.GRANTED) {
            return PrivilegedControlBackend.ROOT
        }
        if (isShizukuInitialized() && shizukuProvider()?.isActivelyAuthorized == true) {
            return PrivilegedControlBackend.SHIZUKU
        }
        return PrivilegedControlBackend.STOCK_UNPRIVILEGED
    }

    suspend fun setRuntimePermission(
        packageName: String,
        permissionName: String,
        grant: Boolean,
        userId: Int = 0
    ): PermissionActionOutcome = withContext(Dispatchers.IO) {
        if (!AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(packageName) ||
            !PERMISSION_NAME_REGEX.matches(permissionName) ||
            userId < 0
        ) {
            return@withContext PermissionActionOutcome.Failed(
                UiText.StringResource(R.string.perm_pilot_err_invalid_perm)
            )
        }
        val verb = if (grant) "grant" else "revoke"
        val shortName = PermissionClassifier.shortPermissionName(permissionName)
        when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> executeRoot(
                command = "pm $verb --user $userId $packageName $permissionName",
                packageName = packageName,
                shortTarget = shortName
            )
            PrivilegedControlBackend.SHIZUKU -> executeShizuku(
                action = verb,
                packageName = packageName,
                target = permissionName,
                mode = "",
                userId = userId,
                shortTarget = shortName
            )
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> PermissionActionOutcome.Failed(
                UiText.StringResource(R.string.perm_pilot_err_backend_unavailable)
            )
        }
    }

    suspend fun setSpecialAccessOp(
        packageName: String,
        kind: SpecialAccessKind,
        mode: AppOpsModeChoice,
        userId: Int = 0
    ): PermissionActionOutcome = withContext(Dispatchers.IO) {
        val opName = kind.cliOpName
        if (!kind.isAppOpsToggleable || opName.isNullOrBlank() ||
            !AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(packageName) ||
            userId < 0
        ) {
            return@withContext PermissionActionOutcome.Failed(
                UiText.StringResource(R.string.perm_pilot_err_invalid_perm)
            )
        }
        when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> executeRoot(
                command = "appops set --user $userId $packageName $opName ${mode.cliValue}",
                packageName = packageName,
                shortTarget = opName
            )
            PrivilegedControlBackend.SHIZUKU -> executeShizuku(
                action = "appops-set",
                packageName = packageName,
                target = opName,
                mode = mode.cliValue,
                userId = userId,
                shortTarget = opName
            )
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> PermissionActionOutcome.Failed(
                UiText.StringResource(R.string.perm_pilot_err_backend_unavailable)
            )
        }
    }

    suspend fun queryLiveAppOpsModes(
        packageName: String,
        userId: Int = 0
    ): Map<SpecialAccessKind, AppOpsModeChoice> = withContext(Dispatchers.IO) {
        if (!AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(packageName) || userId < 0) {
            return@withContext emptyMap()
        }
        val stdout = when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> runCatching {
                val res = rootProvider()?.daemon?.execute("appops get --user $userId $packageName")
                if (res?.isSuccess == true) res.stdoutText else ""
            }.getOrDefault("")
            PrivilegedControlBackend.SHIZUKU ->
                shizukuProvider()?.runPermissionCommand("appops-get", packageName, "", "", userId)?.getOrDefault("").orEmpty()
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> ""
        }
        parseAppOpsGetOutput(stdout)
    }

    fun buildAppDetailsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun buildSpecialAccessIntent(packageName: String, kind: SpecialAccessKind): Intent {
        val pkgUri = Uri.fromParts("package", packageName, null)
        val candidates = when (kind) {
            SpecialAccessKind.MANAGE_EXTERNAL_STORAGE -> listOf(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkgUri),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            )
            SpecialAccessKind.SYSTEM_ALERT_WINDOW -> listOf(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            )
            SpecialAccessKind.REQUEST_INSTALL_PACKAGES -> listOf(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
            )
            SpecialAccessKind.GET_USAGE_STATS -> listOf(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, pkgUri),
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            )
            SpecialAccessKind.WRITE_SETTINGS -> listOf(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri)
            )
            SpecialAccessKind.PICTURE_IN_PICTURE -> listOf(
                Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", pkgUri)
            )
            SpecialAccessKind.SCHEDULE_EXACT_ALARM -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkgUri))
            } else emptyList()
            SpecialAccessKind.ACCESSIBILITY_SERVICE -> listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            SpecialAccessKind.NOTIFICATION_LISTENER -> listOf(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            SpecialAccessKind.DEVICE_ADMIN -> listOf(Intent(Settings.ACTION_SECURITY_SETTINGS))
            SpecialAccessKind.BATTERY_UNRESTRICTED -> listOf(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        }
        val pm = appContext.packageManager
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { intent.resolveActivity(pm) != null }.getOrDefault(false)) {
                return intent
            }
        }
        return buildAppDetailsIntent(packageName)
    }

    private suspend fun executeRoot(
        command: String,
        packageName: String,
        shortTarget: String
    ): PermissionActionOutcome {
        val root = rootProvider()
            ?: return PermissionActionOutcome.Failed(UiText.StringResource(R.string.perm_pilot_err_backend_unavailable))
        return runCatching {
            val res = root.daemon.execute(command)
            if (res.isSuccess) {
                PackageChangeEventBus.emit(packageName)
                PermissionActionOutcome.Succeeded(UiText.StringResource(R.string.perm_pilot_toggle_ok, shortTarget, packageName))
            } else {
                val msg = res.stderr.ifBlank { res.stdoutText.ifBlank { "Exit ${res.exitCode}" } }
                PermissionActionOutcome.Failed(UiText.StringResource(R.string.perm_pilot_toggle_failed, msg))
            }
        }.getOrElse { PermissionActionOutcome.Failed(UserFriendlyErrorMapper.map(it)) }
    }

    private suspend fun executeShizuku(
        action: String,
        packageName: String,
        target: String,
        mode: String,
        userId: Int,
        shortTarget: String
    ): PermissionActionOutcome {
        val shizuku = shizukuProvider()
            ?: return PermissionActionOutcome.Failed(UiText.StringResource(R.string.perm_pilot_err_backend_unavailable))
        return shizuku.runPermissionCommand(action, packageName, target, mode, userId).fold(
            onSuccess = {
                PackageChangeEventBus.emit(packageName)
                PermissionActionOutcome.Succeeded(UiText.StringResource(R.string.perm_pilot_toggle_ok, shortTarget, packageName))
            },
            onFailure = { err ->
                PermissionActionOutcome.Failed(
                    UiText.StringResource(R.string.perm_pilot_toggle_failed, err.message ?: err.javaClass.simpleName)
                )
            }
        )
    }

    companion object {
        val PERMISSION_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

        internal fun parseAppOpsGetOutput(output: String): Map<SpecialAccessKind, AppOpsModeChoice> {
            if (output.isBlank()) return emptyMap()
            val result = LinkedHashMap<SpecialAccessKind, AppOpsModeChoice>()
            val opByCliName = SpecialAccessKind.entries
                .filter { !it.cliOpName.isNullOrBlank() }
                .associateBy { it.cliOpName!! }
            for (rawLine in output.lineSequence()) {
                val line = rawLine.trim()
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0) continue
                val opName = line.substring(0, colonIdx).trim()
                val kind = opByCliName[opName] ?: continue
                val modeToken = line.substring(colonIdx + 1).trim().substringBefore(';').substringBefore(' ')
                result[kind] = AppOpsModeChoice.fromCliValue(modeToken)
            }
            return result
        }
    }
}
