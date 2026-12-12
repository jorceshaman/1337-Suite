package com.danielsapps.suite1337.core.remote.smb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Opt-in per-folder `.1337thumbs.pack` indexed binary thumbnail pack cache for SMB shares.
 *
 * Binary format (`1337TPK1` v1, big-endian):
 * - Header (24 bytes):
 *   - 8B ASCII magic `"1337TPK1"`
 *   - 4B version (`1`)
 *   - 4B entryCount
 *   - 8B generatedAtMs
 * - Index table (`entryCount` records):
 *   - 2B `nameByteLen` (unsigned short) + UTF-8 `fileName`
 *   - 8B `sourceSizeBytes`
 *   - 8B `sourceLastModifiedMs`
 *   - 4B `payloadOffset` (relative to start of blob payload region)
 *   - 4B `payloadLength`
 *   - 4B `crc32` (signed int bitwise CRC32 of `payloadSlice`)
 *   - 2B `width`
 *   - 2B `height`
 *   - 1B `formatCode` (`0 = WEBP`, `1 = JPEG`, `2 = PNG`)
 * - Payload blob: concatenated encoded thumbnail bytes.
 *
 * Thread safety & coalescing:
 * - Concurrent thumbnail lookups in the same folder synchronize on a per-folder [Mutex] so an
 *   entire 1,000+ file media directory fetches `.1337thumbs.pack` in **one** sequential read and
 *   serves subsequent items straight from memory.
 * - Read path prefers an existing `.1337thumbs.pack` on the SMB share; if the share copy is missing,
 *   unreadable, or share writes fail because the share is read-only, falls back cleanly to local
 *   cache storage under [cacheDir].
 */
class SmbThumbnailPackCache(
    private val cacheDir: File,
    private val configDir: File = cacheDir,
    private val maxInMemoryPacks: Int = 16,
    private val maxPackSizeBytes: Int = MAX_PACK_SIZE_BYTES,
    private val negativeCacheTtlMs: Long = DEFAULT_NEGATIVE_CACHE_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    constructor(context: Context?) : this(
        cacheDir = if (context != null) {
            File(context.cacheDir, "smb_thumb_packs")
        } else {
            File(System.getProperty("java.io.tmpdir", "."), "suite1337_smb_thumb_packs")
        },
        configDir = if (context != null) {
            File(context.filesDir, "smb_thumb_packs")
        } else {
            File(System.getProperty("java.io.tmpdir", "."), "suite1337_smb_thumb_packs_cfg")
        }
    )

    enum class ThumbFormat(val code: Byte, val mimeType: String) {
        WEBP(0, "image/webp"),
        JPEG(1, "image/jpeg"),
        PNG(2, "image/png");

        companion object {
            fun fromCode(code: Byte): ThumbFormat =
                entries.firstOrNull { it.code == code } ?: JPEG
        }
    }

    enum class PackSource {
        MEMORY,
        SHARE,
        LOCAL_FALLBACK
    }

    data class ThumbEntry(
        val fileName: String,
        val sourceSizeBytes: Long,
        val sourceLastModifiedMs: Long,
        val width: Int,
        val height: Int,
        val format: ThumbFormat,
        val encodedBytes: ByteArray
    )

    private data class IndexRecord(
        val fileName: String,
        val sourceSizeBytes: Long,
        val sourceLastModifiedMs: Long,
        val payloadOffset: Int,
        val payloadLength: Int,
        val crc32: Int,
        val width: Int,
        val height: Int,
        val format: ThumbFormat
    )

    data class ParsedPack(
        val generatedAtMs: Long,
        val entries: Map<String, ThumbEntry>
    )

    data class LookupResult(
        val entry: ThumbEntry,
        val source: PackSource
    )

    private data class FolderKey(
        val mountId: String,
        val folderPath: String
    ) {
        fun asStringKey(): String = "$mountId::$folderPath"
    }

    private data class CachedFolderState(
        val pack: ParsedPack?,
        val source: PackSource?,
        val loadedAtMs: Long
    )

    private val folderMutexes = ConcurrentHashMap<FolderKey, Mutex>()
    private val optInLock = Any()
    private val optedInFolderOverrides = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var overridesLoaded = false

    private val memoryCache: MutableMap<FolderKey, CachedFolderState> = Collections.synchronizedMap(
        object : LinkedHashMap<FolderKey, CachedFolderState>(maxInMemoryPacks + 1, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<FolderKey, CachedFolderState>?
            ): Boolean = size > maxInMemoryPacks
        }
    )

    private val overridesFile: File
        get() = File(configDir, OPT_IN_STATE_FILE_NAME)

    suspend fun isFolderOptedInAsync(
        mountId: String,
        folderPath: String,
        globalDefaultEnabled: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        isFolderOptedIn(mountId, folderPath, globalDefaultEnabled)
    }

    fun isFolderOptedIn(
        mountId: String,
        folderPath: String,
        globalDefaultEnabled: Boolean
    ): Boolean {
        ensureOverridesLoaded()
        val key = FolderKey(mountId, normalizeFolderPath(folderPath)).asStringKey()
        return optedInFolderOverrides[key] ?: globalDefaultEnabled
    }

    suspend fun setFolderOptedInAsync(
        mountId: String,
        folderPath: String,
        enabled: Boolean
    ) = withContext(Dispatchers.IO) {
        setFolderOptedIn(mountId, folderPath, enabled)
    }

    fun setFolderOptedIn(
        mountId: String,
        folderPath: String,
        enabled: Boolean
    ) {
        ensureOverridesLoaded()
        val normPath = normalizeFolderPath(folderPath)
        val folderKey = FolderKey(mountId, normPath)
        synchronized(optInLock) {
            optedInFolderOverrides[folderKey.asStringKey()] = enabled
            persistOverridesLocked()
        }
        if (!enabled) {
            memoryCache.remove(folderKey)
        }
    }

    fun clearFolderOverride(mountId: String, folderPath: String) {
        ensureOverridesLoaded()
        val folderKey = FolderKey(mountId, normalizeFolderPath(folderPath))
        synchronized(optInLock) {
            optedInFolderOverrides.remove(folderKey.asStringKey())
            persistOverridesLocked()
        }
    }

    fun invalidateFolder(mountId: String, folderPath: String) {
        memoryCache.remove(FolderKey(mountId, normalizeFolderPath(folderPath)))
    }

    fun clearLocalFallbackCache() {
        memoryCache.clear()
        val packsDir = File(cacheDir, "packs")
        if (packsDir.exists()) {
            packsDir.listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    /**
     * Looks up [fileName] inside a folder's `.1337thumbs.pack` (preferring an existing share copy,
     * falling back to local cache). Concurrent callers for the same folder coalesce under one
     * per-folder mutex so `.1337thumbs.pack` is transferred in a single sequential read.
     */
    suspend fun lookupThumbnail(
        mountId: String,
        folderPath: String,
        fileName: String,
        expectedSizeBytes: Long,
        expectedLastModifiedMs: Long,
        shareReader: suspend (packRelativePath: String) -> ByteArray?
    ): LookupResult? = withContext(Dispatchers.IO) {
        val normFolder = normalizeFolderPath(folderPath)
        val folderKey = FolderKey(mountId, normFolder)
        val nowMs = clockMs()

        synchronized(memoryCache) {
            val cached = memoryCache[folderKey]
            if (cached != null) {
                if (cached.pack != null) {
                    val matched = findValidEntry(
                        pack = cached.pack,
                        fileName = fileName,
                        expectedSizeBytes = expectedSizeBytes,
                        expectedLastModifiedMs = expectedLastModifiedMs
                    )
                    if (matched != null) {
                        return@withContext LookupResult(matched, PackSource.MEMORY)
                    }
                    // If folder pack is still fresh, miss quickly without re-reading over SMB
                    if (nowMs - cached.loadedAtMs <= negativeCacheTtlMs) {
                        return@withContext null
                    }
                } else if (nowMs - cached.loadedAtMs <= negativeCacheTtlMs) {
                    return@withContext null
                }
            }
        }

        val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
        mutex.withLock {
            val recheckNow = clockMs()
            synchronized(memoryCache) {
                val cached = memoryCache[folderKey]
                if (cached != null) {
                    if (cached.pack != null) {
                        val matched = findValidEntry(
                            pack = cached.pack,
                            fileName = fileName,
                            expectedSizeBytes = expectedSizeBytes,
                            expectedLastModifiedMs = expectedLastModifiedMs
                        )
                        if (matched != null) {
                            return@withLock LookupResult(matched, PackSource.MEMORY)
                        }
                        if (recheckNow - cached.loadedAtMs <= negativeCacheTtlMs) {
                            return@withLock null
                        }
                    } else if (recheckNow - cached.loadedAtMs <= negativeCacheTtlMs) {
                        return@withLock null
                    }
                }
            }

            val packPath = packPathInFolder(normFolder)
            val loaded = loadPackPreferShareThenLocal(
                folderKey = folderKey,
                packPath = packPath,
                shareReader = shareReader
            )

            synchronized(memoryCache) {
                memoryCache[folderKey] = CachedFolderState(
                    pack = loaded?.first,
                    source = loaded?.second,
                    loadedAtMs = clockMs()
                )
            }

            val parsedPack = loaded?.first ?: return@withLock null
            val entry = findValidEntry(
                pack = parsedPack,
                fileName = fileName,
                expectedSizeBytes = expectedSizeBytes,
                expectedLastModifiedMs = expectedLastModifiedMs
            ) ?: return@withLock null
            LookupResult(entry, loaded.second)
        }
    }

    /**
     * Reads an existing `.1337thumbs.pack` (preferring share over local fallback) or returns empty.
     */
    suspend fun readExistingPack(
        mountId: String,
        folderPath: String,
        shareReader: suspend (packRelativePath: String) -> ByteArray?
    ): Pair<ParsedPack, PackSource>? = withContext(Dispatchers.IO) {
        val normFolder = normalizeFolderPath(folderPath)
        val folderKey = FolderKey(mountId, normFolder)
        val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
        mutex.withLock {
            loadPackPreferShareThenLocal(
                folderKey = folderKey,
                packPath = packPathInFolder(normFolder),
                shareReader = shareReader
            )
        }
    }

    /**
     * Upserts [newEntries] into the folder pack and writes it back: tries the SMB share first
     * when [writeToShare] is true, and transparently falls back to local disk cache when the share
     * is read-only, denies permission, or [writeToShare] is false.
     */
    suspend fun upsertAndPersistEntries(
        mountId: String,
        folderPath: String,
        newEntries: List<ThumbEntry>,
        writeToShare: Boolean,
        shareReader: suspend (packRelativePath: String) -> ByteArray?,
        shareWriter: suspend (packRelativePath: String, bytes: ByteArray) -> Boolean
    ): PackSource = withContext(Dispatchers.IO) {
        val normFolder = normalizeFolderPath(folderPath)
        val folderKey = FolderKey(mountId, normFolder)
        val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
        mutex.withLock {
            val packPath = packPathInFolder(normFolder)
            val existing = loadPackPreferShareThenLocal(folderKey, packPath, shareReader)?.first
            val merged = LinkedHashMap<String, ThumbEntry>()
            existing?.entries?.forEach { (name, entry) -> merged[name] = entry }
            newEntries.forEach { entry -> merged[entry.fileName] = entry }

            val nowMs = clockMs()
            val updatedPack = ParsedPack(
                generatedAtMs = nowMs,
                entries = merged
            )
            val encoded = encodePack(updatedPack)

            val savedToShare = if (writeToShare && encoded.size <= maxPackSizeBytes) {
                runCatching { shareWriter(packPath, encoded) }.getOrDefault(false)
            } else {
                false
            }

            // Always mirror locally when falling back from read-only share, or cache locally alongside share
            writeLocalFallbackBytes(folderKey, encoded)

            val source = if (savedToShare) PackSource.SHARE else PackSource.LOCAL_FALLBACK
            synchronized(memoryCache) {
                memoryCache[folderKey] = CachedFolderState(
                    pack = updatedPack,
                    source = source,
                    loadedAtMs = nowMs
                )
            }
            source
        }
    }

    private suspend fun loadPackPreferShareThenLocal(
        folderKey: FolderKey,
        packPath: String,
        shareReader: suspend (packRelativePath: String) -> ByteArray?
    ): Pair<ParsedPack, PackSource>? {
        val shareBytes = runCatching { shareReader(packPath) }.getOrNull()
        if (shareBytes != null && shareBytes.size <= maxPackSizeBytes) {
            val parsedShare = runCatching { decodePack(shareBytes) }.getOrNull()
            if (parsedShare != null) {
                return parsedShare to PackSource.SHARE
            }
        }
        val localBytes = readLocalFallbackBytes(folderKey)
        if (localBytes != null && localBytes.size <= maxPackSizeBytes) {
            val parsedLocal = runCatching { decodePack(localBytes) }.getOrNull()
            if (parsedLocal != null) {
                return parsedLocal to PackSource.LOCAL_FALLBACK
            }
        }
        return null
    }

    private fun findValidEntry(
        pack: ParsedPack,
        fileName: String,
        expectedSizeBytes: Long,
        expectedLastModifiedMs: Long
    ): ThumbEntry? {
        val entry = pack.entries[fileName] ?: return null
        if (expectedSizeBytes >= 0L && entry.sourceSizeBytes != expectedSizeBytes) {
            return null
        }
        if (expectedLastModifiedMs > 0L &&
            abs(entry.sourceLastModifiedMs - expectedLastModifiedMs) > TIMESTAMP_TOLERANCE_MS
        ) {
            return null
        }
        return entry
    }

    private fun localPackFile(folderKey: FolderKey): File {
        val dir = File(cacheDir, "packs")
        if (!dir.exists()) dir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${folderKey.mountId}::${folderKey.folderPath}".toByteArray(StandardCharsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            digest.forEach { b ->
                append(((b.toInt() shr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
        return File(dir, "$hex$PACK_FILE_NAME")
    }

    private fun readLocalFallbackBytes(folderKey: FolderKey): ByteArray? {
        val file = localPackFile(folderKey)
        if (!file.isFile || file.length() <= 0L || file.length() > maxPackSizeBytes) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    private fun writeLocalFallbackBytes(folderKey: FolderKey, bytes: ByteArray) {
        val target = localPackFile(folderKey)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            target.writeBytes(bytes)
            temp.delete()
        }
    }

    private fun ensureOverridesLoaded() {
        if (overridesLoaded) return
        synchronized(optInLock) {
            if (overridesLoaded) return
            val file = overridesFile
            if (file.isFile) {
                runCatching {
                    file.readLines(StandardCharsets.UTF_8).forEach { line ->
                        val tab = line.indexOf('\t')
                        if (tab > 0) {
                            val enabledFlag = line.substring(0, tab) == "1"
                            val encodedKey = line.substring(tab + 1)
                            val key = URLDecoder.decode(encodedKey, StandardCharsets.UTF_8.name())
                            if (key.isNotBlank()) {
                                optedInFolderOverrides[key] = enabledFlag
                            }
                        }
                    }
                }
            }
            overridesLoaded = true
        }
    }

    private fun persistOverridesLocked() {
        runCatching {
            val file = overridesFile
            file.parentFile?.mkdirs()
            val content = optedInFolderOverrides.entries
                .sortedBy { it.key }
                .joinToString("\n") { (key, enabled) ->
                    val flag = if (enabled) "1" else "0"
                    val encKey = URLEncoder.encode(key, StandardCharsets.UTF_8.name())
                    "$flag\t$encKey"
                }
            file.writeText(content, StandardCharsets.UTF_8)
        }
    }

    companion object {
        const val PACK_FILE_NAME = ".1337thumbs.pack"
        const val MAX_PACK_SIZE_BYTES = 32 * 1024 * 1024
        const val DEFAULT_NEGATIVE_CACHE_TTL_MS = 10_000L
        private const val OPT_IN_STATE_FILE_NAME = "enabled_folders.json"
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L
        private val MAGIC_BYTES = "1337TPK1".toByteArray(StandardCharsets.US_ASCII)
        private const val FORMAT_VERSION = 1

        fun normalizeFolderPath(folderPath: String): String {
            val clean = folderPath.replace('\\', '/').trim().trim('/')
            return if (clean.isBlank()) "/" else "/$clean"
        }

        fun packPathInFolder(folderPath: String): String {
            val norm = normalizeFolderPath(folderPath)
            return if (norm == "/") "/$PACK_FILE_NAME" else "$norm/$PACK_FILE_NAME"
        }

        fun encodePack(pack: ParsedPack): ByteArray {
            val indexOut = ByteArrayOutputStream()
            val payloadOut = ByteArrayOutputStream()
            val entries = pack.entries.values.toList()
            val records = ArrayList<IndexRecord>(entries.size)

            entries.forEach { entry ->
                val offset = payloadOut.size()
                val crc = CRC32().apply { update(entry.encodedBytes) }.value.toInt()
                payloadOut.write(entry.encodedBytes)
                records += IndexRecord(
                    fileName = entry.fileName,
                    sourceSizeBytes = entry.sourceSizeBytes,
                    sourceLastModifiedMs = entry.sourceLastModifiedMs,
                    payloadOffset = offset,
                    payloadLength = entry.encodedBytes.size,
                    crc32 = crc,
                    width = entry.width.coerceIn(0, Short.MAX_VALUE.toInt()),
                    height = entry.height.coerceIn(0, Short.MAX_VALUE.toInt()),
                    format = entry.format
                )
            }

            DataOutputStream(indexOut).use { out ->
                out.write(MAGIC_BYTES)
                out.writeInt(FORMAT_VERSION)
                out.writeInt(records.size)
                out.writeLong(pack.generatedAtMs)

                records.forEach { record ->
                    val nameBytes = record.fileName.toByteArray(StandardCharsets.UTF_8)
                    require(nameBytes.size <= 65_535) { "Entry name too long: ${record.fileName}" }
                    out.writeShort(nameBytes.size)
                    out.write(nameBytes)
                    out.writeLong(record.sourceSizeBytes)
                    out.writeLong(record.sourceLastModifiedMs)
                    out.writeInt(record.payloadOffset)
                    out.writeInt(record.payloadLength)
                    out.writeInt(record.crc32)
                    out.writeShort(record.width)
                    out.writeShort(record.height)
                    out.writeByte(record.format.code.toInt())
                }
                out.flush()
            }

            val headerAndIndex = indexOut.toByteArray()
            val blob = payloadOut.toByteArray()
            val outBytes = ByteArray(headerAndIndex.size + blob.size)
            System.arraycopy(headerAndIndex, 0, outBytes, 0, headerAndIndex.size)
            System.arraycopy(blob, 0, outBytes, headerAndIndex.size, blob.size)
            return outBytes
        }

        fun decodePack(bytes: ByteArray): ParsedPack {
            if (bytes.size >= com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec.FOOTER_SIZE_V2) {
                val footer = bytes.copyOfRange(
                    bytes.size - com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec.FOOTER_SIZE_V2,
                    bytes.size
                )
                if (com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec.isV2Footer(footer)) {
                    val v2Entries = com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec.decodeV2All(bytes)
                        ?: throw IOException("Corrupt .1337thumbs.pack v2 archive")
                    val map = LinkedHashMap<String, ThumbEntry>(v2Entries.size)
                    v2Entries.forEach { d ->
                        map[d.entry.fileName] = ThumbEntry(
                            fileName = d.entry.fileName,
                            sourceSizeBytes = d.entry.sourceSizeBytes,
                            sourceLastModifiedMs = d.entry.sourceModifiedMs,
                            width = d.entry.width,
                            height = d.entry.height,
                            format = ThumbFormat.fromCode(d.entry.format.code),
                            encodedBytes = d.encodedBytes
                        )
                    }
                    return ParsedPack(generatedAtMs = System.currentTimeMillis(), entries = map)
                }
            }
            if (bytes.size < 24 || bytes.size > MAX_PACK_SIZE_BYTES) {
                throw IOException("Invalid .1337thumbs.pack size: ${bytes.size}")
            }
            for (i in MAGIC_BYTES.indices) {
                if (bytes[i] != MAGIC_BYTES[i]) {
                    throw IOException("Invalid .1337thumbs.pack magic header")
                }
            }

            val input = bytes.inputStream()
            val data = DataInputStream(input)
            val magicSkip = ByteArray(8)
            data.readFully(magicSkip)
            val version = data.readInt()
            if (version != FORMAT_VERSION) {
                throw IOException("Unsupported .1337thumbs.pack version $version")
            }
            val count = data.readInt()
            if (count < 0 || count > 200_000) {
                throw IOException("Corrupt .1337thumbs.pack entry count: $count")
            }
            val generatedAtMs = data.readLong()

            val records = ArrayList<IndexRecord>(count)
            repeat(count) {
                val nameLen = data.readUnsignedShort()
                if (nameLen <= 0 || nameLen > 4096) {
                    throw IOException("Invalid .1337thumbs.pack entry name length: $nameLen")
                }
                val nameBytes = ByteArray(nameLen)
                data.readFully(nameBytes)
                val fileName = String(nameBytes, StandardCharsets.UTF_8)
                val sourceSize = data.readLong()
                val sourceMtime = data.readLong()
                val payloadOffset = data.readInt()
                val payloadLen = data.readInt()
                val crc32 = data.readInt()
                val width = data.readUnsignedShort()
                val height = data.readUnsignedShort()
                val formatCode = data.readByte()

                records += IndexRecord(
                    fileName = fileName,
                    sourceSizeBytes = sourceSize,
                    sourceLastModifiedMs = sourceMtime,
                    payloadOffset = payloadOffset,
                    payloadLength = payloadLen,
                    crc32 = crc32,
                    width = width,
                    height = height,
                    format = ThumbFormat.fromCode(formatCode)
                )
            }

            val payloadStart = bytes.size - input.available()
            val result = LinkedHashMap<String, ThumbEntry>(records.size)
            records.forEach { rec ->
                if (rec.payloadOffset < 0 || rec.payloadLength <= 0) {
                    return@forEach
                }
                val absStart = payloadStart + rec.payloadOffset
                val absEnd = absStart + rec.payloadLength
                if (absStart < payloadStart || absEnd > bytes.size) {
                    return@forEach
                }
                val slice = bytes.copyOfRange(absStart, absEnd)
                val actualCrc = CRC32().apply { update(slice) }.value.toInt()
                if (actualCrc != rec.crc32) {
                    return@forEach
                }
                result[rec.fileName] = ThumbEntry(
                    fileName = rec.fileName,
                    sourceSizeBytes = rec.sourceSizeBytes,
                    sourceLastModifiedMs = rec.sourceLastModifiedMs,
                    width = rec.width,
                    height = rec.height,
                    format = rec.format,
                    encodedBytes = slice
                )
            }

            return ParsedPack(
                generatedAtMs = generatedAtMs,
                entries = result
            )
        }

        /**
         * Encodes downscaled WebP/JPEG thumbnail bytes from an image byte payload on Android; returns
         * `null` on unsupported codecs or JVM unit-test environments without Android bitmap decoding.
         */
        fun encodeImageThumbnailBytes(
            sourceBytes: ByteArray,
            fileName: String,
            sourceSizeBytes: Long,
            sourceLastModifiedMs: Long,
            maxEdgePx: Int = 320
        ): ThumbEntry? {
            if (sourceBytes.isEmpty()) return null
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var sampleSize = 1
            while (max(srcW / sampleSize, srcH / sampleSize) > maxEdgePx * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize; inPreferredConfig = Bitmap.Config.RGB_565 }
            val decoded = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, decodeOpts)
                ?: return null
            var scaled: Bitmap? = null
            try {
                val maxSide = max(decoded.width, decoded.height)
                val targetBitmap = if (maxSide > maxEdgePx) {
                    val scale = maxEdgePx.toFloat() / maxSide.toFloat()
                    val dstW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                    val dstH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also { scaled = it }
                } else {
                    decoded
                }
                val out = ByteArrayOutputStream()
                val compressFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                if (!targetBitmap.compress(compressFormat, 78, out)) {
                    out.reset()
                    if (!targetBitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)) {
                        return null
                    }
                    return ThumbEntry(
                        fileName = fileName,
                        sourceSizeBytes = sourceSizeBytes,
                        sourceLastModifiedMs = sourceLastModifiedMs,
                        width = targetBitmap.width,
                        height = targetBitmap.height,
                        format = ThumbFormat.JPEG,
                        encodedBytes = out.toByteArray()
                    )
                }
                return ThumbEntry(
                    fileName = fileName,
                    sourceSizeBytes = sourceSizeBytes,
                    sourceLastModifiedMs = sourceLastModifiedMs,
                    width = targetBitmap.width,
                    height = targetBitmap.height,
                    format = ThumbFormat.WEBP,
                    encodedBytes = out.toByteArray()
                )
            } finally {
                if (scaled != null && scaled !== decoded) {
                    scaled?.recycle()
                }
                decoded.recycle()
            }
        }
    }
}
