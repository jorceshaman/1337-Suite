package com.danielsapps.suite1337.core.camera.pro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.danielsapps.suite1337.core.camera.burst.GyroSampleRingBuffer
import com.danielsapps.suite1337.core.camera.burst.TripodGyroWindow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

data class SpiritLevelState(
    val rollDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val isLevel: Boolean = false,
    val exifOrientationDegrees: Int = 0,
    val isTripodStable: Boolean = false,
    val gyroRmsRadSec: Float = 0f
)

/**
 * Dual-axis gyroscope/accelerometer spirit level (`TYPE_ROTATION_VECTOR` with `TYPE_ACCELEROMETER`
 * fallback), `TYPE_GYROSCOPE` tripod stability monitor + inter-frame sample ring buffer, and
 * discrete EXIF capture orientation helper. Deterministically unregisters on [stop].
 */
class ProCameraOrientationAndLevelSensor(
    context: Context,
    private val onUpdate: (SpiritLevelState) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var isRegistered = false
    private var isGyroRegistered = false
    private var lastEmitMs = 0L
    private var lastGyroEmitMs = 0L

    val gyroRingBuffer = GyroSampleRingBuffer(capacity = 256)
    val tripodWindow = TripodGyroWindow()

    @Volatile
    private var lastState = SpiritLevelState()

    fun start() {
        val sm = sensorManager ?: return
        if (!isRegistered) {
            val target = rotationSensor ?: accelSensor
            if (target != null) {
                isRegistered = sm.registerListener(this, target, SensorManager.SENSOR_DELAY_UI)
            }
        }
        if (!isGyroRegistered && gyroSensor != null) {
            isGyroRegistered = sm.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun startGyroOnly() {
        val sm = sensorManager ?: return
        if (!isGyroRegistered && gyroSensor != null) {
            isGyroRegistered = sm.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        if (isRegistered || isGyroRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            isRegistered = false
            isGyroRegistered = false
        }
        tripodWindow.reset()
        gyroRingBuffer.clear()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        val nowMs = System.currentTimeMillis()
        if (ev.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (ev.values.size >= 3) {
                val wx = ev.values[0]
                val wy = ev.values[1]
                val wz = ev.values[2]
                gyroRingBuffer.record(ev.timestamp, wx, wy, wz)
                val stable = tripodWindow.push(ev.timestamp, wx, wy, wz)
                val rms = tripodWindow.lastRmsRadSec
                if (nowMs - lastGyroEmitMs >= 180L || stable != lastState.isTripodStable) {
                    lastGyroEmitMs = nowMs
                    val updated = lastState.copy(isTripodStable = stable, gyroRmsRadSec = rms)
                    lastState = updated
                    onUpdate(updated)
                }
            }
            return
        }
        if (nowMs - lastEmitMs < 60L) return
        lastEmitMs = nowMs

        val rollDeg: Float
        val pitchDeg: Float
        val exifDeg: Int

        if (ev.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, ev.values)
            SensorManager.getOrientation(rotationMatrix, orientationAngles)
            pitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat().coerceIn(-90f, 90f)
            rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat().coerceIn(-180f, 180f)
            exifDeg = discreteOrientationFromAngles(rollDeg, pitchDeg)
        } else {
            val gx = ev.values[0]
            val gy = ev.values[1]
            val gz = ev.values[2]
            rollDeg = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat().coerceIn(-180f, 180f)
            pitchDeg = Math.toDegrees(atan2(gz.toDouble(), kotlin.math.sqrt((gx * gx + gy * gy).toDouble()))).toFloat()
            exifDeg = discreteOrientationFromGravity(gx, gy)
        }

        val level = abs(rollDeg) < 1.2f && abs(pitchDeg) < 2.5f
        val updated = SpiritLevelState(
            rollDeg = (rollDeg * 10f).roundToInt() / 10f,
            pitchDeg = (pitchDeg * 10f).roundToInt() / 10f,
            isLevel = level,
            exifOrientationDegrees = exifDeg,
            isTripodStable = tripodWindow.isTripodStable,
            gyroRmsRadSec = tripodWindow.lastRmsRadSec
        )
        lastState = updated
        onUpdate(updated)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun discreteOrientationFromAngles(rollDeg: Float, pitchDeg: Float): Int {
        if (abs(pitchDeg) > 65f) return 0
        return when {
            rollDeg in -45f..45f -> 0
            rollDeg > 45f && rollDeg <= 135f -> 90
            rollDeg < -45f && rollDeg >= -135f -> 270
            else -> 180
        }
    }

    private fun discreteOrientationFromGravity(gx: Float, gy: Float): Int = when {
        abs(gy) >= abs(gx) -> if (gy >= 0f) 0 else 180
        gx > 0f -> 90
        else -> 270
    }
}
