package com.danielsapps.suite1337.core.media.dsp

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Zero-permission, lazy [AudioDeviceCallback] monitor resolving the active audio output route
 * (*USB DAC / Car*, *Bluetooth*, *Wired Headset*, or *Speaker*) without `BLUETOOTH_CONNECT`.
 */
class AudioOutputRouteMonitor(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private val _activeRoute = MutableStateFlow(AudioOutputRouteKey(AudioOutputProfileType.SPEAKER))
    val activeRoute: StateFlow<AudioOutputRouteKey> = _activeRoute.asStateFlow()

    @Volatile
    private var isRegistered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshRoute()
        }
    }

    fun start() {
        if (isRegistered) return
        val am = audioManager ?: return
        runCatching {
            am.registerAudioDeviceCallback(callback, handler)
            isRegistered = true
        }
        refreshRoute()
    }

    fun stop() {
        if (!isRegistered) return
        val am = audioManager ?: return
        runCatching {
            am.unregisterAudioDeviceCallback(callback)
        }
        isRegistered = false
    }

    fun refreshRoute() {
        val am = audioManager ?: return
        val outputs = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        }.getOrNull().orEmpty()
        _activeRoute.value = resolveRouteFromDevices(outputs)
    }

    companion object {
        fun resolveRouteFromDevices(devices: Array<out AudioDeviceInfo>): AudioOutputRouteKey {
            val usb = devices.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                    d.type == AudioDeviceInfo.TYPE_AUX_LINE
            }
            if (usb != null) {
                return AudioOutputRouteKey(AudioOutputProfileType.USB_DAC_CAR, null)
            }

            val bt = devices.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (d.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            d.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                            d.type == AudioDeviceInfo.TYPE_BLE_BROADCAST))
            }
            if (bt != null) {
                val label = runCatching { bt.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
                    .getOrNull()
                return AudioOutputRouteKey(AudioOutputProfileType.BLUETOOTH, label)
            }

            val wired = devices.firstOrNull { d ->
                d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    d.type == AudioDeviceInfo.TYPE_LINE_ANALOG ||
                    d.type == AudioDeviceInfo.TYPE_LINE_DIGITAL
            }
            if (wired != null) {
                return AudioOutputRouteKey(AudioOutputProfileType.WIRED_HEADSET, null)
            }

            return AudioOutputRouteKey(AudioOutputProfileType.SPEAKER, null)
        }
    }
}
