package com.danielsapps.suite1337.core.studio.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailExtractors
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Multi-scheme photo stream resolver & EXIF-aware decoder shared by `QuickPhotoCropOverlay`,
 * `QuickPhotoCropSaver`, and `MediaStudioScreen`.
 *
 * Handles:
 * - Remote `ExplorerFileSystem` mounts (`smb://`, `cifs://`, `sftp://`, `ftps://`, `webdav://`,
 *   `nextcloud://`, `cloud://`, `s3://`, `gdrive://`, `dropbox://`, `onedrive://`, `box://`,
 *   `cryptomator://`, `shizuku://`, `root://`, `archive://`, `suite-mount://`), including
 *   `serverId` / `displayName` / IP authorities and `%20`-encoded vs raw spaces.
 * - Local `file://` URIs (percent-decoding `%20` and symbols safely) & bare `/storage/...` paths
 *   (including `.nomedia` directories).
 * - Android `content://` URIs via `ContentResolver.openInputStream`.
 * - EXIF orientation normalization, `HARDWARE` -> `ARGB_8888` conversion, and multi-tier fallback
 *   through `BitmapFactory` -> `ImageDecoder` -> `ImageFormatTranscoder` (`ImageToolboxLibs` / `LibRaw`).
 */
object UniversalPhotoStreamResolver {

    const val MAX_MEMORY_DECODE_BYTES: Long = 16L * 1024L * 1024L
    const val MAX_PREVIEW_BYTES: Long = 80L * 1024L * 1024L

    private val REMOTE_SCHEMES = setOf(
        "smb", "cifs", "sftp", "ftps", "webdav", "nextcloud",
        "cloud", "s3", "gdrive", "dropbox", "onedrive", "box",
        "cryptomator", "shizuku", "root", "archive", "suite-mount"
    )

    data class RemotePhotoLocation(
        val mountId: String,
        val fileSystem: ExplorerFileSystem,
        val normalizedPath: String,
        val parentPath: String,
        val fileName: String,
        val serverLabel: String
    )

    data class ResolvedPhotoSource(
        val rawUriString: String,
        val displayName: String,
        val extension: String,
        val mimeType: String,
        val sizeBytes: Long = 0L,
        val remoteLocation: RemotePhotoLocation? = null,
        val localFile: File? = null,
        val contentUri: Uri? = null
    )

    data class DecodedPhotoInfo(
        val width: Int,
        val height: Int,
        val originalUprightWidth: Int,
        val originalUprightHeight: Int,
        val exifOrientation: Int,
        val bitmap: Bitmap?
    )

    data class RemoteCropCommitResult(
        val savedName: String,
        val savedNode: ExplorerNode,
        val parentPath: String,
        val mountId: String
    )

    interface PhotoByteDecoder {
        fun decode(
            bytes: ByteArray,
            extension: String,
            maxSidePx: Int,
            fullRes: Boolean
        ): DecodedPhotoInfo?
    }

    fun isRemoteExplorerUri(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        val scheme = uriString.substringBefore("://", "").lowercase(Locale.US)
        return scheme in REMOTE_SCHEMES
    }

    fun isLocalFileUri(uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        return uriString.startsWith("file://", ignoreCase = true) || uriString.startsWith("/")
    }

    /**
     * Resolves a local `file://` URI or bare `/storage/...` path into a [File], safely decoding
     * `%20` / `%XX` sequences so paths with spaces never fail `java.io.File` lookups.
     */
    fun resolveLocalFile(uriString: String): File? {
        if (uriString.isBlank()) return null
        val rawPath = when {
            uriString.startsWith("file://localhost/", ignoreCase = true) ->
                "/" + uriString.substring("file://localhost/".length)
            uriString.startsWith("file://", ignoreCase = true) ->
                uriString.substring("file://".length)
            uriString.startsWith("/") -> uriString
            else -> return null
        }
        val pathNoQuery = rawPath.substringBefore('?').substringBefore('#')
        val direct = File(pathNoQuery)
        if (direct.exists()) return direct
        val decodedSegments = pathNoQuery.split('/').joinToString("/") { seg ->
            SmbUriAndHostResolver.decodeSingleUriSegment(seg)
        }
        val decodedFile = File(decodedSegments)
        return when {
            decodedFile.exists() -> decodedFile
            decodedSegments != pathNoQuery -> decodedFile
            else -> direct
        }
    }

    /**
     * Parses a remote/custom URI (`smb://KESTREL04/Private/My%20Photos/sample.jpg`,
     * `suite-mount://...`, etc.) and resolves its backing [ExplorerFileSystem].
     */
    fun resolveRemoteLocation(
        uriString: String,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null
    ): RemotePhotoLocation? {
        if (!isRemoteExplorerUri(uriString)) return null
        val scheme = uriString.substringBefore("://", "").lowercase(Locale.US)
        val rest = uriString.substringAfter("://", "")
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val rawAuthority = SmbUriAndHostResolver.decodeSingleUriSegment(
            rest.substring(0, slash).substringAfterLast('@')
        ).trim()
        val decodedPath = rest.substring(slash)
            .substringBefore('?')
            .substringBefore('#')
            .split('/')
            .joinToString("/") { SmbUriAndHostResolver.decodeSingleUriSegment(it) }
        val normalizedPath = ExplorerPathUtils.normalizePath(decodedPath)
        val fileName = normalizedPath.substringAfterLast('/').ifBlank { return null }
        val parentPath = ExplorerPathUtils.parentPath(normalizedPath, "/") ?: "/"

        val preferredService = when (scheme) {
            "smb", "cifs" -> RemoteServiceId.SMB
            "sftp" -> RemoteServiceId.SFTP
            "ftps" -> RemoteServiceId.FTPS
            "webdav" -> RemoteServiceId.WEBDAV
            "nextcloud" -> RemoteServiceId.NEXTCLOUD
            "gdrive" -> RemoteServiceId.GOOGLE_DRIVE
            "dropbox" -> RemoteServiceId.DROPBOX
            "onedrive" -> RemoteServiceId.ONEDRIVE
            "box" -> RemoteServiceId.BOX
            "s3" -> RemoteServiceId.S3
            else -> null
        }

        // 1. Exact mountId lookup
        mountRegistry?.getFileSystem(rawAuthority)?.let { fs ->
            val label = remoteStorageCoordinator?.serverLabelForMountId(fs.mountId)
                ?.takeIf { it.isNotBlank() } ?: rawAuthority
            return RemotePhotoLocation(fs.mountId, fs, normalizedPath, parentPath, fileName, label)
        }

        // 2. Canonical authority match via RemoteStorageCoordinator (handles displayLabel / IP / NetBIOS)
        val canonicalId = remoteStorageCoordinator?.resolveCanonicalMountId(rawAuthority, preferredService)
        if (canonicalId != null) {
            val fs = mountRegistry?.getFileSystem(canonicalId)
                ?: remoteStorageCoordinator.fileSystemForMountId(canonicalId)
            if (fs != null) {
                val label = remoteStorageCoordinator.serverLabelForMountId(canonicalId)
                    .takeIf { it.isNotBlank() } ?: rawAuthority
                return RemotePhotoLocation(canonicalId, fs, normalizedPath, parentPath, fileName, label)
            }
        }

        // 3. Match active MountRegistry mounts by mountId, displayName, or subtitle token
        val matchedMount = mountRegistry?.mounts?.value?.firstOrNull { m ->
            val matchesName = m.mountId.equals(rawAuthority, ignoreCase = true) ||
                m.displayName.equals(rawAuthority, ignoreCase = true) ||
                m.displayName.contains("($rawAuthority)", ignoreCase = true) ||
                m.subtitle.split(' ', '\t', '|', '•').any { it.equals(rawAuthority, ignoreCase = true) }
            val matchesProtocol = preferredService == null || when (preferredService) {
                RemoteServiceId.SMB -> m.providerType == ExplorerProviderType.SMB
                RemoteServiceId.SFTP -> m.providerType == ExplorerProviderType.SFTP
                RemoteServiceId.FTPS -> m.providerType == ExplorerProviderType.FTPS
                RemoteServiceId.WEBDAV -> m.providerType == ExplorerProviderType.WEBDAV
                RemoteServiceId.NEXTCLOUD -> m.providerType == ExplorerProviderType.NEXTCLOUD
                RemoteServiceId.GOOGLE_DRIVE -> m.providerType == ExplorerProviderType.GOOGLE_DRIVE
                RemoteServiceId.DROPBOX -> m.providerType == ExplorerProviderType.DROPBOX
                RemoteServiceId.ONEDRIVE -> m.providerType == ExplorerProviderType.ONEDRIVE
                RemoteServiceId.BOX -> m.providerType == ExplorerProviderType.BOX
                RemoteServiceId.S3 -> m.providerType == ExplorerProviderType.S3
                else -> true
            }
            matchesName && matchesProtocol
        }
        if (matchedMount != null) {
            val fs = mountRegistry.getFileSystem(matchedMount.mountId)
            if (fs != null) {
                val label = remoteStorageCoordinator?.serverLabelForMountId(matchedMount.mountId)
                    ?.takeIf { it.isNotBlank() } ?: matchedMount.displayName
                return RemotePhotoLocation(matchedMount.mountId, fs, normalizedPath, parentPath, fileName, label)
            }
        }

        // 4. Fallback for smb:// when only one SMB mount exists
        if (scheme == "smb" || scheme == "cifs") {
            val smbMounts = mountRegistry?.mounts?.value?.filter { it.providerType == ExplorerProviderType.SMB }.orEmpty()
            if (smbMounts.size == 1) {
                val only = smbMounts.first()
                val fs = mountRegistry?.getFileSystem(only.mountId)
                if (fs != null) {
                    return RemotePhotoLocation(only.mountId, fs, normalizedPath, parentPath, fileName, only.displayName)
                }
            }
        }
        return null
    }

    fun resolveSource(
        uriString: String,
        displayNameHint: String = "",
        extensionHint: String = "",
        mimeTypeHint: String = "",
        sizeBytesHint: Long = 0L,
        contentUri: Uri? = null,
        mountRegistry: MountRegistry? = null,
        remoteStorageCoordinator: RemoteStorageCoordinator? = null
    ): ResolvedPhotoSource {
        val remote = resolveRemoteLocation(uriString, mountRegistry, remoteStorageCoordinator)
        val localFile = if (remote == null && isLocalFileUri(uriString)) resolveLocalFile(uriString) else null
        val displayName = displayNameHint.ifBlank {
            remote?.fileName ?: localFile?.name ?: uriString.substringAfterLast('/').substringBefore('?').ifBlank { "image.jpg" }
        }
        val ext = extensionHint.ifBlank {
            displayName.substringAfterLast('.', "")
        }.lowercase(Locale.US)
        val mime = mimeTypeHint.ifBlank {
            ExplorerPathUtils.guessMimeType(displayName, isDirectory = false)
        }
        val size = if (sizeBytesHint > 0L) sizeBytesHint else localFile?.takeIf { it.isFile }?.length() ?: 0L
        return ResolvedPhotoSource(
            rawUriString = uriString,
            displayName = displayName,
            extension = ext,
            mimeType = mime,
            sizeBytes = size,
            remoteLocation = remote,
            localFile = localFile,
            contentUri = contentUri
        )
    }

    suspend fun openInputStream(
        source: ResolvedPhotoSource,
        context: Context? = null,
        mountRegistry: MountRegistry? = null
    ): InputStream? = withContext(Dispatchers.IO) {
        val remote = source.remoteLocation
        if (remote != null) {
            return@withContext runCatching {
                remote.fileSystem.openInputStream(remote.normalizedPath)
            }.getOrElse {
                runCatching {
                    val ra = remote.fileSystem.openRandomAccess(remote.normalizedPath)
                    ra.seek(0L)
                    object : InputStream() {
                        private val single = ByteArray(1)
                        override fun read(): Int = if (read(single, 0, 1) <= 0) -1 else single[0].toInt() and 0xFF
                        override fun read(b: ByteArray, off: Int, len: Int): Int = ra.read(b, off, len)
                        override fun close() = ra.close()
                    }
                }.getOrNull()
            }
        }
        val file = source.localFile
        if (file != null) {
            if (file.isFile && file.canRead()) {
                return@withContext runCatching { FileInputStream(file) }.getOrNull()
            }
            val localFs = mountRegistry?.getFileSystem(MountRegistry.PRIMARY_LOCAL_MOUNT_ID)
            if (localFs != null) {
                runCatching { return@withContext localFs.openInputStream(file.absolutePath) }
            }
            val shizukuFs = mountRegistry?.getFileSystem(MountRegistry.SHIZUKU_PRIMARY_MOUNT_ID)
            if (shizukuFs != null) {
                runCatching { return@withContext shizukuFs.openInputStream(file.absolutePath) }
            }
        }
        val uri = source.contentUri
        if (uri != null && context != null) {
            return@withContext runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
        }
        null
    }

    /** Pure-JVM-safe EXIF orientation parser reading the JPEG APP1 / TIFF header directly or via [ExifInterface]. */
    fun readExifOrientation(bytes: ByteArray): Int {
        val viaExif = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_UNDEFINED)
        if (viaExif != ExifInterface.ORIENTATION_UNDEFINED && viaExif != 0) return viaExif
        return parseJpegExifOrientationPureJvm(bytes) ?: ExifInterface.ORIENTATION_NORMAL
    }

    fun uprightDimensions(rawWidth: Int, rawHeight: Int, exifOrientation: Int): Pair<Int, Int> {
        val w = rawWidth.coerceAtLeast(0)
        val h = rawHeight.coerceAtLeast(0)
        return when (exifOrientation) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> h to w
            else -> w to h
        }
    }

    fun exifOrientationMatrix(orientation: Int): Matrix? = Matrix().apply {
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

    /** Returns a mutable/immutable software `ARGB_8888` copy safe for Canvas & crop transforms. */
    fun copyToSoftwareArgb8888(bitmap: Bitmap): Bitmap {
        if (bitmap.isRecycled) return bitmap
        return bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    }

    /** Converts `HARDWARE` bitmaps (or non-ARGB configs) into software `ARGB_8888`. */
    fun ensureSoftwareArgb8888(bitmap: Bitmap): Bitmap {
        val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE
        if (!isHardware && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        return bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    }

    suspend fun decodePhoto(
        context: Context,
        source: ResolvedPhotoSource,
        maxSidePx: Int = 2048,
        fullRes: Boolean = false,
        mountRegistry: MountRegistry? = null,
        transcoder: ImageFormatTranscoder? = null,
        customByteDecoder: PhotoByteDecoder? = null
    ): DecodedPhotoInfo? = withContext(Dispatchers.IO) {
        val ext = source.extension.lowercase(Locale.US)
        val isRaw = ext in MediaFormatRegistry.RAW_EXTENSIONS
        val isExotic = ext in setOf("jxl", "tif", "tiff", "psd", "qoi", "svg", "svgz")
        val useTempFile = fullRes || isRaw || isExotic || source.sizeBytes > MAX_MEMORY_DECODE_BYTES

        if (customByteDecoder != null) {
            val stream = openInputStream(source, context, mountRegistry) ?: return@withContext null
            val bytes = stream.use { it.readBytes() }
            return@withContext customByteDecoder.decode(bytes, ext, maxSidePx, fullRes)
        }

        if (!useTempFile) {
            val stream = openInputStream(source, context, mountRegistry) ?: return@withContext null
            val bytes = stream.use { readBytesBounded(it, MAX_PREVIEW_BYTES) } ?: return@withContext null
            decodeBytesAndroid(context, bytes, ext, maxSidePx, fullRes = false, transcoder = transcoder)?.let {
                return@withContext it
            }
        }

        val tempFile = File.createTempFile("u_photo_", if (ext.isNotBlank()) ".$ext" else ".bin", context.cacheDir)
        try {
            val stream = openInputStream(source, context, mountRegistry) ?: return@withContext null
            val written = stream.use { inp ->
                FileOutputStream(tempFile).use { out -> inp.copyTo(out, 64 * 1024) }
            }
            if (written <= 0L || !tempFile.isFile) return@withContext null
            if (!isRaw && !isExotic) {
                if (tempFile.length() <= MAX_PREVIEW_BYTES) {
                    val bytes = tempFile.readBytes()
                    decodeBytesAndroid(context, bytes, ext, maxSidePx, fullRes, transcoder)?.let { return@withContext it }
                }
            }
            val exif = runCatching {
                ExifInterface(tempFile.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            if (isRaw && !fullRes) {
                val rawPreview = runCatching {
                    val bytes = if (tempFile.length() <= MAX_PREVIEW_BYTES) tempFile.readBytes() else null
                    bytes?.let(SmbThumbnailExtractors::extractEmbeddedJpegPreview)
                }.getOrNull()
                if (rawPreview != null) {
                    decodeBytesAndroid(context, rawPreview, "jpg", maxSidePx, fullRes = false, transcoder = transcoder)?.let {
                        return@withContext it
                    }
                }
            }
            val viaImageDecoder = runCatching { decodeFileViaImageDecoder(tempFile, if (fullRes) 8192 else maxSidePx) }.getOrNull()
            if (viaImageDecoder != null) {
                val sw = ensureSoftwareArgb8888(viaImageDecoder)
                return@withContext DecodedPhotoInfo(sw.width, sw.height, sw.width, sw.height, exif, sw)
            }
            val viaTranscoder = transcoder?.let {
                runCatching { it.decodeBitmap(Uri.fromFile(tempFile), maxDimensionPx = if (fullRes) 8192 else maxSidePx) }.getOrNull()
            }
            if (viaTranscoder != null) {
                val sw = ensureSoftwareArgb8888(viaTranscoder)
                return@withContext DecodedPhotoInfo(sw.width, sw.height, sw.width, sw.height, exif, sw)
            }
            null
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private suspend fun decodeBytesAndroid(
        context: Context,
        bytes: ByteArray,
        ext: String,
        maxSidePx: Int,
        fullRes: Boolean,
        transcoder: ImageFormatTranscoder?
    ): DecodedPhotoInfo? {
        val orientation = readExifOrientation(bytes)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val (origUprightW, origUprightH) = uprightDimensions(bounds.outWidth, bounds.outHeight, orientation)
            val targetMax = if (fullRes) 8192 else maxSidePx
            var sample = 1
            while (max(bounds.outWidth / sample, bounds.outHeight / sample) > targetMax) sample *= 2
            val raw = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            )
            if (raw != null) {
                val sw = ensureSoftwareArgb8888(raw)
                val matrix = exifOrientationMatrix(orientation)
                val upright = if (matrix != null) {
                    Bitmap.createBitmap(sw, 0, 0, sw.width, sw.height, matrix, true).also {
                        if (it !== sw) sw.recycle()
                    }
                } else sw
                return DecodedPhotoInfo(upright.width, upright.height, origUprightW, origUprightH, orientation, upright)
            }
        }
        // Fallback 2: ImageDecoder (handles HEIC/AVIF/WebP and applies EXIF orientation automatically)
        val viaDecoder = runCatching {
            val src = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val targetMax = if (fullRes) 8192 else maxSidePx
                val maxDim = max(info.size.width, info.size.height)
                if (maxDim > targetMax) {
                    val s = targetMax.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * s).toInt().coerceAtLeast(1),
                        (info.size.height * s).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
        if (viaDecoder != null) {
            val sw = ensureSoftwareArgb8888(viaDecoder)
            return DecodedPhotoInfo(sw.width, sw.height, sw.width, sw.height, orientation, sw)
        }
        // Fallback 3: ImageFormatTranscoder (ImageToolboxLibs / LibRaw / JXL / TIFF / FFmpeg)
        if (transcoder != null) {
            val tmp = File.createTempFile("u_dec_", if (ext.isNotBlank()) ".$ext" else ".bin", context.cacheDir)
            try {
                tmp.writeBytes(bytes)
                val tBmp = runCatching {
                    transcoder.decodeBitmap(Uri.fromFile(tmp), maxDimensionPx = if (fullRes) 8192 else maxSidePx)
                }.getOrNull()
                if (tBmp != null) {
                    val sw = ensureSoftwareArgb8888(tBmp)
                    return DecodedPhotoInfo(sw.width, sw.height, sw.width, sw.height, orientation, sw)
                }
            } finally {
                runCatching { tmp.delete() }
            }
        }
        return null
    }

    private fun decodeFileViaImageDecoder(file: File, maxSidePx: Int): Bitmap {
        val src = ImageDecoder.createSource(file)
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val maxDim = max(info.size.width, info.size.height)
            if (maxDim > maxSidePx) {
                val s = maxSidePx.toFloat() / maxDim.toFloat()
                decoder.setTargetSize(
                    (info.size.width * s).toInt().coerceAtLeast(1),
                    (info.size.height * s).toInt().coerceAtLeast(1)
                )
            }
        }
    }

    /**
     * Atomically writes cropped image bytes into a remote/custom [ExplorerFileSystem] via
     * `.<finalName>.1337part_<uuid8>` staging + `moveOnServerWithStats`, and updates both
     * [MirroredThumbDbStore] (`thumbs.1337db`) and [MirroredHashListStore] (`hashes.1337hash`).
     */
    suspend fun saveCroppedBytesToExplorerFs(
        fs: ExplorerFileSystem,
        parentPath: String,
        targetFileName: String,
        mimeType: String,
        overwrite: Boolean,
        outputFile: File,
        mirroredThumbDbStore: MirroredThumbDbStore? = null,
        serverLabel: String = fs.mountId,
        encodedThumbWebp: ByteArray? = null,
        thumbWidth: Int = 0,
        thumbHeight: Int = 0
    ): RemoteCropCommitResult = withContext(Dispatchers.IO) {
        val finalName = if (overwrite) targetFileName else uniqueRemoteName(fs, parentPath, targetFileName)
        val tempName = ".${finalName}.1337part_${UUID.randomUUID().toString().take(8)}"
        val tempPath = ExplorerPathUtils.joinPath(parentPath, tempName)
        val finalPath = ExplorerPathUtils.joinPath(parentPath, finalName)
        try {
            fs.openOutputStream(tempPath, mimeType, append = false).use { out ->
                FileInputStream(outputFile).use { it.copyTo(out, 64 * 1024) }
                out.flush()
            }
            val moveRes = fs.moveOnServerWithStats(
                sourceFs = fs,
                sourcePath = tempPath,
                targetParentPath = parentPath,
                targetName = finalName,
                overwrite = overwrite,
                sourceIsDirectory = false,
                sourceSizeBytesHint = outputFile.length().coerceAtLeast(0L)
            )
            val savedNode = moveRes.node ?: fs.stat(finalPath) ?: throw IOException("Remote crop commit failed for $finalName")
            updateMirroredStoresAfterCrop(
                mirroredThumbDbStore = mirroredThumbDbStore,
                mountId = fs.mountId,
                providerType = fs.providerType,
                parentPath = parentPath,
                serverLabel = serverLabel,
                fileName = finalName,
                outputFile = outputFile,
                modifiedMs = savedNode.lastModifiedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                encodedThumbWebp = encodedThumbWebp,
                thumbWidth = thumbWidth,
                thumbHeight = thumbHeight
            )
            RemoteCropCommitResult(finalName, savedNode, parentPath, fs.mountId)
        } catch (t: Throwable) {
            runCatching { fs.delete(tempPath, recursive = false) }
            throw t
        }
    }

    suspend fun updateMirroredStoresAfterCrop(
        mirroredThumbDbStore: MirroredThumbDbStore?,
        mountId: String,
        providerType: ExplorerProviderType,
        parentPath: String,
        serverLabel: String,
        fileName: String,
        outputFile: File,
        modifiedMs: Long,
        encodedThumbWebp: ByteArray? = null,
        thumbWidth: Int = 0,
        thumbHeight: Int = 0
    ) {
        val store = mirroredThumbDbStore ?: return
        runCatching {
            val spec = MirroredThumbFolderSpec(mountId, providerType, parentPath, serverLabel)
            store.pruneDeletedEntries(spec, listOf(fileName))
            store.hashListStore.pruneDeletedEntries(spec, listOf(fileName))
            if (encodedThumbWebp != null && encodedThumbWebp.isNotEmpty()) {
                store.upsertEntries(
                    spec,
                    listOf(
                        PackWriteItem(
                            fileName = fileName,
                            sourceSizeBytes = outputFile.length().coerceAtLeast(0L),
                            sourceModifiedMs = modifiedMs,
                            width = thumbWidth.coerceAtLeast(1),
                            height = thumbHeight.coerceAtLeast(1),
                            encodedBytes = encodedThumbWebp
                        )
                    )
                )
            }
            val hash = TwoTierFileSha256Hasher.hashFileSync(outputFile)
            store.hashListStore.upsertEntry(
                spec,
                HashListEntry(
                    fileName = fileName,
                    sampleSha256 = hash.sampleSha256,
                    fullSha256 = hash.fullSha256,
                    sizeBytes = outputFile.length().coerceAtLeast(0L),
                    modifiedMs = modifiedMs
                )
            )
        }
    }

    suspend fun uniqueRemoteName(fs: ExplorerFileSystem, parentPath: String, desired: String): String {
        val stem = desired.substringBeforeLast('.', desired)
        val ext = desired.substringAfterLast('.', "")
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        for (i in 0..99) {
            val candidate = if (i == 0) desired else "${stem}_$i$suffix"
            if (runCatching { fs.stat(ExplorerPathUtils.joinPath(parentPath, candidate)) }.getOrNull() == null) {
                return candidate
            }
        }
        return "${stem}_${UUID.randomUUID().toString().take(6)}$suffix"
    }

    private fun readBytesBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream(64 * 1024)
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Minimal pure-JVM JPEG APP1 Exif TIFF orientation reader (`0x0112`). */
    internal fun parseJpegExifOrientationPureJvm(bytes: ByteArray): Int? {
        if (bytes.size < 14 || (bytes[0].toInt() and 0xFF) != 0xFF || (bytes[1].toInt() and 0xFF) != 0xD8) return null
        var offset = 2
        while (offset + 4 <= bytes.size) {
            if ((bytes[offset].toInt() and 0xFF) != 0xFF) break
            val marker = bytes[offset + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val segLen = ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
            if (segLen < 2 || offset + 2 + segLen > bytes.size) break
            if (marker == 0xE1 && segLen >= 16) {
                val p = offset + 4
                val isExif = bytes[p] == 'E'.code.toByte() && bytes[p + 1] == 'x'.code.toByte() &&
                    bytes[p + 2] == 'i'.code.toByte() && bytes[p + 3] == 'f'.code.toByte() &&
                    bytes[p + 4] == 0.toByte() && bytes[p + 5] == 0.toByte()
                if (isExif) {
                    val tiff = p + 6
                    val le = bytes[tiff] == 'I'.code.toByte() && bytes[tiff + 1] == 'I'.code.toByte()
                    fun u16(i: Int): Int = if (le) ((bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8))
                    else (((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF))
                    fun u32(i: Int): Int = if (le) (u16(i) or (u16(i + 2) shl 16)) else ((u16(i) shl 16) or u16(i + 2))
                    val ifd0 = tiff + u32(tiff + 4)
                    if (ifd0 + 2 <= offset + 2 + segLen) {
                        val count = u16(ifd0)
                        for (k in 0 until count) {
                            val entry = ifd0 + 2 + k * 12
                            if (entry + 10 > offset + 2 + segLen) break
                            if (u16(entry) == 0x0112) {
                                return u16(entry + 8).takeIf { it in 1..8 }
                            }
                        }
                    }
                }
            }
            offset += 2 + segLen
        }
        return null
    }
}
