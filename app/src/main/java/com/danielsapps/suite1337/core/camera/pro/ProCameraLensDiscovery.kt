package com.danielsapps.suite1337.core.camera.pro

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import kotlin.math.abs

/**
 * Enumerates logical and physical rear/front Camera2 lenses via
 * [CameraCharacteristics.LOGICAL_MULTI_CAMERA_PHYSICAL_IDS], probing RAW (`ImageFormat.RAW_SENSOR`),
 * HEIC, `ULTRA_HIGH_RESOLUTION_SENSOR` (`SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION`),
 * manual sensor ranges, and 10-bit HLG video capability independently per lens.
 */
object ProCameraLensDiscovery {

    fun discoverLenses(context: Context): List<ProLensInfo> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return emptyList()
        val publicIds = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        if (publicIds.isEmpty()) return emptyList()

        val publicSet = publicIds.toHashSet()
        val discovered = LinkedHashMap<String, RawLensDescriptor>()

        for (id in publicIds) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val physicalIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
            if (physicalIds.size > 1) {
                for (physId in physicalIds) {
                    val physChars = runCatching { manager.getCameraCharacteristics(physId) }.getOrNull() ?: continue
                    val directOpenable = physId in publicSet
                    val descriptor = inspectCamera(
                        cameraId = physId,
                        logicalParentId = if (directOpenable) null else id,
                        isPhysicalSubCamera = true,
                        chars = physChars
                    ) ?: continue
                    val existing = discovered[physId]
                    if (existing == null || (!directOpenable && existing.logicalParentId != null)) {
                        discovered[physId] = descriptor
                    }
                }
                // Keep logical camera only if no physical sub-cameras were readable
                if (physicalIds.none { it in discovered }) {
                    inspectCamera(id, logicalParentId = null, isPhysicalSubCamera = false, chars = chars)
                        ?.let { discovered[id] = it }
                }
            } else {
                inspectCamera(id, logicalParentId = null, isPhysicalSubCamera = false, chars = chars)
                    ?.let { discovered.putIfAbsent(id, it) }
            }
        }

        if (discovered.isEmpty()) return emptyList()

        val rearLenses = discovered.values.filter { !it.isFrontFacing }
        // Choose primary 1x reference focal length from the rear lens closest to 24–28mm equiv (typically widest non-ultrawide).
        val primaryRear = rearLenses
            .filter { it.equivalent35mmMm in 20f..35f }
            .maxByOrNull { if (it.supportsRawSensor) 1 else 0 }
            ?: rearLenses.minByOrNull { abs(it.equivalent35mmMm - 24f) }
        val primaryEquiv = primaryRear?.equivalent35mmMm ?: 24f

        val sortedRear = rearLenses.sortedBy { it.equivalent35mmMm }
        val sortedFront = discovered.values.filter { it.isFrontFacing }.sortedBy { it.equivalent35mmMm }

        return (sortedRear + sortedFront).map { desc ->
            val badge = ProCameraMathAndPolicies.computeZoomBadge(
                equiv35mm = desc.equivalent35mmMm,
                primaryEquiv35mm = primaryEquiv,
                isFrontFacing = desc.isFrontFacing
            )
            ProLensInfo(
                cameraId = desc.cameraId,
                logicalParentId = desc.logicalParentId,
                isPhysicalSubCamera = desc.isPhysicalSubCamera,
                isFrontFacing = desc.isFrontFacing,
                focalLengthMm = desc.focalLengthMm,
                equivalent35mmMm = desc.equivalent35mmMm,
                zoomBadge = badge,
                supportsRawSensor = desc.supportsRawSensor,
                supportsHeic = desc.supportsHeic,
                supportsMaxResolutionSensor = desc.supportsMaxResolutionSensor,
                standardJpegSizes = desc.standardJpegSizes,
                maxResolutionSizes = desc.maxResolutionSizes,
                rawSizes = desc.rawSizes,
                maxResolutionRawSizes = desc.maxResolutionRawSizes,
                isoRange = desc.isoRange,
                exposureTimeNsRange = desc.exposureTimeNsRange,
                evCompensationRange = desc.evCompensationRange,
                evStepRatio = desc.evStepRatio,
                minFocusDistanceDiopters = desc.minFocusDistanceDiopters,
                supportsManualFocus = desc.supportsManualFocus,
                supportsManualSensor = desc.supportsManualSensor,
                supportsHlg10Video = desc.supportsHlg10Video,
                sensorOrientation = desc.sensorOrientation,
                yuvSizes = desc.yuvSizes
            )
        }.let(::deduplicateRearZoomBadges)
    }

    private fun deduplicateRearZoomBadges(lenses: List<ProLensInfo>): List<ProLensInfo> {
        val seenRear = HashMap<String, Int>()
        return lenses.map { lens ->
            if (lens.isFrontFacing) return@map lens
            val count = (seenRear[lens.zoomBadge] ?: 0) + 1
            seenRear[lens.zoomBadge] = count
            if (count == 1) lens else lens.copy(zoomBadge = "${lens.equivalent35mmMm.toInt()}mm")
        }
    }

    private fun inspectCamera(
        cameraId: String,
        logicalParentId: String?,
        isPhysicalSubCamera: Boolean,
        chars: CameraCharacteristics
    ): RawLensDescriptor? {
        val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: return null
        val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val stdMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val maxResMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)

        val stdJpegSizes = sizesFor(stdMap, ImageFormat.JPEG)
        val yuvSizes = sizesFor(stdMap, ImageFormat.YUV_420_888)
        val rawSizes = sizesFor(stdMap, ImageFormat.RAW_SENSOR)
        val heicSizes = sizesFor(stdMap, ImageFormat.HEIC)
        val maxResJpegSizes = maxResMap?.let { sizesFor(it, ImageFormat.JPEG) }.orEmpty()
        val maxResRawSizes = maxResMap?.let { sizesFor(it, ImageFormat.RAW_SENSOR) }.orEmpty()

        val hasRawCapability = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps &&
            rawSizes.isNotEmpty()
        val hasUltraHighRes = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps &&
            (maxResJpegSizes.isNotEmpty() || maxResRawSizes.isNotEmpty())

        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val focalMm = focalLengths?.firstOrNull()?.takeIf { it > 0f } ?: 4.0f
        val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val equiv35 = ProCameraMathAndPolicies.compute35mmEquivalentMm(focalMm, physSize?.width ?: 6.4f)

        val isoNative = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val isoRange = if (isoNative != null) isoNative.lower..isoNative.upper else 50..3200
        val expNative = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val expRange = if (expNative != null) {
            expNative.lower.coerceAtLeast(1L)..expNative.upper.coerceAtLeast(expNative.lower)
        } else {
            ProCameraMathAndPolicies.MIN_SHUTTER_NS..1_000_000_000L
        }
        val evNative = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val evRange = if (evNative != null) evNative.lower..evNative.upper else -6..6
        val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: (1f / 3f)
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val hasManualSensor = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps

        val supportsHlg10 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val profiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            profiles?.supportedProfiles?.contains(DynamicRangeProfiles.HLG10) == true
        } else {
            false
        }

        return RawLensDescriptor(
            cameraId = cameraId,
            logicalParentId = logicalParentId,
            isPhysicalSubCamera = isPhysicalSubCamera,
            isFrontFacing = isFront,
            focalLengthMm = focalMm,
            equivalent35mmMm = equiv35,
            supportsRawSensor = hasRawCapability,
            supportsHeic = heicSizes.isNotEmpty(),
            supportsMaxResolutionSensor = hasUltraHighRes,
            standardJpegSizes = stdJpegSizes,
            maxResolutionSizes = maxResJpegSizes,
            rawSizes = rawSizes,
            maxResolutionRawSizes = maxResRawSizes,
            isoRange = isoRange,
            exposureTimeNsRange = expRange,
            evCompensationRange = evRange,
            evStepRatio = evStep.takeIf { it > 0f } ?: (1f / 3f),
            minFocusDistanceDiopters = minFocus,
            supportsManualFocus = minFocus > 0f,
            supportsManualSensor = hasManualSensor,
            supportsHlg10Video = supportsHlg10,
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            yuvSizes = yuvSizes
        )
    }

    private fun sizesFor(map: StreamConfigurationMap, format: Int): List<SizeSpec> =
        runCatching {
            map.getOutputSizes(format)
                ?.map { SizeSpec(it.width, it.height) }
                ?.sortedByDescending { it.pixelCount }
                .orEmpty()
        }.getOrDefault(emptyList())

    private data class RawLensDescriptor(
        val cameraId: String,
        val logicalParentId: String?,
        val isPhysicalSubCamera: Boolean,
        val isFrontFacing: Boolean,
        val focalLengthMm: Float,
        val equivalent35mmMm: Float,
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
        val yuvSizes: List<SizeSpec>
    )
}
