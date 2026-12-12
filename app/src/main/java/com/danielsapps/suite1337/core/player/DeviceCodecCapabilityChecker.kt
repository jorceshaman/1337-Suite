package com.danielsapps.suite1337.core.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import java.util.Locale

data class EncoderCapabilitySnapshot(
    val supportedEncoderMimes: Set<String> = emptySet(),
    val hardwareEncoderMimes: Set<String> = emptySet(),
    val tenBitEncoderMimes: Set<String> = emptySet(),
    val sdkInt: Int = Build.VERSION.SDK_INT
) {
    fun supportsEncoder(mimeType: String?): Boolean {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank()) return false
        if (clean == DeviceCodecCapabilityChecker.MIME_APV) {
            return sdkInt >= 36 && clean in supportedEncoderMimes
        }
        return clean in supportedEncoderMimes
    }

    fun supportsHardwareEncoder(mimeType: String?): Boolean {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank()) return false
        if (clean == DeviceCodecCapabilityChecker.MIME_APV) {
            return sdkInt >= 36 && clean in hardwareEncoderMimes
        }
        return clean in hardwareEncoderMimes
    }

    fun supports10BitEncoder(mimeType: String?): Boolean {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank()) return false
        if (clean == DeviceCodecCapabilityChecker.MIME_APV) {
            return sdkInt >= 36 && clean in supportedEncoderMimes
        }
        return clean in tenBitEncoderMimes
    }

    @StringRes
    fun describeEncoderBackendRes(mimeType: String?): Int {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank()) return R.string.player_backend_stream_copy
        return when {
            supportsHardwareEncoder(clean) -> R.string.player_backend_hw_mediacodec
            supportsEncoder(clean) -> R.string.player_backend_sw_mediacodec
            else -> R.string.player_backend_ffmpeg_sw
        }
    }
}

/**
 * Probes device [MediaCodecList] decoders and encoders once per process to determine whether
 * Jetpack Media3 (`ExoPlayer` / `Transformer`) can decode or hardware-encode advanced codecs
 * natively on this device (e.g. Android 16+ APV, 10-bit HEVC, AV1, VP9, AC-3, E-AC-3) before
 * routing to `LibVLC` or `FfmpegEngine`.
 */
object DeviceCodecCapabilityChecker {

    private val supportedDecoderMimes: Set<String> by lazy {
        runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS)
            buildSet {
                list.codecInfos
                    .filter { !it.isEncoder }
                    .forEach { info ->
                        info.supportedTypes.forEach { type ->
                            add(type.lowercase(Locale.US))
                        }
                    }
            }
        }.getOrDefault(emptySet())
    }

    val encoderCapabilities: EncoderCapabilitySnapshot by lazy {
        runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS)
            val allEncoders = linkedSetOf<String>()
            val hwEncoders = linkedSetOf<String>()
            val tenBitEncoders = linkedSetOf<String>()

            list.codecInfos
                .filter { it.isEncoder }
                .forEach { info ->
                    val isHw = info.isHardwareAccelerated
                    info.supportedTypes.forEach { rawType ->
                        val type = rawType.lowercase(Locale.US)
                        allEncoders.add(type)
                        if (isHw) hwEncoders.add(type)

                        val caps = runCatching { info.getCapabilitiesForType(rawType) }.getOrNull()
                        if (caps != null && has10BitProfile(type, caps)) {
                            tenBitEncoders.add(type)
                        }
                    }
                }

            EncoderCapabilitySnapshot(
                supportedEncoderMimes = allEncoders,
                hardwareEncoderMimes = hwEncoders,
                tenBitEncoderMimes = tenBitEncoders,
                sdkInt = Build.VERSION.SDK_INT
            )
        }.getOrDefault(EncoderCapabilitySnapshot())
    }

    private fun has10BitProfile(mime: String, caps: MediaCodecInfo.CodecCapabilities): Boolean {
        val profiles = caps.profileLevels?.map { it.profile } ?: return false
        return when (mime) {
            MIME_HEVC -> profiles.any {
                it == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    it == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    it == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            }
            MIME_AV1 -> profiles.any {
                it == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 ||
                    it == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                    it == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus
            }
            MIME_VP9 -> profiles.any {
                it == MediaCodecInfo.CodecProfileLevel.VP9Profile2 ||
                    it == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR ||
                    it == MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus ||
                    it == MediaCodecInfo.CodecProfileLevel.VP9Profile3 ||
                    it == MediaCodecInfo.CodecProfileLevel.VP9Profile3HDR
            }
            MIME_H264 -> profiles.any {
                it == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10
            }
            MIME_APV -> Build.VERSION.SDK_INT >= 36
            else -> false
        }
    }

    fun supportsMime(mimeType: String?): Boolean {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (clean.isBlank()) return false
        if (clean == MIME_APV) {
            return Build.VERSION.SDK_INT >= 36 && MIME_APV in supportedDecoderMimes
        }
        return clean in supportedDecoderMimes
    }

    fun supportsEncoderMime(mimeType: String?): Boolean =
        encoderCapabilities.supportsEncoder(mimeType)

    fun supportsHardwareEncoderMime(mimeType: String?): Boolean =
        encoderCapabilities.supportsHardwareEncoder(mimeType)

    fun supports10BitEncoderMime(mimeType: String?): Boolean =
        encoderCapabilities.supports10BitEncoder(mimeType)

    fun supportsApv(): Boolean = supportsMime(MIME_APV)

    fun supportsApvEncoder(): Boolean = supportsEncoderMime(MIME_APV)

    fun supportsAc3(): Boolean = supportsMime(MIME_AC3)

    fun supportsEac3(): Boolean = supportsMime(MIME_EAC3) || supportsMime(MIME_EAC3_JOC)

    fun supportsAv1(): Boolean = supportsMime(MIME_AV1)

    fun supportsHevc(): Boolean = supportsMime(MIME_HEVC)

    const val MIME_APV = "video/apv"
    const val MIME_AV1 = "video/av01"
    const val MIME_HEVC = "video/hevc"
    const val MIME_H264 = "video/avc"
    const val MIME_VP9 = "video/x-vnd.on2.vp9"
    const val MIME_VP8 = "video/x-vnd.on2.vp8"
    const val MIME_AC3 = "audio/ac3"
    const val MIME_EAC3 = "audio/eac3"
    const val MIME_EAC3_JOC = "audio/eac3-joc"
}
