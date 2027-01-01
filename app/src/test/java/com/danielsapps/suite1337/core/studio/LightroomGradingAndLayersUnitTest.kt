package com.danielsapps.suite1337.core.studio

import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.media.photo.LayerShadowEffect
import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import com.danielsapps.suite1337.core.media.photo.StudioBlendMode
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.layers.LayerProjectArchivePayload
import com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec
import com.danielsapps.suite1337.core.studio.layers.PsdBinaryEncoder
import com.danielsapps.suite1337.core.studio.layers.PsdLayerInput
import com.danielsapps.suite1337.core.studio.raw.CurveControlPoint
import com.danielsapps.suite1337.core.studio.raw.HslChannelAdjustment
import com.danielsapps.suite1337.core.studio.raw.HslColorChannel
import com.danielsapps.suite1337.core.studio.raw.HslColorMixerParams
import com.danielsapps.suite1337.core.studio.raw.LightroomGradingBundle
import com.danielsapps.suite1337.core.studio.raw.LocalMaskComponent
import com.danielsapps.suite1337.core.studio.raw.LocalMaskSourceKind
import com.danielsapps.suite1337.core.studio.raw.MaskBooleanOp
import com.danielsapps.suite1337.core.studio.raw.RawDehazeAndOpticsEngine
import com.danielsapps.suite1337.core.studio.raw.RawLightroomGradingEngine
import com.danielsapps.suite1337.core.studio.raw.RawLocalMaskEngine
import com.danielsapps.suite1337.core.studio.raw.RawXmpPresetParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LightroomGradingAndLayersUnitTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun hslAngularBandWeightsPartitionOfUnityAndWrapAround() {
        val weights = FloatArray(8)
        for (deg in 0 until 360) {
            RawLightroomGradingEngine.computeHslChannelWeights(deg.toFloat(), weights)
            val sum = weights.sum()
            assertEquals("Weights must sum to 1 at ${deg}°", 1f, sum, 1e-4f)
            weights.forEach { assertTrue("Weight non-negative at ${deg}°", it >= 0f) }
        }
        // Exact center hues yield 1.0f on the matching channel
        HslColorChannel.entries.forEachIndexed { idx, ch ->
            RawLightroomGradingEngine.computeHslChannelWeights(ch.centerHueDeg, weights)
            assertEquals("Center ${ch.name}", 1f, weights[idx], 1e-4f)
        }
        // Seamless Magenta (315) -> Red (0/360) wrap
        RawLightroomGradingEngine.computeHslChannelWeights(359f, weights)
        assertTrue("359° should be almost entirely Red", weights[HslColorChannel.RED.ordinal] > 0.95f)
        assertTrue("359° carries residual Magenta", weights[HslColorChannel.MAGENTA.ordinal] > 0f)

        // Neutral gray stays unaffected by HSL shift
        val grayTile = floatArrayOf(0.5f, 0.5f, 0.5f)
        val mixer = HslColorMixerParams(mapOf(HslColorChannel.RED to HslChannelAdjustment(hue = 1f, saturation = 1f, luminance = 1f)))
        RawLightroomGradingEngine.applyGradingToFloatRgbTile(grayTile, 1, mixer, null, null)
        assertEquals(0.5f, grayTile[0], 1e-3f)
        assertEquals(0.5f, grayTile[1], 1e-3f)
        assertEquals(0.5f, grayTile[2], 1e-3f)
    }

    @Test
    fun threeWayColorWheelLuminanceCrossoverAndBalance() {
        val w = FloatArray(3)
        RawLightroomGradingEngine.computeThreeWayLuminanceWeights(0f, 0f, 0.5f, w)
        assertEquals(1f, w[0], 1e-4f); assertEquals(0f, w[1], 1e-4f); assertEquals(0f, w[2], 1e-4f)

        RawLightroomGradingEngine.computeThreeWayLuminanceWeights(1f, 0f, 0.5f, w)
        assertEquals(0f, w[0], 1e-4f); assertEquals(0f, w[1], 1e-4f); assertEquals(1f, w[2], 1e-4f)

        for (step in 0..20) {
            val lum = step / 20f
            RawLightroomGradingEngine.computeThreeWayLuminanceWeights(lum, 0f, 0.6f, w)
            assertEquals("Sum=1 at lum=$lum", 1f, w[0] + w[1] + w[2], 1e-4f)
            assertTrue(w[0] >= 0f && w[1] >= 0f && w[2] >= 0f)
        }

        // Midtone/balance check (Lightroom convention: negative balance shifts toward Shadows, positive toward Highlights)
        val wNeg = FloatArray(3); val wPos = FloatArray(3)
        RawLightroomGradingEngine.computeThreeWayLuminanceWeights(0.45f, -0.6f, 0.5f, wNeg)
        RawLightroomGradingEngine.computeThreeWayLuminanceWeights(0.45f, +0.6f, 0.5f, wPos)
        assertTrue("Negative balance increases shadow weight vs positive balance (${wNeg[0]} vs ${wPos[0]})", wNeg[0] > wPos[0])
        assertTrue("Positive balance increases highlight weight vs negative balance (${wPos[2]} vs ${wNeg[2]})", wPos[2] > wNeg[2])
    }

    @Test
    fun monotoneSplineCurveLutZeroOvershootAndEndpoints() {
        val sCurve = listOf(
            CurveControlPoint(0f, 0f),
            CurveControlPoint(0.25f, 0.12f),
            CurveControlPoint(0.50f, 0.50f),
            CurveControlPoint(0.75f, 0.90f),
            CurveControlPoint(1f, 1f)
        )
        val lut = RawLightroomGradingEngine.buildMonotoneSplineLut(sCurve, 1025)
        assertEquals(0f, lut.first(), 1e-4f)
        assertEquals(1f, lut.last(), 1e-4f)
        assertEquals(0.50f, lut[512], 0.01f)
        for (i in 0 until lut.lastIndex) {
            assertTrue("Spline must be monotonic at $i (${lut[i]} -> ${lut[i + 1]})", lut[i + 1] + 1e-5f >= lut[i])
            assertTrue("Clamped [0,1]", lut[i] in 0f..1f)
        }
    }

    @Test
    fun dehazeTransmissionClampedOnPureWhiteHazeAndBlack() {
        val w = 32; val h = 32
        val whiteHaze = FloatArray(w * h * 3) { 1f }
        val (atmW, transW) = RawDehazeAndOpticsEngine.computeDarkChannelTransmission(whiteHaze, w, h, 1f)
        assertTrue(atmW.all { it.isFinite() && it in 0.55f..1f })
        assertTrue(transW.all { it.isFinite() && it in RawDehazeAndOpticsEngine.MIN_TRANSMISSION..1f })

        val black = FloatArray(w * h * 3) { 0f }
        val (atmB, transB) = RawDehazeAndOpticsEngine.computeDarkChannelTransmission(black, w, h, 1f)
        assertTrue(atmB.all { it.isFinite() && it in 0.55f..1f })
        assertTrue(transB.all { it.isFinite() && it in RawDehazeAndOpticsEngine.MIN_TRANSMISSION..1f })

        // Verify dehaze enhances contrast on hazy synthetic frame
        val hazy = FloatArray(w * h * 3) { i ->
            val x = (i / 3) % w
            if (x < w / 2) 0.55f else 0.85f
        }
        val origSpread = abs(hazy[(16 * w + 24) * 3] - hazy[(16 * w + 8) * 3])
        RawDehazeAndOpticsEngine.applyDehazeFloatRgb(hazy, w, h, 0.9f)
        val afterSpread = abs(hazy[(16 * w + 24) * 3] - hazy[(16 * w + 8) * 3])
        assertTrue("Dehaze must boost separation ($origSpread -> $afterSpread)", afterSpread > origSpread)
    }

    @Test
    fun booleanLocalMaskCompositionSubjectMinusLinearInvertAndClamp() {
        val w = 32; val h = 16
        val rgb = FloatArray(w * h * 3) { 0.5f }
        val subjectAlpha = FloatArray(w * h) { 1f }
        val subjectCmp = LocalMaskComponent(
            id = "subj",
            kind = LocalMaskSourceKind.AI_SUBJECT,
            op = MaskBooleanOp.ADD,
            rasterWidth = w,
            rasterHeight = h,
            compressedAlphaBase64 = LocalMaskComponent.encodeRasterAlpha(subjectAlpha, w, h)
        )
        // Linear gradient = 1 on top/left (x=0), 0 on right (x=31)
        val linearSub = LocalMaskComponent(
            id = "lin",
            kind = LocalMaskSourceKind.LINEAR_GRADIENT,
            op = MaskBooleanOp.SUBTRACT,
            startX = 0f, startY = 0.5f, endX = 1f, endY = 0.5f
        )
        val composed = RawLocalMaskEngine.composeBooleanMasks(listOf(subjectCmp, linearSub), rgb, w, h, topInverted = false, opacity = 1f)
        composed.forEach { assertTrue("Mask weight must stay in [0,1], got $it", it in 0f..1f) }
        assertTrue("Left side subtracted away", composed[8 * w + 1] < 0.08f)
        assertTrue("Right side retained from subject", composed[8 * w + (w - 2)] > 0.92f)

        val inverted = RawLocalMaskEngine.composeBooleanMasks(listOf(subjectCmp, linearSub), rgb, w, h, topInverted = true, opacity = 1f)
        for (i in composed.indices) {
            assertEquals("Invert symmetry", 1f - composed[i], inverted[i], 1e-4f)
        }
    }

    @Test
    fun layersZipRoundTripPsdEncoderXmpParserAndFormatRegistry() {
        val previewWebp = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x10, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50)
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val group = StudioLayer.LayerGroup(id = "grp1", name = "Foreground", collapsed = false)
        val base = StudioLayer.BasePhoto(id = "b1", name = "Base", photoUri = "file:///base.jpg", embeddedAssetPath = "base_b1.png")
        val cutout = StudioLayer.ImageOverlay(
            id = "c1", name = "Cutout", imageUri = "", embeddedAssetPath = "ov_c1.png",
            centerX = 0.42f, centerY = 0.61f, scale = 0.77f, rotationDeg = 12.5f,
            isSubjectCutout = true, harmonizeStrength = 0.65f,
            shadowEffect = LayerShadowEffect(dropEnabled = true, contactEnabled = true),
            blendMode = StudioBlendMode.SOFT_LIGHT, clipToBelow = true, parentGroupId = "grp1"
        )
        val text = StudioLayer.TextOverlay(
            id = "t1", name = "Headline", text = "Hello 1337",
            customFontPath = "fonts/title.ttf", customFontName = "Title", pillBackgroundEnabled = true
        )
        val shape = StudioLayer.ShapeSticker(id = "s1", name = "Bubble", shapeType = StudioShapeType.CALLOUT_SPEECH)
        val adj = StudioLayer.AdjustmentLayer(
            id = "a1", name = "Warm Grade", blendMode = StudioBlendMode.LUMINOSITY,
            grading = LightroomGradingBundle(hsl = HslColorMixerParams(mapOf(HslColorChannel.BLUE to HslChannelAdjustment(saturation = 0.4f))))
        )
        val project = LayerStudioProject(
            basePhotoUri = "file:///base.jpg",
            layers = listOf(base, group, cutout, text, shape, adj),
            canvasWidth = 1080, canvasHeight = 1350
        )

        val zipFile = File(tempDir.root, "compose_demo.1337layers")
        zipFile.outputStream().use { out ->
            LayerProjectZipCodec.writeArchive(
                LayerProjectArchivePayload(project, previewWebp, mapOf("base_b1.png" to fakePng, "ov_c1.png" to fakePng)),
                out
            )
        }
        assertArrayEquals(previewWebp, LayerProjectZipCodec.extractPreviewWebp(zipFile))
        val reloaded = zipFile.inputStream().use { LayerProjectZipCodec.readArchive(it) }
        assertEquals(listOf("b1", "grp1", "c1", "t1", "s1", "a1"), reloaded.project.layers.map { it.id })
        val reCutout = reloaded.project.layers[2] as StudioLayer.ImageOverlay
        assertEquals(StudioBlendMode.SOFT_LIGHT, reCutout.blendMode)
        assertTrue(reCutout.clipToBelow)
        assertEquals("grp1", reCutout.parentGroupId)
        assertEquals(0.42f, reCutout.centerX, 1e-4f)
        assertEquals(12.5f, reCutout.rotationDeg, 1e-4f)
        assertEquals(0.65f, reCutout.harmonizeStrength, 1e-4f)
        assertTrue(reCutout.shadowEffect.dropEnabled && reCutout.shadowEffect.contactEnabled)
        assertArrayEquals(fakePng, reloaded.assets["ov_c1.png"])

        // Pure-JVM PSD binary verification
        val psdOut = ByteArrayOutputStream()
        val px = IntArray(4 * 4) { 0xFF336699.toInt() }
        PsdBinaryEncoder.encodePsd(
            4, 4,
            listOf(
                PsdLayerInput("SoftLayer", 4, 4, px, 200, true, true, StudioBlendMode.SOFT_LIGHT.psdKey),
                PsdLayerInput("LumLayer", 4, 4, px, 255, true, false, StudioBlendMode.LUMINOSITY.psdKey)
            ),
            px, psdOut
        )
        val psdBytes = psdOut.toByteArray()
        assertEquals("8BPS", String(psdBytes, 0, 4, StandardCharsets.US_ASCII))
        val psdAscii = String(psdBytes, StandardCharsets.ISO_8859_1)
        assertTrue("Contains Soft Light PSD key", psdAscii.contains("sLit"))
        assertTrue("Contains Luminosity PSD key", psdAscii.contains("lum "))
        assertTrue("Contains layer name", psdAscii.contains("SoftLayer"))

        // XMP parser verification
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:Description crs:Exposure2012="+1.25" crs:Contrast2012="20" crs:Dehaze="35"
                crs:HueAdjustmentOrange="-15" crs:SaturationAdjustmentBlue="40"
                crs:ColorGradeShadowHue="210" crs:ColorGradeShadowSat="25">
                <crs:ToneCurvePV2012><rdf:Seq><rdf:li>0, 12</rdf:li><rdf:li>255, 248</rdf:li></rdf:Seq></crs:ToneCurvePV2012>
              </rdf:Description>
            </x:xmpmeta>
        """.trimIndent()
        val parsedXmp = RawXmpPresetParser.parseXmp(xmp)
        assertNotNull(parsedXmp)
        assertEquals(1.25f, parsedXmp!!.exposureEv, 1e-3f)
        assertEquals(0.35f, parsedXmp.grading.optics.dehaze, 1e-3f)
        assertEquals(-0.15f, parsedXmp.grading.hsl.adjustmentFor(HslColorChannel.ORANGE).hue, 1e-3f)
        assertEquals(0.40f, parsedXmp.grading.hsl.adjustmentFor(HslColorChannel.BLUE).saturation, 1e-3f)
        assertEquals(210f, parsedXmp.grading.colorWheels.shadows.hueDeg, 1e-2f)

        // FormatConversionRegistry .1337layers targets
        val targets = FormatConversionRegistry.resolveTargets(
            listOf(ConversionSourceRef(null, "/tmp/demo.1337layers", "file:///tmp/demo.1337layers", "demo.1337layers", "application/octet-stream", 1024L, false)),
            AppSettings(showAllFeatures = true)
        ).map { it.id }.toSet()
        assertTrue(FormatConversionRegistry.IMG_PNG in targets)
        assertTrue(FormatConversionRegistry.IMG_WEBP in targets)
        assertTrue(FormatConversionRegistry.IMG_JPG in targets)
        assertTrue(FormatConversionRegistry.IMG_PDF in targets)
        assertTrue(FormatConversionRegistry.IMG_PSD in targets)
    }
}
