package com.danielsapps.suite1337.core.media.photo

import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.FeatureCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoToolsUnitTest {

    @Test
    fun `all 9 photo export formats expose valid extensions mime types and quality flags`() {
        val expected = setOf(
            ImageOutputFormat.JPEG,
            ImageOutputFormat.PNG,
            ImageOutputFormat.WEBP,
            ImageOutputFormat.WEBP_LOSSLESS,
            ImageOutputFormat.AVIF,
            ImageOutputFormat.HEIC,
            ImageOutputFormat.JXL,
            ImageOutputFormat.TIFF,
            ImageOutputFormat.BMP
        )
        assertEquals(expected, ImageOutputFormat.entries.toSet())
        ImageOutputFormat.entries.forEach { fmt ->
            assertTrue("Empty extension for $fmt", fmt.extension.isNotBlank())
            assertTrue("Invalid mime for $fmt", fmt.mimeType.startsWith("image/"))
            assertTrue("Empty label for $fmt", fmt.label.isNotBlank())
        }
        assertFalse(ImageOutputFormat.PNG.supportsQuality)
        assertFalse(ImageOutputFormat.WEBP_LOSSLESS.supportsQuality)
        assertFalse(ImageOutputFormat.TIFF.supportsQuality)
        assertFalse(ImageOutputFormat.BMP.supportsQuality)
        assertTrue(ImageOutputFormat.JPEG.supportsQuality)
        assertTrue(ImageOutputFormat.WEBP.supportsQuality)
        assertTrue(ImageOutputFormat.AVIF.supportsQuality)
        assertTrue(ImageOutputFormat.HEIC.supportsQuality)
        assertTrue(ImageOutputFormat.JXL.supportsQuality)
    }

    @Test
    fun `format registry helpers identify animated vector and picker mime types`() {
        assertTrue(MediaFormatRegistry.isAnimatedImageExtension("gif"))
        assertTrue(MediaFormatRegistry.isAnimatedImageExtension("webp"))
        assertTrue(MediaFormatRegistry.isAnimatedImageExtension("apng"))
        assertTrue(MediaFormatRegistry.isAnimatedImageExtension("jxl"))
        assertFalse(MediaFormatRegistry.isAnimatedImageExtension("bmp"))

        assertTrue(MediaFormatRegistry.isSvgExtension("svg"))
        assertTrue(MediaFormatRegistry.isSvgExtension("svgz"))
        assertFalse(MediaFormatRegistry.isSvgExtension("png"))

        assertTrue(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES.contains("image/*"))
        assertTrue(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES.contains("application/octet-stream"))
    }

    @Test
    fun `color sampling converts RGB to exact HEX RGB and HSL strings`() {
        val orange = ColorPaletteAndQrEngine.sampleColor(0xFFFF8000.toInt())
        assertEquals("#FF8000", orange.hex)
        assertEquals("rgb(255, 128, 0)", orange.rgbLabel)
        assertEquals(30, orange.hueDeg)
        assertEquals(100, orange.saturationPct)
        assertEquals(50, orange.lightnessPct)

        val white = ColorPaletteAndQrEngine.sampleColor(0xFFFFFFFF.toInt())
        assertEquals("#FFFFFF", white.hex)
        assertEquals(0, white.saturationPct)
        assertEquals(100, white.lightnessPct)

        val black = ColorPaletteAndQrEngine.sampleColor(0xFF000000.toInt())
        assertEquals("#000000", black.hex)
        assertEquals(0, black.lightnessPct)
    }

    @Test
    fun `dominant palette extraction returns distinct prominent colors`() {
        val w = 60
        val h = 40
        val pixels = IntArray(w * h)
        val bands = intArrayOf(
            0xFFE53935.toInt(),
            0xFF1E88E5.toInt(),
            0xFF43A047.toInt(),
            0xFFFDD835.toInt(),
            0xFF8E24AA.toInt(),
            0xFFFB8C00.toInt()
        )
        for (y in 0 until h) {
            for (x in 0 until w) {
                val bandIdx = (x / 10).coerceIn(0, bands.lastIndex)
                pixels[y * w + x] = bands[bandIdx]
            }
        }
        val palette = ColorPaletteAndQrEngine.extractDominantPaletteFromPixels(pixels, count = 6)
        assertEquals(6, palette.size)
        assertEquals(6, palette.map { it.hex }.distinct().size)
    }

    @Test
    fun `offline ZXing QR encode and scan round trip supports text url and wifi`() {
        // 1. Plain text
        val (dimText, pixelsText) = ColorPaletteAndQrEngine.encodeQrMatrix("1337 Offline Studio", sizePx = 320)
        val decodedText = ColorPaletteAndQrEngine.scanPixels(dimText, dimText, pixelsText)
        assertNotNull(decodedText)
        assertEquals("1337 Offline Studio", decodedText!!.rawText)
        assertEquals("QR_CODE", decodedText.formatName)
        assertFalse(decodedText.isUrl)
        assertFalse(decodedText.isWifi)

        // 2. URL
        val (dimUrl, pixelsUrl) = ColorPaletteAndQrEngine.encodeQrMatrix("https://example.org/studio", sizePx = 320)
        val decodedUrl = ColorPaletteAndQrEngine.scanPixels(dimUrl, dimUrl, pixelsUrl)
        assertNotNull(decodedUrl)
        assertTrue(decodedUrl!!.isUrl)
        assertEquals("https://example.org/studio", decodedUrl.rawText)

        // 3. Wi-Fi payload
        val wifiPayload = ColorPaletteAndQrEngine.buildWifiPayload(
            ssid = "StudioNet",
            password = "Secret;Pass:123",
            security = WifiSecurityType.WPA
        )
        assertTrue(wifiPayload.startsWith("WIFI:T:WPA;S:StudioNet;"))
        val (dimWifi, pixelsWifi) = ColorPaletteAndQrEngine.encodeQrMatrix(wifiPayload, sizePx = 360)
        val decodedWifi = ColorPaletteAndQrEngine.scanPixels(dimWifi, dimWifi, pixelsWifi)
        assertNotNull(decodedWifi)
        assertTrue(decodedWifi!!.isWifi)
        assertEquals("StudioNet", decodedWifi.wifiSsid)
        assertEquals("Secret;Pass:123", decodedWifi.wifiPassword)
    }

    @Test
    fun `collage template catalog generates valid normalized partitions for 2 through 10 photos`() {
        for (count in 2..10) {
            val templates = CollageTemplateCatalog.templatesForCount(count)
            assertTrue("Expected multiple templates for $count photos", templates.size >= 4)
            val categories = templates.map { it.category }.toSet()
            assertTrue(CollageLayoutCategory.GRID in categories)
            assertTrue(CollageLayoutCategory.SPLIT in categories)
            assertTrue(CollageLayoutCategory.BENTO in categories)
            assertTrue(CollageLayoutCategory.FILMSTRIP in categories)

            templates.forEach { tpl ->
                assertEquals("Cell count mismatch in ${tpl.id}", count, tpl.cells.size)
                tpl.cells.forEach { cell ->
                    assertTrue("left out of bounds in ${tpl.id}", cell.left in 0f..1f)
                    assertTrue("top out of bounds in ${tpl.id}", cell.top in 0f..1f)
                    assertTrue("right out of bounds in ${tpl.id}", cell.right in 0f..1f)
                    assertTrue("bottom out of bounds in ${tpl.id}", cell.bottom in 0f..1f)
                    assertTrue("degenerate width in ${tpl.id}", cell.right > cell.left)
                    assertTrue("degenerate height in ${tpl.id}", cell.bottom > cell.top)
                }
            }
        }
    }

    @Test
    fun `layer studio models blend modes adjustments and undo redo stack behave cleanly`() {
        assertEquals(14, StudioBlendMode.entries.size)
        assertTrue(ColorAdjustments().isIdentity)
        assertFalse(ColorAdjustments(exposure = 0.25f).isIdentity)
        assertFalse(ColorAdjustments(filterPreset = PhotoFilterPreset.NOIR).isIdentity)

        val textLayer = StudioLayer.TextOverlay(id = "t1", text = "Hello")
        val duplicate = textLayer.duplicateWithNewId() as StudioLayer.TextOverlay
        assertNotEquals(textLayer.id, duplicate.id)
        assertEquals("Hello", duplicate.text)

        val stack = UndoRedoStack<String>(maxHistory = 3)
        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)

        var current = "v0"
        stack.recordBeforeMutation(current); current = "v1"
        stack.recordBeforeMutation(current); current = "v2"
        stack.recordBeforeMutation(current); current = "v3"
        stack.recordBeforeMutation(current); current = "v4" // evicts v0

        assertTrue(stack.canUndo)
        current = stack.undo(current)!!
        assertEquals("v3", current)
        assertTrue(stack.canRedo)

        current = stack.redo(current)!!
        assertEquals("v4", current)

        // New edit invalidates redo stack
        current = stack.undo(current)!!
        stack.recordBeforeMutation(current); current = "v3_branch"
        assertFalse(stack.canRedo)

        // Drain undo stack (bounded by maxHistory = 3)
        assertEquals("v3", stack.undo(current))
        assertEquals("v2", stack.undo("v3"))
        assertEquals("v1", stack.undo("v2"))
        assertNull(stack.undo("v1"))
    }

    @Test
    fun `all new photo tools are registered in AppFeature with unique ids`() {
        val ids = AppFeature.entries.map { it.id }
        assertEquals(ids.size, ids.distinct().size)

        val photoFeatures = AppFeature.entries.filter { it.category == FeatureCategory.PHOTO_TOOLS }
        assertTrue(AppFeature.LAYER_COLLAGE_STUDIO in photoFeatures)
        assertTrue(AppFeature.COLLAGE_MAKER in photoFeatures)
        assertTrue(AppFeature.IMAGE_STITCH_SPLIT in photoFeatures)
        assertTrue(AppFeature.BATCH_WATERMARK_BORDER in photoFeatures)
        assertTrue(AppFeature.SVG_ANIMATED_FRAME_TOOLS in photoFeatures)
        assertTrue(AppFeature.COLOR_QR_TOOLS in photoFeatures)
    }
}
