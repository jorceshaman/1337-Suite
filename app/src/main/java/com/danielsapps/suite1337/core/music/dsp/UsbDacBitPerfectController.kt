package com.danielsapps.suite1337.core.music.dsp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbDacBitPerfectStatus(
    val supportedByOs: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
    val usbDacConnected: Boolean = false,
    val usbDacName: String? = null,
    val bitPerfectSupported: Boolean = false,
    val bitPerfectActive: Boolean = false
)

/**
 * Android 14+ (`API 34+`) **Bit-Perfect USB DAC Mode** controller using
 * `AudioManager.setPreferredMixerAttributes` (`MIXER_BEHAVIOR_BIT_PERFECT`) to bypass Android's
 * system resampler and mixer when a lossless USB-C DAC is attached.
 */
class UsbDacBitPerfectController(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val _status = MutableStateFlow(UsbDacBitPerfectStatus())
    val status: StateFlow<UsbDacBitPerfectStatus> = _status.asStateFlow()

    @Volatile
    private var enabled: Boolean = false
    private var activeDeviceId: Int? = null

    fun setEnabled(enable: Boolean) {
        enabled = enable
        applyOrClear()
    }

    fun onDevicesChanged() {
        applyOrClear()
    }

    fun release() {
        clearCurrent()
    }

    private fun applyOrClear() {
        val am = audioManager ?: run {
            _status.value = UsbDacBitPerfectStatus(bitPerfectActive = false)
            return
        }
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
        val usbDevice = outputs.firstOrNull { d ->
            d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (usbDevice == null) {
            clearCurrent()
            _status.value = UsbDacBitPerfectStatus(
                usbDacConnected = false,
                bitPerfectSupported = false,
                bitPerfectActive = false
            )
            return
        }

        val dacName = runCatching { usbDevice.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } }
            .getOrNull() ?: "USB DAC"

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            _status.value = UsbDacBitPerfectStatus(
                supportedByOs = false,
                usbDacConnected = true,
                usbDacName = dacName,
                bitPerfectSupported = false,
                bitPerfectActive = false
            )
            return
        }

        val supportedAttrs = runCatching { am.getSupportedMixerAttributes(usbDevice) }.getOrNull().orEmpty()
        val bitPerfectAttr = supportedAttrs.firstOrNull { attr ->
            attr.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
        }

        if (!enabled || bitPerfectAttr == null) {
            clearCurrent()
            _status.value = UsbDacBitPerfectStatus(
                supportedByOs = true,
                usbDacConnected = true,
                usbDacName = dacName,
                bitPerfectSupported = bitPerfectAttr != null,
                bitPerfectActive = false
            )
            return
        }

        val applied = runCatching {
            am.setPreferredMixerAttributes(mediaAttributes, usbDevice, bitPerfectAttr)
        }.getOrDefault(false)
        if (applied) {
            activeDeviceId = usbDevice.id
        }
        _status.value = UsbDacBitPerfectStatus(
            supportedByOs = true,
            usbDacConnected = true,
            usbDacName = dacName,
            bitPerfectSupported = true,
            bitPerfectActive = applied
        )
    }

    private fun clearCurrent() {
        val am = audioManager ?: return
        val prevId = activeDeviceId ?: return
        activeDeviceId = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val dev = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == prevId }
                if (dev != null) {
                    am.clearPreferredMixerAttributes(mediaAttributes, dev)
                }
            }
        }
    }
}
