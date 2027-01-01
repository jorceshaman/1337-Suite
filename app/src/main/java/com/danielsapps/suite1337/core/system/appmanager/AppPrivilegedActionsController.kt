package com.danielsapps.suite1337.core.system.appmanager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface AppControlOutcome {
    data class Succeeded(val message: UiText) : AppControlOutcome
    data class LaunchIntent(val intent: Intent) : AppControlOutcome
    data class Failed(val error: UiText) : AppControlOutcome
}

/**
 * Confirmation-gated privileged package controller supporting Root (`su`) and Shizuku
 * (`pm uninstall --user 0`, `pm disable-user --user 0`, `pm enable`, `am force-stop`),
 * degrading cleanly to Android `ACTION_DELETE` / `ACTION_APPLICATION_DETAILS_SETTINGS` on stock
 * unprivileged devices.
 */
class AppPrivilegedActionsController(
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

    suspend fun uninstall(packageName: String): AppControlOutcome = withContext(Dispatchers.IO) {
        if (!PACKAGE_NAME_REGEX.matches(packageName)) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_invalid_pkg))
        }
        if (packageName == appContext.packageName) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_self_action))
        }
        when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> executeRoot(
                command = "pm uninstall --user 0 $packageName",
                successRes = R.string.app_mgr_action_uninstall_done,
                packageName = packageName
            )
            PrivilegedControlBackend.SHIZUKU -> executeShizuku(
                action = "uninstall",
                packageName = packageName,
                successRes = R.string.app_mgr_action_uninstall_done
            )
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> AppControlOutcome.LaunchIntent(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    suspend fun setFrozen(packageName: String, freeze: Boolean): AppControlOutcome = withContext(Dispatchers.IO) {
        if (!PACKAGE_NAME_REGEX.matches(packageName)) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_invalid_pkg))
        }
        if (packageName == appContext.packageName) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_self_action))
        }
        val successRes = if (freeze) R.string.app_mgr_action_freeze_done else R.string.app_mgr_action_unfreeze_done
        when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> executeRoot(
                command = if (freeze) "pm disable-user --user 0 $packageName" else "pm enable $packageName",
                successRes = successRes,
                packageName = packageName
            )
            PrivilegedControlBackend.SHIZUKU -> executeShizuku(
                action = if (freeze) "disable-user" else "enable",
                packageName = packageName,
                successRes = successRes
            )
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> AppControlOutcome.LaunchIntent(appDetailsIntent(packageName))
        }
    }

    suspend fun forceStop(packageName: String): AppControlOutcome = withContext(Dispatchers.IO) {
        if (!PACKAGE_NAME_REGEX.matches(packageName)) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_invalid_pkg))
        }
        if (packageName == appContext.packageName) {
            return@withContext AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_self_action))
        }
        when (detectBackend()) {
            PrivilegedControlBackend.ROOT -> executeRoot(
                command = "am force-stop $packageName",
                successRes = R.string.app_mgr_action_force_stop_done,
                packageName = packageName
            )
            PrivilegedControlBackend.SHIZUKU -> executeShizuku(
                action = "force-stop",
                packageName = packageName,
                successRes = R.string.app_mgr_action_force_stop_done
            )
            PrivilegedControlBackend.STOCK_UNPRIVILEGED -> AppControlOutcome.LaunchIntent(appDetailsIntent(packageName))
        }
    }

    fun appDetailsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private suspend fun executeRoot(
        command: String,
        successRes: Int,
        packageName: String
    ): AppControlOutcome {
        val root = rootProvider()
            ?: return AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_backend_unavailable))
        return runCatching {
            val res = root.daemon.execute(command)
            if (res.isSuccess) {
                PackageChangeEventBus.emit(packageName)
                AppControlOutcome.Succeeded(UiText.StringResource(successRes, packageName))
            } else {
                val msg = res.stderr.ifBlank { res.stdoutText.ifBlank { "Exit ${res.exitCode}" } }
                AppControlOutcome.Failed(UiText.DynamicString(msg))
            }
        }.getOrElse { AppControlOutcome.Failed(UserFriendlyErrorMapper.map(it)) }
    }

    private suspend fun executeShizuku(
        action: String,
        packageName: String,
        successRes: Int
    ): AppControlOutcome {
        val shizuku = shizukuProvider()
            ?: return AppControlOutcome.Failed(UiText.StringResource(R.string.app_mgr_err_backend_unavailable))
        return shizuku.runPackageCommand(action, packageName).fold(
            onSuccess = {
                PackageChangeEventBus.emit(packageName)
                AppControlOutcome.Succeeded(UiText.StringResource(successRes, packageName))
            },
            onFailure = { AppControlOutcome.Failed(UserFriendlyErrorMapper.map(it)) }
        )
    }

    companion object {
        val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    }
}
