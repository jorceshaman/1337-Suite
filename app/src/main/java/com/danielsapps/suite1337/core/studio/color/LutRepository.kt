package com.danielsapps.suite1337.core.studio.color

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Offline repository managing imported `.cube` and `.3dl` 3D LUT files in `filesDir/luts/`
 * with lazy starter LUT seeding, canonical path guards, cached parsed tables, and memory-trim eviction.
 */
class LutRepository(
    private val context: Context,
    private val storage: ScopedMediaStorage
) {
    val lutsDir: File
        get() = File(context.filesDir, LUTS_DIR_NAME).apply { mkdirs() }

    private val tableCache = ConcurrentHashMap<String, Lut3dTable>()
    private val metaCache = ConcurrentHashMap<String, LutEntryInfo>()
    private val swatchCache = ConcurrentHashMap<String, Bitmap>()

    /**
     * Lazily seeds 3 compact `17x17x17` starter `.cube` files on first open (never at cold start)
     * and returns all available LUTs sorted alphabetically.
     */
    suspend fun ensureStarterLutsAndList(): List<LutEntryInfo> = withContext(Dispatchers.IO) {
        val dir = lutsDir
        val marker = File(dir, STARTER_MARKER_NAME)
        if (!marker.exists()) {
            STARTER_PRESETS.forEach { presetId ->
                val target = File(dir, "$presetId.cube")
                if (!target.exists()) {
                    runCatching {
                        target.writeText(Lut3dParser.buildStarterCubeText(presetId), Charsets.UTF_8)
                    }
                }
            }
            runCatching { marker.writeText("v1", Charsets.UTF_8) }
        }
        listLutsInternal(dir)
    }

    suspend fun listLuts(): List<LutEntryInfo> = withContext(Dispatchers.IO) {
        listLutsInternal(lutsDir)
    }

    private fun listLutsInternal(dir: File): List<LutEntryInfo> {
        val files = dir.listFiles { f ->
            f.isFile && f.extension.lowercase(Locale.US) in SUPPORTED_EXTENSIONS
        }.orEmpty().sortedBy { it.name.lowercase(Locale.US) }

        return files.mapNotNull { file ->
            val path = file.canonicalPath
            val cached = metaCache[path]
            if (cached != null && file.exists()) return@mapNotNull cached

            val table = runCatching { Lut3dParser.parse(file) }.getOrNull() ?: return@mapNotNull null
            tableCache[path] = table
            val builtIn = file.nameWithoutExtension in STARTER_PRESETS
            val entry = LutEntryInfo(
                id = file.name,
                displayName = localizedStarterTitleOr(file.nameWithoutExtension, table.title),
                formatBadge = ".${file.extension.lowercase(Locale.US)}",
                cubeSize = table.size,
                filePath = path,
                isBuiltIn = builtIn
            )
            metaCache[path] = entry
            entry
        }
    }

    private fun localizedStarterTitleOr(stem: String, fallback: String): String = when (stem) {
        "cinematic_teal_orange" -> runCatching { context.getString(R.string.lut_preset_teal_orange) }.getOrDefault(fallback)
        "warm_film_stock" -> runCatching { context.getString(R.string.lut_preset_warm_film) }.getOrDefault(fallback)
        "crisp_monochrome" -> runCatching { context.getString(R.string.lut_preset_crisp_mono) }.getOrDefault(fallback)
        else -> fallback
    }

    /**
     * Validates and atomically imports a user-picked `.cube` or `.3dl` LUT into `filesDir/luts/`.
     */
    suspend fun importLut(uri: Uri): Result<LutEntryInfo> = withContext(Dispatchers.IO) {
        runCatching {
            storage.tryTakePersistableReadPermission(uri)
            val displayName = storage.resolveDisplayName(uri)
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext !in SUPPORTED_EXTENSIONS) {
                throw IllegalArgumentException(context.getString(R.string.lut_import_unsupported_ext))
            }

            val dir = lutsDir
            val rawStem = displayName.substringBeforeLast('.')
                .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
                .replace("..", "_")
                .trim()
                .take(48)
                .ifBlank { "lut_${System.currentTimeMillis()}" }

            val tempFile = File(dir, ".tmp_${System.nanoTime()}.$ext")
            try {
                storage.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().buffered().use { output ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                } ?: throw IOException(context.getString(R.string.lut_import_invalid))

                if (tempFile.length() <= 0L || tempFile.length() > MAX_LUT_FILE_BYTES) {
                    throw IllegalArgumentException(context.getString(R.string.lut_import_invalid))
                }

                val parsed = Lut3dParser.parse(tempFile)

                var dest = File(dir, "$rawStem.$ext")
                var suffix = 2
                while (dest.exists()) {
                    dest = File(dir, "${rawStem}_$suffix.$ext")
                    suffix++
                }
                val canonDir = dir.canonicalPath + File.separator
                if (!dest.canonicalPath.startsWith(canonDir)) {
                    throw SecurityException("Refusing to write LUT outside luts directory")
                }

                if (!tempFile.renameTo(dest)) {
                    tempFile.copyTo(dest, overwrite = true)
                    tempFile.delete()
                }
                val canonPath = dest.canonicalPath
                tableCache[canonPath] = parsed
                val entry = LutEntryInfo(
                    id = dest.name,
                    displayName = parsed.title.ifBlank { rawStem },
                    formatBadge = ".$ext",
                    cubeSize = parsed.size,
                    filePath = canonPath,
                    isBuiltIn = false
                )
                metaCache[canonPath] = entry
                entry
            } finally {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    /**
     * Deletes a LUT strictly inside `filesDir/luts/` using a canonical path containment guard.
     */
    suspend fun deleteLut(idOrPath: String): Boolean = withContext(Dispatchers.IO) {
        val dir = lutsDir
        val canonDir = dir.canonicalPath + File.separator
        val candidate = if (idOrPath.contains(File.separatorChar) || idOrPath.contains('/')) {
            File(idOrPath)
        } else {
            File(dir, idOrPath)
        }
        val canonTarget = runCatching { candidate.canonicalFile }.getOrNull() ?: return@withContext false
        if (!canonTarget.path.startsWith(canonDir) || !canonTarget.isFile) {
            return@withContext false
        }
        val deleted = canonTarget.delete()
        if (deleted) {
            tableCache.remove(canonTarget.path)
            metaCache.remove(canonTarget.path)
            swatchCache.keys.filter { it.startsWith("${canonTarget.path}|") }.forEach { key ->
                swatchCache.remove(key)?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
            }
        }
        deleted
    }

    suspend fun loadTable(filePath: String?): Lut3dTable? = withContext(Dispatchers.IO) {
        if (filePath.isNullOrBlank()) return@withContext null
        val file = File(filePath)
        if (!file.isFile) return@withContext null
        val canon = runCatching { file.canonicalPath }.getOrNull() ?: return@withContext null
        tableCache[canon]?.let { return@withContext it }
        runCatching { Lut3dParser.parse(file) }.getOrNull()?.also { parsed ->
            tableCache[canon] = parsed
        }
    }

    /**
     * Renders a small live swatch bitmap for [lutFilePath] (or original when null), using
     * [sourceThumb] if supplied or a rich synthetic color/skin/sky gradient otherwise.
     */
    suspend fun renderSwatchPreview(
        sourceThumb: Bitmap?,
        lutFilePath: String?,
        swatchSizePx: Int = 88
    ): Bitmap = withContext(Dispatchers.Default) {
        val safeSize = swatchSizePx.coerceIn(40, 160)
        val cacheKey = if (sourceThumb == null) "${lutFilePath ?: "ORIG"}|syn|$safeSize" else null
        if (cacheKey != null) {
            swatchCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return@withContext it }
        }

        val base = if (sourceThumb != null && !sourceThumb.isRecycled) {
            val scale = safeSize.toFloat() / maxOf(sourceThumb.width, sourceThumb.height).coerceAtLeast(1)
            val tw = (sourceThumb.width * scale).toInt().coerceAtLeast(1)
            val th = (sourceThumb.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(sourceThumb, tw, th, true)
        } else {
            createSyntheticSwatchBase(safeSize)
        }

        val lut = loadTable(lutFilePath)
        val graded = if (lut == null) {
            base
        } else {
            try {
                Lut3dProcessor.applyTiled(base, lut, intensity = 1f, tileHeight = 64, preserveGainmap = false)
            } finally {
                if (base !== sourceThumb && !base.isRecycled) base.recycle()
            }
        }

        if (cacheKey != null) {
            swatchCache[cacheKey] = graded
        }
        graded
    }

    private fun createSyntheticSwatchBase(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(
                    Color.rgb(38, 92, 168),
                    Color.rgb(218, 168, 132),
                    Color.rgb(66, 132, 86),
                    Color.rgb(28, 32, 42)
                ),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), skyPaint)
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 190, 158)
        }
        canvas.drawCircle(size * 0.65f, size * 0.38f, size * 0.2f, accentPaint)
        return bmp
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            tableCache.clear()
            metaCache.clear()
            val iter = swatchCache.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                iter.remove()
                runCatching { if (!entry.value.isRecycled) entry.value.recycle() }
            }
        }
    }

    suspend fun exportCustomLutsJson(): com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray =
        withContext(Dispatchers.IO) {
            val dir = lutsDir
            val files = dir.listFiles { f ->
                f.isFile &&
                    f.extension.lowercase(Locale.US) in SUPPORTED_EXTENSIONS &&
                    f.nameWithoutExtension !in STARTER_PRESETS &&
                    f.length() in 1L..MAX_BACKUP_LUT_BYTES
            }.orEmpty().sortedBy { it.name.lowercase(Locale.US) }
            val entries = files.mapNotNull { file ->
                runCatching {
                    val content = file.readText(Charsets.UTF_8)
                    com.danielsapps.suite1337.core.remote.immich.ImmichJson.obj(
                        "fileName" to file.name,
                        "content" to content
                    )
                }.getOrNull()
            }
            com.danielsapps.suite1337.core.remote.immich.ImmichJson.arr(entries)
        }

    suspend fun importCustomLutsJson(
        array: com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray,
        merge: Boolean
    ): Int = withContext(Dispatchers.IO) {
        val dir = lutsDir
        val canonPrefix = dir.canonicalPath + File.separator
        if (!merge) {
            dir.listFiles { f ->
                f.isFile &&
                    f.extension.lowercase(Locale.US) in SUPPORTED_EXTENSIONS &&
                    f.nameWithoutExtension !in STARTER_PRESETS
            }.orEmpty().forEach { runCatching { it.delete() } }
            tableCache.clear()
            metaCache.clear()
        }
        var restored = 0
        for (obj in array.objects()) {
            val rawName = obj.nonBlankString("fileName") ?: continue
            val content = obj.nonBlankString("content") ?: continue
            val ext = rawName.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext !in SUPPORTED_EXTENSIONS) continue
            val safeStem = rawName.substringBeforeLast('.')
                .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
                .replace("..", "_")
                .trim()
                .take(48)
                .ifBlank { continue }
            if (safeStem in STARTER_PRESETS) continue
            val target = File(dir, "$safeStem.$ext")
            if (!target.canonicalPath.startsWith(canonPrefix)) continue
            val temp = File(dir, ".restore_${System.nanoTime()}.$ext")
            try {
                temp.writeText(content, Charsets.UTF_8)
                Lut3dParser.parse(temp)
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                metaCache.remove(target.canonicalPath)
                tableCache.remove(target.canonicalPath)
                restored++
            } catch (_: Throwable) {
                runCatching { temp.delete() }
            }
        }
        restored
    }

    companion object {
        const val LUTS_DIR_NAME = "luts"
        private const val STARTER_MARKER_NAME = ".starters_v1"
        private const val MAX_LUT_FILE_BYTES = 32L * 1024L * 1024L
        private const val MAX_BACKUP_LUT_BYTES = 2L * 1024L * 1024L
        val SUPPORTED_EXTENSIONS: Set<String> = setOf("cube", "3dl")
        private val STARTER_PRESETS = listOf(
            "cinematic_teal_orange",
            "warm_film_stock",
            "crisp_monochrome"
        )
    }
}
