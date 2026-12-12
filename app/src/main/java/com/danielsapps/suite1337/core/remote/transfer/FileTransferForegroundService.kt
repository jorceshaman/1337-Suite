package com.danielsapps.suite1337.core.remote.transfer

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android 15/16-compliant `dataSync` foreground service keeping active multi-file or `> 1.5s`
 * streaming transfers alive with a silent `IMPORTANCE_LOW` notification and graceful `onTimeout()`.
 */
class FileTransferForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var fgsSessionId: String? = null

    private val controller: TransferProgressNotificationController
        get() = (application as VideoEditorApplication).container.transferNotificationController

    private val fgsTracker
        get() = (application as VideoEditorApplication).container.foregroundServiceQuotaTracker

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TransferProgressNotificationController.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val detach = intent.getBooleanExtra(EXTRA_DETACH_NOTIFICATION, false)
            stopForegroundAndSelf(startId, detachNotification = detach)
            return START_NOT_STICKY
        }

        val payload = controller.resolveActiveForegroundPayload(this)
        val startedFg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    payload.notificationId,
                    payload.notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(payload.notificationId, payload.notification)
            }
            true
        }.getOrDefault(false)
        if (!startedFg) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!payload.hasActiveSession) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            runCatching { nm?.cancel(null, payload.notificationId) }
            stopForegroundAndSelf(startId, detachNotification = false)
            return START_NOT_STICKY
        }

        serviceScope.launch {
            if (!fgsTracker.canStartForeground(FgsQuotaType.DATA_SYNC)) {
                controller.onForegroundTimeout()
                stopForegroundAndSelf(startId, detachNotification = true)
                return@launch
            }
            if (fgsSessionId == null) {
                fgsSessionId = try {
                    fgsTracker.startSession(FgsQuotaType.DATA_SYNC, "FileTransferForegroundService")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val activeSession = fgsSessionId
        fgsSessionId = null
        controller.onForegroundTimeout()
        stopForegroundAndSelf(startId, detachNotification = true)
        if (!activeSession.isNullOrBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { fgsTracker.endSession(activeSession) }
            }
        }
    }

    override fun onDestroy() {
        val activeSession = fgsSessionId
        fgsSessionId = null
        if (!activeSession.isNullOrBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { fgsTracker.endSession(activeSession) }
            }
        }
        serviceScope.cancel()
        val mode = if (pendingDetachOnStop) {
            ServiceCompat.STOP_FOREGROUND_DETACH
        } else {
            ServiceCompat.STOP_FOREGROUND_REMOVE
        }
        pendingDetachOnStop = false
        runCatching { ServiceCompat.stopForeground(this, mode) }
        super.onDestroy()
    }

    private fun stopForegroundAndSelf(startId: Int, detachNotification: Boolean = false) {
        val mode = if (detachNotification) {
            ServiceCompat.STOP_FOREGROUND_DETACH
        } else {
            ServiceCompat.STOP_FOREGROUND_REMOVE
        }
        pendingDetachOnStop = false
        runCatching { ServiceCompat.stopForeground(this, mode) }
        stopSelf(startId)
    }

    companion object {
        private const val ACTION_START = "com.danielsapps.suite1337.action.START_FILE_TRANSFER_FGS"
        private const val ACTION_STOP = "com.danielsapps.suite1337.action.STOP_FILE_TRANSFER_FGS"
        private const val EXTRA_DETACH_NOTIFICATION = "extra_detach_notification"

        @Volatile
        private var pendingDetachOnStop: Boolean = false

        fun startOrUpdate(context: Context) {
            val appCtx = context.applicationContext
            pendingDetachOnStop = false
            val intent = Intent(appCtx, FileTransferForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }

        fun stop(context: Context, detachNotification: Boolean = false) {
            val appCtx = context.applicationContext
            pendingDetachOnStop = detachNotification
            val intent = Intent(appCtx, FileTransferForegroundService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_DETACH_NOTIFICATION, detachNotification)
            }
            runCatching { appCtx.stopService(intent) }
        }
    }
}

/** Handles notification **Cancel** button presses, aborting the matching transfer & deleting `.part`/`.tmp`. */
class FileTransferCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TransferProgressNotificationController.ACTION_CANCEL_FILE_TRANSFER) return
        val sessionId = intent.getStringExtra(TransferProgressNotificationController.EXTRA_SESSION_ID) ?: return
        val app = context.applicationContext as? VideoEditorApplication ?: return
        app.container.transferNotificationController.cancelTransferSession(sessionId)
    }
}
