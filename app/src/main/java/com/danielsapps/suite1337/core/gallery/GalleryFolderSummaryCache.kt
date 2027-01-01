package com.danielsapps.suite1337.core.gallery

import android.net.Uri
import java.io.File
import java.util.UUID

/**
 * Lightweight, pure-Kotlin JSON snapshot cache for top-level Gallery album cards persisted at
 * `filesDir/gallery_folders_snapshot.json` for instant (< 100 ms) cold-start first paint.
 *
 * Uses a self-contained RFC-8259 JSON codec (zero `org.json` dependency) and an injectable
 * [uriParser] so pure-JVM unit tests run cleanly without Android stubs.
 */
class GalleryFolderSummaryCache(
    private val snapshotFile: File,
    private val uriParser: (String) -> Uri = { Uri.parse(it) }
) {
    @Volatile
    private var lastSavedSignature: Int? = null

    fun load(): List<GalleryFolder> {
        if (!snapshotFile.isFile || snapshotFile.length() <= 0L) return emptyList()
        val raw = runCatching { snapshotFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return decode(raw, uriParser)
    }

    fun save(folders: List<GalleryFolder>) {
        val eligible = folders.filter { folder ->
            !folder.isHiddenFolder &&
                !folder.isVirtualFavorites &&
                !folder.isRollupParent &&
                !folder.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                !FolderRollup.isRollupId(folder.bucketId)
        }
        val encoded = encode(eligible)
        val sig = encoded.hashCode()
        if (lastSavedSignature == sig && snapshotFile.isFile) return
        runCatching {
            val parent = snapshotFile.parentFile ?: return@runCatching
            if (!parent.exists()) parent.mkdirs()
            val tmp = File(parent, "${snapshotFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
            try {
                tmp.writeText(encoded, Charsets.UTF_8)
                if (!tmp.renameTo(snapshotFile)) {
                    snapshotFile.writeText(encoded, Charsets.UTF_8)
                }
                lastSavedSignature = sig
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "gallery_folders_snapshot.json"
        private const val SNAPSHOT_VERSION = 1

        /**
         * Preserves existing object references for unchanged buckets so Compose skips re-binding
         * untouched album cards when the background MediaStore refresh finishes.
         */
        fun mergeUnchangedBuckets(
            previous: List<GalleryFolder>,
            fresh: List<GalleryFolder>
        ): List<GalleryFolder> {
            if (previous.isEmpty()) return fresh
            val prevById = previous.associateBy { it.bucketId }
            var anyChanged = previous.size != fresh.size
            val merged = fresh.mapIndexed { idx, candidate ->
                val old = prevById[candidate.bucketId]
                if (old != null && isEquivalentBucket(old, candidate)) {
                    if (previous.getOrNull(idx)?.bucketId != old.bucketId) anyChanged = true
                    old
                } else {
                    anyChanged = true
                    candidate
                }
            }
            return if (anyChanged) merged else previous
        }

        private fun isEquivalentBucket(a: GalleryFolder, b: GalleryFolder): Boolean =
            a.bucketId == b.bucketId &&
                a.displayName == b.displayName &&
                a.relativePath == b.relativePath &&
                a.coverUri.toString() == b.coverUri.toString() &&
                a.coverIsVideo == b.coverIsVideo &&
                a.itemCount == b.itemCount &&
                a.effectiveLatestModifiedMs == b.effectiveLatestModifiedMs &&
                a.totalSizeBytes == b.totalSizeBytes &&
                a.mediaTag == b.mediaTag &&
                a.isManualTag == b.isManualTag &&
                a.mediaTags == b.mediaTags &&
                a.isPinned == b.isPinned &&
                a.isProtected == b.isProtected &&
                a.hasCustomCover == b.hasCustomCover &&
                a.categoryType == b.categoryType &&
                a.isManualCategory == b.isManualCategory

        internal fun encode(folders: List<GalleryFolder>): String {
            val sb = StringBuilder(256 + folders.size * 180)
            sb.append("{\"version\":").append(SNAPSHOT_VERSION).append(",\"folders\":[")
            folders.forEachIndexed { index, f ->
                if (index > 0) sb.append(',')
                sb.append('{')
                appendJsonField(sb, "bucketId", f.bucketId, first = true)
                appendJsonField(sb, "folderPath", f.relativePath)
                appendJsonField(sb, "displayName", f.displayName)
                appendJsonField(sb, "coverUri", f.coverUri.toString())
                appendJsonBool(sb, "coverIsVideo", f.coverIsVideo)
                appendJsonNumber(sb, "mediaCount", f.itemCount.toLong())
                appendJsonField(sb, "classifiedType", f.mediaTag.name)
                appendJsonNumber(sb, "latestModifiedMs", f.effectiveLatestModifiedMs)
                appendJsonNumber(sb, "totalSizeBytes", f.totalSizeBytes)
                appendJsonBool(sb, "isManualTag", f.isManualTag)
                appendJsonField(sb, "mediaTags", f.effectiveTags.joinToString(",") { it.name })
                appendJsonBool(sb, "isPinned", f.isPinned)
                appendJsonBool(sb, "isProtected", f.isProtected)
                appendJsonBool(sb, "hasCustomCover", f.hasCustomCover)
                appendJsonField(sb, "categoryType", f.categoryType.name)
                appendJsonBool(sb, "isManualCategory", f.isManualCategory)
                sb.append('}')
            }
            sb.append("]}")
            return sb.toString()
        }

        internal fun decode(raw: String, uriParser: (String) -> Uri): List<GalleryFolder> {
            return runCatching {
                val root = MiniJsonReader(raw).parseValue() as? Map<*, *> ?: return emptyList()
                val version = (root["version"] as? Number)?.toInt() ?: SNAPSHOT_VERSION
                if (version != SNAPSHOT_VERSION) return emptyList()
                val arr = root["folders"] as? List<*> ?: return emptyList()
                arr.mapNotNull { entry ->
                    val obj = entry as? Map<*, *> ?: return@mapNotNull null
                    val bucketId = obj["bucketId"] as? String ?: return@mapNotNull null
                    if (bucketId.isBlank()) return@mapNotNull null
                    val coverUriStr = obj["coverUri"] as? String ?: return@mapNotNull null
                    val coverUri = runCatching { uriParser(coverUriStr) }.getOrNull() ?: return@mapNotNull null
                    val tagName = obj["classifiedType"] as? String
                    val mediaTag = runCatching {
                        if (tagName.isNullOrBlank()) FolderMediaTag.MIXED else FolderMediaTag.valueOf(tagName)
                    }.getOrDefault(FolderMediaTag.MIXED)
                    val tagSet = (obj["mediaTags"] as? String)
                        ?.split(',')
                        ?.mapNotNull { token ->
                            val clean = token.trim()
                            if (clean.isEmpty()) null
                            else runCatching { FolderMediaTag.valueOf(clean) }.getOrNull()
                        }
                        ?.toSet()
                        ?.takeIf { it.isNotEmpty() }
                        ?: setOf(mediaTag)
                    val catName = obj["categoryType"] as? String
                    val category = runCatching {
                        if (catName.isNullOrBlank()) FolderMediaClassifier.categoryFromTag(mediaTag)
                        else FolderCategoryType.valueOf(catName)
                    }.getOrDefault(FolderMediaClassifier.categoryFromTag(mediaTag))
                    val latestMs = ((obj["latestModifiedMs"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                    val totalSizeBytes = ((obj["totalSizeBytes"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                    val mediaCount = ((obj["mediaCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                    if (mediaCount <= 0) return@mapNotNull null
                    GalleryFolder(
                        bucketId = bucketId,
                        displayName = (obj["displayName"] as? String).orEmpty(),
                        relativePath = (obj["folderPath"] as? String).orEmpty(),
                        coverUri = coverUri,
                        coverIsVideo = obj["coverIsVideo"] as? Boolean ?: false,
                        itemCount = mediaCount,
                        latestModifiedSec = latestMs / 1_000L,
                        isHiddenFolder = false,
                        mediaTag = mediaTag,
                        isManualTag = obj["isManualTag"] as? Boolean ?: false,
                        mediaTags = tagSet,
                        isPinned = obj["isPinned"] as? Boolean ?: false,
                        isProtected = obj["isProtected"] as? Boolean ?: false,
                        isVirtualFavorites = false,
                        hasCustomCover = obj["hasCustomCover"] as? Boolean ?: false,
                        hasNomedia = false,
                        categoryType = category,
                        isManualCategory = obj["isManualCategory"] as? Boolean ?: false,
                        totalSizeBytes = totalSizeBytes,
                        latestModifiedMs = latestMs
                    )
                }
            }.getOrDefault(emptyList())
        }

        private fun appendJsonField(sb: StringBuilder, key: String, value: String, first: Boolean = false) {
            if (!first) sb.append(',')
            sb.append('"')
            appendEscaped(sb, key)
            sb.append("\":\"")
            appendEscaped(sb, value)
            sb.append('"')
        }

        private fun appendJsonNumber(sb: StringBuilder, key: String, value: Long) {
            sb.append(",\"")
            appendEscaped(sb, key)
            sb.append("\":").append(value)
        }

        private fun appendJsonBool(sb: StringBuilder, key: String, value: Boolean) {
            sb.append(",\"")
            appendEscaped(sb, key)
            sb.append("\":").append(value)
        }

        private fun appendEscaped(sb: StringBuilder, value: String) {
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch < ' ') {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
    }

    private class MiniJsonReader(private val input: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) return null
            return when (input[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected JSON token at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < input.length && input[pos] == '}') {
                pos++
                return map
            }
            while (pos < input.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                require(pos < input.length && input[pos] == ':') { "Expected ':' at $pos" }
                pos++
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                if (pos >= input.length) break
                when (input[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
            error("Unterminated JSON object")
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < input.length && input[pos] == ']') {
                pos++
                return list
            }
            while (pos < input.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos >= input.length) break
                when (input[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
            error("Unterminated JSON array")
        }

        private fun parseString(): String {
            require(pos < input.length && input[pos] == '"') { "Expected '\"' at $pos" }
            pos++
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\' && pos < input.length) {
                    when (val esc = input[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            require(pos + 4 <= input.length) { "Truncated unicode escape at $pos" }
                            val code = input.substring(pos, pos + 4).toInt(16)
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (input[pos] == '-') pos++
            while (pos < input.length && input[pos].isDigit()) pos++
            var isFloat = false
            if (pos < input.length && input[pos] == '.') {
                isFloat = true
                pos++
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            val token = input.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun expectLiteral(lit: String, value: Any?): Any? {
            require(input.startsWith(lit, pos)) { "Expected $lit at $pos" }
            pos += lit.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }
    }
}
