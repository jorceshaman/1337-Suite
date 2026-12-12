package com.danielsapps.suite1337.ui.explorer.viewers.comic

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.archive.ArchiveEntryInfo
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSessionPasswordStore
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.data.local.PdfContentHasher
import com.danielsapps.suite1337.core.music.podcasts.PodcastXmlPullParserSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ComicReadingMode {
    LEFT_TO_RIGHT,
    MANGA_RTL,
    DOUBLE_PAGE_SPREAD,
    WEBTOON_VERTICAL;

    companion object {
        fun fromStored(raw: String?): ComicReadingMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LEFT_TO_RIGHT
    }
}

data class ComicInfoMetadata(
    val series: String = "",
    val title: String = "",
    val number: String = "",
    val writer: String = "",
    val penciller: String = "",
    val publisher: String = "",
    val year: String = "",
    val summary: String = ""
) {
    val hasAnyField: Boolean
        get() = listOf(series, title, number, writer, penciller, publisher, year, summary)
            .any { it.isNotBlank() }
}

/**
 * Pure-Kotlin natural numeric sorting for comic archive image entries and `ComicInfo.xml` parsing.
 */
object ComicArchiveHelpers {

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "jxl")
    private val TOKEN_REGEX = Regex("""(\d+)|(\D+)""")

    fun isComicImageEntry(entryPath: String): Boolean {
        val clean = entryPath.trim()
        if (clean.isEmpty() || clean.endsWith("/")) return false
        if (clean.contains("__MACOSX/", ignoreCase = true)) return false
        val name = clean.substringAfterLast('/')
        if (name.startsWith(".")) return false
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in IMAGE_EXTENSIONS
    }

    fun sortEntriesNaturally(entryPaths: List<String>): List<String> =
        entryPaths.filter(::isComicImageEntry).sortedWith(::compareNaturalPaths)

    fun compareNaturalPaths(a: String, b: String): Int {
        val ta = TOKEN_REGEX.findAll(a.lowercase(Locale.US)).map { it.value }.toList()
        val tb = TOKEN_REGEX.findAll(b.lowercase(Locale.US)).map { it.value }.toList()
        val n = min(ta.size, tb.size)
        for (i in 0 until n) {
            val sa = ta[i]
            val sb = tb[i]
            val aDigits = sa.first().isDigit()
            val bDigits = sb.first().isDigit()
            val cmp = if (aDigits && bDigits) {
                val na = sa.trimStart('0').ifEmpty { "0" }
                val nb = sb.trimStart('0').ifEmpty { "0" }
                if (na.length != nb.length) na.length.compareTo(nb.length) else na.compareTo(nb)
            } else {
                sa.compareTo(sb)
            }
            if (cmp != 0) return cmp
        }
        return ta.size.compareTo(tb.size)
    }

    fun parseComicInfoXml(xml: String): ComicInfoMetadata {
        return runCatching {
            val parser = PodcastXmlPullParserSupport.newPullParser(xml)
            var event = parser.eventType
            var activeTag: String? = null
            val buf = StringBuilder()
            var series = ""; var title = ""; var number = ""; var writer = ""
            var penciller = ""; var publisher = ""; var year = ""; var summary = ""

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        activeTag = parser.name?.lowercase(Locale.US)
                        buf.setLength(0)
                    }
                    XmlPullParser.TEXT -> {
                        if (activeTag != null) buf.append(parser.text.orEmpty())
                    }
                    XmlPullParser.END_TAG -> {
                        val txt = buf.toString().trim()
                        when (activeTag) {
                            "series" -> series = txt
                            "title" -> title = txt
                            "number" -> number = txt
                            "writer" -> writer = txt
                            "penciller" -> penciller = txt
                            "publisher" -> publisher = txt
                            "year" -> year = txt
                            "summary" -> summary = txt
                        }
                        activeTag = null
                        buf.setLength(0)
                    }
                }
                event = parser.next()
            }
            ComicInfoMetadata(series, title, number, writer, penciller, publisher, year, summary)
        }.getOrDefault(ComicInfoMetadata())
    }
}

/**
 * Pure-Kotlin border-whitespace / solid-margin crop detector tested directly under JVM JUnit.
 */
object ComicWhitespaceTrimmer {

    data class CropBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left + 1).coerceAtLeast(1)
        val height: Int get() = (bottom - top + 1).coerceAtLeast(1)
        fun isFull(fullW: Int, fullH: Int): Boolean =
            left <= 2 && top <= 2 && right >= fullW - 3 && bottom >= fullH - 3
    }

    fun detectCropBounds(argb: IntArray, width: Int, height: Int, tolerance: Int = 22): CropBounds {
        if (width < 16 || height < 16 || argb.size < width * height) {
            return CropBounds(0, 0, max(0, width - 1), max(0, height - 1))
        }
        // Sample border pixels to find dominant uniform background (white paper or dark/black margin)
        val borderLumas = ArrayList<Int>(width * 2 + height * 2)
        for (x in 0 until width step 4) {
            borderLumas.add(luma(argb[x]))
            borderLumas.add(luma(argb[(height - 1) * width + x]))
        }
        for (y in 0 until height step 4) {
            borderLumas.add(luma(argb[y * width]))
            borderLumas.add(luma(argb[y * width + (width - 1)]))
        }
        val bgLuma = borderLumas.sorted().let { if (it.isEmpty()) 255 else it[it.size / 2] }
        val maxMarginX = (width * 0.24f).toInt()
        val maxMarginY = (height * 0.24f).toInt()
        val nonBgThreshold = 0.015f

        fun isRowMargin(y: Int): Boolean {
            var nonBg = 0
            var sampled = 0
            val row = y * width
            for (x in 0 until width step 2) {
                sampled++
                if (abs(luma(argb[row + x]) - bgLuma) > tolerance) nonBg++
            }
            return (nonBg.toFloat() / max(1, sampled)) < nonBgThreshold
        }

        fun isColMargin(x: Int): Boolean {
            var nonBg = 0
            var sampled = 0
            for (y in 0 until height step 2) {
                sampled++
                if (abs(luma(argb[y * width + x]) - bgLuma) > tolerance) nonBg++
            }
            return (nonBg.toFloat() / max(1, sampled)) < nonBgThreshold
        }

        var top = 0
        while (top < maxMarginY && isRowMargin(top)) top++
        var bottom = height - 1
        while (bottom > height - 1 - maxMarginY && isRowMargin(bottom)) bottom--
        var left = 0
        while (left < maxMarginX && isColMargin(left)) left++
        var right = width - 1
        while (right > width - 1 - maxMarginX && isColMargin(right)) right--

        if (right - left < width / 2 || bottom - top < height / 2) {
            return CropBounds(0, 0, width - 1, height - 1)
        }
        return CropBounds(left, top, right, bottom)
    }

    private fun luma(px: Int): Int {
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        return (r * 77 + g * 150 + b * 29) ushr 8
    }
}

/**
 * Thin closeable comic archive abstraction enabling pure-JVM unit tests of [ComicPageWindowCore].
 */
internal interface CloseableComicSource : Closeable {
    suspend fun listEntries(passwordSessionKey: String?): List<ArchiveEntryInfo>
    suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray
}

/**
 * Pure-Kotlin lifecycle core for comic/manga archive sessions:
 * - Stores passwords under `"comic_session_<uuid>"` instead of `"job_pwd_..."` so
 *   `ArchiveManager.listEntries` never wipes the session password before page reads.
 * - Cleans up password & staged archive immediately if [open] fails or cancels.
 * - Maintains strictly the `[currentIndex - 1 .. currentIndex + 3]` 5-page lookahead window.
 * - Guards deferred [close] with a closing flag + session epoch so queued decodes fail fast
 *   and stale deferred closes never clobber a subsequent [open].
 */
internal class ComicPageWindowCore<B : Any>(
    private val passwordStore: ArchiveSessionPasswordStore,
    private val isValid: (B) -> Boolean = { true },
    private val disposePage: (B) -> Unit = {},
    private val decodeBytes: (bytes: ByteArray, trimWhitespace: Boolean, maxEdgePx: Int) -> B?,
    private val parseComicInfo: (xml: String) -> ComicInfoMetadata = ComicArchiveHelpers::parseComicInfoXml,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val closeScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
) : Closeable {

    private val mutex = Mutex()
    private val epochLock = Any()

    @Volatile
    private var sessionEpoch: Long = 0L

    @Volatile
    private var closingOrClosed: Boolean = true

    private val decodedWindow = LinkedHashMap<String, B>()
    private var activeSource: CloseableComicSource? = null
    private var passwordKey: String? = null

    var pageEntries: List<String> = emptyList()
        private set

    var metadata: ComicInfoMetadata = ComicInfoMetadata()
        private set

    val pageCount: Int
        get() = pageEntries.size

    val activePasswordKey: String?
        get() = passwordKey

    suspend fun open(
        passwordChars: CharArray?,
        sourceFactory: suspend () -> CloseableComicSource
    ) = mutex.withLock {
        withContext(ioDispatcher) {
            closeLocked()
            val newEpoch = synchronized(epochLock) {
                sessionEpoch += 1L
                sessionEpoch
            }
            var createdSource: CloseableComicSource? = null
            var createdPwdKey: String? = null
            try {
                createdSource = sourceFactory()
                if (passwordChars != null && passwordChars.isNotEmpty()) {
                    // Use a session-scoped prefix (not "job_pwd_") so ArchiveManager.listEntries
                    // does not wipe the password before ComicInfo.xml and page reads run.
                    val key = "comic_session_${UUID.randomUUID()}"
                    passwordStore.putPassword(key, passwordChars)
                    createdPwdKey = key
                }
                val allEntries = createdSource.listEntries(createdPwdKey)
                val sortedPages = ComicArchiveHelpers.sortEntriesNaturally(
                    allEntries.filter { !it.isDirectory }.map { it.entryPath }
                )
                val infoEntry = allEntries.firstOrNull {
                    !it.isDirectory && it.name.equals("ComicInfo.xml", ignoreCase = true)
                }
                val parsedInfo = if (infoEntry != null) {
                    try {
                        val xml = createdSource.readEntryBytes(infoEntry.entryPath, createdPwdKey)
                            .toString(StandardCharsets.UTF_8)
                        parseComicInfo(xml)
                    } catch (auth: com.danielsapps.suite1337.core.explorer.archive.ArchivePasswordRequiredException) {
                        throw auth
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        ComicInfoMetadata()
                    }
                } else {
                    ComicInfoMetadata()
                }
                if (synchronized(epochLock) { sessionEpoch != newEpoch }) {
                    throw CancellationException("Comic session superseded during open.")
                }
                activeSource = createdSource
                passwordKey = createdPwdKey
                pageEntries = sortedPages
                metadata = parsedInfo
                closingOrClosed = false
            } catch (t: Throwable) {
                createdPwdKey?.let { passwordStore.removePassword(it) }
                runCatching { createdSource?.close() }
                pageEntries = emptyList()
                metadata = ComicInfoMetadata()
                throw t
            }
        }
    }

    suspend fun getPage(
        pageIndex: Int,
        trimWhitespace: Boolean,
        maxEdgePx: Int = 1800
    ): B? = mutex.withLock {
        withContext(ioDispatcher) {
            if (closingOrClosed) return@withContext null
            val source = activeSource ?: return@withContext null
            if (pageIndex !in pageEntries.indices) return@withContext null
            val cacheKey = "${pageIndex}_$trimWhitespace"
            synchronized(decodedWindow) { decodedWindow[cacheKey] }?.let { cached ->
                if (isValid(cached)) return@withContext cached
            }
            val startEpoch = sessionEpoch
            val bytes = source.readEntryBytes(pageEntries[pageIndex], passwordKey)
            val decoded = decodeBytes(bytes, trimWhitespace, maxEdgePx) ?: return@withContext null
            if (closingOrClosed || sessionEpoch != startEpoch) {
                disposePage(decoded)
                return@withContext null
            }
            synchronized(decodedWindow) { decodedWindow[cacheKey] = decoded }
            decoded
        }
    }

    /**
     * Keeps strictly pages `[currentIndex - 1 .. currentIndex + 3]` (3-page lookahead) resident in RAM.
     */
    suspend fun updateLookaheadWindow(
        currentIndex: Int,
        trimWhitespace: Boolean,
        maxEdgePx: Int = 1800
    ) = mutex.withLock {
        withContext(ioDispatcher) {
            if (closingOrClosed || pageEntries.isEmpty()) return@withContext
            val source = activeSource ?: return@withContext
            val startEpoch = sessionEpoch
            val keepRange = (currentIndex - 1).coerceAtLeast(0)..(currentIndex + 3).coerceAtMost(pageEntries.lastIndex)
            val keepKeys = keepRange.map { "${it}_$trimWhitespace" }.toSet()

            // decodedWindow is also touched from the main thread (onTrimMemory/close), so every access is locked.
            val evicted = synchronized(decodedWindow) {
                decodedWindow.keys.filter { it !in keepKeys }.mapNotNull { decodedWindow.remove(it) }
            }
            evicted.forEach(disposePage)

            for (idx in keepRange) {
                currentCoroutineContext().ensureActive()
                if (closingOrClosed || sessionEpoch != startEpoch) return@withContext
                val key = "${idx}_$trimWhitespace"
                val alreadyResident = synchronized(decodedWindow) {
                    decodedWindow[key]?.let(isValid) == true
                }
                if (alreadyResident) continue
                try {
                    val bytes = source.readEntryBytes(pageEntries[idx], passwordKey)
                    val decoded = decodeBytes(bytes, trimWhitespace, maxEdgePx) ?: continue
                    if (closingOrClosed || sessionEpoch != startEpoch) {
                        disposePage(decoded)
                        return@withContext
                    }
                    synchronized(decodedWindow) { decodedWindow[key] = decoded }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort lookahead decode for corrupt/unreadable single page.
                }
            }
        }
    }

    fun onTrimMemory(level: Int, retainPageIndices: Set<Int> = emptySet()) {
        if (level >= TRIM_MEMORY_UI_HIDDEN_LEVEL) {
            val retained = HashSet<B>()
            val toDispose = ArrayList<B>()
            synchronized(decodedWindow) {
                decodedWindow.entries.forEach { (key, page) ->
                    val idx = key.substringBefore('_').toIntOrNull()
                    if (idx != null && idx in retainPageIndices) {
                        retained.add(page)
                    }
                }
                val iterator = decodedWindow.entries.iterator()
                while (iterator.hasNext()) {
                    val (key, page) = iterator.next()
                    val idx = key.substringBefore('_').toIntOrNull()
                    if (idx == null || idx !in retainPageIndices) {
                        iterator.remove()
                        if (page !in retained) {
                            toDispose.add(page)
                        }
                    }
                }
            }
            toDispose.forEach(disposePage)
        }
    }

    fun cachedKeysSnapshot(): Set<String> = synchronized(decodedWindow) { LinkedHashSet(decodedWindow.keys) }

    override fun close() {
        val targetEpoch = synchronized(epochLock) {
            closingOrClosed = true
            sessionEpoch += 1L
            sessionEpoch
        }
        if (mutex.tryLock()) {
            try {
                closeLocked(expectedEpoch = targetEpoch)
            } finally {
                mutex.unlock()
            }
        } else {
            closeScope.launch {
                mutex.withLock {
                    closeLocked(expectedEpoch = targetEpoch)
                }
            }
        }
    }

    private fun closeLocked(expectedEpoch: Long? = null) {
        if (expectedEpoch != null && synchronized(epochLock) { sessionEpoch != expectedEpoch }) {
            return
        }
        closingOrClosed = true
        val list = synchronized(decodedWindow) {
            decodedWindow.values.toList().also { decodedWindow.clear() }
        }
        list.forEach(disposePage)
        passwordKey?.let { passwordStore.removePassword(it) }
        passwordKey = null
        pageEntries = emptyList()
        metadata = ComicInfoMetadata()
        runCatching { activeSource?.close() }
        activeSource = null
    }

    companion object {
        const val TRIM_MEMORY_UI_HIDDEN_LEVEL = 20
    }
}

/**
 * Streaming comic/manga archive session backed by [ArchiveManager] (`.cbz`, `.cbr`, `.cb7`, `.cbt`).
 * Maintains strictly a bounded **3-page lookahead** bitmap window (`[current - 1 .. current + 3]`,
 * at most 5 active bitmaps) and evicts immediately on [onTrimMemory] or [close].
 */
class ComicArchiveSession(
    private val context: Context,
    private val archiveManager: ArchiveManager,
    private val mountRegistry: MountRegistry? = null
) : Closeable {

    private val core = ComicPageWindowCore<Bitmap>(
        passwordStore = archiveManager.passwordStore,
        isValid = { bmp -> !bmp.isRecycled },
        disposePage = { bmp -> if (!bmp.isRecycled) bmp.recycle() },
        decodeBytes = ::decodeBitmapBytes
    )

    val pageEntries: List<String>
        get() = core.pageEntries

    var displayName: String = "Comic.cbz"
        private set

    var docContentHash: String = ""
        private set

    val metadata: ComicInfoMetadata
        get() = core.metadata

    val pageCount: Int
        get() = core.pageCount

    suspend fun open(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileName: String?,
        passwordChars: CharArray? = null
    ) {
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Comic.cbz"
        displayName = resolvedName
        docContentHash = ""

        core.open(passwordChars) {
            var stagedDir: File? = null
            try {
                // Support loose image folders (local or ExplorerFileSystem directory) seamlessly.
                val localDir = path?.takeIf { mountId.isNullOrBlank() || mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
                    ?.let { File(ExplorerPathUtils.normalizePath(it)) }
                    ?.takeIf { it.isDirectory }
                    ?: uri?.takeIf { it.scheme.equals("file", true) && !it.path.isNullOrBlank() }
                        ?.let { File(it.path!!) }
                        ?.takeIf { it.isDirectory }
                if (localDir != null) {
                    val files = localDir.listFiles()?.filter { it.isFile }.orEmpty()
                    docContentHash = PdfContentHasher.hashManifest(files.map { it.name to it.length() })
                    return@open LocalDirectoryComicSource(localDir)
                }
                if (!mountId.isNullOrBlank() && !path.isNullOrBlank() && mountRegistry != null) {
                    val fs = mountRegistry.getFileSystem(mountId)
                    val node = runCatching { fs?.stat(path) }.getOrNull()
                    if (fs != null && node?.isDirectory == true) {
                        val children = runCatching { fs.listDirectory(path, includeHidden = false) }.getOrDefault(emptyList())
                        docContentHash = PdfContentHasher.hashManifest(children.map { it.name to it.sizeBytes })
                        return@open MountDirectoryComicSource(fs, path, children)
                    }
                }

                val (effectiveMountId, effectivePath, effectiveArchiveName) = when {
                    !mountId.isNullOrBlank() && !path.isNullOrBlank() ->
                        Triple(mountId, path, resolvedName)
                    uri != null -> {
                        if (uri.scheme.equals("file", true) && !uri.path.isNullOrBlank() && File(uri.path!!).isFile) {
                            Triple(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, uri.path!!, resolvedName)
                        } else {
                            val hash = uri.toString().hashCode().toUInt().toString(16)
                            val dir = File(File(context.cacheDir, "explorer_staging"), "comic_$hash").apply {
                                deleteRecursively()
                                mkdirs()
                            }
                            stagedDir = dir
                            val safeName = resolvedName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                                .ifBlank { "comic.cbz" }
                            val target = File(dir, safeName)
                            val input = context.contentResolver.openInputStream(uri)
                                ?: throw IOException("Unable to open comic archive stream.")
                            input.use { s ->
                                val buffer = ByteArray(64 * 1024)
                                FileOutputStream(target).use { out ->
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val read = s.read(buffer)
                                        if (read < 0) break
                                        out.write(buffer, 0, read)
                                    }
                                    out.flush()
                                }
                            }
                            Triple(MountRegistry.PRIMARY_LOCAL_MOUNT_ID, target.absolutePath, safeName)
                        }
                    }
                    else -> throw IOException("No comic archive provided.")
                }
                val hashFile = if (effectiveMountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID) {
                    File(ExplorerPathUtils.normalizePath(effectivePath))
                } else null
                docContentHash = if (hashFile != null && hashFile.isFile) {
                    PdfContentHasher.hashFileFast(hashFile)
                } else {
                    PdfContentHasher.hashStringFallback("$effectiveMountId:$effectivePath:$effectiveArchiveName")
                }
                ArchiveManagerComicSource(
                    archiveManager = archiveManager,
                    mountId = effectiveMountId,
                    archivePath = effectivePath,
                    archiveName = effectiveArchiveName,
                    stagedDir = stagedDir
                )
            } catch (t: Throwable) {
                runCatching { stagedDir?.deleteRecursively() }
                throw t
            }
        }
    }

    suspend fun getPageBitmap(
        pageIndex: Int,
        trimWhitespace: Boolean,
        maxEdgePx: Int = 1800
    ): Bitmap? = core.getPage(pageIndex, trimWhitespace, maxEdgePx)

    /**
     * Keeps strictly pages `[currentIndex - 1 .. currentIndex + 3]` (3-page lookahead) resident in RAM.
     */
    suspend fun updateLookaheadWindow(
        currentIndex: Int,
        trimWhitespace: Boolean,
        maxEdgePx: Int = 1800
    ) {
        core.updateLookaheadWindow(currentIndex, trimWhitespace, maxEdgePx)
    }

    fun onTrimMemory(level: Int, retainPageIndices: Set<Int> = emptySet()) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            core.onTrimMemory(level, retainPageIndices)
        }
    }

    override fun close() {
        core.close()
    }

    private fun decodeBitmapBytes(
        bytes: ByteArray,
        trimWhitespace: Boolean,
        maxEdgePx: Int
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null

        if (max(bmp.width, bmp.height) > maxEdgePx) {
            val scale = maxEdgePx.toFloat() / max(bmp.width, bmp.height).toFloat()
            val scaled = Bitmap.createScaledBitmap(
                bmp,
                (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        if (!trimWhitespace) return bmp

        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val crop = ComicWhitespaceTrimmer.detectCropBounds(pixels, bmp.width, bmp.height)
        if (crop.isFull(bmp.width, bmp.height)) return bmp

        val cropped = Bitmap.createBitmap(bmp, crop.left, crop.top, crop.width, crop.height)
        if (cropped !== bmp) bmp.recycle()
        return cropped
    }

    private class ArchiveManagerComicSource(
        private val archiveManager: ArchiveManager,
        private val mountId: String,
        private val archivePath: String,
        private val archiveName: String,
        private val stagedDir: File?
    ) : CloseableComicSource {
        override suspend fun listEntries(passwordSessionKey: String?): List<ArchiveEntryInfo> =
            archiveManager.listEntries(
                mountId = mountId,
                archivePath = archivePath,
                archiveName = archiveName,
                passwordSessionKey = passwordSessionKey
            )

        override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray =
            archiveManager.openEntryInputStream(
                mountId = mountId,
                archivePath = archivePath,
                archiveName = archiveName,
                entryPath = entryPath,
                passwordSessionKey = passwordSessionKey
            ).use { it.readBytes() }

        override fun close() {
            runCatching { stagedDir?.deleteRecursively() }
        }
    }

    private class LocalDirectoryComicSource(
        private val dir: File
    ) : CloseableComicSource {
        override suspend fun listEntries(passwordSessionKey: String?): List<ArchiveEntryInfo> =
            dir.listFiles()?.filter { it.isFile }?.map { f ->
                ArchiveEntryInfo(
                    entryPath = f.name,
                    name = f.name,
                    isDirectory = false,
                    uncompressedSizeBytes = f.length(),
                    compressedSizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
            }.orEmpty()

        override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray =
            File(dir, entryPath).readBytes()

        override fun close() = Unit
    }

    private class MountDirectoryComicSource(
        private val fs: com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem,
        private val dirPath: String,
        private val children: List<com.danielsapps.suite1337.core.explorer.fs.ExplorerNode>
    ) : CloseableComicSource {
        override suspend fun listEntries(passwordSessionKey: String?): List<ArchiveEntryInfo> =
            children.filter { !it.isDirectory }.map { n ->
                ArchiveEntryInfo(
                    entryPath = n.path,
                    name = n.name,
                    isDirectory = false,
                    uncompressedSizeBytes = n.sizeBytes,
                    compressedSizeBytes = n.sizeBytes,
                    lastModifiedMs = n.lastModifiedMs
                )
            }

        override suspend fun readEntryBytes(entryPath: String, passwordSessionKey: String?): ByteArray =
            fs.openInputStream(entryPath).use { it.readBytes() }

        override fun close() = Unit
    }
}
