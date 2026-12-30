package com.danielsapps.suite1337.ui.gallery.viewer

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface QuickCropSaveResult {
    data class Success(
        val savedName: String,
        val replacedOriginal: Boolean,
        val fellBackToExportCopy: Boolean = false,
        val newUri: Uri? = null,
        val outputWidth: Int,
        val outputHeight: Int
    ) : QuickCropSaveResult

    data class NeedsWritePermission(val intentSender: IntentSender) : QuickCropSaveResult
    data class Failure(val reason: String) : QuickCropSaveResult
}

/**
 * Full-resolution crop/straighten/rotate/flip saver supporting Local `MediaStore`, `.nomedia`
 * `file://`, and remote `smb://`/`sftp://`/`webdav://` shares via atomic `.1337part` writes.
 */
object QuickPhotoCropSaver {

    suspend fun decodePreviewBitmap(
        context: Context,
        item: GalleryMediaItem,
        mountRegistry: MountRegistry?,
        maxSidePx: Int = 2048
    ): Bitmap? = withContext(Dispatchers.IO) {
        val uriStr = item.uri.toString()
        val isCustomRemote = ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uriStr)
        val rawBytes: ByteArray? = if (isCustomRemote && mountRegistry != null) {
            runCatching {
                ExplorerSeekableMediaDataSource.openFromMountRegistry(mountRegistry, uriStr).use { ra ->
                    val len = ra.length
                    if (len <= 0L || len > 80L * 1024L * 1024L) return@use null
                    ra.seek(0L)
                    val out = ByteArrayOutputStream(len.toInt().coerceAtMost(4 * 1024 * 1024))
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ra.read(buf, 0, buf.size)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
        } else {
            runCatching {
                if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
                    FileInputStream(File(item.uri.path!!)).use { it.readBytes() }
                } else {
                    context.contentResolver.openInputStream(item.uri)?.use { it.readBytes() }
                }
            }.getOrNull()
        }
        val bytes = rawBytes ?: return@withContext null
        decodeSampledWithExif(bytes, maxSidePx)
    }

    private fun decodeSampledWithExif(bytes: ByteArray, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxSidePx) sample *= 2
        val raw = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        ) ?: return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = exifOrientationMatrix(orientation) ?: return raw
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
            if (it !== raw) raw.recycle()
        }
    }

    private fun exifOrientationMatrix(orientation: Int): Matrix? = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            else -> return null
        }
    }

    suspend fun executeSave(
        context: Context,
        item: GalleryMediaItem,
        cropState: QuickPhotoCropState,
        saveMode: QuickCropSaveMode,
        transcoder: ImageFormatTranscoder?,
        scopedStorage: ScopedMediaStorage?,
        exportDestinationManager: ExportDestinationManager?,
        mountRegistry: MountRegistry?,
        mirroredThumbDbStore: MirroredThumbDbStore? = null,
        serverLabelProvider: ((String) -> String)? = null
    ): QuickCropSaveResult = withContext(Dispatchers.IO) {
        val storage = scopedStorage ?: ScopedMediaStorage(context)
        val uriStr = item.uri.toString()
        val isRemoteExplorer = ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uriStr)
        val localFile = if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) File(item.uri.path!!) else null
        val extLower = item.extension.ifBlank { item.displayName.substringAfterLast('.', "jpg") }.lowercase(Locale.US)
        val outFormat = when (extLower) {
            "png" -> ImageOutputFormat.PNG
            "webp" -> ImageOutputFormat.WEBP
            else -> ImageOutputFormat.JPEG
        }
        val enhancerFormat = when (outFormat) {
            ImageOutputFormat.PNG -> EnhancerOutputFormat.PNG
            ImageOutputFormat.WEBP -> EnhancerOutputFormat.WEBP
            else -> EnhancerOutputFormat.JPEG
        }
        val baseNameNoExt = item.displayName.substringBeforeLast('.', item.displayName)
        val copyName = "${baseNameNoExt}_crop.${outFormat.extension}"

        val sourceFileTemp = File.createTempFile("quick_crop_src_", ".$extLower", context.cacheDir)
        val outputFileTemp = File.createTempFile("quick_crop_out_", ".${outFormat.extension}", context.cacheDir)
        var decoded: Bitmap? = null
        var transformed: Bitmap? = null
        var cropped: Bitmap? = null

        try {
            val copiedSourceOk = if (isRemoteExplorer && mountRegistry != null) {
                runCatching {
                    ExplorerSeekableMediaDataSource.openFromMountRegistry(mountRegistry, uriStr).use { ra ->
                        ra.seek(0L)
                        FileOutputStream(sourceFileTemp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = ra.read(buf, 0, buf.size)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }.isSuccess
            } else if (localFile != null && localFile.isFile) {
                runCatching { localFile.inputStream().use { inp -> FileOutputStream(sourceFileTemp).use { inp.copyTo(it) } } }.isSuccess
            } else {
                runCatching { context.contentResolver.openInputStream(item.uri)?.use { inp -> FileOutputStream(sourceFileTemp).use { inp.copyTo(it) } } != null }.getOrDefault(false)
            }
            if (!copiedSourceOk || !sourceFileTemp.isFile || sourceFileTemp.length() <= 0L) {
                return@withContext QuickCropSaveResult.Failure("Unable to read source image.")
            }

            decoded = if (transcoder != null) runCatching { transcoder.decodeBitmap(Uri.fromFile(sourceFileTemp)) }.getOrNull() else null
            if (decoded == null) decoded = decodeSampledWithExif(sourceFileTemp.readBytes(), 8192)
            val srcBmp = decoded ?: return@withContext QuickCropSaveResult.Failure("Unable to decode image.")

            transformed = applyRotationFlipStraighten(srcBmp, cropState)
            val bounds = QuickPhotoCropMath.computeTargetPixelBounds(cropState, srcBmp.width, srcBmp.height)
            cropped = ImageFormatTranscoder.cropBitmapPreservingGainmap(transformed, cropState.toNormalizedCrop())
            val outBmp = cropped

            if (transcoder != null) {
                transcoder.encodeBitmapToFile(bitmap = outBmp, format = outFormat, quality = 95, outFile = outputFileTemp)
            } else {
                val compressFmt = when (outFormat) {
                    ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                    ImageOutputFormat.WEBP -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
                        else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    }
                    else -> Bitmap.CompressFormat.JPEG
                }
                FileOutputStream(outputFileTemp).use { out ->
                    if (!outBmp.compress(compressFmt, 95, out)) error("Bitmap compression failed.")
                }
            }

            runCatching {
                ExtendedExifMetadataCodec.applyExtendedMetadata(
                    sourceStreamProvider = { FileInputStream(sourceFileTemp) },
                    targetFile = outputFileTemp,
                    format = enhancerFormat,
                    outputWidth = outBmp.width,
                    outputHeight = outBmp.height,
                    preserveExif = true,
                    preserveGps = true
                )
            }

            if (isRemoteExplorer && mountRegistry != null) {
                val remoteResult = commitToRemoteMount(
                    mountRegistry = mountRegistry,
                    uriStr = uriStr,
                    targetFileName = if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) item.displayName else copyName,
                    overwrite = saveMode == QuickCropSaveMode.REPLACE_ORIGINAL,
                    mimeType = outFormat.mimeType,
                    outputFile = outputFileTemp,
                    mirroredThumbDbStore = mirroredThumbDbStore,
                    serverLabelProvider = serverLabelProvider
                )
                if (remoteResult != null) {
                    return@withContext QuickCropSaveResult.Success(
                        savedName = remoteResult,
                        replacedOriginal = saveMode == QuickCropSaveMode.REPLACE_ORIGINAL,
                        outputWidth = outBmp.width,
                        outputHeight = outBmp.height
                    )
                }
                val fallback = exportCopyViaManager(storage, exportDestinationManager, outputFileTemp, baseNameNoExt, outFormat, outBmp.width, outBmp.height)
                    ?: return@withContext QuickCropSaveResult.Failure("Remote write failed and fallback export failed.")
                return@withContext QuickCropSaveResult.Success(fallback.second, false, true, fallback.first, outBmp.width, outBmp.height)
            }

            if (localFile != null && localFile.isFile) {
                val targetFile = if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) localFile
                else uniqueSiblingFile(localFile.parentFile ?: context.cacheDir, copyName)
                val partFile = File(targetFile.parentFile, ".${targetFile.name}.1337part_${UUID.randomUUID().toString().take(8)}")
                val writeOk = runCatching {
                    FileInputStream(outputFileTemp).use { inp -> FileOutputStream(partFile).use { inp.copyTo(it) } }
                    if (!partFile.renameTo(targetFile)) {
                        FileInputStream(partFile).use { inp -> FileOutputStream(targetFile).use { inp.copyTo(it) } }
                        partFile.delete()
                    }
                    true
                }.getOrDefault(false)
                if (partFile.exists()) partFile.delete()
                if (writeOk) {
                    if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) {
                        val parentDir = targetFile.parentFile?.absolutePath
                        if (parentDir != null && mirroredThumbDbStore != null) {
                            runCatching {
                                val spec = MirroredThumbFolderSpec("local_primary", ExplorerProviderType.LOCAL_DIRECT, parentDir)
                                mirroredThumbDbStore.pruneDeletedEntries(spec, listOf(targetFile.name))
                                mirroredThumbDbStore.hashListStore.invalidateDeletedLocalPath(targetFile.absolutePath)
                            }
                        }
                    }
                    return@withContext QuickCropSaveResult.Success(
                        targetFile.name, saveMode == QuickCropSaveMode.REPLACE_ORIGINAL, false, Uri.fromFile(targetFile), outBmp.width, outBmp.height
                    )
                }
                val fallback = exportCopyViaManager(storage, exportDestinationManager, outputFileTemp, baseNameNoExt, outFormat, outBmp.width, outBmp.height)
                    ?: return@withContext QuickCropSaveResult.Failure("Folder is read-only and fallback export failed.")
                return@withContext QuickCropSaveResult.Success(fallback.second, false, true, fallback.first, outBmp.width, outBmp.height)
            }

            if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) {
                try {
                    val os = context.contentResolver.openOutputStream(item.uri, "wt")
                        ?: error("Cannot open output stream for original item.")
                    os.use { out -> FileInputStream(outputFileTemp).use { it.copyTo(out) } }
                    return@withContext QuickCropSaveResult.Success(item.displayName, true, false, item.uri, bounds.outputWidth, bounds.outputHeight)
                } catch (sec: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && (sec is RecoverableSecurityException || item.uri.authority == MediaStore.AUTHORITY)) {
                        return@withContext QuickCropSaveResult.NeedsWritePermission(
                            MediaStore.createWriteRequest(context.contentResolver, listOf(item.uri)).intentSender
                        )
                    }
                    val fallback = exportCopyViaManager(storage, exportDestinationManager, outputFileTemp, baseNameNoExt, outFormat, outBmp.width, outBmp.height)
                        ?: return@withContext QuickCropSaveResult.Failure(sec.message ?: "Write permission denied.")
                    return@withContext QuickCropSaveResult.Success(fallback.second, false, true, fallback.first, outBmp.width, outBmp.height)
                }
            } else {
                val exported = exportCopyViaManager(storage, exportDestinationManager, outputFileTemp, baseNameNoExt, outFormat, outBmp.width, outBmp.height)
                    ?: return@withContext QuickCropSaveResult.Failure("Unable to export cropped copy.")
                return@withContext QuickCropSaveResult.Success(exported.second, false, false, exported.first, outBmp.width, outBmp.height)
            }
        } catch (t: Throwable) {
            QuickCropSaveResult.Failure(t.message ?: "Crop failed.")
        } finally {
            cropped?.let { if (it !== transformed && it !== decoded && !it.isRecycled) it.recycle() }
            transformed?.let { if (it !== decoded && !it.isRecycled) it.recycle() }
            decoded?.let { if (!it.isRecycled) it.recycle() }
            sourceFileTemp.delete()
            outputFileTemp.delete()
        }
    }

    private fun applyRotationFlipStraighten(src: Bitmap, state: QuickPhotoCropState): Bitmap {
        val rot = if (state.rotationDegrees != 0) ImageFormatTranscoder.rotateBitmapPreservingGainmap(src, state.rotationDegrees) else src
        val flipped = if (state.flipHorizontal || state.flipVertical) {
            ImageFormatTranscoder.flipBitmapPreservingGainmap(rot, state.flipHorizontal, state.flipVertical).also {
                if (rot !== src && it !== rot) rot.recycle()
            }
        } else rot
        if (abs(state.straightenDegrees) < 0.05f) return flipped
        val scale = QuickPhotoCropMath.straightenSafeScale(flipped.width.toFloat(), flipped.height.toFloat(), state.straightenDegrees)
        val out = Bitmap.createBitmap(flipped.width, flipped.height, flipped.config ?: Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val matrix = Matrix().apply {
            postTranslate(-flipped.width * 0.5f, -flipped.height * 0.5f)
            postRotate(state.straightenDegrees)
            postScale(scale, scale)
            postTranslate(out.width * 0.5f, out.height * 0.5f)
        }
        canvas.drawBitmap(flipped, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        ImageFormatTranscoder.copyGainmapIfPresent(flipped, out)
        if (flipped !== src && flipped !== out) flipped.recycle()
        return out
    }

    private suspend fun commitToRemoteMount(
        mountRegistry: MountRegistry,
        uriStr: String,
        targetFileName: String,
        overwrite: Boolean,
        mimeType: String,
        outputFile: File,
        mirroredThumbDbStore: MirroredThumbDbStore?,
        serverLabelProvider: ((String) -> String)?
    ): String? = runCatching {
        val (mountId, parsedPath) = ExplorerMediaGalleryBridge.parseCustomStreamUri(uriStr) ?: return@runCatching null
        val fs: ExplorerFileSystem = mountRegistry.getFileSystem(mountId) ?: return@runCatching null
        val parentPath = parsedPath.substringBeforeLast('/', "/")
        val finalName = if (overwrite) targetFileName else uniqueRemoteName(fs, parentPath, targetFileName)
        val tempName = ".${finalName}.1337part_${UUID.randomUUID().toString().take(8)}"
        val tempPath = if (parentPath.endsWith('/')) "$parentPath$tempName" else "$parentPath/$tempName"
        try {
            fs.openOutputStream(tempPath, mimeType, append = false).use { out ->
                FileInputStream(outputFile).use { it.copyTo(out, 64 * 1024) }
            }
            fs.moveOnServer(fs, tempPath, parentPath, finalName, overwrite = overwrite)
            if (mirroredThumbDbStore != null) {
                runCatching {
                    val label = serverLabelProvider?.invoke(mountId) ?: mountId
                    val spec = MirroredThumbFolderSpec(mountId, fs.providerType, parentPath, label)
                    mirroredThumbDbStore.pruneDeletedEntries(spec, listOf(finalName))
                    mirroredThumbDbStore.hashListStore.invalidateDeletedLocalPath("$parentPath/$finalName")
                }
            }
            finalName
        } catch (t: Throwable) {
            runCatching { fs.delete(tempPath, recursive = false) }
            throw t
        }
    }.getOrNull()

    private suspend fun uniqueRemoteName(fs: ExplorerFileSystem, parentPath: String, desired: String): String {
        val stem = desired.substringBeforeLast('.', desired)
        val ext = desired.substringAfterLast('.', "")
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        for (i in 0..99) {
            val candidate = if (i == 0) desired else "${stem}_$i$suffix"
            val p = if (parentPath.endsWith('/')) "$parentPath$candidate" else "$parentPath/$candidate"
            if (runCatching { fs.stat(p) }.getOrNull() == null) return candidate
        }
        return "${stem}_${UUID.randomUUID().toString().take(6)}$suffix"
    }

    private fun uniqueSiblingFile(parentDir: File, desired: String): File {
        val candidate = File(parentDir, desired)
        if (!candidate.exists()) return candidate
        val stem = desired.substringBeforeLast('.', desired)
        val ext = desired.substringAfterLast('.', "")
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        for (i in 1..999) {
            val f = File(parentDir, "${stem}_$i$suffix")
            if (!f.exists()) return f
        }
        return File(parentDir, "${stem}_${UUID.randomUUID().toString().take(6)}$suffix")
    }

    private suspend fun exportCopyViaManager(
        storage: ScopedMediaStorage,
        exportDestinationManager: ExportDestinationManager?,
        outputFile: File,
        baseNameNoExt: String,
        outFormat: ImageOutputFormat,
        outW: Int,
        outH: Int
    ): Pair<Uri, String>? = runCatching {
        val suggested = "${baseNameNoExt}_crop"
        if (exportDestinationManager != null) {
            val uri = exportDestinationManager.exportFile(
                sourceFile = outputFile,
                extension = outFormat.extension,
                mimeType = outFormat.mimeType,
                filenameContext = ExportFilenameContext(
                    originalName = "$suggested.${outFormat.extension}",
                    resolution = "${outW}x${outH}",
                    codec = outFormat.label,
                    tool = "crop"
                )
            )
            uri to "$suggested.${outFormat.extension}"
        } else {
            val uri = storage.commitScratchFile(
                scratchFile = outputFile,
                explicitTargetUri = null,
                suggestedBaseName = suggested,
                extension = outFormat.extension,
                mimeType = outFormat.mimeType,
                resolutionLabel = "${outW}x${outH}",
                codecLabel = outFormat.label,
                toolLabel = "crop"
            )
            uri to "$suggested.${outFormat.extension}"
        }
    }.getOrNull()
}
