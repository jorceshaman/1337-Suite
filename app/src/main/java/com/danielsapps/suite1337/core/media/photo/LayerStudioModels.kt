package com.danielsapps.suite1337.core.media.photo

import android.graphics.BlendMode
import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs

enum class StudioBlendMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String,
    val androidBlendMode: BlendMode
) {
    NORMAL(R.string.layer_blend_normal, "Normal", BlendMode.SRC_OVER),
    MULTIPLY(R.string.layer_blend_multiply, "Multiply", BlendMode.MULTIPLY),
    SCREEN(R.string.layer_blend_screen, "Screen", BlendMode.SCREEN),
    OVERLAY(R.string.layer_blend_overlay, "Overlay", BlendMode.OVERLAY),
    DARKEN(R.string.layer_blend_darken, "Darken", BlendMode.DARKEN),
    LIGHTEN(R.string.layer_blend_lighten, "Lighten", BlendMode.LIGHTEN),
    COLOR_DODGE(R.string.layer_blend_color_dodge, "Color Dodge", BlendMode.COLOR_DODGE),
    COLOR_BURN(R.string.layer_blend_color_burn, "Color Burn", BlendMode.COLOR_BURN),
    DIFFERENCE(R.string.layer_blend_difference, "Difference", BlendMode.DIFFERENCE)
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
    val brightness: Float = 0f,     // -1f..1f
    val contrast: Float = 0f,       // -1f..1f
    val saturation: Float = 0f,     // -1f..1f
    val exposure: Float = 0f,       // -1f..1f
    val warmth: Float = 0f,         // -1f..1f
    val highlights: Float = 0f,     // -1f..1f
    val shadows: Float = 0f,        // -1f..1f
    val sharpness: Float = 0f,      // 0f..1f
    val vignette: Float = 0f,       // 0f..1f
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

    fun toJson(): JSONObject = JSONObject().apply {
        put("brightness", brightness.toDouble())
        put("contrast", contrast.toDouble())
        put("saturation", saturation.toDouble())
        put("exposure", exposure.toDouble())
        put("warmth", warmth.toDouble())
        put("highlights", highlights.toDouble())
        put("shadows", shadows.toDouble())
        put("sharpness", sharpness.toDouble())
        put("vignette", vignette.toDouble())
        put("filterPreset", filterPreset.name)
        lutFilePath?.let { put("lutFilePath", it) }
        put("lutIntensity", lutIntensity.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): ColorAdjustments {
            if (obj == null) return ColorAdjustments()
            val preset = runCatching {
                PhotoFilterPreset.valueOf(obj.optString("filterPreset", PhotoFilterPreset.NONE.name))
            }.getOrDefault(PhotoFilterPreset.NONE)
            return ColorAdjustments(
                brightness = obj.optDouble("brightness", 0.0).toFloat(),
                contrast = obj.optDouble("contrast", 0.0).toFloat(),
                saturation = obj.optDouble("saturation", 0.0).toFloat(),
                exposure = obj.optDouble("exposure", 0.0).toFloat(),
                warmth = obj.optDouble("warmth", 0.0).toFloat(),
                highlights = obj.optDouble("highlights", 0.0).toFloat(),
                shadows = obj.optDouble("shadows", 0.0).toFloat(),
                sharpness = obj.optDouble("sharpness", 0.0).toFloat(),
                vignette = obj.optDouble("vignette", 0.0).toFloat(),
                filterPreset = preset,
                lutFilePath = obj.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                lutIntensity = obj.optDouble("lutIntensity", 1.0).toFloat().coerceIn(0f, 1f)
            )
        }
    }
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
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("tool", tool.name)
        put("colorArgb", colorArgb)
        put("widthFraction", widthFraction.toDouble())
        put("softness", softness.toDouble())
        val pts = JSONArray()
        points.forEach { pt ->
            pts.put(JSONObject().put("x", pt.x.toDouble()).put("y", pt.y.toDouble()))
        }
        put("points", pts)
    }

    companion object {
        fun fromJson(obj: JSONObject): BrushStroke {
            val tool = runCatching { BrushToolType.valueOf(obj.optString("tool")) }
                .getOrDefault(BrushToolType.FREEHAND_PEN)
            val arr = obj.optJSONArray("points")
            val pts = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.getJSONObject(i)
                        add(NormalizedPoint(p.optDouble("x", 0.5).toFloat(), p.optDouble("y", 0.5).toFloat()))
                    }
                }
            }
            return BrushStroke(
                tool = tool,
                colorArgb = obj.optInt("colorArgb", 0xFFFF3B30.toInt()),
                widthFraction = obj.optDouble("widthFraction", 0.025).toFloat(),
                softness = obj.optDouble("softness", 0.25).toFloat(),
                points = pts
            )
        }
    }
}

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
    HEART(R.string.layer_shape_heart, "Heart"),
    BADGE(R.string.layer_shape_badge, "Pill Badge"),
    CHECKMARK(R.string.layer_shape_check, "Check")
}

sealed interface StudioLayer {
    val id: String
    val name: String
    val visible: Boolean
    val locked: Boolean
    val opacity: Float
    val blendMode: StudioBlendMode

    fun withCommon(
        name: String = this.name,
        visible: Boolean = this.visible,
        locked: Boolean = this.locked,
        opacity: Float = this.opacity,
        blendMode: StudioBlendMode = this.blendMode
    ): StudioLayer

    fun duplicateWithNewId(): StudioLayer

    data class BasePhoto(
        override val id: String = "base_photo",
        override val name: String = "Base Photo",
        val photoUri: String,
        val adjustments: ColorAdjustments = ColorAdjustments(),
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL
    ) : StudioLayer {
        override fun withCommon(
            name: String,
            visible: Boolean,
            locked: Boolean,
            opacity: Float,
            blendMode: StudioBlendMode
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode)

        override fun duplicateWithNewId(): StudioLayer = ImageOverlay(
            id = UUID.randomUUID().toString(),
            name = "$name Copy",
            imageUri = photoUri,
            centerX = 0.5f,
            centerY = 0.5f,
            scale = 1f,
            rotationDeg = 0f,
            visible = visible,
            locked = false,
            opacity = opacity,
            blendMode = blendMode
        )
    }

    data class ImageOverlay(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Photo Layer",
        val imageUri: String,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val scale: Float = 0.5f,
        val rotationDeg: Float = 0f,
        val isSubjectCutout: Boolean = false,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL
    ) : StudioLayer {
        override fun withCommon(
            name: String,
            visible: Boolean,
            locked: Boolean,
            opacity: Float,
            blendMode: StudioBlendMode
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(),
            name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f),
            locked = false
        )
    }

    data class BrushDraw(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Brush Layer",
        val strokes: List<BrushStroke> = emptyList(),
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL
    ) : StudioLayer {
        override fun withCommon(
            name: String,
            visible: Boolean,
            locked: Boolean,
            opacity: Float,
            blendMode: StudioBlendMode
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(),
            name = "$name Copy",
            locked = false
        )
    }

    data class TextOverlay(
        override val id: String = UUID.randomUUID().toString(),
        override val name: String = "Text Layer",
        val text: String = "Tap to edit",
        val fontStyle: StudioFontStyle = StudioFontStyle.BOLD,
        val textAlign: StudioTextAlign = StudioTextAlign.CENTER,
        val fontSizeFraction: Float = 0.08f,
        val colorArgb: Int = 0xFFFFFFFF.toInt(),
        val strokeColorArgb: Int = 0xFF000000.toInt(),
        val strokeWidthFraction: Float = 0.004f,
        val hasShadow: Boolean = true,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f,
        override val visible: Boolean = true,
        override val locked: Boolean = false,
        override val opacity: Float = 1f,
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL
    ) : StudioLayer {
        override fun withCommon(
            name: String,
            visible: Boolean,
            locked: Boolean,
            opacity: Float,
            blendMode: StudioBlendMode
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(),
            name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f),
            locked = false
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
        override val blendMode: StudioBlendMode = StudioBlendMode.NORMAL
    ) : StudioLayer {
        override fun withCommon(
            name: String,
            visible: Boolean,
            locked: Boolean,
            opacity: Float,
            blendMode: StudioBlendMode
        ) = copy(name = name, visible = visible, locked = locked, opacity = opacity, blendMode = blendMode)

        override fun duplicateWithNewId(): StudioLayer = copy(
            id = UUID.randomUUID().toString(),
            name = "$name Copy",
            centerX = (centerX + 0.04f).coerceIn(0.05f, 0.95f),
            centerY = (centerY + 0.04f).coerceIn(0.05f, 0.95f),
            locked = false
        )
    }
}

data class LayerStudioProject(
    val basePhotoUri: String,
    val layers: List<StudioLayer>
) {
    val baseLayer: StudioLayer.BasePhoto?
        get() = layers.filterIsInstance<StudioLayer.BasePhoto>().firstOrNull()

    fun toJson(): String {
        val root = JSONObject()
        root.put("basePhotoUri", basePhotoUri)
        val arr = JSONArray()
        layers.forEach { layer ->
            val o = JSONObject()
            o.put("id", layer.id)
            o.put("name", layer.name)
            o.put("visible", layer.visible)
            o.put("locked", layer.locked)
            o.put("opacity", layer.opacity.toDouble())
            o.put("blendMode", layer.blendMode.name)
            when (layer) {
                is StudioLayer.BasePhoto -> {
                    o.put("type", "BasePhoto")
                    o.put("photoUri", layer.photoUri)
                    o.put("adjustments", layer.adjustments.toJson())
                }
                is StudioLayer.ImageOverlay -> {
                    o.put("type", "ImageOverlay")
                    o.put("imageUri", layer.imageUri)
                    o.put("centerX", layer.centerX.toDouble())
                    o.put("centerY", layer.centerY.toDouble())
                    o.put("scale", layer.scale.toDouble())
                    o.put("rotationDeg", layer.rotationDeg.toDouble())
                    o.put("isSubjectCutout", layer.isSubjectCutout)
                }
                is StudioLayer.BrushDraw -> {
                    o.put("type", "BrushDraw")
                    val strokesArr = JSONArray()
                    layer.strokes.forEach { strokesArr.put(it.toJson()) }
                    o.put("strokes", strokesArr)
                }
                is StudioLayer.TextOverlay -> {
                    o.put("type", "TextOverlay")
                    o.put("text", layer.text)
                    o.put("fontStyle", layer.fontStyle.name)
                    o.put("textAlign", layer.textAlign.name)
                    o.put("fontSizeFraction", layer.fontSizeFraction.toDouble())
                    o.put("colorArgb", layer.colorArgb)
                    o.put("strokeColorArgb", layer.strokeColorArgb)
                    o.put("strokeWidthFraction", layer.strokeWidthFraction.toDouble())
                    o.put("hasShadow", layer.hasShadow)
                    o.put("centerX", layer.centerX.toDouble())
                    o.put("centerY", layer.centerY.toDouble())
                    o.put("scale", layer.scale.toDouble())
                    o.put("rotationDeg", layer.rotationDeg.toDouble())
                }
                is StudioLayer.ShapeSticker -> {
                    o.put("type", "ShapeSticker")
                    o.put("shapeType", layer.shapeType.name)
                    o.put("fillColorArgb", layer.fillColorArgb)
                    o.put("strokeColorArgb", layer.strokeColorArgb)
                    o.put("strokeWidthFraction", layer.strokeWidthFraction.toDouble())
                    o.put("filled", layer.filled)
                    o.put("widthFraction", layer.widthFraction.toDouble())
                    o.put("heightFraction", layer.heightFraction.toDouble())
                    o.put("centerX", layer.centerX.toDouble())
                    o.put("centerY", layer.centerY.toDouble())
                    o.put("scale", layer.scale.toDouble())
                    o.put("rotationDeg", layer.rotationDeg.toDouble())
                }
            }
            arr.put(o)
        }
        root.put("layers", arr)
        return root.toString()
    }

    companion object {
        fun initial(baseUri: Uri): LayerStudioProject {
            val uriStr = baseUri.toString()
            return LayerStudioProject(
                basePhotoUri = uriStr,
                layers = listOf(StudioLayer.BasePhoto(photoUri = uriStr))
            )
        }

        fun fromJson(json: String): LayerStudioProject {
            val root = JSONObject(json)
            val baseUri = root.optString("basePhotoUri", "")
            val arr = root.optJSONArray("layers") ?: JSONArray()
            val layers = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id", UUID.randomUUID().toString())
                    val name = o.optString("name", "Layer")
                    val visible = o.optBoolean("visible", true)
                    val locked = o.optBoolean("locked", false)
                    val opacity = o.optDouble("opacity", 1.0).toFloat()
                    val blendMode = runCatching {
                        StudioBlendMode.valueOf(o.optString("blendMode", StudioBlendMode.NORMAL.name))
                    }.getOrDefault(StudioBlendMode.NORMAL)

                    when (o.optString("type")) {
                        "BasePhoto" -> add(
                            StudioLayer.BasePhoto(
                                id = id,
                                name = name,
                                photoUri = o.optString("photoUri", baseUri),
                                adjustments = ColorAdjustments.fromJson(o.optJSONObject("adjustments")),
                                visible = visible,
                                locked = locked,
                                opacity = opacity,
                                blendMode = blendMode
                            )
                        )
                        "ImageOverlay" -> add(
                            StudioLayer.ImageOverlay(
                                id = id,
                                name = name,
                                imageUri = o.optString("imageUri", ""),
                                centerX = o.optDouble("centerX", 0.5).toFloat(),
                                centerY = o.optDouble("centerY", 0.5).toFloat(),
                                scale = o.optDouble("scale", 0.5).toFloat(),
                                rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat(),
                                isSubjectCutout = o.optBoolean("isSubjectCutout", false),
                                visible = visible,
                                locked = locked,
                                opacity = opacity,
                                blendMode = blendMode
                            )
                        )
                        "BrushDraw" -> {
                            val sArr = o.optJSONArray("strokes") ?: JSONArray()
                            val strokes = buildList {
                                for (j in 0 until sArr.length()) {
                                    add(BrushStroke.fromJson(sArr.getJSONObject(j)))
                                }
                            }
                            add(
                                StudioLayer.BrushDraw(
                                    id = id,
                                    name = name,
                                    strokes = strokes,
                                    visible = visible,
                                    locked = locked,
                                    opacity = opacity,
                                    blendMode = blendMode
                                )
                            )
                        }
                        "TextOverlay" -> add(
                            StudioLayer.TextOverlay(
                                id = id,
                                name = name,
                                text = o.optString("text", ""),
                                fontStyle = runCatching { StudioFontStyle.valueOf(o.optString("fontStyle")) }.getOrDefault(StudioFontStyle.BOLD),
                                textAlign = runCatching { StudioTextAlign.valueOf(o.optString("textAlign")) }.getOrDefault(StudioTextAlign.CENTER),
                                fontSizeFraction = o.optDouble("fontSizeFraction", 0.08).toFloat(),
                                colorArgb = o.optInt("colorArgb", 0xFFFFFFFF.toInt()),
                                strokeColorArgb = o.optInt("strokeColorArgb", 0xFF000000.toInt()),
                                strokeWidthFraction = o.optDouble("strokeWidthFraction", 0.004).toFloat(),
                                hasShadow = o.optBoolean("hasShadow", true),
                                centerX = o.optDouble("centerX", 0.5).toFloat(),
                                centerY = o.optDouble("centerY", 0.5).toFloat(),
                                scale = o.optDouble("scale", 1.0).toFloat(),
                                rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat(),
                                visible = visible,
                                locked = locked,
                                opacity = opacity,
                                blendMode = blendMode
                            )
                        )
                        "ShapeSticker" -> add(
                            StudioLayer.ShapeSticker(
                                id = id,
                                name = name,
                                shapeType = runCatching { StudioShapeType.valueOf(o.optString("shapeType")) }.getOrDefault(StudioShapeType.STAR),
                                fillColorArgb = o.optInt("fillColorArgb", 0xFFFFD60A.toInt()),
                                strokeColorArgb = o.optInt("strokeColorArgb", 0xFFFFFFFF.toInt()),
                                strokeWidthFraction = o.optDouble("strokeWidthFraction", 0.008).toFloat(),
                                filled = o.optBoolean("filled", true),
                                widthFraction = o.optDouble("widthFraction", 0.28).toFloat(),
                                heightFraction = o.optDouble("heightFraction", 0.28).toFloat(),
                                centerX = o.optDouble("centerX", 0.5).toFloat(),
                                centerY = o.optDouble("centerY", 0.5).toFloat(),
                                scale = o.optDouble("scale", 1.0).toFloat(),
                                rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat(),
                                visible = visible,
                                locked = locked,
                                opacity = opacity,
                                blendMode = blendMode
                            )
                        )
                    }
                }
            }
            return LayerStudioProject(basePhotoUri = baseUri, layers = layers)
        }
    }
}

/**
 * Bounded immutable Undo/Redo history stack (default 40 snapshots) for Layer Photo Studio.
 */
class UndoRedoStack<T>(
    private val maxHistory: Int = 40
) {
    private val undoList = ArrayDeque<T>()
    private val redoList = ArrayDeque<T>()

    val canUndo: Boolean get() = undoList.isNotEmpty()
    val canRedo: Boolean get() = redoList.isNotEmpty()

    fun recordBeforeMutation(previousState: T) {
        if (undoList.lastOrNull() == previousState) return
        undoList.addLast(previousState)
        while (undoList.size > maxHistory) {
            undoList.removeFirst()
        }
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

    fun clear() {
        undoList.clear()
        redoList.clear()
    }
}
