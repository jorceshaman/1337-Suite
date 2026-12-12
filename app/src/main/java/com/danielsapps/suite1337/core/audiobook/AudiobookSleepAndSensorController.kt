package com.danielsapps.suite1337.core.audiobook

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import kotlin.math.sqrt

enum class SleepTimerPreset(val minutes: Int?) {
    OFF(null),
    MIN_5(5),
    MIN_15(15),
    MIN_30(30),
    MIN_45(45),
    MIN_60(60),
    MIN_90(90),
    MIN_120(120),
    END_OF_CHAPTER(null);

    val isActive: Boolean get() = this != OFF
    val isEndOfChapter: Boolean get() = this == END_OF_CHAPTER

    companion object {
        fun fromStored(raw: String?): SleepTimerPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

enum class ShakeSensitivity(val thresholdG: Float) {
    GENTLE(1.55f),
    MEDIUM(2.15f),
    FIRM(2.85f);

    companion object {
        fun fromStored(raw: String?): ShakeSensitivity =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

/**
 * Pure-JVM boundary math for fixed-duration & End-of-Chapter sleep timers plus gentle 60s fade.
 */
object SleepTimerMath {
    const val FADE_WINDOW_MS = 60_000L
    const val CHIME_WINDOW_MS = 3_000L
    private const val GRAVITY_MPS2 = 9.80665f

    fun computeRemainingToEndOfChapterMs(
        currentPositionMs: Long,
        currentChapterEndMs: Long?,
        currentTrackDurationMs: Long
    ): Long {
        val pos = currentPositionMs.coerceAtLeast(0L)
        val targetEnd = when {
            currentChapterEndMs != null && currentChapterEndMs > pos -> currentChapterEndMs
            currentTrackDurationMs > pos -> currentTrackDurationMs
            else -> pos
        }
        return (targetEnd - pos).coerceAtLeast(0L)
    }

    fun computeFadeGain(
        remainingMs: Long,
        fadeWindowMs: Long = FADE_WINDOW_MS,
        fadeEnabled: Boolean = true
    ): Float {
        if (!fadeEnabled || fadeWindowMs <= 0L) return 1f
        if (remainingMs <= 0L) return 0f
        if (remainingMs >= fadeWindowMs) return 1f
        val linear = (remainingMs.toFloat() / fadeWindowMs.toFloat()).coerceIn(0f, 1f)
        // Smooth quadratic ease-out curve for gentle bedtime volume fade
        return (linear * linear).coerceIn(0.05f, 1f)
    }

    fun shouldTriggerChime(
        previousRemainingMs: Long,
        newRemainingMs: Long,
        chimeWindowMs: Long = CHIME_WINDOW_MS
    ): Boolean = previousRemainingMs > chimeWindowMs && newRemainingMs <= chimeWindowMs

    fun accelerationMagnitudeG(ax: Float, ay: Float, az: Float): Float {
        val mag = sqrt((ax * ax + ay * ay + az * az).toDouble()).toFloat()
        return mag / GRAVITY_MPS2
    }
}

/**
 * Pure-JVM debounced accelerometer shake state machine used strictly while the Sleep Timer is active.
 */
class ShakeDetectorStateMachine(
    private var thresholdG: Float = ShakeSensitivity.MEDIUM.thresholdG,
    private val debounceMs: Long = 1_500L
) {
    private var lastTriggerAtMs: Long = -1L

    fun setThresholdG(newThresholdG: Float) {
        thresholdG = newThresholdG.coerceAtLeast(1.1f)
    }

    fun reset() {
        lastTriggerAtMs = -1L
    }

    fun onAccelerometerSample(ax: Float, ay: Float, az: Float, nowMs: Long): Boolean {
        val gForce = SleepTimerMath.accelerationMagnitudeG(ax, ay, az)
        if (gForce < thresholdG) return false
        if (lastTriggerAtMs >= 0L && (nowMs - lastTriggerAtMs) < debounceMs) {
            return false
        }
        lastTriggerAtMs = nowMs
        return true
    }
}

enum class FaceDownAction {
    NONE,
    PAUSE,
    AUTO_RESUME
}

/**
 * Pure-JVM face-down orientation state machine combining Z-axis gravity (`< -7.5 m/s^2`) with an
 * optional proximity guard, stable-hold debounce (`1.2s`), and `15s` pickup auto-resume window.
 */
class FaceDownOrientationStateMachine(
    private val faceDownZThreshold: Float = -7.5f,
    private val faceUpZThreshold: Float = -4.0f,
    private val stableHoldMs: Long = 1_200L,
    private val resumeGraceWindowMs: Long = 15_000L
) {
    private var faceDownSinceMs: Long = -1L
    private var pausedByFaceDownAtMs: Long = -1L

    fun reset() {
        faceDownSinceMs = -1L
        pausedByFaceDownAtMs = -1L
    }

    fun onSample(
        zAxisMps2: Float,
        isNearProximity: Boolean,
        isPlaying: Boolean,
        autoResumeEnabled: Boolean,
        nowMs: Long
    ): FaceDownAction {
        val isFaceDown = zAxisMps2 <= faceDownZThreshold && isNearProximity
        val isPickedUp = zAxisMps2 >= faceUpZThreshold && !isNearProximity

        if (pausedByFaceDownAtMs >= 0L) {
            if (isPlaying) {
                pausedByFaceDownAtMs = -1L
                faceDownSinceMs = -1L
                return FaceDownAction.NONE
            }
            val elapsedSincePause = (nowMs - pausedByFaceDownAtMs).coerceAtLeast(0L)
            if (elapsedSincePause > resumeGraceWindowMs) {
                pausedByFaceDownAtMs = -1L
                return FaceDownAction.NONE
            }
            if (autoResumeEnabled && isPickedUp) {
                pausedByFaceDownAtMs = -1L
                faceDownSinceMs = -1L
                return FaceDownAction.AUTO_RESUME
            }
            return FaceDownAction.NONE
        }

        if (!isPlaying) {
            faceDownSinceMs = -1L
            return FaceDownAction.NONE
        }

        if (isFaceDown) {
            if (faceDownSinceMs < 0L) {
                faceDownSinceMs = nowMs
            } else if ((nowMs - faceDownSinceMs) >= stableHoldMs) {
                faceDownSinceMs = -1L
                pausedByFaceDownAtMs = nowMs
                return FaceDownAction.PAUSE
            }
        } else {
            faceDownSinceMs = -1L
        }
        return FaceDownAction.NONE
    }
}

/**
 * Lifecycle-scoped Android sensor bridge:
 * - Shake-to-Extend accelerometer listener registered strictly while Sleep Timer is active and
 *   unregistered immediately on timer cancel/stop/`ON_STOP`.
 * - Face-Down gravity/accelerometer + proximity listener registered strictly during active
 *   audiobook playback (or the 15s pickup auto-resume window) when enabled.
 */
internal class AudiobookHardwareSensorBridge(
    context: Context,
    private val onShakeDetected: () -> Unit,
    private val onFaceDownAction: (FaceDownAction) -> Unit,
    private val isPlayingProvider: () -> Boolean,
    private val autoResumeProvider: () -> Boolean
) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: accelSensor
    private val proximitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PROXIMITY)

    private val shakeMachine = ShakeDetectorStateMachine()
    private val faceDownMachine = FaceDownOrientationStateMachine()

    @Volatile
    private var isShakeRegistered = false

    @Volatile
    private var isFaceDownRegistered = false

    @Volatile
    private var lastNearProximity = true

    fun updateShakeSensitivity(sensitivity: ShakeSensitivity) {
        shakeMachine.setThresholdG(sensitivity.thresholdG)
    }

    fun setShakeListening(enabled: Boolean) {
        val sm = sensorManager ?: return
        val sensor = accelSensor ?: return
        if (enabled && !isShakeRegistered) {
            shakeMachine.reset()
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
            isShakeRegistered = true
        } else if (!enabled && isShakeRegistered) {
            if (!(isFaceDownRegistered && gravitySensor == accelSensor)) {
                sm.unregisterListener(this, sensor)
            }
            shakeMachine.reset()
            isShakeRegistered = false
        }
    }

    fun setFaceDownListening(enabled: Boolean) {
        val sm = sensorManager ?: return
        val gSensor = gravitySensor ?: return
        if (enabled && !isFaceDownRegistered) {
            faceDownMachine.reset()
            lastNearProximity = proximitySensor == null
            sm.registerListener(this, gSensor, SensorManager.SENSOR_DELAY_NORMAL)
            proximitySensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
            isFaceDownRegistered = true
        } else if (!enabled && isFaceDownRegistered) {
            if (!(isShakeRegistered && gSensor == accelSensor)) {
                sm.unregisterListener(this, gSensor)
            }
            proximitySensor?.let { sm.unregisterListener(this, it) }
            faceDownMachine.reset()
            isFaceDownRegistered = false
        }
    }

    fun unregisterAll() {
        sensorManager?.unregisterListener(this)
        shakeMachine.reset()
        faceDownMachine.reset()
        isShakeRegistered = false
        isFaceDownRegistered = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        val nowMs = System.currentTimeMillis()
        when (e.sensor.type) {
            Sensor.TYPE_PROXIMITY -> {
                val maxRange = e.sensor.maximumRange.takeIf { it > 0f } ?: 5f
                lastNearProximity = e.values.firstOrNull()?.let { it < maxRange * 0.6f } ?: true
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (isShakeRegistered && shakeMachine.onAccelerometerSample(e.values[0], e.values[1], e.values[2], nowMs)) {
                    onShakeDetected()
                }
                if (isFaceDownRegistered && gravitySensor == accelSensor) {
                    evaluateFaceDown(e.values[2], nowMs)
                }
            }
            Sensor.TYPE_GRAVITY -> {
                if (isFaceDownRegistered) {
                    evaluateFaceDown(e.values[2], nowMs)
                }
            }
        }
    }

    private fun evaluateFaceDown(zAxis: Float, nowMs: Long) {
        val action = faceDownMachine.onSample(
            zAxisMps2 = zAxis,
            isNearProximity = if (proximitySensor == null) true else lastNearProximity,
            isPlaying = isPlayingProvider(),
            autoResumeEnabled = autoResumeProvider(),
            nowMs = nowMs
        )
        if (action != FaceDownAction.NONE) {
            onFaceDownAction(action)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun playGentleChimeCue() {
            runCatching {
                val gen = ToneGenerator(AudioManager.STREAM_MUSIC, 30)
                try {
                    gen.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
                    Thread.sleep(220L)
                } finally {
                    gen.release()
                }
            }
        }
    }
}
