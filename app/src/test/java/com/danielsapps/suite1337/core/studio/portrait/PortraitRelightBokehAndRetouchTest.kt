package com.danielsapps.suite1337.core.studio.portrait

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class PortraitRelightBokehAndRetouchTest {

    @Test
    fun `flat depth produces unit forward normals and positive X ramp tilts nx negative`() {
        val w = 8
        val h = 8
        val flat = FloatArray(w * h) { 0.5f }
        val flatNormals = DepthRelightAndBokehMath.deriveSurfaceNormals(flat, w, h, normalStrength = 2.5f)
        assertEquals(w * h * 3, flatNormals.size)
        val center = (4 * w + 4) * 3
        assertEquals(0f, flatNormals[center], 1e-4f)
        assertEquals(0f, flatNormals[center + 1], 1e-4f)
        assertEquals(1f, flatNormals[center + 2], 1e-4f)

        val rampX = FloatArray(w * h) { idx -> (idx % w).toFloat() / (w - 1) }
        val rampNormals = DepthRelightAndBokehMath.deriveSurfaceNormals(rampX, w, h, normalStrength = 3.0f)
        val rc = (4 * w + 4) * 3
        val nx = rampNormals[rc]; val ny = rampNormals[rc + 1]; val nz = rampNormals[rc + 2]
        assertTrue("Expected negative nx for ascending +X depth ramp, got $nx", nx < -0.2f)
        assertEquals(0f, ny, 1e-4f)
        assertTrue(nz > 0f)
        assertEquals(1f, sqrt(nx * nx + ny * ny + nz * nz), 1e-4f)
    }

    @Test
    fun `virtual light Lambertian, Phong specular, and inverse-square attenuation follow physics`() {
        val nearLight = VirtualLightSource(id = 1, x = 0.5f, y = 0.5f, z = 0.5f, intensity = 1.0f, falloff = 2.0f, specularStrength = 0.8f)
        val farLight = nearLight.copy(z = 2.0f)
        val cNear = DepthRelightAndBokehMath.evaluateLightContribution(0.5f, 0.5f, 0.0f, 0f, 0f, 1f, nearLight)
        val cFar = DepthRelightAndBokehMath.evaluateLightContribution(0.5f, 0.5f, 0.0f, 0f, 0f, 1f, farLight)
        assertTrue(cNear.attenuation > cFar.attenuation)
        assertTrue(cNear.diffuse > cFar.diffuse)
        assertTrue(cNear.specular > cFar.specular)

        // Grazing surface gets lower Lambertian diffuse than front-facing surface; back-facing gets 0
        val front = DepthRelightAndBokehMath.evaluateLightContribution(0.5f, 0.5f, 0.0f, 0f, 0f, 1f, nearLight)
        val grazing = DepthRelightAndBokehMath.evaluateLightContribution(0.5f, 0.5f, 0.0f, 0.9f, 0f, 0.435f, nearLight)
        val back = DepthRelightAndBokehMath.evaluateLightContribution(0.5f, 0.5f, 0.0f, 0f, 0f, -1f, nearLight)
        assertTrue(front.diffuse > grazing.diffuse)
        assertEquals(0f, back.diffuse, 1e-5f)

        // Specular peaks when normal aligns with half vector
        assertTrue(front.specular > grazing.specular)
    }

    @Test
    fun `optical bokeh circle of confusion scales with f-stop and vanishes at focus plane`() {
        val focusCoC = DepthRelightAndBokehMath.computeCircleOfConfusionPx(0.75f, 0.75f, 1.4f, 24f)
        val wideCoC = DepthRelightAndBokehMath.computeCircleOfConfusionPx(0.15f, 0.75f, 1.4f, 24f)
        val stoppedDownCoC = DepthRelightAndBokehMath.computeCircleOfConfusionPx(0.15f, 0.75f, 16f, 24f)
        assertEquals(0f, focusCoC, 1e-5f)
        assertTrue(wideCoC > stoppedDownCoC)
        assertTrue(wideCoC in 1f..24f)

        val hex = DepthRelightAndBokehMath.buildApertureKernelOffsets(BokehApertureShape.HEXAGONAL, 20)
        val anamorphic = DepthRelightAndBokehMath.buildApertureKernelOffsets(BokehApertureShape.ANAMORPHIC, 20)
        assertEquals(20, hex.size)
        assertTrue(anamorphic.maxOf { abs(it.second) } > anamorphic.maxOf { abs(it.first) })
    }

    @Test
    fun `parallax camera offsets stay bounded across motion presets`() {
        val cfg = ParallaxExportConfig(motionPreset = ParallaxMotionPreset.CIRCULAR_ORBIT, amplitudeFraction = 0.05f)
        for (i in 0 until 30) {
            val (dx, dy, zoom) = DepthParallaxProjector.cameraOffsetForFrame(i, 30, cfg)
            assertTrue(abs(dx) <= 0.051f)
            assertTrue(abs(dy) <= 0.051f)
            assertTrue(zoom >= 1.0f)
        }
    }

    @Test
    fun `frequency separation reconstruction satisfies exact identity low plus high equals original`() {
        val w = 24
        val h = 24
        val original = IntArray(w * h) { idx ->
            val x = idx % w; val y = idx / w
            val r = (x * 10 + (idx % 7) * 5).coerceIn(0, 255)
            val g = (y * 9 + ((idx * 3) % 11) * 4).coerceIn(0, 255)
            val b = (((x + y) * 5) + ((idx * 7) % 13) * 3).coerceIn(0, 255)
            0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
        }
        val bands = FrequencySeparationRetouchMath.decomposeFrequencyBands(original, w, h, sigmaPx = 2.5f)
        val reconstructed = FrequencySeparationRetouchMath.reconstructFrequencyBands(bands, original, highPassRetention = 1.0f)
        for (i in original.indices) {
            assertEquals("Mismatch at pixel $i", original[i], reconstructed[i])
        }
    }

    @Test
    fun `skin smoothing lowers low-frequency variance while Lab teeth whitening cuts positive bStar`() {
        val w = 48
        val h = 48
        // Create patchy warm skin with high-frequency alternating pore texture
        val img = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val patch = if ((x / 6 + y / 6) % 2 == 0) 20 else -20
            val pore = if ((x + y) % 2 == 0) 4 else -4
            val r = (195 + patch + pore).coerceIn(0, 255)
            val g = (155 + patch + pore).coerceIn(0, 255)
            val b = (128 + patch + pore).coerceIn(0, 255)
            0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
        }
        val face = DetectedFace5(
            x = 8f, y = 6f, width = 32f, height = 36f, confidence = 0.99f,
            landmarks = FaceLandmarks5(18f, 18f, 30f, 18f, 24f, 25f, 18f, 33f, 30f, 33f)
        )
        val smoothed = FrequencySeparationRetouchMath.applyPortraitRetouch(
            img, w, h, listOf(face), PortraitRetouchParams(skinSmoothing = 1.0f)
        )
        val origBands = FrequencySeparationRetouchMath.decomposeFrequencyBands(img, w, h, 2.5f)
        val smoothBands = FrequencySeparationRetouchMath.decomposeFrequencyBands(smoothed, w, h, 2.5f)
        val c = 28 * w + 24
        assertTrue("Expected low-pass variance reduction inside face ROI", varianceAround(smoothBands.lowR, w, 24, 28, 6) < varianceAround(origBands.lowR, w, 24, 28, 6))
        assertTrue("Expected valid pixel retention", ((smoothed[c] ushr 16) and 0xFF) in 120..240)

        // Teeth whitening on yellowish pixel at mouth midpoint
        val yellowTooth = 0xFFEDE2A0.toInt()
        val toothBuf = IntArray(w * h) { yellowTooth }
        val labBefore = FloatArray(3)
        val labAfter = FloatArray(3)
        FrequencySeparationRetouchMath.rgbToLab((yellowTooth ushr 16) and 0xFF, (yellowTooth ushr 8) and 0xFF, yellowTooth and 0xFF, labBefore)
        FrequencySeparationRetouchMath.applyTeethWhiteningLab(toothBuf, w, h, face.landmarks, amount = 1.0f)
        val afterPx = toothBuf[33 * w + 24]
        FrequencySeparationRetouchMath.rgbToLab((afterPx ushr 16) and 0xFF, (afterPx ushr 8) and 0xFF, afterPx and 0xFF, labAfter)
        assertTrue("Expected positive b* yellow reduction (${labBefore[2]} -> ${labAfter[2]})", labAfter[2] < labBefore[2] - 4f)
        assertTrue("Expected luminance preserved without gray clipping (${labAfter[0]})", labAfter[0] >= labBefore[0] && labAfter[0] <= 97f)
    }

    @Test
    fun `freeze mask locks pixels strictly while unfrozen liquify displaces neighboring pixels`() {
        val w = 40; val h = 40
        val img = IntArray(w * h) { i ->
            val x = i % w
            val v = (x * 6).coerceIn(0, 255)
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val params = PortraitRetouchParams(
            liquifyStrokes = listOf(LiquifyWarpStroke(0.5f, 0.5f, 0.8f, 0.5f, radiusNorm = 0.45f, strength = 1.0f)),
            freezeMaskStrokes = listOf(FreezeMaskStroke(0.5f, 0.5f, radiusNorm = 0.12f))
        )
        val out = FrequencySeparationRetouchMath.applyPortraitRetouch(img, w, h, emptyList(), params)
        // Center pixel inside freeze mask remains strictly unchanged
        assertEquals(img[20 * w + 20], out[20 * w + 20])
        // Unfrozen pixel within liquify brush shifts value
        val movedIdx = 20 * w + 28
        assertTrue("Expected unfrozen pixel to warp", out[movedIdx] != img[movedIdx])
    }

    private fun varianceAround(arr: FloatArray, w: Int, cx: Int, cy: Int, r: Int): Float {
        var sum = 0f; var cnt = 0
        for (y in (cy - r)..(cy + r)) for (x in (cx - r)..(cx + r)) { sum += arr[y * w + x]; cnt++ }
        val mean = sum / cnt
        var sq = 0f
        for (y in (cy - r)..(cy + r)) for (x in (cx - r)..(cx + r)) { val d = arr[y * w + x] - mean; sq += d * d }
        return sq / cnt
    }
}
