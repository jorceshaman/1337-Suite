package com.danielsapps.suite1337.core.studio.photo.stack

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Pure-Kotlin JSON codec for [PhotoEditStack], [PhotoStackSidecarDocument], and [PhotoLookRecipe].
 * Reuses [ImmichJson] so encoding/decoding works identically in Android runtime and pure-JVM tests.
 */
object PhotoEditStackCodec {

    fun encodeStackJson(stack: PhotoEditStack): String =
        ImmichJson.stringify(encodeStackObject(stack))

    fun decodeStackJson(rawJson: String): PhotoEditStack? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        return decodeStackObject(root)
    }

    fun encodeSidecarJson(doc: PhotoStackSidecarDocument): String =
        ImmichJson.stringify(
            ImmichJson.obj(
                "schemaVersion" to doc.schemaVersion,
                "sourceFileName" to doc.sourceFileName,
                "updatedAtMs" to doc.updatedAtMs,
                "stack" to encodeStackObject(doc.stack)
            )
        )

    fun decodeSidecarJson(rawJson: String): PhotoStackSidecarDocument? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val stackObj = root.obj("stack") ?: return null
        val stack = decodeStackObject(stackObj) ?: return null
        return PhotoStackSidecarDocument(
            schemaVersion = root.int("schemaVersion") ?: 1,
            sourceFileName = root.string("sourceFileName").orEmpty(),
            updatedAtMs = root.long("updatedAtMs") ?: 0L,
            stack = stack
        )
    }

    internal fun encodeStackObject(stack: PhotoEditStack): ImmichJsonObject = ImmichJson.obj(
        "v" to stack.schemaVersion,
        "s" to ImmichJson.arr(stack.steps.map(::encodeStep))
    )

    internal fun decodeStackObject(obj: ImmichJsonObject): PhotoEditStack? {
        val arr = obj.array("s") ?: obj.array("steps") ?: return null
        val steps = arr.objects().mapNotNull(::decodeStep)
        return PhotoEditStack(
            schemaVersion = obj.int("v") ?: obj.int("schemaVersion") ?: PhotoEditStack.CURRENT_SCHEMA_VERSION,
            steps = steps
        )
    }

    private fun encodeStep(step: PhotoEditStep): ImmichJsonObject {
        val maskObj = step.stepBrushMask?.let { m ->
            ImmichJson.obj(
                "w" to m.width,
                "h" to m.height,
                "inv" to m.inverted,
                "d" to m.compressedAlphaBase64
            )
        }
        return ImmichJson.obj(
            "id" to step.stepId,
            "en" to step.enabled,
            "op" to round2(step.opacity),
            "p" to encodePayload(step.toolPayload),
            "m" to maskObj
        )
    }

    private fun decodeStep(obj: ImmichJsonObject): PhotoEditStep? {
        val pObj = obj.obj("p") ?: obj.obj("toolPayload") ?: return null
        val payload = decodePayload(pObj) ?: return null
        val mask = obj.obj("m")?.let { m ->
            val w = m.int("w") ?: 0
            val h = m.int("h") ?: 0
            val data = m.string("d").orEmpty()
            if (w > 0 && h > 0 && data.isNotBlank()) {
                StepBrushMask(w, h, m.boolean("inv") ?: false, data)
            } else null
        }
        return PhotoEditStep(
            stepId = obj.nonBlankString("id") ?: obj.nonBlankString("stepId") ?: return null,
            enabled = obj.boolean("en") ?: obj.boolean("enabled") ?: true,
            opacity = (obj.double("op") ?: obj.double("opacity") ?: 1.0).toFloat().coerceIn(0f, 1f),
            toolPayload = payload,
            stepBrushMask = mask
        )
    }

    private fun encodePayload(payload: PhotoToolPayload): ImmichJsonObject = when (payload) {
        is PhotoToolPayload.TuneImage -> ImmichJson.obj(
            "k" to "TUNE_IMAGE",
            "br" to round2(payload.brightness),
            "ct" to round2(payload.contrast),
            "sa" to round2(payload.saturation),
            "am" to round2(payload.ambiance),
            "hi" to round2(payload.highlights),
            "sh" to round2(payload.shadows),
            "wa" to round2(payload.warmth)
        )
        is PhotoToolPayload.Details -> ImmichJson.obj(
            "k" to "DETAILS",
            "st" to round2(payload.structure),
            "sp" to round2(payload.sharpening)
        )
        is PhotoToolPayload.WhiteBalance -> ImmichJson.obj(
            "k" to "WHITE_BALANCE",
            "tm" to round2(payload.temperature),
            "ti" to round2(payload.tint)
        )
        is PhotoToolPayload.SelectiveUPoint -> ImmichJson.obj(
            "k" to "SELECTIVE_UPOINT",
            "pts" to ImmichJson.arr(payload.points.take(PhotoToolPayload.SelectiveUPoint.MAX_CONTROL_POINTS).map { pt ->
                ImmichJson.obj(
                    "id" to pt.id,
                    "x" to round4(pt.normX),
                    "y" to round4(pt.normY),
                    "r" to round4(pt.radiusNorm),
                    "br" to round2(pt.brightness),
                    "ct" to round2(pt.contrast),
                    "sa" to round2(pt.saturation),
                    "st" to round2(pt.structure),
                    "tol" to round2(pt.labTolerance)
                )
            })
        )
        is PhotoToolPayload.Healing -> ImmichJson.obj(
            "k" to "HEALING",
            "ai" to payload.useOnnxAiInpaint,
            "st" to ImmichJson.arr(payload.strokes.map { stroke ->
                ImmichJson.obj(
                    "r" to round4(stroke.radiusNorm),
                    "pts" to ImmichJson.arr(stroke.points.map { p ->
                        ImmichJson.obj("x" to round4(p.x), "y" to round4(p.y))
                    })
                )
            })
        )
        is PhotoToolPayload.Perspective -> ImmichJson.obj(
            "k" to "PERSPECTIVE",
            "md" to payload.mode.name,
            "tx" to round2(payload.tiltX),
            "ty" to round2(payload.tiltY),
            "rt" to round2(payload.rotateDeg),
            "sx" to round2(payload.scaleX),
            "sy" to round2(payload.scaleY),
            "tlx" to round4(payload.freeTopLeftX),
            "tly" to round4(payload.freeTopLeftY),
            "trx" to round4(payload.freeTopRightX),
            "try" to round4(payload.freeTopRightY),
            "brx" to round4(payload.freeBottomRightX),
            "bry" to round4(payload.freeBottomRightY),
            "blx" to round4(payload.freeBottomLeftX),
            "bly" to round4(payload.freeBottomLeftY),
            "fm" to payload.fillMode.name
        )
        is PhotoToolPayload.ExpandCanvas -> ImmichJson.obj(
            "k" to "EXPAND_CANVAS",
            "l" to round2(payload.leftPercent),
            "t" to round2(payload.topPercent),
            "r" to round2(payload.rightPercent),
            "b" to round2(payload.bottomPercent),
            "fm" to payload.fillMode.name
        )
        is PhotoToolPayload.Vignette -> ImmichJson.obj(
            "k" to "VIGNETTE",
            "cx" to round4(payload.centerX),
            "cy" to round4(payload.centerY),
            "r" to round4(payload.radius),
            "ob" to round2(payload.outerBrightness),
            "ib" to round2(payload.innerBrightness)
        )
        is PhotoToolPayload.LensBlur -> ImmichJson.obj(
            "k" to "LENS_BLUR",
            "sh" to payload.shape.name,
            "cx" to round4(payload.centerX),
            "cy" to round4(payload.centerY),
            "r" to round4(payload.radius),
            "tr" to round4(payload.transition),
            "an" to round2(payload.angleDeg),
            "bl" to round2(payload.blurStrength),
            "vg" to round2(payload.vignetteStrength)
        )
        is PhotoToolPayload.MotionBlur -> ImmichJson.obj(
            "k" to "MOTION_BLUR",
            "md" to payload.mode.name,
            "st" to round2(payload.strength),
            "an" to round2(payload.angleDeg),
            "cx" to round4(payload.centerX),
            "cy" to round4(payload.centerY),
            "cr" to round4(payload.clearCenterRadius)
        )
        is PhotoToolPayload.HdrScape -> ImmichJson.obj(
            "k" to "HDR_SCAPE",
            "sy" to payload.style.name,
            "fs" to round2(payload.filterStrength),
            "br" to round2(payload.brightness),
            "sa" to round2(payload.saturation)
        )
        is PhotoToolPayload.TonalContrast -> ImmichJson.obj(
            "k" to "TONAL_CONTRAST",
            "hi" to round2(payload.highTones),
            "md" to round2(payload.midTones),
            "lo" to round2(payload.lowTones),
            "ps" to round2(payload.protectShadows),
            "ph" to round2(payload.protectHighlights)
        )
        is PhotoToolPayload.CreativeLook -> ImmichJson.obj(
            "k" to "CREATIVE_LOOK",
            "fam" to payload.family.name,
            "si" to payload.styleIndex,
            "fs" to round2(payload.filterStrength),
            "br" to round2(payload.brightness),
            "ct" to round2(payload.contrast),
            "sa" to round2(payload.saturation),
            "gr" to round2(payload.grain),
            "vg" to round2(payload.vignette),
            "wa" to round2(payload.warmth),
            "ll" to round2(payload.lightLeak),
            "sc" to round2(payload.scratches),
            "bw" to payload.bwFilter.name
        )
        is PhotoToolPayload.FrameBorder -> ImmichJson.obj(
            "k" to "FRAMES",
            "sy" to payload.style.name,
            "wp" to round2(payload.widthPercent),
            "vr" to payload.variation
        )
        is PhotoToolPayload.DoubleExposure -> ImmichJson.obj(
            "k" to "DOUBLE_EXPOSURE",
            "u" to payload.overlayUri,
            "bm" to payload.blendMode.name,
            "op" to round2(payload.opacity),
            "ox" to round4(payload.offsetX),
            "oy" to round4(payload.offsetY),
            "sc" to round4(payload.scale),
            "rt" to round2(payload.rotationDeg)
        )
        is PhotoToolPayload.HslMixer -> ImmichJson.obj(
            "k" to "HSL_MIXER",
            "d" to com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.encodeHsl(payload.mixer)
        )
        is PhotoToolPayload.ColorWheels -> ImmichJson.obj(
            "k" to "COLOR_WHEELS",
            "d" to com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.encodeWheels(payload.wheels)
        )
        is PhotoToolPayload.RgbCurves -> ImmichJson.obj(
            "k" to "RGB_CURVES",
            "d" to com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.encodeCurves(payload.curves)
        )
        is PhotoToolPayload.DehazeOptics -> ImmichJson.obj(
            "k" to "DEHAZE_OPTICS",
            "d" to com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.encodeOptics(payload.optics)
        )
        is PhotoToolPayload.LocalMasks -> ImmichJson.obj(
            "k" to "LOCAL_MASKS",
            "d" to ImmichJson.arr(payload.masks.map(com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec::encodeMask))
        )
    }

    private fun decodePayload(obj: ImmichJsonObject): PhotoToolPayload? {
        fun f(key: String, def: Float = 0f): Float = (obj.double(key) ?: def.toDouble()).toFloat()
        return when (obj.string("k")) {
            "TUNE_IMAGE" -> PhotoToolPayload.TuneImage(
                brightness = f("br"), contrast = f("ct"), saturation = f("sa"),
                ambiance = f("am"), highlights = f("hi"), shadows = f("sh"), warmth = f("wa")
            )
            "DETAILS" -> PhotoToolPayload.Details(structure = f("st"), sharpening = f("sp"))
            "WHITE_BALANCE" -> PhotoToolPayload.WhiteBalance(temperature = f("tm"), tint = f("ti"))
            "SELECTIVE_UPOINT" -> {
                val pts = obj.array("pts")?.objects()?.take(PhotoToolPayload.SelectiveUPoint.MAX_CONTROL_POINTS)?.map { p ->
                    SelectiveControlPoint(
                        id = p.nonBlankString("id") ?: "pt",
                        normX = (p.double("x") ?: 0.5).toFloat().coerceIn(0f, 1f),
                        normY = (p.double("y") ?: 0.5).toFloat().coerceIn(0f, 1f),
                        radiusNorm = (p.double("r") ?: 0.22).toFloat().coerceIn(0.05f, 0.9f),
                        brightness = (p.double("br") ?: 0.0).toFloat(),
                        contrast = (p.double("ct") ?: 0.0).toFloat(),
                        saturation = (p.double("sa") ?: 0.0).toFloat(),
                        structure = (p.double("st") ?: 0.0).toFloat(),
                        labTolerance = (p.double("tol") ?: 34.0).toFloat().coerceIn(8f, 80f)
                    )
                }.orEmpty()
                PhotoToolPayload.SelectiveUPoint(pts)
            }
            "HEALING" -> {
                val strokes = obj.array("st")?.objects()?.map { st ->
                    val pts = st.array("pts")?.objects()?.map { p ->
                        NormPoint((p.double("x") ?: 0.0).toFloat(), (p.double("y") ?: 0.0).toFloat())
                    }.orEmpty()
                    HealStroke(pts, (st.double("r") ?: 0.035).toFloat().coerceIn(0.005f, 0.2f))
                }.orEmpty()
                PhotoToolPayload.Healing(strokes, obj.boolean("ai") ?: false)
            }
            "PERSPECTIVE" -> PhotoToolPayload.Perspective(
                mode = enumOr(obj.string("md"), PerspectiveMode.TILT),
                tiltX = f("tx"), tiltY = f("ty"), rotateDeg = f("rt"), scaleX = f("sx"), scaleY = f("sy"),
                freeTopLeftX = f("tlx"), freeTopLeftY = f("tly"),
                freeTopRightX = f("trx"), freeTopRightY = f("try"),
                freeBottomRightX = f("brx"), freeBottomRightY = f("bry"),
                freeBottomLeftX = f("blx"), freeBottomLeftY = f("bly"),
                fillMode = enumOr(obj.string("fm"), SmartFillMode.SMART_PATCH)
            )
            "EXPAND_CANVAS" -> PhotoToolPayload.ExpandCanvas(
                leftPercent = f("l"), topPercent = f("t"), rightPercent = f("r"), bottomPercent = f("b"),
                fillMode = enumOr(obj.string("fm"), SmartFillMode.SMART_PATCH)
            )
            "VIGNETTE" -> PhotoToolPayload.Vignette(
                centerX = f("cx", 0.5f), centerY = f("cy", 0.5f), radius = f("r", 0.55f),
                outerBrightness = f("ob", -35f), innerBrightness = f("ib", 0f)
            )
            "LENS_BLUR" -> PhotoToolPayload.LensBlur(
                shape = enumOr(obj.string("sh"), LensBlurShape.ELLIPTICAL),
                centerX = f("cx", 0.5f), centerY = f("cy", 0.5f), radius = f("r", 0.28f),
                transition = f("tr", 0.25f), angleDeg = f("an", 0f),
                blurStrength = f("bl", 45f), vignetteStrength = f("vg", 10f)
            )
            "MOTION_BLUR" -> PhotoToolPayload.MotionBlur(
                mode = enumOr(obj.string("md"), MotionBlurMode.DIRECTIONAL),
                strength = f("st", 35f), angleDeg = f("an", 0f),
                centerX = f("cx", 0.5f), centerY = f("cy", 0.5f), clearCenterRadius = f("cr", 0.18f)
            )
            "HDR_SCAPE" -> PhotoToolPayload.HdrScape(
                style = enumOr(obj.string("sy"), HdrScapeStyle.NATURE),
                filterStrength = f("fs", 40f), brightness = f("br", 0f), saturation = f("sa", 10f)
            )
            "TONAL_CONTRAST" -> PhotoToolPayload.TonalContrast(
                highTones = f("hi", 20f), midTones = f("md", 30f), lowTones = f("lo", 15f),
                protectShadows = f("ps", 25f), protectHighlights = f("ph", 25f)
            )
            "CREATIVE_LOOK" -> PhotoToolPayload.CreativeLook(
                family = enumOr(obj.string("fam"), CreativeLookFamily.DRAMA),
                styleIndex = obj.int("si") ?: 0,
                filterStrength = f("fs", 50f), brightness = f("br"), contrast = f("ct"),
                saturation = f("sa"), grain = f("gr"), vignette = f("vg"),
                warmth = f("wa"), lightLeak = f("ll"), scratches = f("sc"),
                bwFilter = enumOr(obj.string("bw"), BwOpticalFilter.NEUTRAL)
            )
            "FRAMES" -> PhotoToolPayload.FrameBorder(
                style = enumOr(obj.string("sy"), PhotoFrameStyle.CLASSIC_WHITE),
                widthPercent = f("wp", 6f), variation = obj.int("vr") ?: 0
            )
            "DOUBLE_EXPOSURE" -> PhotoToolPayload.DoubleExposure(
                overlayUri = obj.string("u").orEmpty(),
                blendMode = enumOr(obj.string("bm"), DoubleExposureBlendMode.OVERLAY),
                opacity = f("op", 65f), offsetX = f("ox"), offsetY = f("oy"),
                scale = f("sc", 1f), rotationDeg = f("rt")
            )
            "HSL_MIXER" -> PhotoToolPayload.HslMixer(
                com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.decodeHsl(obj.obj("d"))
            )
            "COLOR_WHEELS" -> PhotoToolPayload.ColorWheels(
                com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.decodeWheels(obj.obj("d"))
            )
            "RGB_CURVES" -> PhotoToolPayload.RgbCurves(
                com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.decodeCurves(obj.obj("d"))
            )
            "DEHAZE_OPTICS" -> PhotoToolPayload.DehazeOptics(
                com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec.decodeOptics(obj.obj("d"))
            )
            "LOCAL_MASKS" -> PhotoToolPayload.LocalMasks(
                obj.array("d")?.objects()?.mapNotNull(com.danielsapps.suite1337.core.studio.raw.LightroomGradingJsonCodec::decodeMask).orEmpty()
            )
            else -> null
        }
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, fallback: T): T =
        raw?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: fallback

    private fun round2(v: Float): Double = kotlin.math.round(v.toDouble() * 100.0) / 100.0
    private fun round4(v: Float): Double = kotlin.math.round(v.toDouble() * 10000.0) / 10000.0
}

/**
 * Compact portable Look Recipe codec for `.1337look.json` files and scannable `ZXing` QR Look Cards.
 */
object PhotoLookRecipeCodec {
    const val QR_PREFIX: String = "1337LOOK1:"
    const val MAX_QR_CHARS: Int = 2900
    const val MAX_INFLATED_BYTES: Int = 512 * 1024

    fun isLookQrPayload(raw: String?): Boolean =
        !raw.isNullOrBlank() && raw.trim().startsWith(QR_PREFIX)

    fun encodeLookObject(recipe: PhotoLookRecipe): ImmichJsonObject {
        val cleanStack = recipe.stack.stripImageSpecificMasks()
        return ImmichJson.obj(
            "id" to recipe.id,
            "n" to recipe.name,
            "t" to recipe.createdAtMs,
            "bi" to recipe.isBuiltIn,
            "st" to PhotoEditStackCodec.encodeStackObject(cleanStack)
        )
    }

    fun decodeLookObject(obj: ImmichJsonObject): PhotoLookRecipe? {
        val name = obj.nonBlankString("n") ?: obj.nonBlankString("name") ?: return null
        val stackObj = obj.obj("st") ?: obj.obj("stack") ?: return null
        val stack = PhotoEditStackCodec.decodeStackObject(stackObj)?.stripImageSpecificMasks() ?: return null
        return PhotoLookRecipe(
            id = obj.nonBlankString("id") ?: "look_${name.hashCode()}",
            name = name,
            createdAtMs = obj.long("t") ?: obj.long("createdAtMs") ?: 0L,
            isBuiltIn = obj.boolean("bi") ?: obj.boolean("isBuiltIn") ?: false,
            stack = stack
        )
    }

    fun encodeLookJson(recipe: PhotoLookRecipe): String =
        ImmichJson.stringify(encodeLookObject(recipe))

    fun decodeLookJson(rawJson: String): PhotoLookRecipe? {
        if (rawJson.isBlank()) return null
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        return decodeLookObject(root)
    }

    fun encodeLookListJson(recipes: List<PhotoLookRecipe>): String =
        ImmichJson.stringify(ImmichJson.arr(recipes.map(::encodeLookObject)))

    fun decodeLookListJson(rawJson: String): List<PhotoLookRecipe> {
        if (rawJson.isBlank()) return emptyList()
        val arr = runCatching { ImmichJson.parse(rawJson) as? ImmichJsonArray }.getOrNull() ?: return emptyList()
        return arr.objects().mapNotNull(::decodeLookObject)
    }

    /**
     * Strips image-specific brush masks & healing strokes, deflates UTF-8 JSON with raw zlib,
     * Base64URL-encodes without padding, and enforces a scannable QR byte budget.
     */
    fun encodeToQrPayload(recipe: PhotoLookRecipe): String {
        val clean = recipe.copy(isBuiltIn = false, stack = recipe.stack.stripImageSpecificMasks())
        val rawBytes = encodeLookJson(clean).toByteArray(Charsets.UTF_8)
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        val compressed = try {
            deflater.setInput(rawBytes)
            deflater.finish()
            val out = ByteArrayOutputStream(rawBytes.size.coerceAtLeast(32))
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
        val payload = QR_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
        require(payload.length <= MAX_QR_CHARS) {
            "Look recipe exceeds QR code capacity (${payload.length} > $MAX_QR_CHARS chars). Export as .1337look.json instead."
        }
        return payload
    }

    fun decodeFromQrPayload(qrPayload: String): PhotoLookRecipe? {
        val trimmed = qrPayload.trim()
        if (!trimmed.startsWith(QR_PREFIX)) return null
        val encoded = trimmed.removePrefix(QR_PREFIX)
        val compressed = runCatching { Base64.getUrlDecoder().decode(encoded) }.getOrNull() ?: return null
        if (compressed.isEmpty()) return null
        val inflater = Inflater(true)
        val inflated = try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 2)
            val buf = ByteArray(2048)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                total += n
                if (total > MAX_INFLATED_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } catch (_: Throwable) {
            return null
        } finally {
            inflater.end()
        }
        return decodeLookJson(String(inflated, Charsets.UTF_8))
    }

    fun builtInLooks(): List<PhotoLookRecipe> = listOf(
        PhotoLookRecipe(
            id = "builtin_portrait_pop",
            name = "Portrait Pop",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("bp1", toolPayload = PhotoToolPayload.TuneImage(brightness = 8f, contrast = 12f, ambiance = 22f, shadows = 16f, warmth = 6f)),
                PhotoEditStep("bp2", toolPayload = PhotoToolPayload.Details(structure = 10f, sharpening = 18f)),
                PhotoEditStep("bp3", toolPayload = PhotoToolPayload.Vignette(outerBrightness = -22f, innerBrightness = 8f))
            ))
        ),
        PhotoLookRecipe(
            id = "builtin_morning_warmth",
            name = "Morning Warmth",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("mw1", toolPayload = PhotoToolPayload.WhiteBalance(temperature = 22f, tint = 4f)),
                PhotoEditStep("mw2", toolPayload = PhotoToolPayload.TuneImage(brightness = 10f, saturation = 12f, shadows = 20f, highlights = -12f))
            ))
        ),
        PhotoLookRecipe(
            id = "builtin_accentuate",
            name = "Accentuate",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("ac1", toolPayload = PhotoToolPayload.TonalContrast(highTones = 25f, midTones = 35f, lowTones = 18f)),
                PhotoEditStep("ac2", toolPayload = PhotoToolPayload.TuneImage(ambiance = 28f, saturation = 16f))
            ))
        ),
        PhotoLookRecipe(
            id = "builtin_faded_vintage",
            name = "Faded Vintage",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("fv1", toolPayload = PhotoToolPayload.CreativeLook(CreativeLookFamily.VINTAGE, filterStrength = 60f, warmth = 24f, saturation = -20f, vignette = 28f)),
                PhotoEditStep("fv2", toolPayload = PhotoToolPayload.CreativeLook(CreativeLookFamily.GRAINY_FILM, filterStrength = 35f, grain = 22f))
            ))
        ),
        PhotoLookRecipe(
            id = "builtin_noir_cinema",
            name = "Noir Cinema",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("nc1", toolPayload = PhotoToolPayload.CreativeLook(CreativeLookFamily.NOIR, filterStrength = 80f, contrast = 32f, grain = 24f, vignette = 35f))
            ))
        ),
        PhotoLookRecipe(
            id = "builtin_fine_art_bw",
            name = "Fine Art B&W",
            isBuiltIn = true,
            stack = PhotoEditStack(steps = listOf(
                PhotoEditStep("bw1", toolPayload = PhotoToolPayload.CreativeLook(CreativeLookFamily.BW_OPTICAL, filterStrength = 100f, contrast = 22f, bwFilter = BwOpticalFilter.RED)),
                PhotoEditStep("bw2", toolPayload = PhotoToolPayload.Details(structure = 24f, sharpening = 16f)),
                PhotoEditStep("bw3", toolPayload = PhotoToolPayload.Vignette(outerBrightness = -30f, innerBrightness = 6f))
            ))
        )
    )
}
