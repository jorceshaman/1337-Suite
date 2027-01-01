package com.danielsapps.suite1337.core.media.booster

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
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.media.dsp.AudioOutputRouteMonitor
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Strict zero-idle foreground service (`mediaPlayback`) running **only** while
 * `boostExternalApps == true && (boostPercent > 0 || levelerMode != LiveLevelerMode.OFF)`.
 * Stops immediately and releases every native audio effect handle the instant both hit off
 * or `onTimeout()` fires on Android 15–17.
 */
class VolumeBoosterService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var routeJob: Job? = null
    private var sessionReceiver: ExternalAudioSessionReceiver? = null
    private var routeMonitor: AudioOutputRouteMonitor? = null
    private var lastNotificationUpdateMs: Long = 0L

    private val container
        get() = (application as VideoEditorApplication).container

    private val boosterEngine: VolumeBoosterEngine
        get() = container.volumeBoosterEngine

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
        val receiver = ExternalAudioSessionReceiver(
            ownPackageName = packageName,
            onSessionOpen = { sid, pkg -> boosterEngine.onExternalAudioSessionOpened(sid, pkg) },
            onSessionClose = { sid -> boosterEngine.onExternalAudioSessionClosed(sid) },
            onBecomingNoisy = { boosterEngine.onAudioBecomingNoisy() }
        )
        runCatching {
            ContextCompat.registerReceiver(
                this,
                receiver,
                ExternalAudioSessionReceiver.buildIntentFilter(),
                ContextCompat.RECEIVER_EXPORTED
            )
            sessionReceiver = receiver
        }
        val monitor = AudioOutputRouteMonitor(this)
        monitor.start()
        routeMonitor = monitor
        routeJob = serviceScope.launch {
            monitor.activeRoute.collectLatest { route ->
                boosterEngine.onOutputRouteChanged(route.type)
            }
        }
        boosterEngine.onServiceRunningChanged(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundAndSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_CYCLE_LEVELER -> {
                boosterEngine.cycleLevelerMode()
            }
            ACTION_RESET_BOOST -> {
                boosterEngine.setBoostPercent(0)
            }
            ACTION_STEP_DOWN -> {
                boosterEngine.stepBoostPercent(-10)
            }
            ACTION_STEP_UP -> {
                boosterEngine.stepBoostPercent(10)
            }
            ACTION_TURN_OFF -> {
                boosterEngine.turnOffAll()
                stopForegroundAndSelf(startId)
                return START_NOT_STICKY
            }
        }

        val visible = container.appSettingsPreferences.settingsState.value.isFeatureVisible(AppFeature.VOLUME_BOOSTER)
        val snap = boosterEngine.state.value
        if (!VolumeBoosterMath.shouldRunBackgroundService(snap.config, visible)) {
            stopForegroundAndSelf(startId)
            return START_NOT_STICKY
        }

        val notification = buildNotification(snap)
        val startedFg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)
        if (!startedFg) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        lastNotificationUpdateMs = SystemClock.elapsedRealtime()

        if (stateJob == null) {
            stateJob = serviceScope.launch {
                boosterEngine.state.collectLatest { next ->
                    val featVisible = container.appSettingsPreferences.settingsState.value
                        .isFeatureVisible(AppFeature.VOLUME_BOOSTER)
                    if (!VolumeBoosterMath.shouldRunBackgroundService(next.config, featVisible)) {
                        stopForegroundAndSelf(startId)
                        return@collectLatest
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastNotificationUpdateMs >= NOTIFICATION_THROTTLE_MS) {
                        lastNotificationUpdateMs = now
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        runCatching { nm?.notify(null, NOTIFICATION_ID, buildNotification(next)) }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        boosterEngine.turnOffAll()
        stopForegroundAndSelf(startId)
    }

    override fun onDestroy() {
        stateJob?.cancel()
        routeJob?.cancel()
        sessionReceiver?.let { receiver -> runCatching { unregisterReceiver(receiver) } }
        sessionReceiver = null
        routeMonitor?.stop()
        routeMonitor = null
        boosterEngine.onServiceRunningChanged(false)
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(null, NOTIFICATION_ID) }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopForegroundAndSelf(startId: Int) {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching { nm?.cancel(null, NOTIFICATION_ID) }
        stopSelf(startId)
    }

    private fun buildNotification(state: VolumeBoosterRuntimeState): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, ROUTE_VOLUME_BOOSTER)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this, 5100, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cyclePi = PendingIntent.getService(
            this, 5101, Intent(this, VolumeBoosterService::class.java).setAction(ACTION_CYCLE_LEVELER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val resetBoostPi = PendingIntent.getService(
            this, 5102, Intent(this, VolumeBoosterService::class.java).setAction(ACTION_RESET_BOOST),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val turnOffPi = PendingIntent.getService(
            this, 5103, Intent(this, VolumeBoosterService::class.java).setAction(ACTION_TURN_OFF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val scopeLabel = getString(state.scopeStatus.labelRes)
        val gainLabel = VolumeBoosterMath.formatGainDb(state.effectiveGainMillibels)
        val levelerShort = getString(state.levelerMode.shortLabelRes)
        val title = when {
            state.levelerMode != LiveLevelerMode.OFF && state.boostPercent > 0 ->
                getString(R.string.leveler_notif_title_combined, levelerShort, state.boostPercent, gainLabel)
            state.levelerMode != LiveLevelerMode.OFF ->
                getString(R.string.leveler_notif_title_leveler_only, levelerShort)
            else ->
                getString(R.string.booster_notif_title, state.boostPercent, gainLabel)
        }
        val smallIcon = if (state.levelerMode != LiveLevelerMode.OFF) {
            R.drawable.ic_qs_media_leveler
        } else {
            R.drawable.ic_qs_volume_booster
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(scopeLabel)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.leveler_notif_action_cycle), cyclePi)
            .addAction(0, getString(R.string.leveler_notif_action_reset_boost), resetBoostPi)
            .addAction(0, getString(R.string.booster_notif_action_off), turnOffPi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "volume_booster_active"
        const val NOTIFICATION_ID = 43_137
        private const val NOTIFICATION_THROTTLE_MS = 500L
        private const val ROUTE_VOLUME_BOOSTER = "volume_booster"

        private const val ACTION_START = "com.danielsapps.suite1337.action.START_VOLUME_BOOSTER"
        private const val ACTION_STOP = "com.danielsapps.suite1337.action.STOP_VOLUME_BOOSTER"
        private const val ACTION_CYCLE_LEVELER = "com.danielsapps.suite1337.action.LEVELER_CYCLE"
        private const val ACTION_RESET_BOOST = "com.danielsapps.suite1337.action.LEVELER_RESET_BOOST"
        private const val ACTION_STEP_DOWN = "com.danielsapps.suite1337.action.VOLUME_BOOSTER_DOWN"
        private const val ACTION_STEP_UP = "com.danielsapps.suite1337.action.VOLUME_BOOSTER_UP"
        private const val ACTION_TURN_OFF = "com.danielsapps.suite1337.action.VOLUME_BOOSTER_OFF"

        fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.booster_notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }

        fun syncRunning(context: Context, shouldRun: Boolean) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, VolumeBoosterService::class.java)
            if (shouldRun) {
                intent.action = ACTION_START
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
            } else {
                runCatching { appCtx.stopService(intent) }
            }
        }
    }
}
