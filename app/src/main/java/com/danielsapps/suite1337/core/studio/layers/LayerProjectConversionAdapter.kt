package com.danielsapps.suite1337.core.studio.layers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.Build
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bridges `.1337layers` projects into [FormatConversionRegistry] exports (`.png`, `.webp`, `.jpg`,
 * `.pdf`, `.psd`), single-image -> `.psd` exports, and [MirroredThumbDbStore] `preview.webp` writes.
 */
object LayerProjectConversionAdapter {

    suspend fun exportProjectToFile(
        context: Context,
        project: LayerStudioProject,
        compositor: LayerCompositor,
        transcoder: ImageFormatTranscoder,
        baseBitmap: Bitmap?,
        overlayBitmaps: Map<String, Bitmap>,
        embeddedMasks: Map<String, ByteArray>,
        embeddedFonts: Map<String, File>,
        outputFormatExt: String,
        quality: Int,
        outputFile: File,
        maxDimPx: Int = 2048
    ) = withContext(Dispatchers.IO) {
        val ext = outputFormatExt.lowercase()
        val rendered = compositor.renderComposite(
            project = project,
            baseBitmapOverride = baseBitmap,
            overlayBitmaps = overlayBitmaps,
            embeddedMasks = embeddedMasks,
            embeddedFonts = embeddedFonts,
            maxOutputDimensionPx = maxDimPx,
            preserveGainmap = false
        )
        try {
            when (ext) {
                "png" -> transcoder.encodeBitmapToFile(rendered, ImageOutputFormat.PNG, 100, outputFile)
                "webp" -> transcoder.encodeBitmapToFile(rendered, ImageOutputFormat.WEBP_LOSSLESS, quality, outputFile)
                "jpg", "jpeg" -> transcoder.encodeBitmapToFile(rendered, ImageOutputFormat.JPEG, quality, outputFile)
                "pdf" -> writeSinglePagePdf(rendered, outputFile)
                "psd" -> {
                    val w = rendered.width; val h = rendered.height
                    val merged = IntArray(w * h)
                    rendered.getPixels(merged, 0, w, 0, 0, w, h)
                    val psdLayers = ArrayList<PsdLayerInput>()
                    for (layer in project.layers) {
                        if (layer is StudioLayer.LayerGroup || layer is StudioLayer.AdjustmentLayer) continue
                        val lbmp = compositor.renderSingleLayerBitmap(layer, w, h, baseBitmap, overlayBitmaps, embeddedMasks, embeddedFonts)
                        try {
                            val px = IntArray(w * h)
                            lbmp.getPixels(px, 0, w, 0, 0, w, h)
                            psdLayers += PsdLayerInput(
                                name = layer.name,
                                width = w,
                                height = h,
                                argbPixels = px,
                                opacityByte = (layer.opacity.coerceIn(0f, 1f) * 255f).roundToInt(),
                                visible = layer.visible,
                                clipToBelow = layer.clipToBelow,
                                blendModePsdKey = layer.blendMode.psdKey
                            )
                        } finally {
                            if (!lbmp.isRecycled) lbmp.recycle()
                        }
                    }
                    FileOutputStream(outputFile).use { out ->
                        PsdBinaryEncoder.encodePsd(w, h, psdLayers, merged, out)
                    }
                }
                else -> transcoder.encodeBitmapToFile(rendered, ImageOutputFormat.PNG, 100, outputFile)
            }
        } finally {
            if (!rendered.isRecycled) rendered.recycle()
        }
    }

    /** Handles `FormatConversionExecutor` conversions for `.1337layers` inputs and `IMG_PSD` outputs. */
    suspend fun convertViaFormatRegistry(
        context: Context,
        stagedInput: File,
        sourceExt: String,
        targetId: String,
        quality: Int,
        primaryOut: File,
        transcoder: ImageFormatTranscoder?
    ) = withContext(Dispatchers.IO) {
        if (sourceExt == LayerProjectZipCodec.EXTENSION) {
            val archive = FileInputStream(stagedInput).use { LayerProjectZipCodec.readArchive(it) }
            val tempDir = File(context.cacheDir, "layer_conv_${System.nanoTime()}").apply { mkdirs() }
            val decodedBitmaps = LinkedHashMap<String, Bitmap>()
            val fontFiles = LinkedHashMap<String, File>()
            try {
                archive.assets.forEach { (k, bytes) ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { decodedBitmaps[k] = it }
                }
                archive.fonts.forEach { (k, bytes) ->
                    val f = File(tempDir, k.substringAfterLast('/'))
                    f.writeBytes(bytes)
                    fontFiles[k] = f
                }
                val effTranscoder = transcoder ?: throw IllegalStateException("ImageFormatTranscoder unavailable")
                val storage = com.danielsapps.suite1337.core.storage.ScopedMediaStorage(context)
                val inspector = com.danielsapps.suite1337.core.media.MediaInspector(context)
                val compositor = LayerCompositor(effTranscoder, inspector, storage)
                val baseBmp = archive.project.baseLayer?.embeddedAssetPath?.let { decodedBitmaps[it] }
                val ext = when (targetId) {
                    FormatConversionRegistry.IMG_PNG -> "png"
                    FormatConversionRegistry.IMG_WEBP -> "webp"
                    FormatConversionRegistry.IMG_JPG -> "jpg"
                    FormatConversionRegistry.IMG_PDF -> "pdf"
                    FormatConversionRegistry.IMG_PSD -> "psd"
                    else -> "png"
                }
                exportProjectToFile(
                    context = context, project = archive.project, compositor = compositor,
                    transcoder = effTranscoder, baseBitmap = baseBmp, overlayBitmaps = decodedBitmaps,
                    embeddedMasks = archive.masks, embeddedFonts = fontFiles,
                    outputFormatExt = ext, quality = quality, outputFile = primaryOut
                )
            } finally {
                decodedBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
                tempDir.deleteRecursively()
            }
        } else if (targetId == FormatConversionRegistry.IMG_PSD) {
            val bmp = BitmapFactory.decodeFile(stagedInput.absolutePath)
                ?: throw IllegalArgumentException("Unable to decode image for PSD export.")
            try {
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val layer = PsdLayerInput(stagedInput.nameWithoutExtension, bmp.width, bmp.height, px)
                FileOutputStream(primaryOut).use { out ->
                    PsdBinaryEncoder.encodePsd(bmp.width, bmp.height, listOf(layer), px, out)
                }
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    fun writeSinglePagePdf(bitmap: Bitmap, outputFile: File) {
        val doc = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create()
            val page = doc.startPage(pageInfo)
            val c: Canvas = page.canvas
            c.drawBitmap(bitmap, null, Rect(0, 0, bitmap.width, bitmap.height), null)
            doc.finishPage(page)
            FileOutputStream(outputFile).use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    fun encodePreviewWebp(bitmap: Bitmap, maxEdge: Int = 512, quality: Int = 82): ByteArray {
        val scale = (maxEdge.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1)).coerceAtMost(1f)
        val tw = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val th = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (tw != bitmap.width || th != bitmap.height) Bitmap.createScaledBitmap(bitmap, tw, th, true) else bitmap
        return try {
            val out = ByteArrayOutputStream()
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else {
                @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            scaled.compress(fmt, quality, out)
            out.toByteArray()
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    suspend fun upsertLocalProjectThumbnail(store: MirroredThumbDbStore?, savedFile: File, previewWebp: ByteArray) {
        if (store == null || previewWebp.isEmpty() || !savedFile.isFile) return
        val parent = savedFile.parentFile ?: return
        runCatching {
            val spec = MirroredThumbFolderSpec("local", ExplorerProviderType.LOCAL_DIRECT, parent.absolutePath, "Local")
            val dims = FolderThumbPackCodec.parseImageDimensions(previewWebp) ?: (256 to 256)
            store.upsertEntries(
                spec,
                listOf(
                    PackWriteItem(
                        fileName = savedFile.name,
                        sourceSizeBytes = savedFile.length(),
                        sourceModifiedMs = savedFile.lastModified(),
                        width = dims.first,
                        height = dims.second,
                        format = ThumbPackFormatCode.WEBP,
                        encodedBytes = previewWebp
                    )
                )
            )
        }
    }
}
