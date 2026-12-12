package com.danielsapps.suite1337.core.explorer.apk

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.danielsapps.suite1337.R
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Install lifecycle phases shown by `ApkInspectAndInstallSheet` while an install session is active. */
enum class ApkInstallPhase {
    IDLE,

    /** Streaming verified APK bytes into `PackageInstaller.Session.openWrite(...)` ("Staging... X%"). */
    WRITING_SESSION,

    /** Session committed; Android verifies the package ("Verifying & launching Android installer..."). */
    VERIFYING_AND_LAUNCHING,

    /** `STATUS_PENDING_USER_ACTION` delivered; the system update dialog is showing. */
    AWAITING_USER_CONFIRMATION
}

/**
 * Tracks the currently resumed [Activity] (weakly) so `STATUS_PENDING_USER_ACTION` confirmation
 * intents can be launched from a visible foreground activity, which Android 14-17 / Samsung One UI
 * Background Activity Launch rules always allow.
 */
object ForegroundActivityTracker : Application.ActivityLifecycleCallbacks {
    private val installed = AtomicBoolean(false)

    @Volatile
    private var resumed: WeakReference<Activity>? = null

    fun install(application: Application) {
        if (installed.compareAndSet(false, true)) application.registerActivityLifecycleCallbacks(this)
    }

    fun current(): Activity? = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Process-wide one-shot "Updated to <versionName>" notice consumed by `AppNavHost` as a Snackbar. */
object SelfUpdateNoticeBus {
    private val _pendingVersionName = MutableStateFlow<String?>(null)
    val pendingVersionName: StateFlow<String?> = _pendingVersionName.asStateFlow()

    fun post(versionName: String) {
        _pendingVersionName.value = versionName
    }

    fun consume() {
        _pendingVersionName.value = null
    }
}

/**
 * Heads-up / actionable notifications for the APK installer: "Tap to Confirm APK Update" fallback,
 * install failures, and the post-self-update "1337 Suite updated - Tap to reopen" relaunch banner.
 */
object ApkInstallAlerts {
    const val CHANNEL_ID = "apk_install_alerts"
    const val NOTIFICATION_ID_CONFIRM = 0x1337A1
    const val NOTIFICATION_ID_FAILURE = 0x1337A2
    const val NOTIFICATION_ID_SELF_UPDATED = 0x1337A3

    /** `ActivityOptions` bundle that explicitly allows PendingIntent background activity starts (API 34+). */
    @Suppress("DEPRECATION") // MODE_BACKGROUND_ACTIVITY_START_ALLOWED is the API 34+ constant that works on every supported release.
    fun backgroundLaunchOptions(): Bundle? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
    }

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.apk_install_alerts_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = context.getString(R.string.apk_install_alerts_channel_desc) }
        )
    }

    fun postConfirmUpdate(context: Context, confirmIntent: Intent) {
        val launch = Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, NOTIFICATION_ID_CONFIRM, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            backgroundLaunchOptions()
        )
        post(
            context, NOTIFICATION_ID_CONFIRM,
            baseBuilder(context)
                .setContentTitle(context.getString(R.string.apk_install_notif_confirm_title))
                .setContentText(context.getString(R.string.apk_install_notif_confirm_text))
                .setContentIntent(pi)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
        )
    }

    fun postFailure(context: Context, message: String) {
        post(
            context, NOTIFICATION_ID_FAILURE,
            baseBuilder(context)
                .setContentTitle(context.getString(R.string.apk_install_notif_failed_title))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        )
    }

    /** Auto-cancelling heads-up / full-screen relaunch banner shown after `MY_PACKAGE_REPLACED`. */
    fun postSelfUpdated(context: Context, relaunchIntent: Intent) {
        val pi = PendingIntent.getActivity(
            context, NOTIFICATION_ID_SELF_UPDATED, relaunchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            backgroundLaunchOptions()
        )
        post(
            context, NOTIFICATION_ID_SELF_UPDATED,
            baseBuilder(context)
                .setContentTitle(context.getString(R.string.self_update_notif_title))
                .setContentText(context.getString(R.string.self_update_notif_text))
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
        )
    }

    fun cancelSelfUpdated(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_SELF_UPDATED)
    }

    fun cancelInstallAlerts(context: Context) {
        val nm = NotificationManagerCompat.from(context)
        nm.cancel(NOTIFICATION_ID_CONFIRM)
        nm.cancel(NOTIFICATION_ID_FAILURE)
    }

    private fun baseBuilder(context: Context): NotificationCompat.Builder {
        ensureChannel(context)
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_sync_now)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
    }

    @SuppressLint("MissingPermission")
    private fun post(context: Context, id: Int, builder: NotificationCompat.Builder) {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        runCatching { nm.notify(id, builder.build()) }
    }
}
