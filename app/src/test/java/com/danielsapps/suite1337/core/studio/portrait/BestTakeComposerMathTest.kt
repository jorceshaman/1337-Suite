package com.danielsapps.suite1337.core.studio.portrait

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class BestTakeComposerMathTest {

    @Test
    fun `5-point affine matrix recovers known rotation, scale, and translation accurately`() {
        val src = FaceLandmarks5(
            rightEyeX = 80f, rightEyeY = 100f,
            leftEyeX = 140f, leftEyeY = 100f,
            noseX = 110f, noseY = 132f,
            rightMouthX = 90f, rightMouthY = 160f,
            leftMouthX = 130f, leftMouthY = 160f
        )
        val scale = 1.25f
        val theta = Math.toRadians(14.0).toFloat()
        val c = cos(theta); val s = sin(theta)
        val tx = 42f; val ty = -18f
        fun warp(x: Float, y: Float): Pair<Float, Float> =
            (scale * (c * x - s * y) + tx) to (scale * (s * x + c * y) + ty)

        val re = warp(src.rightEyeX, src.rightEyeY)
        val le = warp(src.leftEyeX, src.leftEyeY)
        val no = warp(src.noseX, src.noseY)
        val rm = warp(src.rightMouthX, src.rightMouthY)
        val lm = warp(src.leftMouthX, src.leftMouthY)
        val dst = FaceLandmarks5(re.first, re.second, le.first, le.second, no.first, no.second, rm.first, rm.second, lm.first, lm.second)

        val mat = BestTakeMath.estimate5PointAffineMatrix(src, dst)
        val ptsSrc = src.asPoints()
        val ptsDst = dst.asPoints()
        for (i in ptsSrc.indices) {
            val (px, py) = mat.transform(ptsSrc[i].first, ptsSrc[i].second)
            assertEquals("X mismatch pt $i", ptsDst[i].first, px, 0.25f)
            assertEquals("Y mismatch pt $i", ptsDst[i].second, py, 0.25f)
        }
    }

    @Test
    fun `Lab skin illumination transfer shifts donor luminance to match base frame`() {
        val w = 32; val h = 32
        val darkDonor = 0xFF705240.toInt()
        val brightBase = 0xFFD8B094.toInt()
        val donorPx = IntArray(w * h) { darkDonor }
        val basePx = IntArray(w * h) { brightBase }
        val mask = FloatArray(w * h) { 1.0f }

        val matched = BestTakeMath.matchLocalSkinIlluminationLab(donorPx, basePx, mask, w, h)
        val labBase = FloatArray(3); val labDonor = FloatArray(3); val labMatched = FloatArray(3)
        FrequencySeparationRetouchMath.rgbToLab((brightBase ushr 16) and 0xFF, (brightBase ushr 8) and 0xFF, brightBase and 0xFF, labBase)
        FrequencySeparationRetouchMath.rgbToLab((darkDonor ushr 16) and 0xFF, (darkDonor ushr 8) and 0xFF, darkDonor and 0xFF, labDonor)
        val mc = matched[16 * w + 16]
        FrequencySeparationRetouchMath.rgbToLab((mc ushr 16) and 0xFF, (mc ushr 8) and 0xFF, mc and 0xFF, labMatched)
        assertTrue(abs(labMatched[0] - labBase[0]) < abs(labDonor[0] - labBase[0]))
        assertEquals(labBase[0], labMatched[0], 2.5f)
    }

    @Test
    fun `multi-band feathered blend preserves base strictly outside mask and transfers interior`() {
        val w = 64; val h = 64
        val baseColor = 0xFF204060.toInt()
        val donorColor = 0xFFE0B090.toInt()
        val base = IntArray(w * h) { baseColor }
        val donor = IntArray(w * h) { donorColor }
        val face = DetectedFace5(
            x = 20f, y = 20f, width = 24f, height = 28f, confidence = 0.95f,
            landmarks = FaceLandmarks5(27f, 30f, 37f, 30f, 32f, 35f, 28f, 40f, 36f, 40f)
        )
        val mask = BestTakeMath.buildFaceFeatherMask(face, w, h)
        val blended = BestTakeMath.blendFaceMultiBandFeathered(base, donor, mask, w, h)

        // Outer border where mask == 0 must remain bit-for-bit identical to base
        var checkedOutside = 0
        for (i in mask.indices) {
            if (mask[i] <= 0f) {
                assertEquals(base[i], blended[i])
                checkedOutside++
            }
        }
        assertTrue(checkedOutside > 1000)

        // Center of face inside mask reflects donor color
        val center = blended[35 * w + 32]
        assertEquals((donorColor ushr 16) and 0xFF, (center ushr 16) and 0xFF)
    }

    @Test
    fun `YuNet flat decoder and NMS cluster faces across frames`() {
        val flat = floatArrayOf(
            // Face 1 high confidence
            10f, 20f, 40f, 50f, 22f, 35f, 38f, 35f, 30f, 45f, 24f, 55f, 36f, 55f, 0.92f,
            // Duplicate overlapping Face 1 lower confidence (should be suppressed by NMS)
            12f, 22f, 38f, 48f, 22f, 35f, 38f, 35f, 30f, 45f, 24f, 55f, 36f, 55f, 0.72f,
            // Face 2 right side
            120f, 24f, 42f, 52f, 132f, 38f, 150f, 38f, 141f, 48f, 134f, 58f, 148f, 58f, 0.88f
        )
        val facesFrame0 = YuNetOutputDecoder.decodeMultiScaleOutputs(mapOf("out" to flat), 320, 320)
        assertEquals(2, facesFrame0.size)

        val shiftedFace1 = facesFrame0[0].copy(x = 13f, y = 21f)
        val clusters = BestTakeMath.clusterFacesAcrossFrames(
            framesFaces = listOf(facesFrame0, listOf(shiftedFace1)),
            baseFrameIndex = 0,
            imageWidth = 320,
            imageHeight = 320
        )
        assertEquals(2, clusters.size)
        assertEquals(2, clusters[0].candidates.size)
        assertEquals(1, clusters[1].candidates.size)
    }

    @Test
    fun `suggestBurstNeighbors puts current photo first and caps between 2 and 8`() {
        fun fakeItem(id: String, sec: Long, isVideo: Boolean = false) = GalleryMediaItem(
            id = id, mediaStoreId = null, uri = TestUriSupport.create(), displayName = "$id.jpg",
            mimeType = if (isVideo) "video/mp4" else "image/jpeg", extension = if (isVideo) "mp4" else "jpg",
            sizeBytes = 100L, width = 100, height = 100, durationMs = 0L,
            dateModifiedSec = sec, dateTakenMs = sec * 1000L, bucketId = "b", bucketName = "b",
            relativePath = "", isVideo = isVideo, mediaFamily = if (isVideo) MediaFamily.VIDEO else MediaFamily.IMAGE
        )
        val current = fakeItem("c", 1_700_000_010L)
        val all = buildList {
            add(current)
            add(fakeItem("vid", 1_700_000_011L, isVideo = true))
            for (i in 1..10) add(fakeItem("p$i", 1_700_000_010L + i))
        }
        val burst = BestTakeMath.suggestBurstNeighbors(current, all, maxCount = 8, maxWindowMs = 30_000L)
        assertEquals(8, burst.size)
        assertEquals("c", burst.first().id)
        assertTrue(burst.none { it.isVideo })
    }
}
