package com.danielsapps.suite1337.ui.gallery.viewer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SubjectClipperState {
    data object Idle : SubjectClipperState
    data class Segmenting(val tapNormX: Float, val tapNormY: Float) : SubjectClipperState
    data class Lifted(
        val cutoutBitmap: Bitmap,
        val contourBitmap: Bitmap,
        val sourceItem: GalleryMediaItem,
        val modelName: String,
        val isBusyAction: Boolean = false
    ) : SubjectClipperState
}

/**
 * Controller behind 1-Tap Long-Press Subject Image Clipping in [com.danielsapps.suite1337.ui.viewer.MediaViewerScreen].
 *
 * Works seamlessly on unzoomed (`scale <= 1.01f`) local, `.nomedia`, `smb://` RAM-only photos and
 * paused video frames, executing on-device segmentation (`birefnet-lite` / `modnet-portrait-matting` /
 * bundled `u2netp.onnx`) sequentially through [LocalAiMaskingAndDepthRunner] (`OnnxSessionLeaseManager`).
 */
@Stable
class SubjectClipperController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val aiRunner: LocalAiMaskingAndDepthRunner,
    private val storage: ScopedMediaStorage,
    private val transcoder: ImageFormatTranscoder?,
    private val mountRegistry: MountRegistry?,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val onShowMessage: (String) -> Unit,
    private val onMediaSaved: () -> Unit = {}
) {
    var state by mutableStateOf<SubjectClipperState>(SubjectClipperState.Idle)
        private set

    private var activeJob: Job? = null

    fun triggerLongPressClip(
        item: GalleryMediaItem,
        currentScale: Float,
        tapOffset: Offset,
        viewportSize: IntSize,
        activePhotoBitmap: Bitmap?,
        activeVideoSurface: View?,
        isVideoPlaying: Boolean,
        photoRotationDeg: Int,
        photoMirrorHorizontal: Boolean
    ) {
        if (currentScale > 1.01f || item.isAudio) return
        if (item.isVideo && isVideoPlaying) return
        if (state is SubjectClipperState.Segmenting) return

        val normX = (tapOffset.x / viewportSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        val normY = (tapOffset.y / viewportSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
        dismiss()
        state = SubjectClipperState.Segmenting(normX, normY)

        activeJob = scope.launch {
            val source = acquireSourceBitmap(
                item = item,
                activePhotoBitmap = activePhotoBitmap,
                activeVideoSurface = activeVideoSurface,
                rotationDeg = photoRotationDeg,
                mirrorH = photoMirrorHorizontal
            )
            if (source == null) {
                state = SubjectClipperState.Idle
                onShowMessage(context.getString(R.string.clipper_err_no_frame))
                return@launch
            }
            val result = runCatching {
                val mask = aiRunner.segmentSubjectFromBitmap(source.bitmap)
                buildCutoutAndContour(source.bitmap, mask.alphaMask, mask.width, mask.height) to mask.modelName
            }
            if (source.ownsBitmap && !source.bitmap.isRecycled) source.bitmap.recycle()

            result.onSuccess { (pair, modelName) ->
                if (pair == null) {
                    state = SubjectClipperState.Idle
                    onShowMessage(context.getString(R.string.clipper_err_no_subject))
                } else {
                    state = SubjectClipperState.Lifted(
                        cutoutBitmap = pair.first,
                        contourBitmap = pair.second,
                        sourceItem = item,
                        modelName = modelName
                    )
                }
            }.onFailure {
                state = SubjectClipperState.Idle
                onShowMessage(context.getString(R.string.clipper_err_failed))
            }
        }
    }

    fun copyCutoutToClipboard() {
        val lifted = state as? SubjectClipperState.Lifted ?: return
        runAction(lifted) {
            val file = storage.createSmartShareFile("subject_clip", "png")
            file.outputStream().use { lifted.cutoutBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = storage.fileProviderUriFor(file)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, context.getString(R.string.clipper_action_copy), uri))
            onShowMessage(context.getString(R.string.clipper_status_copied))
            dismiss()
        }
    }

    fun saveTransparentPng() {
        val lifted = state as? SubjectClipperState.Lifted ?: return
        runAction(lifted) {
            val scratch = storage.createScratchFile("cutout", "png")
            try {
                scratch.outputStream().use { lifted.cutoutBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val stem = lifted.sourceItem.displayName.substringBeforeLast('.').ifBlank { "subject" }
                storage.commitScratchFile(
                    scratchFile = scratch, explicitTargetUri = null, suggestedBaseName = "${stem}_cutout",
                    extension = "png", mimeType = "image/png",
                    resolutionLabel = "${lifted.cutoutBitmap.width}x${lifted.cutoutBitmap.height}",
                    codecLabel = "png", toolLabel = "subject_clipper"
                )
                onMediaSaved()
                onShowMessage(context.getString(R.string.clipper_status_saved_png))
                dismiss()
            } finally {
                scratch.delete()
            }
        }
    }

    fun openAsLayerInLayerStudio(onLaunch: ((Uri) -> Unit)?) {
        val lifted = state as? SubjectClipperState.Lifted ?: return
        if (onLaunch == null) return
        runAction(lifted) {
            val file = storage.createSmartShareFile("subject_layer", "png")
            file.outputStream().use { lifted.cutoutBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = storage.fileProviderUriFor(file)
            dismiss()
            withContext(Dispatchers.Main) { onLaunch(uri) }
        }
    }

    fun makeSticker() {
        val lifted = state as? SubjectClipperState.Lifted ?: return
        runAction(lifted) {
            val sticker = renderSticker512(lifted.cutoutBitmap)
            val scratch = storage.createScratchFile("sticker", "webp")
            try {
                if (transcoder != null) {
                    transcoder.encodeBitmapToFile(sticker, ImageOutputFormat.WEBP_LOSSLESS, 100, scratch)
                } else {
                    val fmt = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSLESS
                    } else {
                        @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    }
                    scratch.outputStream().use { sticker.compress(fmt, 100, it) }
                }
                val stem = lifted.sourceItem.displayName.substringBeforeLast('.').ifBlank { "sticker" }
                storage.commitScratchFile(
                    scratchFile = scratch, explicitTargetUri = null, suggestedBaseName = "${stem}_sticker",
                    extension = "webp", mimeType = "image/webp",
                    resolutionLabel = "512x512", codecLabel = "webp", toolLabel = "subject_sticker"
                )
                onMediaSaved()
                onShowMessage(context.getString(R.string.clipper_status_sticker_saved))
                dismiss()
            } finally {
                if (!sticker.isRecycled) sticker.recycle()
                scratch.delete()
            }
        }
    }

    fun shareCutout(onSmartShare: ((List<Uri>) -> Unit)?) {
        val lifted = state as? SubjectClipperState.Lifted ?: return
        runAction(lifted) {
            val file = storage.createSmartShareFile("subject_share", "png")
            file.outputStream().use { lifted.cutoutBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = storage.fileProviderUriFor(file)
            dismiss()
            withContext(Dispatchers.Main) {
                if (onSmartShare != null) {
                    onSmartShare(listOf(uri))
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, context.getString(R.string.viewer_primary_share)))
                }
            }
        }
    }

    fun dismiss() {
        activeJob?.cancel()
        activeJob = null
        val cur = state
        state = SubjectClipperState.Idle
        if (cur is SubjectClipperState.Lifted) {
            if (!cur.cutoutBitmap.isRecycled) cur.cutoutBitmap.recycle()
            if (!cur.contourBitmap.isRecycled) cur.contourBitmap.recycle()
        }
    }

    private fun runAction(lifted: SubjectClipperState.Lifted, block: suspend () -> Unit) {
        if (lifted.isBusyAction) return
        state = lifted.copy(isBusyAction = true)
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { block() } }.onFailure {
                onShowMessage(context.getString(R.string.clipper_err_failed))
                (state as? SubjectClipperState.Lifted)?.let { state = it.copy(isBusyAction = false) }
            }
        }
    }

    private data class AcquiredBitmap(val bitmap: Bitmap, val ownsBitmap: Boolean)

    private suspend fun acquireSourceBitmap(
        item: GalleryMediaItem,
        activePhotoBitmap: Bitmap?,
        activeVideoSurface: View?,
        rotationDeg: Int,
        mirrorH: Boolean
    ): AcquiredBitmap? {
        val rawBmp: Bitmap? = if (item.isVideo) {
            capturePausedVideoSurface(activeVideoSurface)
        } else {
            activePhotoBitmap?.takeIf { !it.isRecycled }?.let {
                UniversalPhotoStreamResolver.ensureSoftwareArgb8888(it)
            } ?: withContext(Dispatchers.IO) {
                val src = UniversalPhotoStreamResolver.resolveSource(
                    uriString = item.uri.toString(),
                    contentUri = item.uri,
                    mountRegistry = mountRegistry,
                    remoteStorageCoordinator = remoteStorageCoordinator
                )
                UniversalPhotoStreamResolver.decodePhoto(context, src, 1280, false, mountRegistry, transcoder)?.bitmap
            }
        }
        val base = rawBmp ?: return null
        val ownsBase = base !== activePhotoBitmap
        if (rotationDeg == 0 && !mirrorH) return AcquiredBitmap(base, ownsBase)
        val matrix = Matrix().apply {
            if (mirrorH) postScale(-1f, 1f)
            if (rotationDeg != 0) postRotate(rotationDeg.toFloat())
        }
        val transformed = Bitmap.createBitmap(base, 0, 0, base.width, base.height, matrix, true)
        if (ownsBase && transformed !== base && !base.isRecycled) base.recycle()
        return AcquiredBitmap(transformed, true)
    }

    private suspend fun capturePausedVideoSurface(surfaceContainer: View?): Bitmap? {
        if (surfaceContainer == null) return null
        val tv = findView(surfaceContainer, TextureView::class.java)
        if (tv != null && tv.isAvailable) return runCatching { tv.bitmap }.getOrNull()
        val sv = findView(surfaceContainer, SurfaceView::class.java) ?: return null
        if (sv.holder?.surface?.isValid != true || sv.width <= 0 || sv.height <= 0) return null
        val scale = min(1f, 1080f / max(sv.width, sv.height))
        val target = Bitmap.createBitmap((sv.width * scale).roundToInt().coerceAtLeast(16), (sv.height * scale).roundToInt().coerceAtLeast(16), Bitmap.Config.ARGB_8888)
        return withTimeoutOrNull(1800L) {
            suspendCancellableCoroutine { cont ->
                runCatching {
                    PixelCopy.request(sv, target, { code ->
                        if (code == PixelCopy.SUCCESS) cont.resume(target)
                        else { target.recycle(); cont.resume(null) }
                    }, Handler(Looper.getMainLooper()))
                }.onFailure { target.recycle(); cont.resume(null) }
            }
        }
    }

    private suspend fun buildCutoutAndContour(
        source: Bitmap,
        rawAlpha: FloatArray,
        maskW: Int,
        maskH: Int
    ): Pair<Bitmap, Bitmap>? = withContext(Dispatchers.Default) {
        val sw = source.width; val sh = source.height
        val resampled = LocalAiMaskingAndDepthRunner.resampleMaskBilinear(rawAlpha, maskW, maskH, sw, sh)
        val srcPx = IntArray(sw * sh)
        source.getPixels(srcPx, 0, sw, 0, 0, sw, sh)

        var minX = sw; var minY = sh; var maxX = 0; var maxY = 0; var fgCount = 0
        for (y in 0 until sh) {
            val row = y * sw
            for (x in 0 until sw) {
                val a = resampled[row + x]
                if (a > 0.25f) {
                    fgCount++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (fgCount < (sw * sh * 0.003f).toInt() || maxX <= minX || maxY <= minY) return@withContext null

        val pad = 8
        minX = (minX - pad).coerceAtLeast(0); minY = (minY - pad).coerceAtLeast(0)
        maxX = (maxX + pad).coerceAtMost(sw - 1); maxY = (maxY + pad).coerceAtMost(sh - 1)
        val cw = maxX - minX + 1; val ch = maxY - minY + 1
        val cutPx = IntArray(cw * ch)
        val contourPx = IntArray(cw * ch)
        for (y in 0 until ch) {
            val sy = minY + y
            for (x in 0 until cw) {
                val sx = minX + x
                val si = sy * sw + sx
                val a = resampled[si].coerceIn(0f, 1f)
                val ab = (a * 255f).roundToInt().coerceIn(0, 255)
                cutPx[y * cw + x] = (ab shl 24) or (srcPx[si] and 0x00FFFFFF)
                // Edge contour pixels for animated shimmer outline
                val edge = a in 0.12f..0.88f
                contourPx[y * cw + x] = if (edge) Color.argb(235, 255, 255, 255) else Color.TRANSPARENT
            }
        }
        Bitmap.createBitmap(cutPx, cw, ch, Bitmap.Config.ARGB_8888) to Bitmap.createBitmap(contourPx, cw, ch, Bitmap.Config.ARGB_8888)
    }

    private fun renderSticker512(cutout: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val maxSide = 468f
        val scale = min(maxSide / cutout.width.coerceAtLeast(1), maxSide / cutout.height.coerceAtLeast(1))
        val tw = cutout.width * scale; val th = cutout.height * scale
        val left = (512f - tw) / 2f; val top = (512f - th) / 2f
        val scaled = Bitmap.createScaledBitmap(cutout, tw.roundToInt().coerceAtLeast(1), th.roundToInt().coerceAtLeast(1), true)
        val alphaMask = runCatching { scaled.extractAlpha() }.getOrNull()
        if (alphaMask != null) {
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val r = 8f
            for (ang in 0 until 12) {
                val rad = ang * (Math.PI / 6.0)
                canvas.drawBitmap(alphaMask, left + (kotlin.math.cos(rad) * r).toFloat(), top + (kotlin.math.sin(rad) * r).toFloat(), borderPaint)
            }
            alphaMask.recycle()
        }
        canvas.drawBitmap(scaled, left, top, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        if (scaled !== cutout && !scaled.isRecycled) scaled.recycle()
        return out
    }

    private fun <T : View> findView(root: View?, clazz: Class<T>): T? {
        if (root == null) return null
        if (clazz.isInstance(root)) return clazz.cast(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findView(root.getChildAt(i), clazz)?.let { return it }
        }
        return null
    }
}
