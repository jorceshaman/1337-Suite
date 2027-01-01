package com.danielsapps.suite1337.core.studio.layers

import com.danielsapps.suite1337.core.media.photo.BrushStroke
import com.danielsapps.suite1337.core.media.photo.BrushToolType
import com.danielsapps.suite1337.core.media.photo.ColorAdjustments
import com.danielsapps.suite1337.core.media.photo.LayerAlphaMaskData
import com.danielsapps.suite1337.core.media.photo.LayerShadowEffect
import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import com.danielsapps.suite1337.core.media.photo.NormalizedPoint
import com.danielsapps.suite1337.core.media.photo.PhotoFilterPreset
import com.danielsapps.suite1337.core.media.photo.StudioBlendMode
import com.danielsapps.suite1337.core.media.photo.StudioFontStyle
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.core.media.photo.StudioTextAlign
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec
import java.util.UUID

/**
 * Pure-JVM JSON codec for `.1337layers` v2 project graphs (backward-compatible with v1).
 */
object LayerProjectJsonCodec {

    const val SCHEMA_VERSION = 2

    fun encodeProjectJson(project: LayerStudioProject): String {
        val root = ImmichJson.obj(
            "schemaVersion" to SCHEMA_VERSION,
            "basePhotoUri" to project.basePhotoUri,
            "canvasWidth" to project.canvasWidth,
            "canvasHeight" to project.canvasHeight,
            "transparentBackground" to project.transparentBackground,
            "projectFileUri" to project.projectFileUri,
            "layers" to ImmichJson.arr(project.layers.map(::encodeLayer))
        )
        return ImmichJson.stringify(root)
    }

    fun decodeProjectJson(json: String): LayerStudioProject {
        val root = ImmichJson.parseObjectOrNull(json)
            ?: return LayerStudioProject(basePhotoUri = "", layers = emptyList())
        val baseUri = root.string("basePhotoUri").orEmpty()
        val layers = root.array("layers")?.objects()?.mapNotNull { decodeLayer(it, baseUri) }.orEmpty()
        return LayerStudioProject(
            basePhotoUri = baseUri,
            layers = layers,
            canvasWidth = root.int("canvasWidth") ?: 0,
            canvasHeight = root.int("canvasHeight") ?: 0,
            transparentBackground = root.boolean("transparentBackground") ?: baseUri.isBlank(),
            projectFileUri = root.string("projectFileUri")?.takeIf { it.isNotBlank() }
        )
    }

    private fun encodeLayer(layer: StudioLayer): ImmichJsonObject {
        val common = arrayOf<Pair<String, Any?>>(
            "id" to layer.id,
            "name" to layer.name,
            "visible" to layer.visible,
            "locked" to layer.locked,
            "opacity" to layer.opacity,
            "blendMode" to layer.blendMode.name,
            "clipToBelow" to layer.clipToBelow,
            "parentGroupId" to layer.parentGroupId,
            "layerMask" to layer.layerMask?.let(::encodeMask)
        )
        val specific: Array<Pair<String, Any?>> = when (layer) {
            is StudioLayer.BasePhoto -> arrayOf(
                "type" to "BasePhoto",
                "photoUri" to layer.photoUri,
                "embeddedAssetPath" to layer.embeddedAssetPath,
                "adjustments" to encodeAdjustments(layer.adjustments)
            )
            is StudioLayer.ImageOverlay -> arrayOf(
                "type" to "ImageOverlay",
                "imageUri" to layer.imageUri,
                "embeddedAssetPath" to layer.embeddedAssetPath,
                "centerX" to layer.centerX,
                "centerY" to layer.centerY,
                "scale" to layer.scale,
                "rotationDeg" to layer.rotationDeg,
                "isSubjectCutout" to layer.isSubjectCutout,
                "harmonizeStrength" to layer.harmonizeStrength,
                "shadowEffect" to encodeShadow(layer.shadowEffect)
            )
            is StudioLayer.BrushDraw -> arrayOf(
                "type" to "BrushDraw",
                "strokes" to ImmichJson.arr(layer.strokes.map { s ->
                    ImmichJson.obj(
                        "tool" to s.tool.name,
                        "colorArgb" to s.colorArgb,
                        "widthFraction" to s.widthFraction,
                        "softness" to s.softness,
                        "points" to ImmichJson.arr(s.points.map { ImmichJson.obj("x" to it.x, "y" to it.y) })
                    )
                })
            )
            is StudioLayer.TextOverlay -> arrayOf(
                "type" to "TextOverlay",
                "text" to layer.text,
                "fontStyle" to layer.fontStyle.name,
                "customFontPath" to layer.customFontPath,
                "customFontName" to layer.customFontName,
                "textAlign" to layer.textAlign.name,
                "fontSizeFraction" to layer.fontSizeFraction,
                "colorArgb" to layer.colorArgb,
                "strokeColorArgb" to layer.strokeColorArgb,
                "strokeWidthFraction" to layer.strokeWidthFraction,
                "hasShadow" to layer.hasShadow,
                "pillBackgroundEnabled" to layer.pillBackgroundEnabled,
                "pillColorArgb" to layer.pillColorArgb,
                "pillCornerRadiusFraction" to layer.pillCornerRadiusFraction,
                "pillPaddingFraction" to layer.pillPaddingFraction,
                "centerX" to layer.centerX,
                "centerY" to layer.centerY,
                "scale" to layer.scale,
                "rotationDeg" to layer.rotationDeg
            )
            is StudioLayer.ShapeSticker -> arrayOf(
                "type" to "ShapeSticker",
                "shapeType" to layer.shapeType.name,
                "fillColorArgb" to layer.fillColorArgb,
                "strokeColorArgb" to layer.strokeColorArgb,
                "strokeWidthFraction" to layer.strokeWidthFraction,
                "filled" to layer.filled,
                "widthFraction" to layer.widthFraction,
                "heightFraction" to layer.heightFraction,
                "centerX" to layer.centerX,
                "centerY" to layer.centerY,
                "scale" to layer.scale,
                "rotationDeg" to layer.rotationDeg
            )
            is StudioLayer.AdjustmentLayer -> arrayOf(
                "type" to "AdjustmentLayer",
                "adjustments" to encodeAdjustments(layer.adjustments),
                "grading" to LightroomGradingJsonCodec.encodeBundle(layer.grading)
            )
            is StudioLayer.LayerGroup -> arrayOf(
                "type" to "LayerGroup",
                "collapsed" to layer.collapsed
            )
        }
        return ImmichJson.obj(*common, *specific)
    }

    private fun decodeLayer(o: ImmichJsonObject, fallbackBaseUri: String): StudioLayer? {
        val id = o.nonBlankString("id") ?: UUID.randomUUID().toString()
        val name = o.string("name") ?: "Layer"
        val visible = o.boolean("visible") ?: true
        val locked = o.boolean("locked") ?: false
        val opacity = (o.double("opacity") ?: 1.0).toFloat().coerceIn(0f, 1f)
        val blend = enumOr(o.string("blendMode"), StudioBlendMode.NORMAL)
        val clip = o.boolean("clipToBelow") ?: false
        val groupId = o.string("parentGroupId")?.takeIf { it.isNotBlank() }
        val mask = o.obj("layerMask")?.let(::decodeMask)
        fun f(k: String, d: Float): Float = (o.double(k) ?: d.toDouble()).toFloat()

        return when (o.string("type")) {
            "BasePhoto" -> StudioLayer.BasePhoto(
                id, name, o.string("photoUri") ?: fallbackBaseUri, decodeAdjustments(o.obj("adjustments")),
                o.string("embeddedAssetPath")?.takeIf { it.isNotBlank() }, visible, locked, opacity, blend, clip, groupId, mask
            )
            "ImageOverlay" -> StudioLayer.ImageOverlay(
                id, name, o.string("imageUri").orEmpty(), o.string("embeddedAssetPath")?.takeIf { it.isNotBlank() },
                f("centerX", 0.5f), f("centerY", 0.5f), f("scale", 0.5f), f("rotationDeg", 0f),
                o.boolean("isSubjectCutout") ?: false, f("harmonizeStrength", 0f),
                decodeShadow(o.obj("shadowEffect")), visible, locked, opacity, blend, clip, groupId, mask
            )
            "BrushDraw" -> {
                val strokes = o.array("strokes")?.objects()?.map { st ->
                    val pts = st.array("points")?.objects()?.map { p ->
                        NormalizedPoint((p.double("x") ?: 0.5).toFloat(), (p.double("y") ?: 0.5).toFloat())
                    }.orEmpty()
                    BrushStroke(
                        tool = enumOr(st.string("tool"), BrushToolType.FREEHAND_PEN),
                        colorArgb = (st.long("colorArgb") ?: 0xFFFF3B30L).toInt(),
                        widthFraction = (st.double("widthFraction") ?: 0.025).toFloat(),
                        softness = (st.double("softness") ?: 0.25).toFloat(),
                        points = pts
                    )
                }.orEmpty()
                StudioLayer.BrushDraw(id, name, strokes, visible, locked, opacity, blend, clip, groupId, mask)
            }
            "TextOverlay" -> StudioLayer.TextOverlay(
                id, name, o.string("text").orEmpty(),
                enumOr(o.string("fontStyle"), StudioFontStyle.BOLD),
                o.string("customFontPath")?.takeIf { it.isNotBlank() },
                o.string("customFontName")?.takeIf { it.isNotBlank() },
                enumOr(o.string("textAlign"), StudioTextAlign.CENTER),
                f("fontSizeFraction", 0.08f),
                (o.long("colorArgb") ?: 0xFFFFFFFFL).toInt(),
                (o.long("strokeColorArgb") ?: 0xFF000000L).toInt(),
                f("strokeWidthFraction", 0.004f),
                o.boolean("hasShadow") ?: true,
                o.boolean("pillBackgroundEnabled") ?: false,
                (o.long("pillColorArgb") ?: 0xCC000000L).toInt(),
                f("pillCornerRadiusFraction", 0.25f),
                f("pillPaddingFraction", 0.22f),
                f("centerX", 0.5f), f("centerY", 0.5f), f("scale", 1f), f("rotationDeg", 0f),
                visible, locked, opacity, blend, clip, groupId, mask
            )
            "ShapeSticker" -> StudioLayer.ShapeSticker(
                id, name, enumOr(o.string("shapeType"), StudioShapeType.STAR),
                (o.long("fillColorArgb") ?: 0xFFFFD60AL).toInt(),
                (o.long("strokeColorArgb") ?: 0xFFFFFFFFL).toInt(),
                f("strokeWidthFraction", 0.008f),
                o.boolean("filled") ?: true,
                f("widthFraction", 0.28f), f("heightFraction", 0.28f),
                f("centerX", 0.5f), f("centerY", 0.5f), f("scale", 1f), f("rotationDeg", 0f),
                visible, locked, opacity, blend, clip, groupId, mask
            )
            "AdjustmentLayer" -> StudioLayer.AdjustmentLayer(
                id, name, decodeAdjustments(o.obj("adjustments")),
                LightroomGradingJsonCodec.decodeBundle(o.obj("grading")),
                visible, locked, opacity, blend, clip, groupId, mask
            )
            "LayerGroup" -> StudioLayer.LayerGroup(
                id, name, o.boolean("collapsed") ?: false, visible, locked, opacity, blend, clip, groupId, mask
            )
            else -> null
        }
    }

    private fun encodeAdjustments(a: ColorAdjustments) = ImmichJson.obj(
        "brightness" to a.brightness, "contrast" to a.contrast, "saturation" to a.saturation,
        "exposure" to a.exposure, "warmth" to a.warmth, "highlights" to a.highlights,
        "shadows" to a.shadows, "sharpness" to a.sharpness, "vignette" to a.vignette,
        "filterPreset" to a.filterPreset.name, "lutFilePath" to a.lutFilePath, "lutIntensity" to a.lutIntensity
    )

    private fun decodeAdjustments(o: ImmichJsonObject?): ColorAdjustments {
        if (o == null) return ColorAdjustments()
        fun f(k: String, d: Float = 0f) = (o.double(k) ?: d.toDouble()).toFloat()
        return ColorAdjustments(
            brightness = f("brightness"), contrast = f("contrast"), saturation = f("saturation"),
            exposure = f("exposure"), warmth = f("warmth"), highlights = f("highlights"),
            shadows = f("shadows"), sharpness = f("sharpness"), vignette = f("vignette"),
            filterPreset = enumOr(o.string("filterPreset"), PhotoFilterPreset.NONE),
            lutFilePath = o.string("lutFilePath")?.takeIf { it.isNotBlank() },
            lutIntensity = f("lutIntensity", 1f).coerceIn(0f, 1f)
        )
    }

    private fun encodeShadow(s: LayerShadowEffect) = ImmichJson.obj(
        "dropEnabled" to s.dropEnabled, "dropOpacity" to s.dropOpacity, "dropBlurFraction" to s.dropBlurFraction,
        "dropOffsetXFraction" to s.dropOffsetXFraction, "dropOffsetYFraction" to s.dropOffsetYFraction,
        "dropColorArgb" to s.dropColorArgb, "contactEnabled" to s.contactEnabled,
        "contactOpacity" to s.contactOpacity, "contactSpreadFraction" to s.contactSpreadFraction
    )

    private fun decodeShadow(o: ImmichJsonObject?): LayerShadowEffect {
        if (o == null) return LayerShadowEffect()
        fun f(k: String, d: Float) = (o.double(k) ?: d.toDouble()).toFloat()
        return LayerShadowEffect(
            dropEnabled = o.boolean("dropEnabled") ?: false,
            dropOpacity = f("dropOpacity", 0.45f),
            dropBlurFraction = f("dropBlurFraction", 0.025f),
            dropOffsetXFraction = f("dropOffsetXFraction", 0.012f),
            dropOffsetYFraction = f("dropOffsetYFraction", 0.018f),
            dropColorArgb = (o.long("dropColorArgb") ?: 0xFF000000L).toInt(),
            contactEnabled = o.boolean("contactEnabled") ?: false,
            contactOpacity = f("contactOpacity", 0.50f),
            contactSpreadFraction = f("contactSpreadFraction", 0.06f)
        )
    }

    private fun encodeMask(m: LayerAlphaMaskData) = ImmichJson.obj(
        "w" to m.width, "h" to m.height, "b64" to m.compressedAlphaBase64,
        "asset" to m.maskAssetPath, "inv" to m.inverted, "fe" to m.featherPx, "ex" to m.expandContractPx
    )

    private fun decodeMask(o: ImmichJsonObject): LayerAlphaMaskData? {
        val w = o.int("w") ?: return null
        val h = o.int("h") ?: return null
        return LayerAlphaMaskData(
            width = w, height = h, compressedAlphaBase64 = o.string("b64").orEmpty(),
            maskAssetPath = o.string("asset")?.takeIf { it.isNotBlank() },
            inverted = o.boolean("inv") ?: false,
            featherPx = o.int("fe") ?: 0, expandContractPx = o.int("ex") ?: 0
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, fallback: T): T =
        raw?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback
}
