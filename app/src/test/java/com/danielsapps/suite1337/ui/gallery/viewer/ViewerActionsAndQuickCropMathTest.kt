package com.danielsapps.suite1337.ui.gallery.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerActionsAndQuickCropMathTest {

    @Test
    fun `photo viewer exposes strictly 5 primary actions with deduplicated collapsed advanced section`() {
        val caps = ViewerActionCapabilities(
            isVideo = false,
            isAudio = false,
            isRaw = false,
            canShare = true,
            canRevealInExplorer = true,
            canConvertFormat = true,
            canOpenRawLutStudio = true,
            canOpenLayerStudio = true,
            canOpenAiEnhancer = true,
            canOpenAiStudio = true,
            canScanDocument = true,
            canScanQrAndColor = true,
            canStripExif = true,
            canSlideshow = true,
            canArchivePaperless = true,
            canRepairMedia = true
        )
        val partition = ViewerActionsModelBuilder.buildPartition(caps)
        assertEquals(
            listOf(
                ViewerPrimaryActionId.CROP,
                ViewerPrimaryActionId.EDIT,
                ViewerPrimaryActionId.SHARE,
                ViewerPrimaryActionId.DELETE,
                ViewerPrimaryActionId.MORE
            ),
            partition.primaryBarActions
        )
        assertFalse(partition.advancedExpandedByDefault)
        assertFalse(ViewerSheetActionId.DEVELOP_RAW in partition.everydaySheetActions)
        assertTrue(ViewerSheetActionId.DEVELOP_RAW in partition.advancedSheetActions)
        assertEquals(1, partition.advancedSheetActions.count { it == ViewerSheetActionId.CONVERT_FORMAT })
        val overlap = partition.everydaySheetActions.intersect(partition.advancedSheetActions.toSet())
        assertTrue("Expected zero duplicate items across everyday/advanced, got $overlap", overlap.isEmpty())
    }

    @Test
    fun `raw photo promotes Develop RAW to everyday without duplicating inside advanced`() {
        val partition = ViewerActionsModelBuilder.buildPartition(
            ViewerActionCapabilities(isVideo = false, isAudio = false, isRaw = true, canOpenRawLutStudio = true)
        )
        assertTrue(ViewerSheetActionId.DEVELOP_RAW in partition.everydaySheetActions)
        assertFalse(ViewerSheetActionId.DEVELOP_RAW in partition.advancedSheetActions)
    }

    @Test
    fun `video viewer primary bar and hiddenFeatureIds pruning behave strictly`() {
        val partition = ViewerActionsModelBuilder.buildPartition(
            ViewerActionCapabilities(
                isVideo = true,
                isAudio = false,
                canShare = false,
                canRevealInExplorer = false,
                canConvertFormat = false,
                canCastDlna = false,
                canPip = false,
                canPlayBackgroundAudio = false,
                canFrameGrab = false,
                canStabilizeOrSubtitles = false,
                canManualDecoder = false,
                canRepairMedia = false
            )
        )
        assertEquals(
            listOf(
                ViewerPrimaryActionId.TRIM_CROP,
                ViewerPrimaryActionId.DELETE,
                ViewerPrimaryActionId.MORE
            ),
            partition.primaryBarActions
        )
        assertFalse(ViewerSheetActionId.REVEAL_IN_EXPLORER in partition.everydaySheetActions)
        assertFalse(ViewerSheetActionId.CAST_DLNA in partition.advancedSheetActions)
        assertFalse(ViewerSheetActionId.PIP_MODE in partition.advancedSheetActions)
        assertFalse(ViewerSheetActionId.MANUAL_DECODER in partition.advancedSheetActions)
        assertFalse(ViewerSheetActionId.MEDIA_REPAIR in partition.advancedSheetActions)
        assertTrue(ViewerSheetActionId.AB_LOOP_CONTROLS in partition.advancedSheetActions)
    }

    @Test
    fun `quick crop math presets rotations flips and drag clamping stay exact and in bounds`() {
        val srcW = 4000
        val srcH = 3000
        val initial = QuickPhotoCropState()
        assertEquals(CropAspectPreset.FREE, initial.aspectPreset)
        assertTrue(initial.isIdentity)

        val fullBounds = QuickPhotoCropMath.computeTargetPixelBounds(initial, srcW, srcH)
        assertEquals(PixelCropBounds(0, 0, 4000, 3000, 4000, 3000), fullBounds)

        // 90, 180, 270 degree rotations
        val rot90 = QuickPhotoCropMath.rotateClockwise90(initial)
        val b90 = QuickPhotoCropMath.computeTargetPixelBounds(rot90, srcW, srcH)
        assertEquals(3000, b90.outputWidth)
        assertEquals(4000, b90.outputHeight)

        val rot180 = QuickPhotoCropMath.rotateClockwise90(rot90)
        val b180 = QuickPhotoCropMath.computeTargetPixelBounds(rot180, srcW, srcH)
        assertEquals(4000, b180.outputWidth)
        assertEquals(3000, b180.outputHeight)

        val rot270 = QuickPhotoCropMath.rotateClockwise90(rot180)
        val b270 = QuickPhotoCropMath.computeTargetPixelBounds(rot270, srcW, srcH)
        assertEquals(3000, b270.outputWidth)
        assertEquals(4000, b270.outputHeight)

        // Square preset produces 3000x3000 centered crop
        val square = QuickPhotoCropMath.applyAspectPreset(initial, CropAspectPreset.RATIO_1_1, srcW, srcH)
        val sqBounds = QuickPhotoCropMath.computeTargetPixelBounds(square, srcW, srcH)
        assertEquals(3000, sqBounds.outputWidth)
        assertEquals(3000, sqBounds.outputHeight)
        assertTrue(sqBounds.left + sqBounds.width <= srcW)
        assertTrue(sqBounds.top + sqBounds.height <= srcH)

        // Extreme handle drags never go OOB or collapse below 1px
        var dragged = QuickPhotoCropMath.dragHandle(initial, CropDragHandle.TOP_LEFT, 5f, 5f, srcW, srcH)
        dragged = QuickPhotoCropMath.dragHandle(dragged, CropDragHandle.BOTTOM_RIGHT, -5f, -5f, srcW, srcH)
        val dragBounds = QuickPhotoCropMath.computeTargetPixelBounds(dragged, srcW, srcH)
        assertTrue(dragBounds.outputWidth >= 1)
        assertTrue(dragBounds.outputHeight >= 1)
        assertTrue(dragBounds.left + dragBounds.width <= srcW)
        assertTrue(dragBounds.top + dragBounds.height <= srcH)

        // Flip horizontal mirrors asymmetric crop rectangle
        val asym = QuickPhotoCropState(left = 0.1f, top = 0.2f, right = 0.4f, bottom = 0.8f)
        val flippedH = QuickPhotoCropMath.toggleFlipHorizontal(asym)
        assertEquals(0.6f, flippedH.left, 0.0001f)
        assertEquals(0.9f, flippedH.right, 0.0001f)
        assertTrue(flippedH.flipHorizontal)

        val flippedV = QuickPhotoCropMath.toggleFlipVertical(asym)
        assertEquals(0.2f, flippedV.top, 0.0001f)
        assertEquals(0.8f, flippedV.bottom, 0.0001f)
        assertTrue(flippedV.flipVertical)

        // Straighten safe scale strictly grows past 1.0 when tilted
        assertEquals(1.0f, QuickPhotoCropMath.straightenSafeScale(4000f, 3000f, 0f), 0.0001f)
        assertTrue(QuickPhotoCropMath.straightenSafeScale(4000f, 3000f, 15f) > 1.1f)
    }
}
