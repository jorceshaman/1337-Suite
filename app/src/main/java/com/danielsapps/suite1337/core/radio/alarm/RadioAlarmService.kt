package com.danielsapps.suite1337.core.radio.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.ui.radio.RadioAlarmLockscreenActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.sin

data class ActiveRadioAlarmUiState(
    val isRinging: Boolean = false,
    val alarmId: String = "",
    val label: String = "",
    val stationName: String = "",
    val snoozeMinutes: Int = 9,
    val mode: AlarmPlaybackMode = AlarmPlaybackMode.IDLE
)

/**
 * Foreground wake-up radio alarm service playing strictly on `AudioAttributes.USAGE_ALARM`:
 * - Uses a dedicated `ExoPlayer` wired with a `TeeAudioProcessor` PCM tap verifying genuine decoded
 *   audio within `6_000 ms` ([RadioAlarmWatchdogController]).
 * - Automatically falls back to user's chosen local audio file -> system default alarm ringtone ->
 *   synthesized PCM chime on `USAGE_ALARM` if offline or if no decoded PCM arrives in 6s.
 * - Supports optional progressive gentle volume fade-in, vibration, snooze, dismiss, and full-screen
 *   lockscreen notification. Deterministically releases all players/locks in [onDestroy].
 */
@OptIn(UnstableApi::class)
class RadioAlarmService : Service(), AlarmAudioBackend {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var exoPlayer: ExoPlayer? = null
    private var fallbackMediaPlayer: MediaPlayer? = null
    private var synthesizedTrack: AudioTrack? = null
    private var synthJob: Job? = null
    private var fadeJob: Job? = null
    private var autoStopJob: Job? = null
    private var watchdogStateJob: Job? = null
    private var watchdog: RadioAlarmWatchdogController? = null
    private var activeAlarm: RadioAlarmEntity? = null
    private var alarmStartMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISMISS -> {
                stopAlarmAndSelf()
                return START_NOT_STICKY
            }
            ACTION_SNOOZE -> {
                val alarm = activeAlarm
                val snoozeMin = alarm?.snoozeMinutes ?: 9
                val alarmId = alarm?.alarmId ?: intent.getStringExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID)
                if (!alarmId.isNullOrBlank()) {
                    (application as? VideoEditorApplication)?.container?.radioAlarmCoordinator
                        ?.scheduleSnooze(alarmId, snoozeMin)
                }
                stopAlarmAndSelf()
                return START_NOT_STICKY
            }
        }

        val alarmId = intent?.getStringExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID).orEmpty()
        val initialTitle = getString(R.string.radio_alarm_default_label)
        runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildAlarmNotification(alarmId, initialTitle, initialTitle, AlarmPlaybackMode.CONNECTING_LIVE, 9),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        }

        acquireWakeLock()
        serviceScope.launch {
            val container = (application as? VideoEditorApplication)?.container
            val loaded = if (alarmId.isNotBlank() && container != null) {
                runCatching { container.appDatabase.internetRadioDao().getAlarmById(alarmId) }.getOrNull()
            } else null
            val alarm = loaded ?: RadioAlarmEntity(
                alarmId = alarmId.ifBlank { "default" },
                label = initialTitle,
                stationName = initialTitle
            )
            activeAlarm = alarm
            alarmStartMs = System.currentTimeMillis()
            val station = if (alarm.stationId.isNotBlank() && container != null) {
                runCatching { container.appDatabase.internetRadioDao().getStationById(alarm.stationId) }.getOrNull()
            } else null
            val rawUrl = station?.effectiveStreamUrl?.ifBlank { alarm.streamUrl } ?: alarm.streamUrl
            val resolvedUrl = if (rawUrl.isNotBlank() && container != null) {
                runCatching { container.radioBrowserClient.unwrapPlayableStreamUrl(rawUrl, maxDepth = 2).playableUrl }
                    .getOrDefault(rawUrl)
            } else rawUrl

            if (alarm.vibrateEnabled) startVibration()

            val controller = RadioAlarmWatchdogController(
                scope = serviceScope,
                backend = this@RadioAlarmService,
                isNetworkAvailable = ::isNetworkConnected
            )
            watchdog = controller
            watchdogStateJob?.cancel()
            watchdogStateJob = serviceScope.launch {
                controller.state.collect { ws ->
                    val label = alarm.label.ifBlank { getString(R.string.radio_alarm_default_label) }
                    val stationLabel = alarm.stationName.ifBlank { label }
                    _activeAlarmState.value = ActiveRadioAlarmUiState(
                        isRinging = ws.mode != AlarmPlaybackMode.STOPPED && ws.mode != AlarmPlaybackMode.IDLE,
                        alarmId = alarm.alarmId,
                        label = label,
                        stationName = stationLabel,
                        snoozeMinutes = alarm.snoozeMinutes,
                        mode = ws.mode
                    )
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(
                        NOTIFICATION_ID,
                        buildAlarmNotification(alarm.alarmId, label, stationLabel, ws.mode, alarm.snoozeMinutes)
                    )
                }
            }

            controller.start(streamUrl = resolvedUrl, fallbackAudioUri = alarm.fallbackAudioUri)
            startVolumeRamp(alarm.progressiveFadeInSec, alarm.targetVolumePercent)
            startAutoStopTimer(alarm.autoStopMinutes)
            launchLockscreenUi(alarm.alarmId)
        }
        return START_NOT_STICKY
    }

    override fun startLiveStream(streamUrl: String) {
        stopLiveStream()
        val ua = (application as? VideoEditorApplication)?.container?.radioUserAgent ?: "1337Suite (Android)"
        val pcmSink = object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = Unit
            override fun handleBuffer(buffer: ByteBuffer) {
                if (buffer.remaining() > 0) {
                    watchdog?.onDecodedPcmAudioEmitted(buffer.remaining())
                }
            }
        }
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(pcmSink)))
                .build()
        }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(5_000)
            .setReadTimeoutMs(6_000)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 15_000, 500, 1_000)
            .build()
        val attrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_ALARM)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, false)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_BUFFERING) {
                    watchdog?.onLiveStreamBuffering()
                } else if (playbackState == Player.STATE_ENDED) {
                    watchdog?.onLiveStreamError("stream_ended")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                watchdog?.onLiveStreamError(error.message ?: "exo_error")
            }
        })
        player.volume = AlarmVolumeRampCalculator.computeVolume(
            elapsedMs = System.currentTimeMillis() - alarmStartMs,
            fadeInSeconds = activeAlarm?.progressiveFadeInSec ?: 0,
            targetVolumePercent = activeAlarm?.targetVolumePercent ?: 80
        )
        player.setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
        player.prepare()
        player.playWhenReady = true
        exoPlayer = player
    }

    override fun stopLiveStream() {
        exoPlayer?.let { p ->
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        exoPlayer = null
    }

    override fun startFallbackTone(fallbackAudioUri: String) {
        stopFallbackTone()
        val candidates = buildList {
            if (fallbackAudioUri.isNotBlank()) add(runCatching { Uri.parse(fallbackAudioUri) }.getOrNull())
            add(runCatching { RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) }.getOrNull())
            add(runCatching { RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE) }.getOrNull())
        }.filterNotNull()

        val vol = AlarmVolumeRampCalculator.computeVolume(
            elapsedMs = System.currentTimeMillis() - alarmStartMs,
            fadeInSeconds = activeAlarm?.progressiveFadeInSec ?: 0,
            targetVolumePercent = activeAlarm?.targetVolumePercent ?: 80
        )
        for (uri in candidates) {
            val started = runCatching {
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AndroidAudioAttributes.Builder()
                        .setUsage(AndroidAudioAttributes.USAGE_ALARM)
                        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                mp.setDataSource(this, uri)
                mp.isLooping = true
                mp.setVolume(vol, vol)
                mp.prepare()
                mp.start()
                fallbackMediaPlayer = mp
                true
            }.getOrDefault(false)
            if (started) return
        }
        // Final fail-safe: synthesize a pleasant two-tone chime loop on USAGE_ALARM.
        startSynthesizedChimeFallback(vol)
    }

    private fun startSynthesizedChimeFallback(initialVol: Float) {
        synthJob?.cancel()
        val sampleRate = 24_000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate / 2)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AndroidAudioAttributes.Builder()
                        .setUsage(AndroidAudioAttributes.USAGE_ALARM)
                        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return
        runCatching {
            track.setVolume(initialVol)
            track.play()
        }
        synthesizedTrack = track
        synthJob = serviceScope.launch(Dispatchers.IO) {
            val frame = ShortArray(sampleRate / 2)
            for (i in frame.indices) {
                val t = i.toDouble() / sampleRate
                val env = if (i < 1_200) i / 1_200.0 else if (i > frame.size - 2_400) (frame.size - i) / 2_400.0 else 1.0
                val wave = 0.55 * sin(2.0 * PI * 523.25 * t) + 0.45 * sin(2.0 * PI * 659.25 * t)
                frame[i] = (wave * env * 20_000).toInt().toShort()
            }
            val silence = ShortArray(sampleRate / 2)
            while (isActive && synthesizedTrack === track) {
                runCatching {
                    track.write(frame, 0, frame.size)
                    track.write(silence, 0, silence.size)
                }.onFailure { break }
            }
        }
    }

    override fun stopFallbackTone() {
        synthJob?.cancel()
        synthJob = null
        synthesizedTrack?.let { tr ->
            runCatching { tr.stop() }
            runCatching { tr.release() }
        }
        synthesizedTrack = null
        fallbackMediaPlayer?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        fallbackMediaPlayer = null
    }

    override fun applyVolume(volumeFraction: Float) {
        val v = volumeFraction.coerceIn(0f, 1f)
        runCatching { exoPlayer?.volume = v }
        runCatching { fallbackMediaPlayer?.setVolume(v, v) }
        runCatching { synthesizedTrack?.setVolume(v) }
    }

    private fun startVolumeRamp(fadeInSec: Int, targetPercent: Int) {
        fadeJob?.cancel()
        if (fadeInSec <= 0) {
            applyVolume(targetPercent / 100f)
            return
        }
        fadeJob = serviceScope.launch {
            val endMs = fadeInSec * 1_000L
            while (isActive) {
                val elapsed = System.currentTimeMillis() - alarmStartMs
                applyVolume(AlarmVolumeRampCalculator.computeVolume(elapsed, fadeInSec, targetPercent))
                if (elapsed >= endMs) break
                delay(200L)
            }
        }
    }

    private fun startAutoStopTimer(autoStopMinutes: Int) {
        autoStopJob?.cancel()
        val mins = autoStopMinutes.coerceIn(5, 120)
        autoStopJob = serviceScope.launch {
            delay(mins * 60_000L)
            stopAlarmAndSelf()
        }
    }

    private fun isNetworkConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
    }

    private fun startVibration() {
        val vib = (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            ?: return
        runCatching {
            vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 450L, 350L, 450L, 800L), 0))
        }
    }

    private fun stopVibration() {
        val vib = (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            ?: return
        runCatching { vib.cancel() }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "1337Suite:RadioAlarmWakeLock").apply {
            setReferenceCounted(false)
            runCatching { acquire(10 * 60_000L) }
        }
    }

    private fun launchLockscreenUi(alarmId: String) {
        runCatching {
            startActivity(
                Intent(this, RadioAlarmLockscreenActivity::class.java).apply {
                    putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            )
        }
    }

    private fun buildAlarmNotification(
        alarmId: String,
        label: String,
        stationName: String,
        mode: AlarmPlaybackMode,
        snoozeMinutes: Int
    ): Notification {
        val fullScreenIntent = Intent(this, RadioAlarmLockscreenActivity::class.java).apply {
            putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val fullScreenPi = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismissPi = PendingIntent.getService(
            this,
            NOTIFICATION_ID + 1,
            Intent(this, RadioAlarmService::class.java).apply {
                action = ACTION_DISMISS
                putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snoozePi = PendingIntent.getService(
            this,
            NOTIFICATION_ID + 2,
            Intent(this, RadioAlarmService::class.java).apply {
                action = ACTION_SNOOZE
                putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val contentText = when (mode) {
            AlarmPlaybackMode.LIVE_RADIO_ACTIVE -> getString(R.string.radio_alarm_notif_live, stationName)
            AlarmPlaybackMode.FALLBACK_TONE_ACTIVE -> getString(R.string.radio_alarm_notif_fallback)
            else -> getString(R.string.radio_alarm_lock_connecting)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.radio_alarm_notif_title, label))
            .setContentText(contentText)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setFullScreenIntent(fullScreenPi, true)
            .setContentIntent(fullScreenPi)
            .addAction(0, getString(R.string.radio_alarm_btn_snooze, snoozeMinutes), snoozePi)
            .addAction(0, getString(R.string.radio_alarm_btn_dismiss), dismissPi)
            .build()
    }

    private fun stopAlarmAndSelf() {
        fadeJob?.cancel()
        autoStopJob?.cancel()
        watchdogStateJob?.cancel()
        watchdog?.stop()
        stopLiveStream()
        stopFallbackTone()
        stopVibration()
        _activeAlarmState.value = ActiveRadioAlarmUiState()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        fadeJob?.cancel()
        autoStopJob?.cancel()
        watchdogStateJob?.cancel()
        watchdog?.stop()
        stopLiveStream()
        stopFallbackTone()
        stopVibration()
        _activeAlarmState.value = ActiveRadioAlarmUiState()
        wakeLock?.let { wl -> runCatching { if (wl.isHeld) wl.release() } }
        wakeLock = null
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "suite1337_radio_alarms"
        const val NOTIFICATION_ID = 49_133
        const val ACTION_START_ALARM = "com.danielsapps.suite1337.action.RADIO_ALARM_START"
        const val ACTION_SNOOZE = "com.danielsapps.suite1337.action.RADIO_ALARM_SNOOZE"
        const val ACTION_DISMISS = "com.danielsapps.suite1337.action.RADIO_ALARM_DISMISS"

        private val _activeAlarmState = MutableStateFlow(ActiveRadioAlarmUiState())
        val activeAlarmState: StateFlow<ActiveRadioAlarmUiState> = _activeAlarmState.asStateFlow()

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.radio_alarm_notif_channel),
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
        }

        fun startAlarm(context: Context, alarmId: String) {
            val intent = Intent(context, RadioAlarmService::class.java).apply {
                action = ACTION_START_ALARM
                putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendAction(context: Context, action: String, alarmId: String = "") {
            val intent = Intent(context, RadioAlarmService::class.java).apply {
                this.action = action
                if (alarmId.isNotBlank()) putExtra(RadioAlarmCoordinator.EXTRA_ALARM_ID, alarmId)
            }
            runCatching { context.startService(intent) }
        }
    }
}
