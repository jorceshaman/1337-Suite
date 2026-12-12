package com.danielsapps.suite1337.core.music.auto

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Size
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

data class DecodedAutoArtworkRequest(
    val kind: String,
    val sourceUriOrPath: String,
    val bucketId: String? = null
)

/**
 * Pure-Kotlin URI codec, path-traversal validator, and privacy gate for [AutoArtworkContentProvider].
 */
object AutoArtworkUriCodecAndValidator {
    const val AUTHORITY_SUFFIX = ".autoartwork"
    const val PATH_PREFIX = "art"
    const val MAX_ART_SIZE_PX = 384

    fun authorityFor(packageName: String): String = "$packageName$AUTHORITY_SUFFIX"

    fun encodePayload(sourceUriOrPath: String, bucketId: String? = null): String {
        val raw = if (bucketId.isNullOrBlank()) sourceUriOrPath else "$sourceUriOrPath\u001F$bucketId"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
    }

    fun buildUriString(packageName: String, kind: String, sourceUriOrPath: String, bucketId: String? = null): String {
        val safeKind = kind.lowercase(Locale.US).replace(Regex("[^a-z0-9_]"), "").ifBlank { "album" }
        val token = encodePayload(sourceUriOrPath, bucketId)
        return "content://${authorityFor(packageName)}/$PATH_PREFIX/$safeKind/$token"
    }

    fun decodePath(rawPath: String?): DecodedAutoArtworkRequest? {
        if (rawPath.isNullOrBlank()) return null
        val segments = rawPath.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.size != 3 || segments[0] != PATH_PREFIX) return null
        val kind = segments[1].lowercase(Locale.US)
        if (kind !in setOf("album", "video", "book", "podcast", "radio")) return null
        val decoded = runCatching {
            String(Base64.getUrlDecoder().decode(segments[2]), StandardCharsets.UTF_8)
        }.getOrNull() ?: return null
        if (decoded.isBlank() || '\u0000' in decoded) return null
        val sep = decoded.indexOf('\u001F')
        val source = if (sep >= 0) decoded.substring(0, sep) else decoded
        val bucket = if (sep >= 0) decoded.substring(sep + 1).takeIf { it.isNotBlank() } else null
        if (source.isBlank()) return null
        return DecodedAutoArtworkRequest(kind = kind, sourceUriOrPath = source, bucketId = bucket)
    }

    fun validateRequest(
        rawPath: String?,
        mode: String,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String> = emptySet(),
        privateDirPaths: Set<String> = emptySet()
    ): DecodedAutoArtworkRequest {
        if (mode != "r") {
            throw SecurityException("AutoArtworkContentProvider is strictly read-only.")
        }
        val req = decodePath(rawPath) ?: throw FileNotFoundException("Invalid artwork URI path.")
        if (req.kind == "radio" && settings.radioHideStationLogos) {
            throw SecurityException("Radio station logos are disabled.")
        }
        val permitted = CarDashboardPrivacyGuard.isItemPermitted(
            uriOrPath = req.sourceUriOrPath,
            bucketId = req.bucketId,
            relativePath = req.sourceUriOrPath,
            isLanItem = req.sourceUriOrPath.startsWith("smb://", true) ||
                req.sourceUriOrPath.startsWith("jellyfin-", true) ||
                req.sourceUriOrPath.startsWith("abs-img://", true) ||
                req.sourceUriOrPath.startsWith("remote-", true),
            settings = settings,
            isPrivacyUnlocked = isPrivacyUnlocked,
            unlockedVaultIds = unlockedVaultIds,
            privateDirPaths = privateDirPaths,
            checkDiskNomedia = true
        )
        if (!permitted) {
            throw SecurityException("Artwork path blocked by Android Auto privacy guard.")
        }
        return req
    }
}

/**
 * Pure-Kotlin helper checking `MirroredThumbDbStore` (`thumbs.1337db`) FIRST before any fallback
 * bitmap extraction, and managing bounded `cacheDir/auto_art/` caching.
 */
object AutoArtworkThumbResolver {
    const val CACHE_DIR_NAME = "auto_art"
    private const val MAX_CACHE_FILES = 256
    private const val MAX_CACHE_BYTES = 32L * 1024L * 1024L

    fun cacheKeyFor(sourceUriOrPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourceUriOrPath.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun cacheFileFor(cacheRootDir: File, sourceUriOrPath: String, ext: String = "webp"): File {
        val dir = File(cacheRootDir, CACHE_DIR_NAME).apply { mkdirs() }
        return File(dir, "${cacheKeyFor(sourceUriOrPath)}.$ext")
    }

    fun lookupMirroredThumbWebp(
        mirroredThumbDbStore: MirroredThumbDbStore,
        sourceUriOrPath: String
    ): ByteArray? {
        val parsedRemote = RemoteStreamUri.parse(sourceUriOrPath)
        if (parsedRemote != null) {
            val cleanPath = parsedRemote.virtualPath.replace('\\', '/')
            val parent = cleanPath.substringBeforeLast('/', "/")
            val fileName = cleanPath.substringAfterLast('/')
            if (fileName.isBlank()) return null
            val spec = MirroredThumbFolderSpec(
                mountId = parsedRemote.mountId,
                providerType = parsedRemote.providerType,
                folderPath = parent.ifBlank { "/" }
            )
            return mirroredThumbDbStore.readThumbnailWebpSync(spec, fileName, expectedSizeBytes = -1L, expectedModifiedMs = 0L)
        }
        val normSource = sourceUriOrPath.replace('\\', '/')
        val localPath = when {
            normSource.startsWith("file:///", ignoreCase = true) &&
                normSource.length >= 10 && normSource[8].isLetter() && normSource[9] == ':' ->
                normSource.substring(8)
            normSource.startsWith("file://", ignoreCase = true) -> normSource.removePrefix("file://")
            normSource.startsWith("/") -> normSource
            normSource.length >= 3 && normSource[0].isLetter() && normSource[1] == ':' && normSource[2] == '/' -> normSource
            else -> return null
        }.substringBefore('?').substringBefore('#')
        val f = File(localPath)
        val parent = f.parentFile?.absolutePath ?: return null
        if (f.name.isBlank()) return null
        val spec = MirroredThumbFolderSpec(
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = parent
        )
        return mirroredThumbDbStore.readThumbnailWebpSync(spec, f.name, expectedSizeBytes = -1L, expectedModifiedMs = 0L)
    }

    fun pruneCacheIfNeeded(cacheRootDir: File) {
        val dir = File(cacheRootDir, CACHE_DIR_NAME)
        if (!dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() }.orEmpty()
        var totalBytes = files.sumOf { it.length() }
        var remaining = files.size
        for (file in files) {
            if (remaining <= MAX_CACHE_FILES && totalBytes <= MAX_CACHE_BYTES) break
            val len = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                totalBytes -= len
                remaining--
            }
        }
    }
}

/**
 * Read-only `ContentProvider` serving cached `384×384` WebP/JPEG artwork to Android Auto and
 * connected media controllers. Checks `MirroredThumbDbStore` (`thumbs.1337db`) first, caches into
 * `cacheDir/auto_art/`, and strictly enforces [CarDashboardPrivacyGuard].
 */
class AutoArtworkContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "image/webp"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("AutoArtworkContentProvider is read-only.")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("AutoArtworkContentProvider is read-only.")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException("AutoArtworkContentProvider is read-only.")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") {
            throw SecurityException("AutoArtworkContentProvider is strictly read-only.")
        }
        val ctx = context ?: return null
        val app = ctx.applicationContext as? VideoEditorApplication ?: return null
        val container = app.container
        val settings = container.appSettingsPreferences.settingsState.value
        val isPrivacyUnlocked = container.privacyLockManager.isAccessGranted(settings)
        val unlockedVaults = if (container.isCryptomatorVaultManagerInitialized) {
            container.cryptomatorVaultManager.unlockedVaultIds.value
        } else emptySet()
        val privateDirs = buildSet {
            add(ctx.filesDir.absolutePath)
            ctx.noBackupFilesDir?.absolutePath?.let(::add)
        }
        val req = try {
            AutoArtworkUriCodecAndValidator.validateRequest(
                rawPath = uri.path,
                mode = mode,
                settings = settings,
                isPrivacyUnlocked = isPrivacyUnlocked,
                unlockedVaultIds = unlockedVaults,
                privateDirPaths = privateDirs
            )
        } catch (se: SecurityException) {
            // In-process MediaNotificationManager probes fall back cleanly to null artwork; cross-UID callers remain blocked.
            if (android.os.Binder.getCallingUid() == android.os.Process.myUid()) return null
            throw se
        } catch (_: FileNotFoundException) {
            return null
        }

        val cachedFile = AutoArtworkThumbResolver.cacheFileFor(ctx.cacheDir, req.sourceUriOrPath, "webp")
        if (cachedFile.isFile && cachedFile.length() > 0L) {
            cachedFile.setLastModified(System.currentTimeMillis())
            return runCatching { ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        }

        // 1. MirroredThumbDbStore (`thumbs.1337db`) hit FIRST
        val mirroredBytes = runCatching {
            AutoArtworkThumbResolver.lookupMirroredThumbWebp(
                container.mirroredThumbDbStore,
                req.sourceUriOrPath
            )
        }.getOrNull()
        if (mirroredBytes != null && mirroredBytes.isNotEmpty()) {
            writeScaledOrRaw(cachedFile, mirroredBytes)
            AutoArtworkThumbResolver.pruneCacheIfNeeded(ctx.cacheDir)
            return runCatching { ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        }

        // 2. Local extraction / isolated remoteImageLoader fallback (never touches offline local gallery ImageLoader for remote URLs)
        val extracted = runCatching { extractFallbackBitmap(ctx, container, req) }.getOrNull() ?: return null
        try {
            saveBitmapWebp(extracted, cachedFile)
            AutoArtworkThumbResolver.pruneCacheIfNeeded(ctx.cacheDir)
        } finally {
            extracted.recycle()
        }
        return runCatching { ParcelFileDescriptor.open(cachedFile, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    }

    private fun writeScaledOrRaw(target: File, bytes: ByteArray) {
        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        if (decoded == null) {
            target.writeBytes(bytes)
            return
        }
        try {
            val max = AutoArtworkUriCodecAndValidator.MAX_ART_SIZE_PX
            if (decoded.width <= max && decoded.height <= max) {
                target.writeBytes(bytes)
            } else {
                val scaled = scaleCenterMax(decoded, max)
                try {
                    saveBitmapWebp(scaled, target)
                } finally {
                    if (scaled !== decoded) scaled.recycle()
                }
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun extractFallbackBitmap(ctx: Context, container: AppContainer, req: DecodedAutoArtworkRequest): Bitmap? {
        val src = req.sourceUriOrPath
        val max = AutoArtworkUriCodecAndValidator.MAX_ART_SIZE_PX
        val normSrc = src.replace('\\', '/')
        val isLocalUriOrPath = normSrc.startsWith("/") ||
            (normSrc.length >= 3 && normSrc[0].isLetter() && normSrc[1] == ':' && normSrc[2] == '/') ||
            normSrc.startsWith("file://", ignoreCase = true) ||
            normSrc.startsWith("content://", ignoreCase = true)
        if (!isLocalUriOrPath) {
            return runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(2_500L) {
                        val request = ImageRequest.Builder(ctx)
                            .data(src)
                            .size(max, max)
                            .build()
                        val res = container.remoteImageLoader.execute(request)
                        (res as? SuccessResult)?.image?.toBitmap()?.let { scaleAndRecycle(it, max) }
                    }
                }
            }.getOrNull()
        }
        val uri = runCatching { Uri.parse(src) }.getOrNull() ?: return null
        if (uri.scheme == "content") {
            runCatching {
                return scaleAndRecycle(ctx.contentResolver.loadThumbnail(uri, Size(max, max), null), max)
            }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                retriever.setDataSource(uri.path)
            } else {
                retriever.setDataSource(ctx, uri)
            }
            val art = retriever.embeddedPicture
            val bmp = if (art != null) {
                BitmapFactory.decodeByteArray(art, 0, art.size)
            } else if (req.kind == "video") {
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                null
            }
            bmp?.let { scaleAndRecycle(it, max) }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleAndRecycle(raw: Bitmap, maxDim: Int): Bitmap {
        val scaled = scaleCenterMax(raw, maxDim)
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    private fun scaleCenterMax(src: Bitmap, maxDim: Int): Bitmap {
        val largest = maxOf(src.width, src.height)
        if (largest <= maxDim) return src
        val ratio = maxDim.toFloat() / largest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    private fun saveBitmapWebp(bitmap: Bitmap, dest: File) {
        dest.parentFile?.mkdirs()
        dest.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, out)
        }
    }

    companion object {
        fun buildArtworkUri(context: Context, kind: String, sourceUriOrPath: String?, bucketId: String? = null): Uri? {
            if (sourceUriOrPath.isNullOrBlank()) return null
            val raw = AutoArtworkUriCodecAndValidator.buildUriString(context.packageName, kind, sourceUriOrPath, bucketId)
            return runCatching { Uri.parse(raw) }.getOrNull()
        }

        fun grantReadPermissionToControllers(
            context: Context,
            uri: Uri,
            packages: Collection<String>
        ) {
            packages.forEach { pkg ->
                if (pkg.isNotBlank() && pkg != context.packageName) {
                    runCatching {
                        context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
        }
    }
}
