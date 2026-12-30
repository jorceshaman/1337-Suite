package com.danielsapps.suite1337.ui.gallery.viewer

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface QuickCropSaveResult {
    data class Success(
        val savedName: String,
        val replacedOriginal: Boolean,
        val fellBackToExportCopy: Boolean = false,
        val newUri: Uri? = null,
        val outputWidth: Int,
        val outputHeight: Int,
        val savedNode: ExplorerNode? = null,
        val savedParentPath: String? = null,
        val savedMountId: String? = null,
        val savedSizeBytes: Long = 0L,
        val savedModifiedMs: Long = 0L
    ) : QuickCropSaveResult

    data class NeedsWritePermission(val intentSender: IntentSender) : QuickCropSaveResult
    data class Failure(val reason: String) : QuickCropSaveResult
}

/**
 * Full-resolution crop/straighten/rotate/flip saver supporting Local `MediaStore`, `.nomedia`
 * `file://` (including `%20`-encoded paths), and remote `smb://`/`sftp://`/`webdav://`/`cloud://`
 * shares via [UniversalPhotoStreamResolver] atomic `.1337part` writes + thumb/hash store updates.
 */
object QuickPhotoCropSaver {

    suspend fun decodePreviewBitmap(
        context: Context,
        item: GalleryMediaItem,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null,
        transcoder: ImageFormatTranscoder? = null,
        maxSidePx: Int = 2048
    ): Bitmap? {
        val source = UniversalPhotoStreamResolver.resolveSource(
            uriString = item.uri.toString(),
            displayNameHint = item.displayName,
            extensionHint = item.extension,
            mimeTypeHint = item.mimeType,
            sizeBytesHint = item.sizeBytes,
            contentUri = item.uri,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
        return UniversalPhotoStreamResolver.decodePhoto(
            context = context,
            source = source,
            maxSidePx = maxSidePx,
            fullRes = false,
            mountRegistry = mountRegistry,
            transcoder = transcoder
        )?.bitmap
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
        remoteStorageCoordinator: RemoteStorageCoordinator? = null,
        mirroredThumbDbStore: MirroredThumbDbStore? = null,
        serverLabelProvider: ((String) -> String)? = null
    ): QuickCropSaveResult = withContext(Dispatchers.IO) {
        val storage = scopedStorage ?: ScopedMediaStorage(context)
        val uriStr = item.uri.toString()
        val resolvedSource = UniversalPhotoStreamResolver.resolveSource(
            uriString = uriStr,
            displayNameHint = item.displayName,
            extensionHint = item.extension,
            mimeTypeHint = item.mimeType,
            sizeBytesHint = item.sizeBytes,
            contentUri = item.uri,
            mountRegistry = mountRegistry,
            remoteStorageCoordinator = remoteStorageCoordinator
        )
        val remoteLoc = resolvedSource.remoteLocation
        val localFile = resolvedSource.localFile
        val extLower = resolvedSource.extension.ifBlank { "jpg" }.lowercase(Locale.US)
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
        val copyName = "${baseNameNoExt}_cropped.${outFormat.extension}"

        val sourceFileTemp = File.createTempFile("quick_crop_src_", ".$extLower", context.cacheDir)
        val outputFileTemp = File.createTempFile("quick_crop_out_", ".${outFormat.extension}", context.cacheDir)
        var decoded: Bitmap? = null
        var transformed: Bitmap? = null
        var cropped: Bitmap? = null

        try {
            val sourceStream = UniversalPhotoStreamResolver.openInputStream(resolvedSource, context, mountRegistry)
            val copiedSourceOk = sourceStream?.use { inp ->
                FileOutputStream(sourceFileTemp).use { inp.copyTo(it, 64 * 1024) }
                true
            } ?: false
            if (!copiedSourceOk || !sourceFileTemp.isFile || sourceFileTemp.length() <= 0L) {
                return@withContext QuickCropSaveResult.Failure("Unable to read source image.")
            }

            val localTempSource = UniversalPhotoStreamResolver.resolveSource(
                uriString = Uri.fromFile(sourceFileTemp).toString(),
                displayNameHint = item.displayName,
                extensionHint = extLower,
                mimeTypeHint = resolvedSource.mimeType,
                sizeBytesHint = sourceFileTemp.length(),
                contentUri = Uri.fromFile(sourceFileTemp)
            )
            decoded = UniversalPhotoStreamResolver.decodePhoto(
                context = context,
                source = localTempSource,
                maxSidePx = 8192,
                fullRes = true,
                transcoder = transcoder
            )?.bitmap ?: run {
                transcoder?.let { runCatching { it.decodeBitmap(Uri.fromFile(sourceFileTemp)) }.getOrNull() }
            }
            val rawBmp = decoded ?: return@withContext QuickCropSaveResult.Failure("Unable to decode image.")
            val srcBmp = UniversalPhotoStreamResolver.ensureSoftwareArgb8888(rawBmp)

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

            val thumbPair = encodePreviewWebp256(outBmp)
            val outBytesSize = outputFileTemp.length().coerceAtLeast(0L)
            val nowMs = System.currentTimeMillis()

            if (remoteLoc != null) {
                val desiredName = if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) item.displayName else copyName
                val remoteResult = runCatching {
                    val label = serverLabelProvider?.invoke(remoteLoc.mountId)?.takeIf { it.isNotBlank() }
                        ?: remoteLoc.serverLabel
                    UniversalPhotoStreamResolver.saveCroppedBytesToExplorerFs(
                        fs = remoteLoc.fileSystem,
                        parentPath = remoteLoc.parentPath,
                        targetFileName = desiredName,
                        mimeType = outFormat.mimeType,
                        overwrite = saveMode == QuickCropSaveMode.REPLACE_ORIGINAL,
                        outputFile = outputFileTemp,
                        mirroredThumbDbStore = mirroredThumbDbStore,
                        serverLabel = label,
                        encodedThumbWebp = thumbPair?.first,
                        thumbWidth = thumbPair?.second?.first ?: 0,
                        thumbHeight = thumbPair?.second?.second ?: 0
                    )
                }.getOrNull()
                if (remoteResult != null) {
                    return@withContext QuickCropSaveResult.Success(
                        savedName = remoteResult.savedName,
                        replacedOriginal = saveMode == QuickCropSaveMode.REPLACE_ORIGINAL,
                        outputWidth = outBmp.width,
                        outputHeight = outBmp.height,
                        savedNode = remoteResult.savedNode,
                        savedParentPath = remoteResult.parentPath,
                        savedMountId = remoteResult.mountId,
                        savedSizeBytes = remoteResult.savedNode.sizeBytes.takeIf { it > 0L } ?: outBytesSize,
                        savedModifiedMs = remoteResult.savedNode.lastModifiedMs.takeIf { it > 0L } ?: nowMs
                    )
                }
                val fallback = exportCopyViaManager(storage, exportDestinationManager, outputFileTemp, baseNameNoExt, outFormat, outBmp.width, outBmp.height)
                    ?: return@withContext QuickCropSaveResult.Failure("Remote write failed and fallback export failed.")
                return@withContext QuickCropSaveResult.Success(fallback.second, false, true, fallback.first, outBmp.width, outBmp.height)
            }

            if (localFile != null && localFile.isFile) {
                val parentDirFile = localFile.parentFile ?: context.cacheDir
                val targetFile = if (saveMode == QuickCropSaveMode.REPLACE_ORIGINAL) localFile
                else uniqueSiblingFile(parentDirFile, copyName)
                val partFile = File(parentDirFile, ".${targetFile.name}.1337part_${UUID.randomUUID().toString().take(8)}")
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
                    val mtime = targetFile.lastModified().takeIf { it > 0L } ?: nowMs
                    val finalLen = targetFile.length().coerceAtLeast(outBytesSize)
                    UniversalPhotoStreamResolver.updateMirroredStoresAfterCrop(
                        mirroredThumbDbStore = mirroredThumbDbStore,
                        mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        providerType = ExplorerProviderType.LOCAL_DIRECT,
                        parentPath = parentDirFile.absolutePath,
                        serverLabel = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        fileName = targetFile.name,
                        outputFile = targetFile,
                        modifiedMs = mtime,
                        encodedThumbWebp = thumbPair?.first,
                        thumbWidth = thumbPair?.second?.first ?: 0,
                        thumbHeight = thumbPair?.second?.second ?: 0
                    )
                    val node = ExplorerNode(
                        mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        providerType = ExplorerProviderType.LOCAL_DIRECT,
                        path = targetFile.absolutePath,
                        name = targetFile.name,
                        kind = ExplorerNodeKind.FILE,
                        sizeBytes = finalLen,
                        lastModifiedMs = mtime,
                        mimeType = outFormat.mimeType,
                        extension = outFormat.extension,
                        uriString = Uri.fromFile(targetFile).toString(),
                        isHidden = targetFile.name.startsWith(".")
                    )
                    return@withContext QuickCropSaveResult.Success(
                        savedName = targetFile.name,
                        replacedOriginal = saveMode == QuickCropSaveMode.REPLACE_ORIGINAL,
                        newUri = Uri.fromFile(targetFile),
                        outputWidth = outBmp.width,
                        outputHeight = outBmp.height,
                        savedNode = node,
                        savedParentPath = parentDirFile.absolutePath,
                        savedMountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                        savedSizeBytes = finalLen,
                        savedModifiedMs = mtime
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
                    return@withContext QuickCropSaveResult.Success(
                        item.displayName, true, false, item.uri, bounds.outputWidth, bounds.outputHeight,
                        savedSizeBytes = outBytesSize, savedModifiedMs = nowMs
                    )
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

    private fun encodePreviewWebp256(src: Bitmap): Pair<ByteArray, Pair<Int, Int>>? = runCatching {
        val maxDim = max(src.width, src.height).coerceAtLeast(1)
        val scale = (256f / maxDim.toFloat()).coerceAtMost(1f)
        val tw = (src.width * scale).roundToInt().coerceAtLeast(1)
        val th = (src.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (tw == src.width && th == src.height) src else Bitmap.createScaledBitmap(src, tw, th, true)
        try {
            val out = ByteArrayOutputStream()
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            if (!scaled.compress(fmt, 82, out)) return@runCatching null
            out.toByteArray() to (tw to th)
        } finally {
            if (scaled !== src && !scaled.isRecycled) scaled.recycle()
        }
    }.getOrNull()

    private fun applyRotationFlipStraighten(src: Bitmap, state: QuickPhotoCropState): Bitmap {
        val rot = if (state.rotationDegrees != 0) ImageFormatTranscoder.rotateBitmapPreservingGainmap(src, state.rotationDegrees) else src
        val flipped = if (state.flipHorizontal || state.flipVertical) {
            ImageFormatTranscoder.flipBitmapPreservingGainmap(rot, state.flipHorizontal, state.flipVertical).also {
                if (rot !== src && it !== rot) rot.recycle()
            }
        } else rot
        if (abs(state.straightenDegrees) < 0.05f) return flipped
        val scale = QuickPhotoCropMath.straightenSafeScale(flipped.width.toFloat(), flipped.height.toFloat(), state.straightenDegrees)
        val out = Bitmap.createBitmap(flipped.width, flipped.height, Bitmap.Config.ARGB_8888)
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
        val suggested = "${baseNameNoExt}_cropped"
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
