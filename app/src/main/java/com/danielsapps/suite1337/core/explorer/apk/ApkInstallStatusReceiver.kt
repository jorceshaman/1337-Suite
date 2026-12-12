package com.danielsapps.suite1337.core.explorer.apk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText

/** Outcome of dispatching one `PackageInstaller.Session` status broadcast (exposed for pure-JVM tests). */
enum class ApkInstallDispatch {
    /** Confirmation intent launched directly from the resumed foreground `Activity`. */
    FOREGROUND_ACTIVITY,

    /** No foreground activity: launched with BAL-allowed options AND a "Tap to Confirm" notification posted. */
    BACKGROUND_WITH_NOTIFICATION,

    /** `STATUS_PENDING_USER_ACTION` without a confirmation intent (surfaced as a failure, never dropped). */
    MISSING_CONFIRM_INTENT,
    SUCCESS,
    FAILURE
}

/** Side-effect seam so the dispatcher stays unit-testable without a device. */
internal interface ApkInstallStatusEnvironment {
    fun startFromForegroundActivity(confirmIntent: Intent): Boolean
    fun startWithBackgroundLaunchAllowed(confirmIntent: Intent): Boolean
    fun postConfirmUpdateNotification(confirmIntent: Intent)
    fun postFailureNotification(message: UiText)
    fun clearInstallAlerts()
    fun discardSelfUpdateRestartMarker()
}

/**
 * Android 14-17-safe `PackageInstaller.Session` status dispatcher: launches the system update dialog
 * from the foreground `Activity` when possible, falls back to BAL-allowed launch + actionable
 * notification, and surfaces every `STATUS_FAILURE*` (with `EXTRA_STATUS_MESSAGE`) to the install
 * event bus + a notification instead of dropping it.
 */
internal class ApkInstallStatusHandler(
    private val env: ApkInstallStatusEnvironment,
    private val emit: (ApkInstallEvent) -> Unit = ApkInstallStatusBus::emit
) {
    fun handle(status: Int, packageName: String?, statusMessage: String, confirmIntent: Intent?): ApkInstallDispatch =
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> handlePendingUserAction(confirmIntent)
            PackageInstaller.STATUS_SUCCESS -> {
                env.clearInstallAlerts()
                emit(ApkInstallEvent.Success(packageName))
                ApkInstallDispatch.SUCCESS
            }
            else -> {
                fail(mapFailureStatus(status, statusMessage))
                ApkInstallDispatch.FAILURE
            }
        }

    private fun handlePendingUserAction(confirmIntent: Intent?): ApkInstallDispatch {
        if (confirmIntent == null) {
            fail(UiText.StringResource(R.string.apk_install_err_missing_confirm_intent))
            return ApkInstallDispatch.MISSING_CONFIRM_INTENT
        }
        emit(ApkInstallEvent.PendingUserAction)
        val foregroundOk = runCatching { env.startFromForegroundActivity(confirmIntent) }.getOrDefault(false)
        if (foregroundOk) return ApkInstallDispatch.FOREGROUND_ACTIVITY
        // No visible activity (or the launch threw): BAL-allowed start + always leave a 1-tap notification.
        runCatching { env.startWithBackgroundLaunchAllowed(confirmIntent) }
        env.postConfirmUpdateNotification(confirmIntent)
        return ApkInstallDispatch.BACKGROUND_WITH_NOTIFICATION
    }

    private fun fail(message: UiText) {
        env.discardSelfUpdateRestartMarker()
        env.postFailureNotification(message)
        emit(ApkInstallEvent.Failure(message))
    }

    companion object {
        fun mapFailureStatus(status: Int, detail: String): UiText {
            val base: Int? = when (status) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.apk_install_err_aborted
                PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.apk_install_err_blocked
                PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.apk_install_err_conflict
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.apk_install_err_incompatible
                PackageInstaller.STATUS_FAILURE_INVALID -> R.string.apk_install_err_invalid
                PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.apk_install_err_storage
                else -> null
            }
            val cleanDetail = detail.trim()
            return when {
                base == null && cleanDetail.isNotEmpty() ->
                    UiText.StringResource(R.string.apk_install_err_generic_detail, cleanDetail)
                base == null -> UiText.StringResource(R.string.apk_install_err_generic)
                cleanDetail.isNotEmpty() ->
                    UiText.StringResource(R.string.apk_install_err_status_detail, UiText.StringResource(base), cleanDetail)
                else -> UiText.StringResource(base)
            }
        }
    }
}

private class AndroidApkInstallStatusEnvironment(private val context: Context) : ApkInstallStatusEnvironment {
    override fun startFromForegroundActivity(confirmIntent: Intent): Boolean {
        val activity = ForegroundActivityTracker.current() ?: return false
        activity.startActivity(confirmIntent)
        return true
    }

    override fun startWithBackgroundLaunchAllowed(confirmIntent: Intent): Boolean {
        val launch = Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch, ApkInstallAlerts.backgroundLaunchOptions())
        return true
    }

    override fun postConfirmUpdateNotification(confirmIntent: Intent) =
        ApkInstallAlerts.postConfirmUpdate(context, confirmIntent)

    override fun postFailureNotification(message: UiText) =
        ApkInstallAlerts.postFailure(context, message.asString(context))

    override fun clearInstallAlerts() = ApkInstallAlerts.cancelInstallAlerts(context)

    override fun discardSelfUpdateRestartMarker() = SelfUpdateRestartMarkerStore.delete(context.filesDir)
}

/**
 * Receives `PackageInstaller.Session` commit status (`android:exported="false"`, explicit component +
 * mutable `PendingIntent`) and delegates to [ApkInstallStatusHandler].
 */
class ApkInstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        ApkInstallStatusHandler(AndroidApkInstallStatusEnvironment(appContext)).handle(
            status = status,
            packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME),
            statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty(),
            confirmIntent = confirm
        )
    }
}
