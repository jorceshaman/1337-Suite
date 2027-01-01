package com.danielsapps.suite1337.core.media.photo

import android.graphics.BlendMode
import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.layers.LayerProjectJsonCodec
import com.danielsapps.suite1337.core.studio.raw.LightroomGradingBundle
import java.util.UUID
import kotlin.math.abs

/** All 14 compositing blend modes mapped identically to Android [BlendMode] and Adobe `.psd` 4-byte keys. */
enum class StudioBlendMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String,
    val androidBlendMode: BlendMode,
    val psdKey: String
) {
    NORMAL(R.string.layer_blend_normal, "Normal", BlendMode.SRC_OVER, "norm"),
    MULTIPLY(R.string.layer_blend_multiply, "Multiply", BlendMode.MULTIPLY, "mul "),
    SCREEN(R.string.layer_blend_screen, "Screen", BlendMode.SCREEN, "scrn"),
    OVERLAY(R.string.layer_blend_overlay, "Overlay", BlendMode.OVERLAY, "over"),
    SOFT_LIGHT(R.string.layer_blend_soft_light, "Soft Light", BlendMode.SOFT_LIGHT, "sLit"),
    HARD_LIGHT(R.string.layer_blend_hard_light, "Hard Light", BlendMode.HARD_LIGHT, "hLit"),
    COLOR_DODGE(R.string.layer_blend_color_dodge, "Color Dodge", BlendMode.COLOR_DODGE, "div "),
    COLOR_BURN(R.string.layer_blend_color_burn, "Color Burn", BlendMode.COLOR_BURN, "idiv"),
    DARKEN(R.string.layer_blend_darken, "Darken", BlendMode.DARKEN, "dark"),
    LIGHTEN(R.string.layer_blend_lighten, "Lighten", BlendMode.LIGHTEN, "lite"),
    DIFFERENCE(R.string.layer_blend_difference, "Difference", BlendMode.DIFFERENCE, "diff"),
    EXCLUSION(R.string.layer_blend_exclusion, "Exclusion", BlendMode.EXCLUSION, "smud"),
    HUE(R.string.layer_blend_hue, "Hue", BlendMode.HUE, "hue "),
    LUMINOSITY(R.string.layer_blend_luminosity, "Luminosity", BlendMode.LUMINOSITY, "lum ")
}

enum class PhotoFilterPreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    NONE(R.string.layer_filter_none, "Original"),
    VIVID(R.string.layer_filter_vivid, "Vivid"),
    CINEMATIC(R.string.layer_filter_cinematic, "Cinematic"),
    WARM_FILM(R.string.layer_filter_warm_film, "Warm Film"),
    COOL_MIST(R.string.layer_filter_cool_mist, "Cool Mist"),
    NOIR(R.string.layer_filter_noir, "B&W Noir"),
    FADED(R.string.layer_filter_faded, "Faded Matte"),
    GOLDEN_HOUR(R.string.layer_filter_golden_hour, "Golden Hour"),
    CRISP_HDR(R.string.layer_filter_crisp_hdr, "Crisp Punch")
}

data class ColorAdjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val exposure: Float = 0f,
    val warmth: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val sharpness: Float = 0f,
    val vignette: Float = 0f,
    val filterPreset: PhotoFilterPreset = PhotoFilterPreset.NONE,
    val lutFilePath: String? = null,
    val lutIntensity: Float = 1.0f
) {
    val isIdentity: Boolean
        get() = filterPreset == PhotoFilterPreset.NONE &&
            abs(brightness) < 0.005f &&
            abs(contrast) < 0.005f &&
            abs(saturation) < 0.005f &&
            abs(exposure) < 0.005f &&
            abs(warmth) < 0.005f &&
            abs(highlights) < 0.005f &&
            abs(shadows) < 0.005f &&
            sharpness < 0.005f &&
            vignette < 0.005f &&
            (lutFilePath.isNullOrBlank() || lutIntensity <= 0.005f)
}

enum class BrushToolType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    FREEHAND_PEN(R.string.layer_brush_pen, "Pen Brush"),
    SOFT_ERASER(R.string.layer_brush_eraser, "Soft Eraser"),
    MOSAIC_PRIVACY(R.string.layer_brush_mosaic, "Mosaic Privacy"),
    BLUR_PRIVACY(R.string.layer_brush_blur, "Blur Privacy")
}

data class NormalizedPoint(val x: Float, val y: Float)

data class BrushStroke(
    val tool: BrushToolType = BrushToolType.FREEHAND_PEN,
    val colorArgb: Int = 0xFFFF3B30.toInt(),
    val widthFraction: Float = 0.025f,
    val softness: Float = 0.25f,
    val points: List<NormalizedPoint> = emptyList()
)

enum class StudioFontStyle(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    SANS(R.string.layer_font_sans, "Sans"),
    SERIF(R.string.layer_font_serif, "Serif"),
    MONO(R.string.layer_font_mono, "Mono"),
    BOLD(R.string.layer_font_bold, "Bold"),
    ITALIC(R.string.layer_font_italic, "Italic")
}

enum class StudioTextAlign(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    LEFT(R.string.layer_align_left, "Left"),
    CENTER(R.string.layer_align_center, "Center"),
    RIGHT(R.string.layer_align_right, "Right")
}

enum class StudioShapeType(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    RECTANGLE(R.string.layer_shape_rect, "Rectangle"),
    ROUNDED_RECT(R.string.layer_shape_rounded, "Rounded"),
    CIRCLE(R.string.layer_shape_circle, "Circle"),
    STAR(R.string.layer_shape_star, "Star"),
    ARROW(R.string.layer_shape_arrow, "Arrow"),
    LINE_ARROW(R.string.layer_shape_line_arrow, "Line Arrow"),
    CURVED_ARROW(R.string.layer_shape_curved_arrow, "Curved Arrow"),
    CALLOUT_SPEECH(R.string.layer_shape_callout_speech, "Speech Callout"),
    CALLOUT_THOUGHT(R.string.layer_shape_callout_thought, "Thought Callout"),
    POLYGON_HEX(R.string.layer_shape_hex, "Hexagon"),
    HEART(R.string.layer_shape_heart, "Heart"),
    BADGE(R.string.layer_shape_badge, "Pill Badge"),
    CHECKMARK(R.string.layer_shape_check, "Check")
}

data class LayerShadowEffect(
    val dropEnabled: Boolean = false,
    val dropOpacity: Float = 0.45f,
    val dropBlurFraction: Float = 0.025f,
    val dropOffsetXFraction: Float = 0.012f,
    val dropOffsetYFraction: Float = 0.018f,
    val dropColorArgb: Int = 0xFF000000.toInt(),
    val contactEnabled: Boolean = false,
    val contactOpacity: Float = 0.50f,
    val contactSpreadFraction: Float = 0.06f
) {
    val isActive: Boolean get() = (dropEnabled && dropOpacity > 0.01f) || (contactEnabled && contactOpacity > 0.01f)
}

data class LayerAlphaMaskData(
    val width: Int,
    val height: Int,
    val compressedAlphaBase64: String = "",
    val maskAssetPath: String? = null,
    val inverted: Boolean = false,
    val featherPx: Int = 0,
    val expandContractPx: Int = 0
)

sealed interface StudioLayer {
    val id: String
    val name: String
    val visible: Boolean
    val locked: Boolean
    val opacity: Float
    val blendMode: StudioBlendMode
    val clipToBelow: Boolean
    val parentGroupId: String?
    val layerMask: LayerAlphaMaskData?

    fun withCommon(
        name: String = this.name,
        visible: Boolean = this.visible,
        locked: Boolean = this.locked,
        opacity: Float = this.opacity,
        blendMode: StudioBlendMode = this.blendMode,
        clipToBelow: Boolean = this.clipToBelow,
        parentGroupId: String? = this.parentGroupId,
        layerMask: LayerAlphaMaskData? = this.layerMask
    ): StudioLayer

    fun duplicateWithNewId(): StudioLayer

    data class BasePhoto(
        override val id: String = "base_photo",
        override val name: String = "Base Photo",
        val photoUri: String,
        val adjustments: ColorAdjustments = ColorAdjustments(),
        val embeddedAssetPath: String? = null,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = ImageOverlay(
            id = UUID.randomUUID().toString(), name = "$name Copy", imageUri = photoUri,
            embeddedAssetPath = embeddedAssetPath, centerX = 0.5f, centerY = 0.5f, scale = 1f,
            rotationDeg = 0f, visible = visible, locked = false, opacity = opacity, blendMode = blendMode
        )
    }

    data class ImageOverlay(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Photo Layer",
        val imageUri: String,
        val embeddedAssetPath: String? = null,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val scale: Float = 0.5f,
        val rotationDeg: Float = 0f,
        val isSubjectCutout: Boolean = false,
        val harmonizeStrength: Float = 0f,
        val shadowEffect: LayerShadowEffect = LayerShadowEffect(),
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(), name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f), locked = false
        )
    }

    data class BrushDraw(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Brush Layer",
        val strokes: List<BrushStroke> = emptyList(),
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(id = UUID.randomUUID().toString(), name = "$name Copy", locked = false)
    }

    data class TextOverlay(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Text Layer",
        val text: String = "Tap to edit",
        val fontStyle: StudioFontStyle = StudioFontStyle.BOLD,
        val customFontPath: String? = null,
        val customFontName: String? = null,
        val textAlign: StudioTextAlign = StudioTextAlign.CENTER,
        val fontSizeFraction: Float = 0.08f,
        val colorArgb: Int = 0xFFFFFFFF.toInt(),
        val strokeColorArgb: Int = 0xFF000000.toInt(),
        val strokeWidthFraction: Float = 0.004f,
        val hasShadow: Boolean = true,
        val pillBackgroundEnabled: Boolean = false,
        val pillColorArgb: Int = 0xCC000000.toInt(),
        val pillCornerRadiusFraction: Float = 0.25f,
        val pillPaddingFraction: Float = 0.22f,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(), name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f), locked = false
        )
    }

    data class ShapeSticker(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Shape",
        val shapeType: StudioShapeType = StudioShapeType.STAR,
        val fillColorArgb: Int = 0xFFFFD60A.toInt(),
        val strokeColorArgb: Int = 0xFFFFFFFF.toInt(),
        val strokeWidthFraction: Float = 0.008f,
        val filled: Boolean = true,
        val widthFraction: Float = 0.28f,
        val heightFraction: Float = 0.28f,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(), name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f), locked = false
        )
    }

    data class AdjustmentLayer(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Adjustment",
        val adjustments: ColorAdjustments = ColorAdjustments(),
        val grading: LightroomGradingBundle = LightroomGradingBundle(),
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(id = UUID.randomUUID().toString(), name = "$name Copy", locked = false)
    }

    data class LayerGroup(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Group",
        val collapsed: Boolean = false,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL,
        override val clipToBelow: Boolean = false,
        override val parentGroupId: String? = null,
        override val layerMask: LayerAlphaMaskData? = null
    ) : StudioLayer {
        override fun withCommon(
            name: String, visible: Boolean, locked: Boolean, opacity: Float,
            blendMode: StudioBlendMode, clipToBelow: Boolean, parentGroupId: String?, layerMask: LayerAlphaMaskData?
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode, clipToBelow = clipToBelow, parentGroupId = parentGroupId, layerMask = layerMask)

        override fun duplicateWithNewId(): StudioLayer = copy(id = UUID.randomUUID().toString(), name = "$name Copy", locked = false)
    }
}

data class LayerStudioProject(
    val basePhotoUri: String,
    val layers: List<StudioLayer>,
    val canvasWidth: Int = 0,
    val canvasHeight: Int = 0,
    val transparentBackground: Boolean = false,
    val projectFileUri: String? = null
) {
    val baseLayer: StudioLayer.BasePhoto?
        get() = layers.filterIsInstance<StudioLayer.BasePhoto>().firstOrNull()

    fun toJson(): String = LayerProjectJsonCodec.encodeProjectJson(this)

    companion object {
        fun initial(baseUri: Uri): LayerStudioProject {
            val uriStr = baseUri.toString()
            return LayerStudioProject(basePhotoUri = uriStr, layers = listOf(StudioLayer.BasePhoto(photoUri = uriStr)))
        }

        fun transparentCanvas(width: Int = 1080, height: Int = 1080): LayerStudioProject =
            LayerStudioProject(basePhotoUri = "", layers = emptyList(), canvasWidth = width, canvasHeight = height, transparentBackground = true)

        fun fromJson(json: String): LayerStudioProject = LayerProjectJsonCodec.decodeProjectJson(json)
    }
}

class UndoRedoStack<T>(private val maxHistory: Int = 40) {
    private val undoList = ArrayDeque<T>()
    private val redoList = ArrayDeque<T>()

    val canUndo: Boolean get() = undoList.isNotEmpty()
    val canRedo: Boolean get() = redoList.isNotEmpty()

    fun recordBeforeMutation(previousState: T) {
        if (undoList.lastOrNull() == previousState) return
        undoList.addLast(previousState)
        while (undoList.size > maxHistory) undoList.removeFirst()
        redoList.clear()
    }

    fun undo(currentState: T): T? {
        if (undoList.isEmpty()) return null
        val prev = undoList.removeLast()
        redoList.addLast(currentState)
        return prev
    }

    fun redo(currentState: T): T? {
        if (redoList.isEmpty()) return null
        val next = redoList.removeLast()
        undoList.addLast(currentState)
        return next
    }

    fun clear() { undoList.clear(); redoList.clear() }
}
