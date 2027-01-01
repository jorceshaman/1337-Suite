package com.danielsapps.suite1337.core.system.openwith

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.graphics.drawable.toBitmap
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.system.appmanager.AppPrivilegedActionsController
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class VerifiedDomainInfo(
    val host: String,
    val state: Int
) {
    val isVerified: Boolean
        get() = state == DomainVerificationUserState.DOMAIN_STATE_VERIFIED

    val isSelected: Boolean
        get() = state == DomainVerificationUserState.DOMAIN_STATE_SELECTED
}

data class VerifiedAppLinkEntry(
    val packageName: String,
    val appLabel: String,
    val isLinkHandlingAllowed: Boolean,
    val domains: List<VerifiedDomainInfo>,
    val icon: Bitmap? = null
) {
    val verifiedCount: Int get() = domains.count { it.isVerified || it.isSelected }
}

sealed interface AppLinkActionOutcome {
    data class Succeeded(val message: UiText) : AppLinkActionOutcome
    data class Failed(val error: UiText) : AppLinkActionOutcome
}

/**
 * Scans installed apps claiming verified web domains via [DomainVerificationManager] (API 31+)
 * and toggles link hijacking via `pm set-app-links-allowed --user current --package <pkg> false|true`
 * on Shizuku/Root or launches `Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS` on stock Android.
 */
class VerifiedAppLinksController(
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

    suspend fun scanVerifiedAppLinks(): List<VerifiedAppLinkEntry> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val dvm = appContext.getSystemService(DomainVerificationManager::class.java) ?: return@withContext emptyList()
        val ownPkg = appContext.packageName
        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        val entries = mutableListOf<VerifiedAppLinkEntry>()
        for (pkgInfo in packages) {
            val pkgName = pkgInfo.packageName ?: continue
            if (pkgName == ownPkg) continue
            val userState = runCatching { dvm.getDomainVerificationUserState(pkgName) }.getOrNull() ?: continue
            val hostMap = userState.hostToStateMap
            if (hostMap.isEmpty()) continue
            val domains = hostMap.entries
                .map { (host, st) -> VerifiedDomainInfo(host = host, state = st) }
                .sortedWith(compareBy({ !it.isVerified }, { !it.isSelected }, { it.host.lowercase(Locale.US) }))
            val appInfo = pkgInfo.applicationInfo
            val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                ?.takeIf { it.isNotBlank() } ?: pkgName
            val icon = appInfo?.let { info ->
                runCatching { pm.getApplicationIcon(info).toBitmap(96, 96) }.getOrNull()
            }
            entries += VerifiedAppLinkEntry(
                packageName = pkgName,
                appLabel = label,
                isLinkHandlingAllowed = userState.isLinkHandlingAllowed,
                domains = domains,
                icon = icon
            )
        }
        entries.sortedWith(
            compareBy({ !it.isLinkHandlingAllowed }, { -it.verifiedCount }, { it.appLabel.lowercase(Locale.US) })
        )
    }

    suspend fun setAppLinksAllowed(packageName: String, allowed: Boolean): AppLinkActionOutcome =
        withContext(Dispatchers.IO) {
            if (!AppPrivilegedActionsController.PACKAGE_NAME_REGEX.matches(packageName)) {
                return@withContext AppLinkActionOutcome.Failed(
                    UiText.StringResource(R.string.smart_open_links_err_invalid_pkg)
                )
            }
            val valueStr = if (allowed) "true" else "false"
            when (detectBackend()) {
                PrivilegedControlBackend.ROOT -> {
                    val root = rootProvider() ?: return@withContext AppLinkActionOutcome.Failed(
                        UiText.StringResource(R.string.smart_open_links_err_backend)
                    )
                    runCatching {
                        val res = root.daemon.execute(
                            "pm set-app-links-allowed --user current --package $packageName $valueStr"
                        )
                        if (res.isSuccess) {
                            AppLinkActionOutcome.Succeeded(
                                UiText.StringResource(R.string.smart_open_links_toggle_ok, packageName)
                            )
                        } else {
                            val msg = res.stderr.ifBlank { res.stdoutText.ifBlank { "Exit ${res.exitCode}" } }
                            AppLinkActionOutcome.Failed(
                                UiText.StringResource(R.string.smart_open_links_toggle_failed, msg)
                            )
                        }
                    }.getOrElse { AppLinkActionOutcome.Failed(UserFriendlyErrorMapper.map(it)) }
                }
                PrivilegedControlBackend.SHIZUKU -> {
                    val shizuku = shizukuProvider() ?: return@withContext AppLinkActionOutcome.Failed(
                        UiText.StringResource(R.string.smart_open_links_err_backend)
                    )
                    shizuku.runPermissionCommand(
                        action = "set-app-links-allowed",
                        packageName = packageName,
                        target = "",
                        mode = valueStr,
                        userId = 0
                    ).fold(
                        onSuccess = {
                            AppLinkActionOutcome.Succeeded(
                                UiText.StringResource(R.string.smart_open_links_toggle_ok, packageName)
                            )
                        },
                        onFailure = { err ->
                            AppLinkActionOutcome.Failed(
                                UiText.StringResource(
                                    R.string.smart_open_links_toggle_failed,
                                    err.message ?: err.javaClass.simpleName
                                )
                            )
                        }
                    )
                }
                PrivilegedControlBackend.STOCK_UNPRIVILEGED -> AppLinkActionOutcome.Failed(
                    UiText.StringResource(R.string.smart_open_links_err_backend)
                )
            }
        }

    suspend fun setAppLinksAllowedBatch(
        packageNames: Collection<String>,
        allowed: Boolean
    ): Pair<Int, UiText?> = withContext(Dispatchers.IO) {
        var succeeded = 0
        var firstError: UiText? = null
        for (pkg in packageNames.distinct()) {
            when (val outcome = setAppLinksAllowed(pkg, allowed)) {
                is AppLinkActionOutcome.Succeeded -> succeeded++
                is AppLinkActionOutcome.Failed -> if (firstError == null) firstError = outcome.error
            }
        }
        succeeded to firstError
    }

    fun buildOpenByDefaultIntent(packageName: String): Intent {
        val pkgUri = Uri.fromParts("package", packageName, null)
        val openByDefault = Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, pkgUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = runCatching { openByDefault.resolveActivity(appContext.packageManager) != null }.getOrDefault(false)
        return if (resolved) {
            openByDefault
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
