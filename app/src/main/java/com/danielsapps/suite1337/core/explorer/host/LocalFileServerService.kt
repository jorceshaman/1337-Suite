package com.danielsapps.suite1337.core.explorer.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service hosting the wireless LAN File Server (`FTP/FTPS`, `WebDAV`, `SMB2/3`)
 * with an ongoing notification displaying active endpoints and a 1-tap **Stop Server** action.
 */
class LocalFileServerService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val controller: LocalFileServerController
        get() = (application as VideoEditorApplication).container.localFileServerController

    private val fgsTracker
        get() = (application as VideoEditorApplication).container.foregroundServiceQuotaTracker

    @Volatile
    private var fgsSessionId: String? = null

    @Volatile
    private var dlnaCastActive: Boolean = false

    private var startJob: Job? = null
    private var stateCollectorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVER -> {
                startJob?.cancel()
                stateCollectorJob?.cancel()
                controller.requestStopServersAfterServiceTeardown(getString(R.string.lan_host_ctrl_stopped_notif))
                if (!dlnaCastActive) {
                    stopForegroundCompat()
                    stopSelf(startId)
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(
                        NOTIFICATION_ID,
                        buildDlnaCastNotification(
                            context = this,
                            deviceName = intent.getStringExtra(EXTRA_DLNA_DEVICE_NAME).orEmpty(),
                            mediaTitle = intent.getStringExtra(EXTRA_DLNA_MEDIA_TITLE).orEmpty()
                        )
                    )
                }
                return START_NOT_STICKY
            }
            ACTION_START_DLNA_CAST -> {
                val deviceName = intent.getStringExtra(EXTRA_DLNA_DEVICE_NAME).orEmpty()
                val mediaTitle = intent.getStringExtra(EXTRA_DLNA_MEDIA_TITLE).orEmpty()
                val notif = buildDlnaCastNotification(this, deviceName, mediaTitle)
                val lanRunning = controller.state.value.isRunning || controller.state.value.status == LanServerStatus.STARTING
                val startedFg = runCatching {
                    if (!lanRunning) {
                        startForegroundCompat(notif)
                    } else {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(NOTIFICATION_ID, buildNotification(this, controller.state.value))
                    }
                    true
                }.getOrElse { false }
                if (!startedFg) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                dlnaCastActive = true
                if (!lanRunning) {
                    serviceScope.launch {
                        if (!fgsTracker.canStartForeground(FgsQuotaType.DATA_SYNC)) {
                            dlnaCastActive = false
                            controller.stopDlnaCastRangeServer()
                            (application as VideoEditorApplication).container.dlnaCastSessionController.onServiceRequestedStop()
                            stopForegroundCompat()
                            stopSelf(startId)
                            return@launch
                        }
                        if (fgsSessionId == null) {
                            fgsSessionId = try {
                                fgsTracker.startSession(FgsQuotaType.DATA_SYNC, "LocalFileServerService:DLNA")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_DLNA_CAST -> {
                dlnaCastActive = false
                controller.stopDlnaCastRangeServer()
                runCatching {
                    (application as VideoEditorApplication).container.dlnaCastSessionController.onServiceRequestedStop()
                }
                val lanRunning = controller.state.value.isRunning || controller.state.value.status == LanServerStatus.STARTING
                if (!lanRunning) {
                    stopForegroundCompat()
                    stopSelf(startId)
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(this, controller.state.value))
                }
                return START_NOT_STICKY
            }
        }

        val initialNotif = buildNotification(this, controller.state.value)
        val startedFg = runCatching {
            startForegroundCompat(initialNotif)
            true
        }.getOrElse { false }
        if (!startedFg) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val currentStatus = controller.state.value.status
        if (startJob?.isActive == true ||
            (currentStatus == LanServerStatus.RUNNING && stateCollectorJob?.isActive == true)
        ) {
            return START_NOT_STICKY
        }

        stateCollectorJob?.cancel()
        startJob = serviceScope.launch {
            if (!fgsTracker.canStartForeground(FgsQuotaType.DATA_SYNC)) {
                val usedMs = fgsTracker.latestSummarySnapshot().dataSync.usedMs
                controller.requestStopServersAfterServiceTeardown(
                    getString(
                        R.string.lan_host_ctrl_bg_limit_stopped,
                        com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker.formatDurationCompact(usedMs)
                    )
                )
                stopForegroundCompat()
                stopSelf(startId)
                return@launch
            }
            if (fgsSessionId == null) {
                fgsSessionId = try {
                    fgsTracker.startSession(FgsQuotaType.DATA_SYNC, "LocalFileServerService")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }

            val result = controller.startServersFromService()
            if (result.isFailure) {
                stopForegroundCompat()
                stopSelf(startId)
                return@launch
            }
            stateCollectorJob?.cancel()
            stateCollectorJob = serviceScope.launch {
                controller.state.collectLatest { snap ->
                    if (!snap.isRunning && snap.status != LanServerStatus.STARTING) {
                        if (!dlnaCastActive) {
                            stopForegroundCompat()
                            stopSelf(startId)
                        }
                    } else if (snap.isRunning) {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(NOTIFICATION_ID, buildNotification(this@LocalFileServerService, snap))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ dataSync FGS runtime ceiling reached — stop synchronously to avoid ANR, then close sockets.
        val activeSession = fgsSessionId
        fgsSessionId = null
        dlnaCastActive = false
        controller.stopDlnaCastRangeServer()
        controller.stopWebDropPortal()
        startJob?.cancel()
        stateCollectorJob?.cancel()
        stopForegroundCompat()
        stopSelf(startId)
        if (!activeSession.isNullOrBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { fgsTracker.endSession(activeSession) }
            }
        }
        controller.requestStopServersAfterServiceTeardown(
            getString(R.string.lan_host_ctrl_bg_limit_proactive)
        )
    }

    override fun onDestroy() {
        val activeSession = fgsSessionId
        fgsSessionId = null
        dlnaCastActive = false
        controller.stopDlnaCastRangeServer()
        controller.stopWebDropPortal()
        startJob?.cancel()
        stateCollectorJob?.cancel()
        if (!activeSession.isNullOrBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { fgsTracker.endSession(activeSession) }
            }
        }
        val status = controller.state.value.status
        if (status == LanServerStatus.RUNNING || status == LanServerStatus.STARTING) {
            controller.requestStopServersAfterServiceTeardown(getString(R.string.lan_host_ctrl_stopped_destroy))
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    companion object {
        const val ACTION_START_SERVER = "com.danielsapps.suite1337.action.START_LAN_FILE_SERVER"
        const val ACTION_STOP_SERVER = "com.danielsapps.suite1337.action.STOP_LAN_FILE_SERVER"
        const val ACTION_START_DLNA_CAST = "com.danielsapps.suite1337.action.START_DLNA_CAST"
        const val ACTION_STOP_DLNA_CAST = "com.danielsapps.suite1337.action.STOP_DLNA_CAST"
        const val EXTRA_DLNA_DEVICE_NAME = "extra_dlna_device_name"
        const val EXTRA_DLNA_MEDIA_TITLE = "extra_dlna_media_title"
        const val CHANNEL_ID = "lan_file_server_channel"
        const val NOTIFICATION_ID = 0x1337A

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LocalFileServerService::class.java).apply {
                action = ACTION_START_SERVER
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }

        fun startDlnaCast(context: Context, deviceName: String, mediaTitle: String) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LocalFileServerService::class.java).apply {
                action = ACTION_START_DLNA_CAST
                putExtra(EXTRA_DLNA_DEVICE_NAME, deviceName)
                putExtra(EXTRA_DLNA_MEDIA_TITLE, mediaTitle)
            }
            runCatching { ContextCompat.startForegroundService(appCtx, intent) }
        }

        fun stopDlnaCast(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LocalFileServerService::class.java).apply {
                action = ACTION_STOP_DLNA_CAST
            }
            runCatching { appCtx.startService(intent) }
        }

        fun buildDlnaCastNotification(
            context: Context,
            deviceName: String,
            mediaTitle: String
        ): Notification {
            ensureChannel(context)
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                1003,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopIntent = Intent(context, LocalFileServerService::class.java).apply {
                action = ACTION_STOP_DLNA_CAST
            }
            val stopPending = PendingIntent.getService(
                context,
                1004,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val safeDevice = deviceName.ifBlank { context.getString(R.string.dlna_btn_cast_here) }
            val safeTitle = mediaTitle.ifBlank { context.getString(R.string.app_name_short) }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_lan_server)
                .setContentTitle(context.getString(R.string.dlna_notif_casting_title, safeDevice))
                .setContentText(context.getString(R.string.dlna_notif_casting_text, safeTitle))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.dlna_btn_stop_cast),
                    stopPending
                )
                .build()
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LocalFileServerService::class.java).apply {
                action = ACTION_STOP_SERVER
            }
            runCatching { appCtx.stopService(intent) }
        }

        fun updateNotificationIfRunning(context: Context, state: LanServerState) {
            if (!state.isRunning) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureChannel(context)
            nm.notify(NOTIFICATION_ID, buildNotification(context, state))
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.lan_server_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.lan_server_channel_description)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        fun buildNotification(context: Context, state: LanServerState): Notification {
            ensureChannel(context)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "device_host_server")
            }
            val openPending = PendingIntent.getActivity(
                context,
                1001,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopIntent = Intent(context, LocalFileServerService::class.java).apply {
                action = ACTION_STOP_SERVER
            }
            val stopPending = PendingIntent.getService(
                context,
                1002,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val ip = state.activeLanInterface?.ipv4Address ?: context.getString(R.string.lan_host_fallback_lan)
            val endpoints = listOfNotNull(
                state.webDavUrl?.let { context.getString(R.string.brand_webdav) },
                state.ftpUrl?.let { context.getString(R.string.lan_host_proto_ftp) },
                state.smbUrl?.let { context.getString(R.string.brand_smb) }
            ).joinToString(" • ").ifBlank { context.getString(R.string.lan_host_status_starting) }
            val clientCount = state.connectedClients.size
            val summary = context.resources.getQuantityString(
                R.plurals.lan_host_notif_summary,
                clientCount,
                ip,
                endpoints,
                clientCount
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_lan_server)
                .setContentTitle(
                    context.getString(
                        R.string.lan_host_notif_title,
                        context.getString(R.string.app_name_short)
                    )
                )
                .setContentText(summary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(buildString {
                    append(summary)
                    state.webDavUrl?.let {
                        append(context.getString(R.string.lan_host_notif_endpoint_line, context.getString(R.string.brand_webdav), it))
                    }
                    state.ftpUrl?.let {
                        append(context.getString(R.string.lan_host_notif_endpoint_line, context.getString(R.string.lan_host_proto_ftp), it))
                    }
                    state.smbUrl?.let {
                        append(context.getString(R.string.lan_host_notif_endpoint_line, context.getString(R.string.brand_smb), it))
                    }
                }))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.stop_server),
                    stopPending
                )
                .build()
        }
    }
}
