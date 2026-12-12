package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read seam allowing [PremadeThumbDbSeeder] to inspect sidecars across Local, SMB, SFTP, FTPS, WebDAV, and SAF. */
interface PremadeSidecarReader {
    suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray?
    suspend fun listSubdirNames(relativeDirPath: String): List<String> = emptyList()
}

/** Local filesystem implementation of [PremadeSidecarReader]. */
class LocalPremadeSidecarReader(private val folder: File) : PremadeSidecarReader {
    override suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
        val target = File(folder, relativePath)
        if (!target.isFile || target.length() <= 0L || target.length() > maxBytes.toLong()) return@withContext null
        runCatching { target.readBytes() }.getOrNull()
    }

    override suspend fun listSubdirNames(relativeDirPath: String): List<String> = withContext(Dispatchers.IO) {
        val dir = File(folder, relativeDirPath)
        if (!dir.isDirectory) return@withContext emptyList()
        dir.list()?.toList().orEmpty()
    }
}

/** Seam for reading SQLite-magic (`"SQLite format 3\u0000"`) folder `thumbs.db` blob tables on Android. */
fun interface SqliteThumbTableReader {
    fun readThumbBlobs(dbBytes: ByteArray, knownFileNames: Set<String>): Map<String, ByteArray>
}

/** Seam normalizing extracted JPEG/PNG/WebP bytes to `<= 256px` WebP for `.1337thumbs.pack` v2. */
fun interface PremadeThumbNormalizer {
    fun normalize(rawImageBytes: ByteArray, maxEdgePx: Int): Pair<ByteArray, Pair<Int, Int>>?
}

data class SeedResult(
    val seededCount: Int,
    val fromThumbsDb: Int,
    val fromSynologyEaDir: Int,
    val fromQnapThumb: Int,
    val fromFolderThumbnails: Int,
    val fromSqliteDb: Int
)

/**
 * Automatically imports matching pre-made thumbnails from Windows `Thumbs.db`/`ehthumbs.db`,
 * Synology `@eaDir`, QNAP `.@__thumb`, `.thumbnails`/`.thumbs` (including freedesktop PNG
 * `Thumb::URI` tags), and SQLite `thumbs.db` databases into `.1337thumbs.pack` v2 BEFORE decoding
 * full source media.
 */
class PremadeThumbDbSeeder(
    private val packStore: UniversalFolderThumbPackStore,
    private val sqliteReader: SqliteThumbTableReader = SqliteThumbTableReader { _, _ -> emptyMap() },
    private val normalizer: PremadeThumbNormalizer = defaultNormalizer()
) {
    suspend fun seedFolder(
        folderKey: String,
        folderNodes: List<ExplorerNode>,
        hints: FolderAuxSidecarHints,
        sidecarReader: PremadeSidecarReader,
        packBackend: ThumbPackStorageBackend,
        alreadyIndexedNames: Set<String> = emptySet(),
        knownFileIdsHex: Map<String, String> = emptyMap(),
        maxEdgePx: Int = 256
    ): SeedResult = withContext(Dispatchers.IO) {
        if (folderNodes.isEmpty()) return@withContext SeedResult(0, 0, 0, 0, 0, 0)
        val missingByName = LinkedHashMap<String, ExplorerNode>()
        val missingByLower = HashMap<String, ExplorerNode>()
        folderNodes.forEach { node ->
            if (!node.isDirectory && node.name !in alreadyIndexedNames) {
                missingByName[node.name] = node
                missingByLower[node.name.lowercase(Locale.US)] = node
            }
        }
        if (missingByName.isEmpty()) return@withContext SeedResult(0, 0, 0, 0, 0, 0)

        val collected = LinkedHashMap<String, PackWriteItem>()
        var fromThumbsDb = 0
        var fromSyno = 0
        var fromQnap = 0
        var fromFolderThumbs = 0
        var fromSqlite = 0

        fun addSeeded(node: ExplorerNode, rawBytes: ByteArray): Boolean {
            if (node.name in collected || rawBytes.size < 32) return false
            val normalized = normalizer.normalize(rawBytes, maxEdgePx) ?: return false
            val (encoded, dims) = normalized
            val format = if (FolderThumbPackCodec.isWebpBytes(encoded)) ThumbPackFormatCode.WEBP
            else if (encoded.size >= 4 && (encoded[0].toInt() and 0xFF) == 0x89) ThumbPackFormatCode.PNG
            else ThumbPackFormatCode.JPEG
            collected[node.name] = PackWriteItem(
                fileName = node.name,
                sourceSizeBytes = node.sizeBytes,
                sourceModifiedMs = node.lastModifiedMs,
                width = dims.first.coerceIn(1, 4096),
                height = dims.second.coerceIn(1, 4096),
                format = format,
                encodedBytes = encoded
            )
            return true
        }

        // 1. Windows Thumbs.db / ehthumbs.db (OLE2 MS-CFB or SQLite-magic DB)
        val dbCandidates = buildList {
            if (hints.hasWindowsThumbsDb) add("Thumbs.db")
            if (hints.hasWindowsEhThumbsDb) add("ehthumbs.db")
            if (hints.hasWindowsEhThumbsVistaDb) add("ehthumbs_vista.db")
            if (hints.hasWindowsThumbsDb) add("thumbs.db")
        }.distinct()
        for (dbName in dbCandidates) {
            if (missingByName.keys.all { it in collected }) break
            val bytes = tryRead(sidecarReader, dbName, MAX_DB_FILE_BYTES) ?: continue
            if (Ole2CompoundFileReader.isOle2CompoundFile(bytes)) {
                val extracted = Ole2CompoundFileReader.extractThumbsDbEntries(bytes, knownFileIdsHex)
                extracted.byFileName.values.forEach { entry ->
                    val node = missingByName[entry.fileName] ?: missingByLower[entry.fileName.lowercase(Locale.US)] ?: return@forEach
                    if (entry.fileTimeMs != null && node.lastModifiedMs > 0L &&
                        abs(entry.fileTimeMs - node.lastModifiedMs) > THUMBS_DB_FRESHNESS_TOLERANCE_MS
                    ) {
                        return@forEach
                    }
                    if (addSeeded(node, entry.imageBytes)) fromThumbsDb++
                }
            } else if (isSqliteDatabase(bytes)) {
                val blobs = runCatching { sqliteReader.readThumbBlobs(bytes, missingByName.keys) }.getOrDefault(emptyMap())
                blobs.forEach { (name, blob) ->
                    val node = missingByName[name] ?: missingByLower[name.lowercase(Locale.US)] ?: return@forEach
                    if (addSeeded(node, blob)) fromSqlite++
                }
            }
        }

        // 2. Synology @eaDir/<fileName>/SYNOPHOTO_THUMB_XL.jpg (_M / _B fallback)
        if (hints.hasSynologyEaDir && missingByName.keys.any { it !in collected }) {
            for (node in missingByName.values) {
                if (node.name in collected) continue
                for (suffix in SYNOLOGY_THUMB_CANDIDATES) {
                    val bytes = tryRead(sidecarReader, "@eaDir/${node.name}/$suffix", MAX_SINGLE_THUMB_BYTES)
                    if (bytes != null && addSeeded(node, bytes)) {
                        fromSyno++
                        break
                    }
                }
            }
        }

        // 3. QNAP .@__thumb/s800<fileName> (default<fileName> fallback)
        if (hints.hasQnapThumbDir && missingByName.keys.any { it !in collected }) {
            for (node in missingByName.values) {
                if (node.name in collected) continue
                for (prefix in QNAP_THUMB_PREFIXES) {
                    val bytes = tryRead(sidecarReader, ".@__thumb/$prefix${node.name}", MAX_SINGLE_THUMB_BYTES)
                    if (bytes != null && addSeeded(node, bytes)) {
                        fromQnap++
                        break
                    }
                }
            }
        }

        // 4. Folder .thumbnails / .thumbs (direct filename match + freedesktop PNG Thumb::URI)
        val thumbDirNames = buildList {
            if (hints.hasThumbnailsDir) add(".thumbnails")
            if (hints.hasThumbsDir) add(".thumbs")
        }
        for (dirName in thumbDirNames) {
            if (missingByName.keys.all { it in collected }) break
            val subEntries = runCatching { sidecarReader.listSubdirNames(dirName) }.getOrDefault(emptyList())
            val lowerSub = subEntries.associateBy { it.lowercase(Locale.US) }
            for (node in missingByName.values) {
                if (node.name in collected) continue
                val stem = ExplorerPathUtils.splitStemAndExtension(node.name, isDirectory = false).first
                val directMatch = DIRECT_THUMB_EXTS.firstNotNullOfOrNull { ext ->
                    lowerSub["${node.name}.$ext".lowercase(Locale.US)]
                        ?: lowerSub["$stem.$ext".lowercase(Locale.US)]
                }
                if (directMatch != null) {
                    val bytes = tryRead(sidecarReader, "$dirName/$directMatch", MAX_SINGLE_THUMB_BYTES)
                    if (bytes != null && addSeeded(node, bytes)) {
                        fromFolderThumbs++
                        continue
                    }
                }
            }
            // Freedesktop PNG Thumb::URI check for remaining unmatched PNG entries
            if (missingByName.keys.any { it !in collected }) {
                for (entryName in subEntries.filter { it.endsWith(".png", ignoreCase = true) }.take(MAX_FREEDESKTOP_PNG_SCAN)) {
                    val pngBytes = tryRead(sidecarReader, "$dirName/$entryName", MAX_SINGLE_THUMB_BYTES) ?: continue
                    val thumbUri = extractFreedesktopThumbUri(pngBytes) ?: continue
                    val leafName = runCatching {
                        URI(thumbUri).path?.substringAfterLast('/')
                    }.getOrNull() ?: thumbUri.substringAfterLast('/')
                    val node = missingByName[leafName] ?: missingByLower[leafName.lowercase(Locale.US)] ?: continue
                    if (addSeeded(node, pngBytes)) fromFolderThumbs++
                }
            }
        }

        if (collected.isNotEmpty()) {
            packStore.appendBatch(folderKey, packBackend, collected.values.toList())
        }
        SeedResult(
            seededCount = collected.size,
            fromThumbsDb = fromThumbsDb,
            fromSynologyEaDir = fromSyno,
            fromQnapThumb = fromQnap,
            fromFolderThumbnails = fromFolderThumbs,
            fromSqliteDb = fromSqlite
        )
    }

    private suspend fun tryRead(reader: PremadeSidecarReader, relPath: String, maxBytes: Int): ByteArray? =
        try {
            reader.readBoundedFile(relPath, maxBytes)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

    companion object {
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
        private val SYNOLOGY_THUMB_CANDIDATES = listOf(
            "SYNOPHOTO_THUMB_XL.jpg",
            "SYNOPHOTO_THUMB_M.jpg",
            "SYNOPHOTO_THUMB_B.jpg"
        )
        private val QNAP_THUMB_PREFIXES = listOf("s800", "default")
        private val DIRECT_THUMB_EXTS = listOf("webp", "jpg", "jpeg", "png")
        private const val MAX_DB_FILE_BYTES = 32 * 1024 * 1024
        private const val MAX_SINGLE_THUMB_BYTES = 2 * 1024 * 1024
        private const val MAX_FREEDESKTOP_PNG_SCAN = 256
        private const val THUMBS_DB_FRESHNESS_TOLERANCE_MS = 60_000L

        fun isSqliteDatabase(bytes: ByteArray): Boolean {
            if (bytes.size < SQLITE_MAGIC.size) return false
            for (i in SQLITE_MAGIC.indices) if (bytes[i] != SQLITE_MAGIC[i]) return false
            return true
        }

        /** Parses PNG `tEXt` chunk keyword `Thumb::URI` without loading Android bitmap decoders. */
        fun extractFreedesktopThumbUri(pngBytes: ByteArray): String? {
            if (pngBytes.size < 33) return null
            if ((pngBytes[0].toInt() and 0xFF) != 0x89 || (pngBytes[1].toInt() and 0xFF) != 0x50) return null
            var pos = 8
            while (pos + 12 <= pngBytes.size) {
                val len = ((pngBytes[pos].toInt() and 0xFF) shl 24) or
                    ((pngBytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((pngBytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (pngBytes[pos + 3].toInt() and 0xFF)
                val type = String(pngBytes, pos + 4, 4, StandardCharsets.US_ASCII)
                val dataStart = pos + 8
                val dataEnd = dataStart + len
                if (len < 0 || dataEnd + 4 > pngBytes.size) break
                if (type == "tEXt") {
                    val nul = (dataStart until dataEnd).firstOrNull { pngBytes[it].toInt() == 0 }
                    if (nul != null) {
                        val key = String(pngBytes, dataStart, nul - dataStart, StandardCharsets.ISO_8859_1)
                        if (key == "Thumb::URI") {
                            return String(pngBytes, nul + 1, dataEnd - (nul + 1), StandardCharsets.ISO_8859_1)
                        }
                    }
                }
                if (type == "IEND") break
                pos = dataEnd + 4
            }
            return null
        }

        fun defaultNormalizer(): PremadeThumbNormalizer = PremadeThumbNormalizer { raw, maxEdgePx ->
            val dims = FolderThumbPackCodec.parseImageDimensions(raw)
            if (FolderThumbPackCodec.isWebpBytes(raw) && dims != null && dims.first <= maxEdgePx && dims.second <= maxEdgePx) {
                return@PremadeThumbNormalizer raw to dims
            }
            // Fallback safe passthrough when Android BitmapFactory isn't available (pure-JVM tests)
            val fallbackDims = dims ?: (256 to 256)
            raw to fallbackDims
        }
    }
}
