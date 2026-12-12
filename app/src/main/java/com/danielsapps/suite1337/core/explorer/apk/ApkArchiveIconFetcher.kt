package com.danielsapps.suite1337.core.explorer.apk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-LRU (`64` entries) + disk PNG cache (`cacheDir/apk_icons/`) for real embedded launcher
 * icons extracted from local `.apk`/`.apks`/`.xapk`/`.apkm` files and already-staged remote packages.
 * Never performs network downloads during list scrolling.
 */
class ApkArchiveIconFetcher(context: Context) {

    private val appContext = context.applicationContext
    private val diskCacheDir: File by lazy {
        File(appContext.cacheDir, ICON_CACHE_DIR_NAME).apply { mkdirs() }
    }
    private val memoryCache = object : LruCache<String, Bitmap>(MAX_MEMORY_ENTRIES) {}

    fun onTrimMemory() {
        memoryCache.evictAll()
    }

    fun clearDiskAndMemoryCache() {
        memoryCache.evictAll()
        runCatching {
            diskCacheDir.listFiles()?.forEach { it.delete() }
        }
    }

    suspend fun loadApkIcon(node: ExplorerNode, stagingDir: File): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!node.isAndroidInstallablePackage) return@withContext null
            val cacheKey = buildCacheKey(node)
            memoryCache.get(cacheKey)?.let { return@withContext it }

            val diskFile = File(diskCacheDir, "$cacheKey.png")
            if (diskFile.isFile && diskFile.length() > 0L) {
                val decoded = runCatching { BitmapFactory.decodeFile(diskFile.absolutePath) }.getOrNull()
                if (decoded != null) {
                    memoryCache.put(cacheKey, decoded)
                    return@withContext decoded
                }
            }

            val localFile: File = if (node.providerType == ExplorerProviderType.LOCAL_DIRECT && node.path.isNotBlank()) {
                File(node.path).takeIf { it.isFile && it.canRead() } ?: return@withContext null
            } else {
                ApkStagingCachePolicy.resolveReusableStagedFile(
                    stagingDir = stagingDir,
                    fileName = ApkStagingCachePolicy.keyedStagingFileName(node.name, node.sizeBytes, node.lastModifiedMs),
                    expectedSizeBytes = node.sizeBytes,
                    expectedModifiedMs = node.lastModifiedMs,
                    sourceId = "${node.mountId}::${ExplorerPathUtils.normalizePath(node.path)}"
                ) ?: return@withContext null
            }

            val extracted = extractIconFromFile(localFile, node.name) ?: return@withContext null
            persistPngAtomically(diskFile, extracted)
            memoryCache.put(cacheKey, extracted)
            extracted
        }

    private fun extractIconFromFile(file: File, displayName: String): Bitmap? {
        val kind = ApkSplitBundlePlanner.detectContainerKind(displayName)
        return if (!kind.isSplitBundle) {
            extractSingleApkIcon(file)
        } else {
            extractSplitBundleIcon(file, displayName)
        }
    }

    private fun extractSingleApkIcon(apkFile: File): Bitmap? = runCatching {
        val pm = appContext.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageArchiveInfo(apkFile.absolutePath, 0) ?: return@runCatching null
        val appInfo = info.applicationInfo ?: return@runCatching null
        appInfo.sourceDir = apkFile.absolutePath
        appInfo.publicSourceDir = apkFile.absolutePath
        drawableToSquareBitmap(pm.getApplicationIcon(appInfo), ICON_SIZE_PX)
    }.getOrNull()

    private fun extractSplitBundleIcon(bundleFile: File, displayName: String): Bitmap? = runCatching {
        if (!diskCacheDir.exists()) diskCacheDir.mkdirs()
        ZipFile(bundleFile).use { zip ->
            val iconEntry = zip.getEntry("icon.png")
            if (iconEntry != null && iconEntry.size in 1L..MAX_XAPK_ICON_BYTES) {
                val raw = zip.getInputStream(iconEntry).use { it.readBytes() }
                val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                if (bmp != null) return@runCatching Bitmap.createScaledBitmap(bmp, ICON_SIZE_PX, ICON_SIZE_PX, true)
            }
            val names = mutableListOf<String>()
            val en = zip.entries()
            while (en.hasMoreElements()) {
                names += en.nextElement().name
            }
            val plan = ApkSplitBundlePlanner.planSplitApkSelection(
                entryNames = names,
                deviceSupportedAbis = emptyList(),
                fileNameHint = displayName
            )
            val baseName = plan.baseEntryName ?: return@runCatching null
            val baseEntry = zip.getEntry(baseName) ?: return@runCatching null
            val probeFile = File(diskCacheDir, ".probe_${UUID.randomUUID()}.apk")
            try {
                zip.getInputStream(baseEntry).use { input ->
                    FileOutputStream(probeFile).use { out ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
                extractSingleApkIcon(probeFile)
            } finally {
                runCatching { probeFile.delete() }
            }
        }
    }.getOrNull()

    private fun drawableToSquareBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            return if (bmp.width == sizePx && bmp.height == sizePx) bmp
            else Bitmap.createScaledBitmap(bmp, sizePx, sizePx, true)
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }

    private fun persistPngAtomically(target: File, bitmap: Bitmap) {
        runCatching {
            if (!diskCacheDir.exists()) diskCacheDir.mkdirs()
            val tmp = File(diskCacheDir, ".tmp_${UUID.randomUUID()}.png")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun buildCacheKey(node: ExplorerNode): String {
        val raw = "${node.mountId}|${ExplorerPathUtils.normalizePath(node.path)}|${node.sizeBytes}|${node.lastModifiedMs}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (i in 0 until 16) {
                append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xFF))
            }
        }
    }

    companion object {
        const val ICON_CACHE_DIR_NAME = "apk_icons"
        private const val MAX_MEMORY_ENTRIES = 64
        private const val ICON_SIZE_PX = 96
        private const val MAX_XAPK_ICON_BYTES = 4L * 1024L * 1024L
    }
}
