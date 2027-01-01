package com.danielsapps.suite1337.core.backup.telephony.role

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.openwith.AndroidComponentStateGateway
import com.danielsapps.suite1337.core.system.openwith.ComponentStateGateway
import com.danielsapps.suite1337.core.system.permissions.PermissionActionOutcome
import com.danielsapps.suite1337.core.system.permissions.PermissionPrivilegedController

enum class SmsRolePurpose {
    RESTORE_MESSAGES,
    BACKUP_PROTECTED_RCS_OTP,
    DELETE_AFTER_BACKUP
}

data class TelephonyPermissionSnapshot(
    val hasReadSms: Boolean = false,
    val hasReadCallLog: Boolean = false,
    val hasWriteCallLog: Boolean = false,
    val hasReadContacts: Boolean = false,
    val isRestrictedSettingsLikely: Boolean = false,
    val isPrivilegedGrantAvailable: Boolean = false
) {
    val canBackupSms: Boolean get() = hasReadSms
    val canBackupCalls: Boolean get() = hasReadCallLog
    val canRestoreCalls: Boolean get() = hasWriteCallLog
}

/**
 * Manages the ephemeral enable/disable lifecycle of the 4 disabled-by-default `ROLE_SMS`
 * manifest components, recording the previous default SMS app so the user is prompted to
 * switch back immediately after restore/backup/delete completes.
 */
class TemporarySmsRoleController(
    private val gateway: ComponentStateGateway,
    private val appContext: Context? = null,
    private val isRoleHeldProbe: (() -> Boolean)? = null
) {
    constructor(context: Context) : this(
        gateway = AndroidComponentStateGateway(context),
        appContext = context.applicationContext
    )

    @Volatile
    var previousDefaultSmsPackage: String? = null
        private set

    @Volatile
    var previousDefaultSmsLabel: String? = null
        private set

    @Volatile
    var activePurpose: SmsRolePurpose? = null
        private set

    fun enableComponentsAndPrepareRoleRequest(purpose: SmsRolePurpose): Intent? {
        activePurpose = purpose
        capturePreviousDefaultSmsApp()
        ROLE_SMS_COMPONENTS.forEach { className ->
            runCatching { gateway.setComponentEnabledSetting(className, enabled = true) }
        }
        val ctx = appContext ?: return null
        val roleManager = ctx.getSystemService(RoleManager::class.java)
        return if (roleManager != null && runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_SMS) }.getOrDefault(false)) {
            runCatching { roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS) }.getOrNull()
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, ctx.packageName)
            }
        }
    }

    fun isRoleHeld(): Boolean {
        isRoleHeldProbe?.let { return it() }
        val ctx = appContext ?: return false
        val roleManager = ctx.getSystemService(RoleManager::class.java)
        if (roleManager != null) {
            return runCatching { roleManager.isRoleHeld(RoleManager.ROLE_SMS) }.getOrDefault(false)
        }
        return runCatching { Telephony.Sms.getDefaultSmsPackage(ctx) == ctx.packageName }.getOrDefault(false)
    }

    fun createRestorePreviousDefaultSmsIntent(): Intent? {
        val ctx = appContext ?: return null
        val prevPkg = previousDefaultSmsPackage?.takeIf { it.isNotBlank() && it != ctx.packageName }
        return if (prevPkg != null) {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, prevPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Flips all 4 `ROLE_SMS` components back to `COMPONENT_ENABLED_STATE_DISABLED` (`DONT_KILL_APP`)
     * whenever [forceDisable] is true or this app no longer holds `ROLE_SMS`.
     */
    fun releaseAndDisableComponents(forceDisable: Boolean = false): Boolean {
        if (!forceDisable && isRoleHeld()) return false
        ROLE_SMS_COMPONENTS.forEach { className ->
            runCatching { gateway.setComponentEnabledSetting(className, enabled = false) }
        }
        activePurpose = null
        return true
    }

    fun areAnyComponentsEnabled(): Boolean = ROLE_SMS_COMPONENTS.any { className ->
        gateway.getComponentEnabledSetting(className) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }

    private fun capturePreviousDefaultSmsApp() {
        val ctx = appContext ?: return
        val pkg = runCatching { Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull()
        if (!pkg.isNullOrBlank() && pkg != ctx.packageName) {
            previousDefaultSmsPackage = pkg
            previousDefaultSmsLabel = runCatching {
                val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
                ctx.packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg)
        }
    }

    companion object {
        val ROLE_SMS_COMPONENTS: List<String> = listOf(
            "com.danielsapps.suite1337.core.backup.telephony.role.SmsDeliverReceiver",
            "com.danielsapps.suite1337.core.backup.telephony.role.WapPushMmsReceiver",
            "com.danielsapps.suite1337.core.backup.telephony.role.HeadlessSmsSendService",
            "com.danielsapps.suite1337.core.backup.telephony.role.TemporarySmsRoleActivity"
        )
    }
}

object TelephonyPermissionHelper {
    val BACKUP_PERMISSIONS: Array<String> = arrayOf(
        Manifest.permission.READ_SMS,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.WRITE_CALL_LOG,
        Manifest.permission.READ_CONTACTS
    )

    val GRANTABLE_VIA_PRIVILEGED: List<String> = listOf(
        Manifest.permission.READ_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.RECEIVE_MMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.WRITE_CALL_LOG,
        Manifest.permission.READ_CONTACTS
    )

    fun evaluate(
        context: Context,
        activity: Activity? = null,
        requestedOnce: Boolean = false,
        privilegedController: PermissionPrivilegedController? = null
    ): TelephonyPermissionSnapshot {
        fun granted(perm: String) =
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

        val hasReadSms = granted(Manifest.permission.READ_SMS)
        val hasReadCallLog = granted(Manifest.permission.READ_CALL_LOG)
        val hasWriteCallLog = granted(Manifest.permission.WRITE_CALL_LOG)
        val hasReadContacts = granted(Manifest.permission.READ_CONTACTS)

        val sideloaded = isLikelySideloaded(context)
        val rationaleBlocked = if (activity != null && requestedOnce) {
            (!hasReadSms && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_SMS)) ||
                (!hasReadCallLog && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CALL_LOG))
        } else false
        val restrictedLikely = Build.VERSION.SDK_INT >= 33 && (!hasReadSms || !hasReadCallLog) && (sideloaded && (requestedOnce || rationaleBlocked))

        val privAvailable = privilegedController != null &&
            privilegedController.detectBackend() != PrivilegedControlBackend.STOCK_UNPRIVILEGED

        return TelephonyPermissionSnapshot(
            hasReadSms = hasReadSms,
            hasReadCallLog = hasReadCallLog,
            hasWriteCallLog = hasWriteCallLog,
            hasReadContacts = hasReadContacts,
            isRestrictedSettingsLikely = restrictedLikely,
            isPrivilegedGrantAvailable = privAvailable
        )
    }

    fun isLikelySideloaded(context: Context): Boolean = runCatching {
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
        installer.isNullOrBlank() || installer != "com.android.vending"
    }.getOrDefault(false)

    fun buildAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    suspend fun grantAllViaPrivileged(
        context: Context,
        privilegedController: PermissionPrivilegedController
    ): Pair<Int, String?> {
        var grantedCount = 0
        var lastError: String? = null
        for (perm in GRANTABLE_VIA_PRIVILEGED) {
            when (val res = privilegedController.setRuntimePermission(context.packageName, perm, grant = true)) {
                is PermissionActionOutcome.Succeeded -> grantedCount++
                is PermissionActionOutcome.Failed -> lastError = res.error.toString()
            }
        }
        return grantedCount to lastError
    }
}
