package com.danielsapps.suite1337.core.camera.burst

import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

class BurstCapturePipelineAndAddMeTest {

    // (a) Laplacian sharpness reference-frame selection
    @Test
    fun `laplacian sharpness ranks crisp frame above blurred and avoids blown-out reference`() {
        val w = 96
        val h = 72
        val crisp = buildTexturedFrame(w, h)
        val crispLuma = crisp.extractLumaOrGreen()
        val blur3Luma = boxBlurLuma(crispLuma, w, h, radius = 1)
        val blur7Luma = boxBlurLuma(crispLuma, w, h, radius = 3)

        val sCrisp = TilePyramidAligner.computeLaplacianSharpness(crispLuma, w, h)
        val sBlur3 = TilePyramidAligner.computeLaplacianSharpness(blur3Luma, w, h)
        val sBlur7 = TilePyramidAligner.computeLaplacianSharpness(blur7Luma, w, h)

        assertTrue("Expected crisp ($sCrisp) > blur3 ($sBlur3)", sCrisp > sBlur3 * 1.8f)
        assertTrue("Expected blur3 ($sBlur3) > blur7 ($sBlur7)", sBlur3 > sBlur7 * 1.5f)

        // Even if frame 0 scores slightly higher, 85% highlight clipping penalizes it below frame 2
        val scores = floatArrayOf(sCrisp * 1.15f, sBlur3, sCrisp, sBlur7)
        val clipped = floatArrayOf(0.85f, 0.01f, 0.02f, 0.0f)
        assertEquals(2, TilePyramidAligner.selectSharpestReferenceIndex(scores, clipped))
    }

    // (b) Sub-pixel tile alignment offset recovery + motion-ghost rejection weighting
    @Test
    fun `sub-pixel tile alignment recovers fractional shift and suppresses moving ghost`() {
        val w = 128
        val h = 96
        val ref = buildTexturedFrame(w, h)
        val trueDx = 1.35f
        val trueDy = -0.65f
        // cand(x, y) = continuous scene at (x - trueDx, y - trueDy) so cand(x + trueDx, y + trueDy) == ref(x, y)
        val cand = buildTexturedFrame(w, h, offsetX = -trueDx, offsetY = -trueDy)

        // Inject a contrasting moving foreground object into candidate
        for (y in 32 until 56) {
            val row = y * w
            for (x in 48 until 72) {
                cand.r[row + x] = 0.96f
                cand.g[row + x] = 0.08f
                cand.b[row + x] = 0.08f
            }
        }

        val motion = TilePyramidAligner.alignFrameToReference(
            refLuma = ref.extractLumaOrGreen(),
            candLuma = cand.extractLumaOrGreen(),
            width = w,
            height = h
        )
        // Inspect static border tiles away from moving foreground object
        val staticDx = ArrayList<Float>()
        val staticDy = ArrayList<Float>()
        for (r in 1 until motion.gridRows - 1) {
            val cy = r * motion.tileSize + motion.tileSize / 2
            for (c in 1 until motion.gridCols - 1) {
                val cx = c * motion.tileSize + motion.tileSize / 2
                if (cx in 36..84 && cy in 20..68) continue
                staticDx.add(motion.dx[r * motion.gridCols + c])
                staticDy.add(motion.dy[r * motion.gridCols + c])
            }
        }
        staticDx.sort()
        staticDy.sort()
        val medDx = staticDx[staticDx.size / 2]
        val medDy = staticDy[staticDy.size / 2]
        assertEquals("Recovered sub-pixel dx", trueDx, medDx, 0.22f)
        assertEquals("Recovered sub-pixel dy", trueDy, medDy, 0.22f)

        val aligned = TilePyramidAligner.warpAndComputeWienerWeights(
            reference = ref,
            candidate = cand,
            motionField = motion
        )
        var staticWSum = 0f
        var staticCnt = 0
        for (y in 12 until 24) {
            for (x in 12 until 36) {
                staticWSum += aligned.weights[y * w + x]
                staticCnt++
            }
        }
        var movingWSum = 0f
        var movingCnt = 0
        for (y in 38 until 50) {
            for (x in 54 until 66) {
                movingWSum += aligned.weights[y * w + x]
                movingCnt++
            }
        }
        val staticMeanW = staticWSum / staticCnt
        val movingMeanW = movingWSum / movingCnt
        assertTrue("Static background weight should stay high: $staticMeanW", staticMeanW > 0.80f)
        assertTrue("Moving object weight must reject ghosting: $movingMeanW", movingMeanW < 0.18f)

        val hdr = BurstHdrAndNdFuser.fuseHdrBurstToLinear16(listOf(ref, cand), referenceIndex = 0)
        assertEquals(w, hdr.width)
        assertEquals(h, hdr.height)
        val centerIdx = 44 * w + 60
        val refLinR = BurstHdrAndNdFuser.srgbToLinear(ref.r[centerIdx])
        val fusedLinR = (hdr.r16[centerIdx].toInt() and 0xFFFF) * (hdr.maxRadianceScale / 65535f)
        assertTrue(
            "Fused pixel should remain anchored to ref without ghost bleed (ref=$refLinR, fused=$fusedLinR)",
            abs(fusedLinR - refLinR) < 0.18f
        )
    }

    // (c) 2x Drizzle super-resolution grid accumulation dimensions & energy conservation
    @Test
    fun `2x drizzle doubles dimensions conserves energy sharper than bilinear and publishes queue state`() {
        val w = 64
        val h = 48
        val base = buildSharpEdgeScene(w, h)
        val jitters = listOf(
            0.0f to 0.0f,
            0.5f to 0.0f,
            0.0f to 0.5f,
            0.5f to 0.5f,
            0.25f to 0.75f,
            -0.25f to 0.5f,
            0.5f to -0.25f,
            -0.5f to -0.25f
        )
        val frames = jitters.mapIndexed { idx, (jx, jy) ->
            shiftFrameBilinear(base, jx, jy).copy(timestampNs = idx * 33_000_000L)
        }

        val drizzled = DrizzleSuperResEngine.drizzleSuperResolve(
            frames = frames,
            referenceIndex = 0,
            deconvPasses = 1,
            deconvStrength = 0.28f
        )
        assertEquals(w * 2, drizzled.width)
        assertEquals(h * 2, drizzled.height)

        // Confirm constant-memory streaming overload reuses a single candidate buffer cleanly
        val sharedBuf = frames[0].copyOf()
        var providerCalls = 0
        val streamed = DrizzleSuperResEngine.drizzleSuperResolve(
            frameCount = frames.size,
            referenceIndex = 0,
            frameProvider = { idx ->
                providerCalls++
                val src = frames[idx]
                System.arraycopy(src.r, 0, sharedBuf.r, 0, src.r.size)
                System.arraycopy(src.g, 0, sharedBuf.g, 0, src.g.size)
                System.arraycopy(src.b, 0, sharedBuf.b, 0, src.b.size)
                sharedBuf
            },
            deconvPasses = 1,
            deconvStrength = 0.28f
        )
        assertTrue("Expected streaming provider invocations > frames.size", providerCalls > frames.size)
        assertTrue("Streamed Drizzle matches in-memory output", streamed.r.contentEquals(drizzled.r))

        assertEquals("Red energy", mean(base.r), mean(drizzled.r), 0.02f)
        assertEquals("Green energy", mean(base.g), mean(drizzled.g), 0.02f)
        assertEquals("Blue energy", mean(base.b), mean(drizzled.b), 0.02f)

        val drizzledEdgeGrad = meanHorizontalEdgeEnergy(drizzled.extractLumaOrGreen(), drizzled.width, drizzled.height)
        val bilinearRef = upscaleBilinear2x(base)
        val bilinearEdgeGrad = meanHorizontalEdgeEnergy(bilinearRef.extractLumaOrGreen(), bilinearRef.width, bilinearRef.height)
        assertTrue(
            "Drizzle sharpness ($drizzledEdgeGrad) should exceed bilinear 2x ($bilinearEdgeGrad)",
            drizzledEdgeGrad > bilinearEdgeGrad
        )

        // Verify UnifiedEditConversionRegistry lifecycle contract for background merge tracking
        val reg = UnifiedEditConversionRegistry()
        val jobId = "procam_burst_test_drizzle"
        reg.register(
            EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, "48 MP Drizzle", state = EditConversionJobState.QUEUED, percent = 0),
            object : EditConversionJobActions {
                override fun pause() = Unit
                override fun resume() = Unit
                override fun cancel() = Unit
                override fun retry() = Unit
            }
        )
        assertEquals(EditConversionJobState.QUEUED, reg.get(jobId)?.state)
        reg.publish(EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, "48 MP Drizzle", state = EditConversionJobState.RUNNING, percent = 55))
        assertEquals(55, reg.get(jobId)?.percent)
        reg.publish(EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, "48 MP Drizzle", state = EditConversionJobState.COMPLETED, percent = 100))
        assertEquals(EditConversionJobState.COMPLETED, reg.get(jobId)?.state)
    }

    // (d) Star-centroid 2D rigid rotation + translation recovery & outlier-streak median rejection
    @Test
    fun `astro star stacker recovers 2d rigid sidereal transform removes hot pixels and rejects streaks`() {
        val w = 180
        val h = 140
        val cx = w * 0.5
        val cy = h * 0.5

        val stars = listOf(
            StarSpec(28f, 24f, 0.90f), StarSpec(74f, 22f, 0.85f), StarSpec(128f, 26f, 0.88f),
            StarSpec(156f, 38f, 0.78f), StarSpec(42f, 52f, 0.82f), StarSpec(88f, 48f, 0.92f),
            StarSpec(114f, 56f, 0.76f), StarSpec(148f, 68f, 0.80f), StarSpec(26f, 84f, 0.84f),
            StarSpec(62f, 78f, 0.89f), StarSpec(98f, 82f, 0.74f), StarSpec(132f, 88f, 0.86f),
            StarSpec(38f, 112f, 0.87f), StarSpec(78f, 118f, 0.91f), StarSpec(118f, 114f, 0.83f),
            StarSpec(152f, 108f, 0.77f), StarSpec(54f, 34f, 0.72f), StarSpec(106f, 34f, 0.75f),
            StarSpec(68f, 96f, 0.70f), StarSpec(140f, 48f, 0.73f)
        )

        val refFrame = renderStarField(w, h, stars, thetaDeg = 0.0, shiftX = 0.0, shiftY = 0.0)
        val testThetaDeg = 1.8
        val testShiftX = 3.2
        val testShiftY = -2.4
        val testCand = renderStarField(w, h, stars, thetaDeg = testThetaDeg, shiftX = testShiftX, shiftY = testShiftY)

        val refStars = AstroStarStacker.detectStarCentroids(refFrame.extractLumaOrGreen(), w, h)
        val candStars = AstroStarStacker.detectStarCentroids(testCand.extractLumaOrGreen(), w, h)
        assertTrue("Detected sufficient ref stars: ${refStars.size}", refStars.size >= 16)
        assertTrue("Detected sufficient cand stars: ${candStars.size}", candStars.size >= 16)

        val xform = AstroStarStacker.estimateStarRigidTransform(refStars, candStars, w, h)
        assertEquals("Recovered sidereal rotation deg", testThetaDeg, xform.thetaDeg, 0.18)

        // Compare predicted center-mapped position with ground truth
        val expectedTx = (1.0 - cos(Math.toRadians(testThetaDeg))) * cx + sin(Math.toRadians(testThetaDeg)) * cy + testShiftX
        val expectedTy = -sin(Math.toRadians(testThetaDeg)) * cx + (1.0 - cos(Math.toRadians(testThetaDeg))) * cy + testShiftY
        assertEquals("Recovered tx", expectedTx, xform.tx, 0.45)
        assertEquals("Recovered ty", expectedTy, xform.ty, 0.45)

        // Hot-pixel suppression removes isolated single-pixel dark-current spike while preserving star
        val hotTest = refFrame.copyOf()
        val hotIdx = 60 * w + 100
        hotTest.r[hotIdx] = 0.99f
        hotTest.g[hotIdx] = 0.99f
        hotTest.b[hotIdx] = 0.99f
        AstroStarStacker.suppressHotPixels(hotTest)
        assertTrue("Hot pixel must be suppressed", hotTest.g[hotIdx] < 0.20f)
        val realStarIdx = 48 * w + 88
        assertTrue("Multi-pixel star must survive hot-pixel filter", hotTest.g[realStarIdx] > 0.65f)

        // Stack 10 rotated frames with bright satellite streaks on frames 2, 5, and 8
        val burst = List(10) { idx ->
            val f = renderStarField(w, h, stars, thetaDeg = idx * 0.25, shiftX = idx * 0.2, shiftY = -idx * 0.15)
            if (idx == 2 || idx == 5 || idx == 8) {
                for (x in 15 until w - 15) {
                    val y = 66 + ((x - 15) * 10) / (w - 30)
                    if (y in 2 until h - 2) {
                        val p = y * w + x
                        f.r[p] = 0.98f; f.g[p] = 0.98f; f.b[p] = 0.98f
                        f.r[p + w] = 0.92f; f.g[p + w] = 0.92f; f.b[p + w] = 0.92f
                    }
                }
            }
            f
        }
        val (stacked, _) = AstroStarStacker.stackStarAlignedFrames(burst, referenceIndex = 0)
        // Sample clean background point traversed by the diagonal streak in frames 2, 5, 8
        val streakSampleIdx = 70 * w + 80
        assertTrue(
            "Satellite streak should be rejected to sky background (< 0.14), got ${stacked.g[streakSampleIdx]}",
            stacked.g[streakSampleIdx] < 0.14f
        )
    }

    // (e) AddMeCompositor homography warp & alpha-feathered mask blending without mutating sources
    @Test
    fun `add me compositor warps background preserves shadow feathers seams and never mutates sources`() {
        val w = 160
        val h = 120
        val bgA = buildLandmarkBackground(w, h)
        // Shift Frame B background by (+4, -2) to simulate handheld hand-off misalignment
        val bgB = shiftFrameBilinear(bgA, -4f, 2f)

        val frameA = bgA.copyOf()
        val maskA = FloatArray(w * h)
        // Subject A on left (blue shirt)
        for (y in 30 until 92) {
            val row = y * w
            for (x in 24 until 50) {
                frameA.r[row + x] = 0.10f
                frameA.g[row + x] = 0.35f
                frameA.b[row + x] = 0.92f
                maskA[row + x] = 1.0f
            }
        }

        val frameB = bgB.copyOf()
        val maskB = FloatArray(w * h)
        // Subject B on right (red shirt), positioned at shifted coordinate (+4, -2) in Frame B space
        for (y in 28 until 90) {
            val row = y * w
            for (x in 108 until 132) {
                frameB.r[row + x] = 0.92f
                frameB.g[row + x] = 0.18f
                frameB.b[row + x] = 0.16f
                maskB[row + x] = 1.0f
            }
        }
        // Neutral ground-plane contact shadow directly beneath Subject B in Frame B coordinates
        for (y in 90 until 101) {
            val row = y * w
            for (x in 108 until 134) {
                frameB.r[row + x] *= 0.55f
                frameB.g[row + x] *= 0.55f
                frameB.b[row + x] *= 0.55f
            }
        }

        val snapAR = frameA.r.copyOf(); val snapAG = frameA.g.copyOf(); val snapAB = frameA.b.copyOf()
        val snapBR = frameB.r.copyOf(); val snapBG = frameB.g.copyOf(); val snapBB = frameB.b.copyOf()
        val snapMaskA = maskA.copyOf(); val snapMaskB = maskB.copyOf()

        val result = AddMeCompositor.compositeAddMe(frameA, maskA, frameB, maskB, featherRadiusPx = 6)

        // Verify zero mutation of source frames or masks
        assertTrue(snapAR.contentEquals(frameA.r))
        assertTrue(snapAG.contentEquals(frameA.g))
        assertTrue(snapAB.contentEquals(frameA.b))
        assertTrue(snapBR.contentEquals(frameB.r))
        assertTrue(snapBG.contentEquals(frameB.g))
        assertTrue(snapBB.contentEquals(frameB.b))
        assertTrue(snapMaskA.contentEquals(maskA))
        assertTrue(snapMaskB.contentEquals(maskB))

        assertTrue("Expected inliers matched on background", result.inlierCount >= 6)
        assertTrue("Homography reprojection error < 1.0 px (got ${result.reprojectionErrorPx})", result.reprojectionErrorPx < 1.0)

        // Subject A remains intact on left
        val subAIdx = 60 * w + 37
        assertTrue("Subject A blue preserved", result.composite.b[subAIdx] > 0.70f && result.composite.r[subAIdx] < 0.25f)

        // Subject B warped onto Frame A grid (~x=116-4=112, y=60+2=62)
        val subBIdx = 62 * w + 116
        assertTrue("Subject B red warped cleanly", result.composite.r[subBIdx] > 0.70f && result.composite.b[subBIdx] < 0.35f)

        // Contact shadow detected and preserved
        assertTrue("Contact shadow pixels detected: ${result.shadowPixelCount}", result.shadowPixelCount > 15)

        // Verify soft feathered mask transitions smoothly (contains intermediate 0.1..0.9 values)
        val midAlphaCount = result.addedMask.count { it in 0.10f..0.90f }
        assertTrue("Feathered seam must contain intermediate alpha values: $midAlphaCount", midAlphaCount > 40)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private data class StarSpec(val x: Float, val y: Float, val peak: Float)

    private fun buildTexturedFrame(w: Int, h: Int, offsetX: Float = 0f, offsetY: Float = 0f): PlanarRgbFrame {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val px = x + offsetX
                val py = y + offsetY
                val v = (0.48 + 0.18 * sin(px * 0.42) + 0.16 * cos(py * 0.37) +
                    0.12 * sin((px + py) * 0.65) + 0.06 * cos((px - py) * 1.1)).toFloat().coerceIn(0.05f, 0.92f)
                r[i] = (v * 1.02f).coerceIn(0f, 0.95f)
                g[i] = v
                b[i] = (v * 0.94f).coerceIn(0f, 0.95f)
            }
        }
        return PlanarRgbFrame(w, h, r, g, b)
    }

    private fun buildSharpEdgeScene(w: Int, h: Int): PlanarRgbFrame {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val stripe = ((x / 5) + (y / 7)) and 1
                val base = if (stripe == 0) 0.22f else 0.78f
                val grad = (x.toFloat() / w) * 0.08f
                r[i] = (base + grad).coerceIn(0f, 1f)
                g[i] = (base * 0.98f + grad).coerceIn(0f, 1f)
                b[i] = (base * 0.95f + grad).coerceIn(0f, 1f)
            }
        }
        return PlanarRgbFrame(w, h, r, g, b)
    }

    private fun buildLandmarkBackground(w: Int, h: Int): PlanarRgbFrame {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                // Deterministic pseudo-random multi-scale wall/brick corner landmarks
                val hx = ((x * 73 + y * 139) % 19) / 19f
                val checker = if (((x / 10) + (y / 10)) and 1 == 0) 0.14f else -0.10f
                val wave = (0.12f * sin(x * 0.55) * cos(y * 0.48)).toFloat()
                val v = (0.56f + checker + wave + (hx - 0.5f) * 0.14f).coerceIn(0.18f, 0.88f)
                r[i] = v
                g[i] = (v * 0.98f).coerceIn(0f, 1f)
                b[i] = (v * 0.95f).coerceIn(0f, 1f)
            }
        }
        return PlanarRgbFrame(w, h, r, g, b)
    }

    private fun shiftFrameBilinear(src: PlanarRgbFrame, sampleDx: Float, sampleDy: Float): PlanarRgbFrame {
        val w = src.width
        val h = src.height
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val sx = x + sampleDx
                val sy = y + sampleDy
                r[row + x] = TilePyramidAligner.sampleBilinear(src.r, w, h, sx, sy)
                g[row + x] = TilePyramidAligner.sampleBilinear(src.g, w, h, sx, sy)
                b[row + x] = TilePyramidAligner.sampleBilinear(src.b, w, h, sx, sy)
            }
        }
        return PlanarRgbFrame(w, h, r, g, b)
    }

    private fun boxBlurLuma(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                var cnt = 0
                for (ky in -radius..radius) {
                    val yy = (y + ky).coerceIn(0, h - 1)
                    for (kx in -radius..radius) {
                        val xx = (x + kx).coerceIn(0, w - 1)
                        sum += src[yy * w + xx]
                        cnt++
                    }
                }
                out[y * w + x] = sum / cnt
            }
        }
        return out
    }

    private fun renderStarField(w: Int, h: Int, stars: List<StarSpec>, thetaDeg: Double, shiftX: Double, shiftY: Double): PlanarRgbFrame {
        val cx = w * 0.5
        val cy = h * 0.5
        val rad = Math.toRadians(thetaDeg)
        val c = cos(rad)
        val s = sin(rad)
        val r = FloatArray(w * h) { 0.04f }
        val g = FloatArray(w * h) { 0.045f }
        val b = FloatArray(w * h) { 0.06f }
        val invTwoSig2 = 1.0 / (2.0 * 1.25 * 1.25)

        for (st in stars) {
            val dx0 = st.x - cx
            val dy0 = st.y - cy
            val sx = c * dx0 - s * dy0 + cx + shiftX
            val sy = s * dx0 + c * dy0 + cy + shiftY
            val yMin = (sy.toInt() - 4).coerceAtLeast(0)
            val yMax = (sy.toInt() + 4).coerceAtMost(h - 1)
            val xMin = (sx.toInt() - 4).coerceAtLeast(0)
            val xMax = (sx.toInt() + 4).coerceAtMost(w - 1)
            for (y in yMin..yMax) {
                val dy = y - sy
                for (x in xMin..xMax) {
                    val dx = x - sx
                    val valAdd = (st.peak * exp(-(dx * dx + dy * dy) * invTwoSig2)).toFloat()
                    val i = y * w + x
                    r[i] = (r[i] + valAdd).coerceIn(0f, 1f)
                    g[i] = (g[i] + valAdd).coerceIn(0f, 1f)
                    b[i] = (b[i] + valAdd).coerceIn(0f, 1f)
                }
            }
        }
        return PlanarRgbFrame(w, h, r, g, b)
    }

    private fun upscaleBilinear2x(src: PlanarRgbFrame): PlanarRgbFrame {
        val ow = src.width * 2
        val oh = src.height * 2
        val r = FloatArray(ow * oh)
        val g = FloatArray(ow * oh)
        val b = FloatArray(ow * oh)
        for (y in 0 until oh) {
            val sy = (y - 0.5f) * 0.5f
            for (x in 0 until ow) {
                val sx = (x - 0.5f) * 0.5f
                val i = y * ow + x
                r[i] = TilePyramidAligner.sampleBilinear(src.r, src.width, src.height, sx, sy)
                g[i] = TilePyramidAligner.sampleBilinear(src.g, src.width, src.height, sx, sy)
                b[i] = TilePyramidAligner.sampleBilinear(src.b, src.width, src.height, sx, sy)
            }
        }
        return PlanarRgbFrame(ow, oh, r, g, b)
    }

    private fun meanHorizontalEdgeEnergy(luma: FloatArray, w: Int, h: Int): Double {
        var sum = 0.0
        var cnt = 0L
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                sum += abs(luma[row + x + 1] - luma[row + x - 1])
                cnt++
            }
        }
        return sum / cnt.coerceAtLeast(1L)
    }

    private fun mean(arr: FloatArray): Float {
        var s = 0.0
        for (v in arr) s += v
        return (s / arr.size).toFloat()
    }
}
