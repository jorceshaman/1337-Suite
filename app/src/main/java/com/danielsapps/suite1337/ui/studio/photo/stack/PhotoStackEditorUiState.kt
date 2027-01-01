package com.danielsapps.suite1337.ui.studio.photo.stack

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.studio.photo.stack.CreativeLookFamily
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStack
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStep
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipe
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSaveMode
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolKind
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolPayload
import com.danielsapps.suite1337.core.studio.photo.stack.SelectiveControlPoint
import com.danielsapps.suite1337.core.studio.photo.stack.StackBrushStrength
import com.danielsapps.suite1337.core.ui.UiText

/** Descriptor for one swipe-adjustable numeric parameter inside a [PhotoToolPayload]. */
data class ToolParamSpec(
    val key: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val min: Float = -100f,
    val max: Float = 100f,
    val getter: (PhotoToolPayload) -> Float,
    val setter: (PhotoToolPayload, Float) -> PhotoToolPayload
)

enum class PhotoEditorMode {
    ROOT,
    EDITING_TOOL,
    STACK_BRUSH_MASK
}

data class ActiveBrushSession(
    val stepId: String,
    val width: Int,
    val height: Int,
    val alphaBytes: ByteArray,
    val inverted: Boolean = false,
    val strength: StackBrushStrength = StackBrushStrength.FULL_100,
    val brushRadiusNorm: Float = 0.06f,
    val showRedOverlay: Boolean = true
)

data class PhotoStackEditorUiState(
    val sourceUriString: String = "",
    val displayName: String = "",
    val isRemoteSource: Boolean = false,
    val isLoading: Boolean = true,
    val isRendering: Boolean = false,
    val isExporting: Boolean = false,
    val errorText: UiText? = null,
    val statusText: UiText? = null,
    val stack: PhotoEditStack = PhotoEditStack(),
    val undoDepth: Int = 0,
    val redoDepth: Int = 0,
    val previewBitmap: Bitmap? = null,
    val originalPreviewBitmap: Bitmap? = null,
    val maskPreviewBitmap: Bitmap? = null,
    val showOriginalCompare: Boolean = false,
    val mode: PhotoEditorMode = PhotoEditorMode.ROOT,
    val editingStepId: String? = null, // non-null when tweaking an existing mid-stack step
    val draftPayload: PhotoToolPayload? = null,
    val activeParamIndex: Int = 0,
    val selectedControlPointId: String? = null,
    val showControlPointMaskPreview: Boolean = false,
    val healBrushRadiusNorm: Float = 0.035f,
    val isWbEyedropperActive: Boolean = false,
    val isOnnxInpaintAvailable: Boolean = false,
    val brushSession: ActiveBrushSession? = null,
    val allLooks: List<PhotoLookRecipe> = emptyList(),
    val pendingDraftRestore: PhotoEditStack? = null,
    val pendingIncomingLook: PhotoLookRecipe? = null,
    val showStackDrawer: Boolean = false,
    val showToolsSheet: Boolean = false,
    val showExportSheet: Boolean = false,
    val qrCardRecipe: PhotoLookRecipe? = null,
    val showQrScannerSheet: Boolean = false,
    val exportSaveMode: PhotoStackSaveMode = PhotoStackSaveMode.SAVE_COPY,
    val exportFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val exportQuality: Int = 95,
    val exportPreserveExif: Boolean = true,
    val exportPreserveGainmap: Boolean = true,
    val exportSaveToRemoteFolder: Boolean = true,
    val exportSaveSidecar: Boolean = true
) {
    val activeStepForUi: PhotoEditStep?
        get() = editingStepId?.let { id -> stack.steps.firstOrNull { it.stepId == id } }
}

object PhotoToolUiRegistry {

    @StringRes
    fun toolLabelRes(kind: PhotoToolKind): Int = when (kind) {
        PhotoToolKind.TUNE_IMAGE -> R.string.pstack_tool_tune_image
        PhotoToolKind.DETAILS -> R.string.pstack_tool_details
        PhotoToolKind.WHITE_BALANCE -> R.string.pstack_tool_white_balance
        PhotoToolKind.SELECTIVE_UPOINT -> R.string.pstack_tool_selective
        PhotoToolKind.HEALING -> R.string.pstack_tool_healing
        PhotoToolKind.PERSPECTIVE -> R.string.pstack_tool_perspective
        PhotoToolKind.EXPAND_CANVAS -> R.string.pstack_tool_expand
        PhotoToolKind.VIGNETTE -> R.string.pstack_tool_vignette
        PhotoToolKind.LENS_BLUR -> R.string.pstack_tool_lens_blur
        PhotoToolKind.MOTION_BLUR -> R.string.pstack_tool_motion_blur
        PhotoToolKind.HDR_SCAPE -> R.string.pstack_tool_hdr_scape
        PhotoToolKind.TONAL_CONTRAST -> R.string.pstack_tool_tonal_contrast
        PhotoToolKind.DRAMA -> R.string.pstack_tool_drama
        PhotoToolKind.GRUNGE -> R.string.pstack_tool_grunge
        PhotoToolKind.VINTAGE -> R.string.pstack_tool_vintage
        PhotoToolKind.GRAINY_FILM -> R.string.pstack_tool_grainy_film
        PhotoToolKind.RETROLUX -> R.string.pstack_tool_retrolux
        PhotoToolKind.NOIR -> R.string.pstack_tool_noir
        PhotoToolKind.BW_OPTICAL -> R.string.pstack_tool_bw_optical
        PhotoToolKind.FRAMES -> R.string.pstack_tool_frames
        PhotoToolKind.DOUBLE_EXPOSURE -> R.string.pstack_tool_double_exposure
        PhotoToolKind.HSL_MIXER -> R.string.lr_hsl_mixer_title
        PhotoToolKind.COLOR_WHEELS -> R.string.lr_wheels_title
        PhotoToolKind.RGB_CURVES -> R.string.lr_curve_title
        PhotoToolKind.DEHAZE_OPTICS -> R.string.lr_optics_title
        PhotoToolKind.LOCAL_MASKS -> R.string.lr_masking_title
    }

    fun paramsFor(
        payload: PhotoToolPayload,
        selectedControlPointId: String? = null
    ): List<ToolParamSpec> = when (payload) {
        is PhotoToolPayload.TuneImage -> listOf(
            ToolParamSpec("brightness", R.string.pstack_param_brightness, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).brightness },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(brightness = v) }),
            ToolParamSpec("contrast", R.string.pstack_param_contrast, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).contrast },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(contrast = v) }),
            ToolParamSpec("saturation", R.string.pstack_param_saturation, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).saturation },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(saturation = v) }),
            ToolParamSpec("ambiance", R.string.pstack_param_ambiance, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).ambiance },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(ambiance = v) }),
            ToolParamSpec("highlights", R.string.pstack_param_highlights, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).highlights },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(highlights = v) }),
            ToolParamSpec("shadows", R.string.pstack_param_shadows, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).shadows },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(shadows = v) }),
            ToolParamSpec("warmth", R.string.pstack_param_warmth, -100f, 100f,
                { (it as PhotoToolPayload.TuneImage).warmth },
                { p, v -> (p as PhotoToolPayload.TuneImage).copy(warmth = v) })
        )
        is PhotoToolPayload.Details -> listOf(
            ToolParamSpec("structure", R.string.pstack_param_structure, -100f, 100f,
                { (it as PhotoToolPayload.Details).structure },
                { p, v -> (p as PhotoToolPayload.Details).copy(structure = v) }),
            ToolParamSpec("sharpening", R.string.pstack_param_sharpening, 0f, 100f,
                { (it as PhotoToolPayload.Details).sharpening },
                { p, v -> (p as PhotoToolPayload.Details).copy(sharpening = v) })
        )
        is PhotoToolPayload.WhiteBalance -> listOf(
            ToolParamSpec("temperature", R.string.pstack_param_temperature, -100f, 100f,
                { (it as PhotoToolPayload.WhiteBalance).temperature },
                { p, v -> (p as PhotoToolPayload.WhiteBalance).copy(temperature = v) }),
            ToolParamSpec("tint", R.string.pstack_param_tint, -100f, 100f,
                { (it as PhotoToolPayload.WhiteBalance).tint },
                { p, v -> (p as PhotoToolPayload.WhiteBalance).copy(tint = v) })
        )
        is PhotoToolPayload.SelectiveUPoint -> {
            val targetPt = payload.points.firstOrNull { it.id == selectedControlPointId }
                ?: payload.points.firstOrNull()
            if (targetPt == null) emptyList() else {
                fun updatePt(p: PhotoToolPayload, fn: (SelectiveControlPoint) -> SelectiveControlPoint): PhotoToolPayload {
                    val s = p as PhotoToolPayload.SelectiveUPoint
                    return s.copy(points = s.points.map { if (it.id == targetPt.id) fn(it) else it })
                }
                listOf(
                    ToolParamSpec("br", R.string.pstack_param_brightness, -100f, 100f,
                        { ptOf(it, targetPt.id)?.brightness ?: 0f },
                        { p, v -> updatePt(p) { pt -> pt.copy(brightness = v) } }),
                    ToolParamSpec("ct", R.string.pstack_param_contrast, -100f, 100f,
                        { ptOf(it, targetPt.id)?.contrast ?: 0f },
                        { p, v -> updatePt(p) { pt -> pt.copy(contrast = v) } }),
                    ToolParamSpec("sa", R.string.pstack_param_saturation, -100f, 100f,
                        { ptOf(it, targetPt.id)?.saturation ?: 0f },
                        { p, v -> updatePt(p) { pt -> pt.copy(saturation = v) } }),
                    ToolParamSpec("st", R.string.pstack_param_structure, -100f, 100f,
                        { ptOf(it, targetPt.id)?.structure ?: 0f },
                        { p, v -> updatePt(p) { pt -> pt.copy(structure = v) } }),
                    ToolParamSpec("tol", R.string.pstack_param_color_tolerance, 8f, 80f,
                        { ptOf(it, targetPt.id)?.labTolerance ?: 34f },
                        { p, v -> updatePt(p) { pt -> pt.copy(labTolerance = v) } })
                )
            }
        }
        is PhotoToolPayload.Perspective -> listOf(
            ToolParamSpec("tiltX", R.string.pstack_param_tilt_v, -100f, 100f,
                { (it as PhotoToolPayload.Perspective).tiltX },
                { p, v -> (p as PhotoToolPayload.Perspective).copy(tiltX = v) }),
            ToolParamSpec("tiltY", R.string.pstack_param_tilt_h, -100f, 100f,
                { (it as PhotoToolPayload.Perspective).tiltY },
                { p, v -> (p as PhotoToolPayload.Perspective).copy(tiltY = v) }),
            ToolParamSpec("rotate", R.string.pstack_param_rotate, -45f, 45f,
                { (it as PhotoToolPayload.Perspective).rotateDeg },
                { p, v -> (p as PhotoToolPayload.Perspective).copy(rotateDeg = v) }),
            ToolParamSpec("scaleX", R.string.pstack_param_scale_h, -100f, 100f,
                { (it as PhotoToolPayload.Perspective).scaleX },
                { p, v -> (p as PhotoToolPayload.Perspective).copy(scaleX = v) }),
            ToolParamSpec("scaleY", R.string.pstack_param_scale_v, -100f, 100f,
                { (it as PhotoToolPayload.Perspective).scaleY },
                { p, v -> (p as PhotoToolPayload.Perspective).copy(scaleY = v) })
        )
        is PhotoToolPayload.ExpandCanvas -> listOf(
            ToolParamSpec("all", R.string.pstack_param_expand_all, 0f, 35f,
                { (it as PhotoToolPayload.ExpandCanvas).leftPercent },
                { p, v -> (p as PhotoToolPayload.ExpandCanvas).copy(leftPercent = v, topPercent = v, rightPercent = v, bottomPercent = v) }),
            ToolParamSpec("left", R.string.pstack_param_expand_left, 0f, 40f,
                { (it as PhotoToolPayload.ExpandCanvas).leftPercent },
                { p, v -> (p as PhotoToolPayload.ExpandCanvas).copy(leftPercent = v) }),
            ToolParamSpec("top", R.string.pstack_param_expand_top, 0f, 40f,
                { (it as PhotoToolPayload.ExpandCanvas).topPercent },
                { p, v -> (p as PhotoToolPayload.ExpandCanvas).copy(topPercent = v) }),
            ToolParamSpec("right", R.string.pstack_param_expand_right, 0f, 40f,
                { (it as PhotoToolPayload.ExpandCanvas).rightPercent },
                { p, v -> (p as PhotoToolPayload.ExpandCanvas).copy(rightPercent = v) }),
            ToolParamSpec("bottom", R.string.pstack_param_expand_bottom, 0f, 40f,
                { (it as PhotoToolPayload.ExpandCanvas).bottomPercent },
                { p, v -> (p as PhotoToolPayload.ExpandCanvas).copy(bottomPercent = v) })
        )
        is PhotoToolPayload.Vignette -> listOf(
            ToolParamSpec("outer", R.string.pstack_param_outer_brightness, -100f, 100f,
                { (it as PhotoToolPayload.Vignette).outerBrightness },
                { p, v -> (p as PhotoToolPayload.Vignette).copy(outerBrightness = v) }),
            ToolParamSpec("inner", R.string.pstack_param_inner_brightness, -100f, 100f,
                { (it as PhotoToolPayload.Vignette).innerBrightness },
                { p, v -> (p as PhotoToolPayload.Vignette).copy(innerBrightness = v) }),
            ToolParamSpec("radius", R.string.pstack_param_radius, 15f, 100f,
                { (it as PhotoToolPayload.Vignette).radius * 100f },
                { p, v -> (p as PhotoToolPayload.Vignette).copy(radius = v / 100f) })
        )
        is PhotoToolPayload.LensBlur -> listOf(
            ToolParamSpec("blur", R.string.pstack_param_blur_strength, 0f, 100f,
                { (it as PhotoToolPayload.LensBlur).blurStrength },
                { p, v -> (p as PhotoToolPayload.LensBlur).copy(blurStrength = v) }),
            ToolParamSpec("trans", R.string.pstack_param_transition, 5f, 70f,
                { (it as PhotoToolPayload.LensBlur).transition * 100f },
                { p, v -> (p as PhotoToolPayload.LensBlur).copy(transition = v / 100f) }),
            ToolParamSpec("vig", R.string.pstack_param_vignette, 0f, 100f,
                { (it as PhotoToolPayload.LensBlur).vignetteStrength },
                { p, v -> (p as PhotoToolPayload.LensBlur).copy(vignetteStrength = v) }),
            ToolParamSpec("angle", R.string.pstack_param_angle, -90f, 90f,
                { (it as PhotoToolPayload.LensBlur).angleDeg },
                { p, v -> (p as PhotoToolPayload.LensBlur).copy(angleDeg = v) })
        )
        is PhotoToolPayload.MotionBlur -> listOf(
            ToolParamSpec("strength", R.string.pstack_param_strength, 0f, 100f,
                { (it as PhotoToolPayload.MotionBlur).strength },
                { p, v -> (p as PhotoToolPayload.MotionBlur).copy(strength = v) }),
            ToolParamSpec("angle", R.string.pstack_param_angle, -180f, 180f,
                { (it as PhotoToolPayload.MotionBlur).angleDeg },
                { p, v -> (p as PhotoToolPayload.MotionBlur).copy(angleDeg = v) }),
            ToolParamSpec("clear", R.string.pstack_param_clear_center, 0f, 65f,
                { (it as PhotoToolPayload.MotionBlur).clearCenterRadius * 100f },
                { p, v -> (p as PhotoToolPayload.MotionBlur).copy(clearCenterRadius = v / 100f) })
        )
        is PhotoToolPayload.HdrScape -> listOf(
            ToolParamSpec("strength", R.string.pstack_param_filter_strength, 0f, 100f,
                { (it as PhotoToolPayload.HdrScape).filterStrength },
                { p, v -> (p as PhotoToolPayload.HdrScape).copy(filterStrength = v) }),
            ToolParamSpec("brightness", R.string.pstack_param_brightness, -100f, 100f,
                { (it as PhotoToolPayload.HdrScape).brightness },
                { p, v -> (p as PhotoToolPayload.HdrScape).copy(brightness = v) }),
            ToolParamSpec("saturation", R.string.pstack_param_saturation, -100f, 100f,
                { (it as PhotoToolPayload.HdrScape).saturation },
                { p, v -> (p as PhotoToolPayload.HdrScape).copy(saturation = v) })
        )
        is PhotoToolPayload.TonalContrast -> listOf(
            ToolParamSpec("high", R.string.pstack_param_high_tones, 0f, 100f,
                { (it as PhotoToolPayload.TonalContrast).highTones },
                { p, v -> (p as PhotoToolPayload.TonalContrast).copy(highTones = v) }),
            ToolParamSpec("mid", R.string.pstack_param_mid_tones, 0f, 100f,
                { (it as PhotoToolPayload.TonalContrast).midTones },
                { p, v -> (p as PhotoToolPayload.TonalContrast).copy(midTones = v) }),
            ToolParamSpec("low", R.string.pstack_param_low_tones, 0f, 100f,
                { (it as PhotoToolPayload.TonalContrast).lowTones },
                { p, v -> (p as PhotoToolPayload.TonalContrast).copy(lowTones = v) }),
            ToolParamSpec("protS", R.string.pstack_param_protect_shadows, 0f, 100f,
                { (it as PhotoToolPayload.TonalContrast).protectShadows },
                { p, v -> (p as PhotoToolPayload.TonalContrast).copy(protectShadows = v) }),
            ToolParamSpec("protH", R.string.pstack_param_protect_highlights, 0f, 100f,
                { (it as PhotoToolPayload.TonalContrast).protectHighlights },
                { p, v -> (p as PhotoToolPayload.TonalContrast).copy(protectHighlights = v) })
        )
        is PhotoToolPayload.CreativeLook -> buildList {
            add(ToolParamSpec("fs", R.string.pstack_param_filter_strength, 0f, 100f,
                { (it as PhotoToolPayload.CreativeLook).filterStrength },
                { p, v -> (p as PhotoToolPayload.CreativeLook).copy(filterStrength = v) }))
            add(ToolParamSpec("br", R.string.pstack_param_brightness, -100f, 100f,
                { (it as PhotoToolPayload.CreativeLook).brightness },
                { p, v -> (p as PhotoToolPayload.CreativeLook).copy(brightness = v) }))
            add(ToolParamSpec("ct", R.string.pstack_param_contrast, -100f, 100f,
                { (it as PhotoToolPayload.CreativeLook).contrast },
                { p, v -> (p as PhotoToolPayload.CreativeLook).copy(contrast = v) }))
            if (payload.family != CreativeLookFamily.BW_OPTICAL && payload.family != CreativeLookFamily.NOIR) {
                add(ToolParamSpec("sa", R.string.pstack_param_saturation, -100f, 100f,
                    { (it as PhotoToolPayload.CreativeLook).saturation },
                    { p, v -> (p as PhotoToolPayload.CreativeLook).copy(saturation = v) }))
                add(ToolParamSpec("wa", R.string.pstack_param_warmth, -100f, 100f,
                    { (it as PhotoToolPayload.CreativeLook).warmth },
                    { p, v -> (p as PhotoToolPayload.CreativeLook).copy(warmth = v) }))
            }
            add(ToolParamSpec("gr", R.string.pstack_param_grain, 0f, 100f,
                { (it as PhotoToolPayload.CreativeLook).grain },
                { p, v -> (p as PhotoToolPayload.CreativeLook).copy(grain = v) }))
            add(ToolParamSpec("vg", R.string.pstack_param_vignette, 0f, 100f,
                { (it as PhotoToolPayload.CreativeLook).vignette },
                { p, v -> (p as PhotoToolPayload.CreativeLook).copy(vignette = v) }))
            if (payload.family == CreativeLookFamily.RETROLUX) {
                add(ToolParamSpec("ll", R.string.pstack_param_light_leak, 0f, 100f,
                    { (it as PhotoToolPayload.CreativeLook).lightLeak },
                    { p, v -> (p as PhotoToolPayload.CreativeLook).copy(lightLeak = v) }))
                add(ToolParamSpec("sc", R.string.pstack_param_scratches, 0f, 100f,
                    { (it as PhotoToolPayload.CreativeLook).scratches },
                    { p, v -> (p as PhotoToolPayload.CreativeLook).copy(scratches = v) }))
            }
        }
        is PhotoToolPayload.FrameBorder -> listOf(
            ToolParamSpec("width", R.string.pstack_param_frame_width, 1f, 20f,
                { (it as PhotoToolPayload.FrameBorder).widthPercent },
                { p, v -> (p as PhotoToolPayload.FrameBorder).copy(widthPercent = v) })
        )
        is PhotoToolPayload.DoubleExposure -> listOf(
            ToolParamSpec("opacity", R.string.pstack_param_opacity, 0f, 100f,
                { (it as PhotoToolPayload.DoubleExposure).opacity },
                { p, v -> (p as PhotoToolPayload.DoubleExposure).copy(opacity = v) }),
            ToolParamSpec("scale", R.string.pstack_param_scale, 25f, 300f,
                { (it as PhotoToolPayload.DoubleExposure).scale * 100f },
                { p, v -> (p as PhotoToolPayload.DoubleExposure).copy(scale = v / 100f) }),
            ToolParamSpec("rot", R.string.pstack_param_rotate, -180f, 180f,
                { (it as PhotoToolPayload.DoubleExposure).rotationDeg },
                { p, v -> (p as PhotoToolPayload.DoubleExposure).copy(rotationDeg = v) })
        )
        is PhotoToolPayload.Healing -> emptyList()
        is PhotoToolPayload.HslMixer -> emptyList()
        is PhotoToolPayload.ColorWheels -> emptyList()
        is PhotoToolPayload.RgbCurves -> emptyList()
        is PhotoToolPayload.DehazeOptics -> listOf(
            ToolParamSpec("dehaze", R.string.lr_opt_dehaze, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.dehaze * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(dehaze = v / 100f)) } }),
            ToolParamSpec("clarity", R.string.lr_opt_clarity, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.clarity * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(clarity = v / 100f)) } }),
            ToolParamSpec("texture", R.string.lr_opt_texture, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.texture * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(texture = v / 100f)) } }),
            ToolParamSpec("caR", R.string.lr_opt_ca_r, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.caRedCyan * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(caRedCyan = v / 100f)) } }),
            ToolParamSpec("caB", R.string.lr_opt_ca_b, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.caBlueYellow * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(caBlueYellow = v / 100f)) } }),
            ToolParamSpec("distort", R.string.lr_opt_distortion, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.lensDistortion * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(lensDistortion = v / 100f)) } }),
            ToolParamSpec("vignette", R.string.lr_opt_vignette, -100f, 100f,
                { (it as PhotoToolPayload.DehazeOptics).optics.lensVignette * 100f },
                { p, v -> (p as PhotoToolPayload.DehazeOptics).let { it.copy(optics = it.optics.copy(lensVignette = v / 100f)) } })
        )
        is PhotoToolPayload.LocalMasks -> emptyList()
    }

    private fun ptOf(payload: PhotoToolPayload, id: String): SelectiveControlPoint? =
        (payload as? PhotoToolPayload.SelectiveUPoint)?.points?.firstOrNull { it.id == id }
}
