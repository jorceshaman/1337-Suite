package com.danielsapps.suite1337.core.camera.pro

import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import kotlin.math.roundToInt

data class ProCaptureRequestParams(
    val mode: ProCameraMode = ProCameraMode.PHOTO,
    val computationalMode: ProComputationalMode = ProComputationalMode.SINGLE,
    val captureFormat: ProCaptureFormat = ProCaptureFormat.RAW_PLUS_JPEG,
    val resolutionTier: ProResolutionTier = ProResolutionTier.BINNED_STANDARD,
    val isoAuto: Boolean = true,
    val isoValue: Int = 100,
    val shutterAuto: Boolean = true,
    val shutterNs: Long = 8_000_000L,
    val evStepIndex: Int = 0,
    val aeAfLocked: Boolean = false,
    val wbPreset: ProWhiteBalancePreset = ProWhiteBalancePreset.AUTO,
    val wbKelvin: Int = 5500,
    val wbTint: Float = 0f,
    val focusAuto: Boolean = true,
    val focusDistanceDiopters: Float = 0f,
    val videoColorProfile: ProVideoColorProfile = ProVideoColorProfile.STANDARD_SDR,
    val videoFps: ProVideoFps = ProVideoFps.FPS_30,
    val computeHistogram: Boolean = true,
    val computePeaking: Boolean = false,
    val detectPalm: Boolean = false,
    val exifOrientationDegrees: Int = 0
)

data class SizeSpec(
    val width: Int,
    val height: Int
) {
    val pixelCount: Long get() = width.toLong() * height.toLong()
    val megapixels: Double get() = pixelCount.toDouble() / 1_000_000.0
    val roundedMegapixels: Int get() = megapixels.roundToInt()
}

enum class ProCameraMode(@param:StringRes @get:StringRes val labelRes: Int) {
    PHOTO(R.string.pro_camera_mode_photo),
    VIDEO(R.string.pro_camera_mode_video)
}

enum class ProCaptureFormat(
    @param:StringRes @get:StringRes val labelRes: Int,
    val includesRaw: Boolean,
    val includesProcessed: Boolean
) {
    RAW_DNG(R.string.pro_camera_format_raw_dng, includesRaw = true, includesProcessed = false),
    JPEG(R.string.pro_camera_format_jpeg, includesRaw = false, includesProcessed = true),
    HEIC(R.string.pro_camera_format_heic, includesRaw = false, includesProcessed = true),
    RAW_PLUS_JPEG(R.string.pro_camera_format_raw_plus_jpeg, includesRaw = true, includesProcessed = true)
}

enum class ProResolutionTier(@param:StringRes @get:StringRes val labelRes: Int) {
    BINNED_STANDARD(R.string.pro_camera_res_binned_12mp),
    MAX_RES_50MP(R.string.pro_camera_res_50mp),
    MAX_RES_200MP(R.string.pro_camera_res_200mp)
}

enum class ProWhiteBalancePreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val kelvin: Int,
    val isManualGains: Boolean
) {
    AUTO(R.string.pro_camera_wb_auto, 5500, isManualGains = false),
    DAYLIGHT(R.string.pro_camera_wb_daylight, 5500, isManualGains = true),
    CLOUDY(R.string.pro_camera_wb_cloudy, 6500, isManualGains = true),
    SHADE(R.string.pro_camera_wb_shade, 7500, isManualGains = true),
    TUNGSTEN(R.string.pro_camera_wb_tungsten, 3200, isManualGains = true),
    FLUORESCENT(R.string.pro_camera_wb_fluorescent, 4200, isManualGains = true),
    FLASH(R.string.pro_camera_wb_flash, 5800, isManualGains = true),
    MANUAL_KELVIN(R.string.pro_camera_wb_manual, 5500, isManualGains = true)
}

enum class ProManualControlTab(@param:StringRes @get:StringRes val labelRes: Int) {
    ISO(R.string.pro_camera_ctrl_iso),
    SHUTTER(R.string.pro_camera_ctrl_shutter),
    EV(R.string.pro_camera_ctrl_ev),
    WB(R.string.pro_camera_ctrl_wb),
    FOCUS(R.string.pro_camera_ctrl_focus)
}

enum class FocusPeakingColor(
    @param:StringRes @get:StringRes val labelRes: Int,
    val argbHex: Long
) {
    OFF(R.string.pro_camera_peaking_off, 0x00000000L),
    RED(R.string.pro_camera_peaking_red, 0xFFFF3D00L),
    GREEN(R.string.pro_camera_peaking_green, 0xFF00E676L),
    YELLOW(R.string.pro_camera_peaking_yellow, 0xFFFFEA00L),
    WHITE(R.string.pro_camera_peaking_white, 0xFFFFFFFFL)
}

enum class FramingGridMode(@param:StringRes @get:StringRes val labelRes: Int) {
    NONE(R.string.pro_camera_grid_none),
    RULE_OF_THIRDS(R.string.pro_camera_grid_thirds),
    GOLDEN_RATIO(R.string.pro_camera_grid_golden),
    CENTER_CROSS(R.string.pro_camera_grid_cross),
    SQUARE(R.string.pro_camera_grid_square)
}

enum class SelfTimerSeconds(
    val seconds: Int,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    OFF(0, R.string.pro_camera_timer_off),
    SEC_2(2, R.string.pro_camera_timer_2s),
    SEC_5(5, R.string.pro_camera_timer_5s),
    SEC_10(10, R.string.pro_camera_timer_10s)
}

enum class ProVideoColorProfile(@param:StringRes @get:StringRes val labelRes: Int) {
    STANDARD_SDR(R.string.pro_camera_video_profile_sdr),
    FLAT_LOG_CURVE(R.string.pro_camera_video_profile_log),
    HLG_10BIT(R.string.pro_camera_video_profile_hlg)
}

enum class ProVideoFps(
    val fps: Int,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    FPS_24(24, R.string.pro_camera_video_fps_24),
    FPS_30(30, R.string.pro_camera_video_fps_30),
    FPS_60(60, R.string.pro_camera_video_fps_60)
}

enum class ProVideoMicSource(@param:StringRes @get:StringRes val labelRes: Int) {
    CAMCORDER(R.string.pro_camera_video_mic_camcorder),
    UNPROCESSED(R.string.pro_camera_video_mic_unprocessed),
    EXTERNAL_USB_C(R.string.pro_camera_video_mic_usb)
}

enum class ProVideoLutOutputMode(@param:StringRes @get:StringRes val labelRes: Int) {
    MONITOR_ONLY_CLEAN_LOG(R.string.pro_camera_video_lut_monitor_only),
    BAKE_LUT_MEDIA3_GPU(R.string.pro_camera_video_lut_bake)
}

enum class ProSaveDestinationKind {
    DEFAULT_DCIM_SUITE,
    CUSTOM_SAF_TREE,
    UNLOCKED_NOMEDIA_DIR,
    FOLDER_SYNC_PAIRED_DIR
}

data class ProSaveTarget(
    val id: String,
    val kind: ProSaveDestinationKind,
    val displayLabel: String,
    val explicitTreeUri: String? = null,
    val absoluteDirPath: String? = null,
    val relativePath: String? = null
)

data class ProLensInfo(
    val cameraId: String,
    val logicalParentId: String?,
    val isPhysicalSubCamera: Boolean,
    val isFrontFacing: Boolean,
    val focalLengthMm: Float,
    val equivalent35mmMm: Float,
    val zoomBadge: String,
    val supportsRawSensor: Boolean,
    val supportsHeic: Boolean,
    val supportsMaxResolutionSensor: Boolean,
    val standardJpegSizes: List<SizeSpec>,
    val maxResolutionSizes: List<SizeSpec>,
    val rawSizes: List<SizeSpec>,
    val maxResolutionRawSizes: List<SizeSpec>,
    val isoRange: IntRange,
    val exposureTimeNsRange: LongRange,
    val evCompensationRange: IntRange,
    val evStepRatio: Float,
    val minFocusDistanceDiopters: Float,
    val supportsManualFocus: Boolean,
    val supportsManualSensor: Boolean,
    val supportsHlg10Video: Boolean,
    val sensorOrientation: Int,
    val yuvSizes: List<SizeSpec> = emptyList()
) {
    val maxAvailableMp: Int
        get() {
            val maxSize = (maxResolutionSizes + standardJpegSizes + maxResolutionRawSizes + rawSizes)
                .maxByOrNull { it.pixelCount }
            return maxSize?.roundedMegapixels ?: 12
        }

    val openCameraId: String
        get() = logicalParentId ?: cameraId

    val requiresPhysicalOutputId: Boolean
        get() = logicalParentId != null && logicalParentId != cameraId
}

data class ProCameraCaptureOutcome(
    val primaryUri: Uri,
    val secondaryUri: Uri? = null,
    val primaryDisplayName: String,
    val isDng: Boolean,
    val mimeType: String,
    val isDrizzle48Mp: Boolean = false,
    val hasUltraHdrGainmap: Boolean = false
)

data class ProCameraCustomPreset(
    val slot: Int,
    val mode: ProCameraMode = ProCameraMode.PHOTO,
    val computationalMode: ProComputationalMode = ProComputationalMode.SINGLE,
    val captureFormat: ProCaptureFormat = ProCaptureFormat.RAW_PLUS_JPEG,
    val resolutionTier: ProResolutionTier = ProResolutionTier.BINNED_STANDARD,
    val isoAuto: Boolean = true,
    val isoValue: Int = 100,
    val shutterAuto: Boolean = true,
    val shutterNs: Long = 8_000_000L,
    val evStepIndex: Int = 0,
    val wbPreset: ProWhiteBalancePreset = ProWhiteBalancePreset.AUTO,
    val wbKelvin: Int = 5500,
    val wbTint: Float = 0f,
    val focusAuto: Boolean = true,
    val focusDistanceDiopters: Float = 0f,
    val peakingColor: FocusPeakingColor = FocusPeakingColor.OFF,
    val showZebra: Boolean = false,
    val showHistogram: Boolean = true,
    val showSpiritLevel: Boolean = true,
    val framingGrid: FramingGridMode = FramingGridMode.RULE_OF_THIRDS,
    val selfTimer: SelfTimerSeconds = SelfTimerSeconds.OFF,
    val palmGestureEnabled: Boolean = false,
    val videoColorProfile: ProVideoColorProfile = ProVideoColorProfile.STANDARD_SDR,
    val videoFps: ProVideoFps = ProVideoFps.FPS_30,
    val videoMicSource: ProVideoMicSource = ProVideoMicSource.CAMCORDER,
    val videoLutOutputMode: ProVideoLutOutputMode = ProVideoLutOutputMode.MONITOR_ONLY_CLEAN_LOG,
    val selectedLutId: String? = null
)

object ProCameraPresetCodec {
    private const val MAX_SLOT = 3

    fun encodeMap(presets: Map<Int, ProCameraCustomPreset>): String {
        val pairs = presets.entries
            .filter { it.key in 1..MAX_SLOT }
            .sortedBy { it.key }
            .map { (slot, preset) -> slot.toString() to encodePreset(preset.copy(slot = slot)) }
        return ImmichJson.stringify(ImmichJson.obj(*pairs.toTypedArray()))
    }

    fun decodeMap(rawJson: String?): Map<Int, ProCameraCustomPreset> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyMap()
        return buildMap {
            for (slot in 1..MAX_SLOT) {
                val obj = root.obj(slot.toString()) ?: continue
                put(slot, decodePreset(slot, obj))
            }
        }
    }

    fun mergeJson(existingJson: String?, incomingJson: String?): String {
        val merged = LinkedHashMap<Int, ProCameraCustomPreset>()
        merged.putAll(decodeMap(existingJson))
        merged.putAll(decodeMap(incomingJson))
        return encodeMap(merged)
    }

    private fun encodePreset(p: ProCameraCustomPreset): ImmichJsonObject = ImmichJson.obj(
        "slot" to p.slot,
        "mode" to p.mode.name,
        "computationalMode" to p.computationalMode.name,
        "captureFormat" to p.captureFormat.name,
        "resolutionTier" to p.resolutionTier.name,
        "isoAuto" to p.isoAuto,
        "isoValue" to p.isoValue,
        "shutterAuto" to p.shutterAuto,
        "shutterNs" to p.shutterNs,
        "evStepIndex" to p.evStepIndex,
        "wbPreset" to p.wbPreset.name,
        "wbKelvin" to p.wbKelvin,
        "wbTint" to p.wbTint.toDouble(),
        "focusAuto" to p.focusAuto,
        "focusDistanceDiopters" to p.focusDistanceDiopters.toDouble(),
        "peakingColor" to p.peakingColor.name,
        "showZebra" to p.showZebra,
        "showHistogram" to p.showHistogram,
        "showSpiritLevel" to p.showSpiritLevel,
        "framingGrid" to p.framingGrid.name,
        "selfTimer" to p.selfTimer.name,
        "palmGestureEnabled" to p.palmGestureEnabled,
        "videoColorProfile" to p.videoColorProfile.name,
        "videoFps" to p.videoFps.name,
        "videoMicSource" to p.videoMicSource.name,
        "videoLutOutputMode" to p.videoLutOutputMode.name,
        "selectedLutId" to p.selectedLutId
    )

    private fun decodePreset(slot: Int, obj: ImmichJsonObject): ProCameraCustomPreset = ProCameraCustomPreset(
        slot = slot,
        mode = enumOr(obj.string("mode"), ProCameraMode.PHOTO),
        computationalMode = enumOr(obj.string("computationalMode"), ProComputationalMode.SINGLE),
        captureFormat = enumOr(obj.string("captureFormat"), ProCaptureFormat.RAW_PLUS_JPEG),
        resolutionTier = enumOr(obj.string("resolutionTier"), ProResolutionTier.BINNED_STANDARD),
        isoAuto = obj.boolean("isoAuto") ?: true,
        isoValue = (obj.int("isoValue") ?: 100).coerceIn(25, 25600),
        shutterAuto = obj.boolean("shutterAuto") ?: true,
        shutterNs = (obj.long("shutterNs") ?: 8_000_000L).coerceIn(83_333L, 30_000_000_000L),
        evStepIndex = (obj.int("evStepIndex") ?: 0).coerceIn(-30, 30),
        wbPreset = enumOr(obj.string("wbPreset"), ProWhiteBalancePreset.AUTO),
        wbKelvin = (obj.int("wbKelvin") ?: 5500).coerceIn(2000, 10000),
        wbTint = (obj.double("wbTint")?.toFloat() ?: 0f).coerceIn(-50f, 50f),
        focusAuto = obj.boolean("focusAuto") ?: true,
        focusDistanceDiopters = (obj.double("focusDistanceDiopters")?.toFloat() ?: 0f).coerceIn(0f, 30f),
        peakingColor = enumOr(obj.string("peakingColor"), FocusPeakingColor.OFF),
        showZebra = obj.boolean("showZebra") ?: false,
        showHistogram = obj.boolean("showHistogram") ?: true,
        showSpiritLevel = obj.boolean("showSpiritLevel") ?: true,
        framingGrid = enumOr(obj.string("framingGrid"), FramingGridMode.RULE_OF_THIRDS),
        selfTimer = enumOr(obj.string("selfTimer"), SelfTimerSeconds.OFF),
        palmGestureEnabled = obj.boolean("palmGestureEnabled") ?: false,
        videoColorProfile = enumOr(obj.string("videoColorProfile"), ProVideoColorProfile.STANDARD_SDR),
        videoFps = enumOr(obj.string("videoFps"), ProVideoFps.FPS_30),
        videoMicSource = enumOr(obj.string("videoMicSource"), ProVideoMicSource.CAMCORDER),
        videoLutOutputMode = enumOr(obj.string("videoLutOutputMode"), ProVideoLutOutputMode.MONITOR_ONLY_CLEAN_LOG),
        selectedLutId = obj.nonBlankString("selectedLutId")
    )

    private inline fun <reified E : Enum<E>> enumOr(raw: String?, fallback: E): E =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
