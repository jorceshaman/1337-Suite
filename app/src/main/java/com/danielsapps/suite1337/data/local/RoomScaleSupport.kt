package com.danielsapps.suite1337.data.local

import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

/**
 * Helpers for safely chunking SQLite `IN (:ids)` queries and bulk Room write transactions
 * well below Android SQLite's 999 bind-variable limit on API 29+.
 */
object RoomBatchChunker {
    const val SQLITE_SAFE_CHUNK_SIZE = 450

    suspend fun <T> forEachChunk(
        items: Collection<T>,
        chunkSize: Int = SQLITE_SAFE_CHUNK_SIZE,
        block: suspend (List<T>) -> Unit
    ) {
        if (items.isEmpty()) return
        val safeSize = chunkSize.coerceIn(1, SQLITE_SAFE_CHUNK_SIZE)
        if (items.size <= safeSize && items is List<T>) {
            block(items)
            return
        }
        val buffer = ArrayList<T>(safeSize)
        for (item in items) {
            buffer.add(item)
            if (buffer.size >= safeSize) {
                block(buffer)
                buffer.clear()
            }
        }
        if (buffer.isNotEmpty()) {
            block(buffer)
        }
    }

    suspend fun <T, R> flatMapChunks(
        items: Collection<T>,
        chunkSize: Int = SQLITE_SAFE_CHUNK_SIZE,
        block: suspend (List<T>) -> List<R>
    ): List<R> {
        if (items.isEmpty()) return emptyList()
        val safeSize = chunkSize.coerceIn(1, SQLITE_SAFE_CHUNK_SIZE)
        if (items.size <= safeSize && items is List<T>) {
            return block(items)
        }
        val out = ArrayList<R>(items.size)
        forEachChunk(items, safeSize) { chunk ->
            out.addAll(block(chunk))
        }
        return out
    }
}

/**
 * Spills oversized Room TEXT payloads (60k-item URI lists, serialized batch specs, OCR dumps)
 * into app-private files so SQLite rows never approach Android's 2 MB `CursorWindow` ceiling.
 */
object ExternalPayloadSpillStore {
    const val FILE_POINTER_PREFIX = "@file:"
    const val INLINE_CHAR_LIMIT = 8_192

    fun writeOrInline(
        dir: File,
        fileStem: String,
        payload: String,
        maxInlineChars: Int = INLINE_CHAR_LIMIT
    ): String {
        if (payload.length <= maxInlineChars) return payload
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80).ifBlank {
            UUID.randomUUID().toString()
        }
        val target = File(dir, "$safeStem.txt")
        val tmp = File(dir, "$safeStem.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(payload, StandardCharsets.UTF_8)
            if (target.exists()) {
                target.delete()
            }
            if (!tmp.renameTo(target)) {
                target.writeText(payload, StandardCharsets.UTF_8)
                tmp.delete()
            }
            return "$FILE_POINTER_PREFIX${target.absolutePath}"
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun readPayload(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        if (!stored.startsWith(FILE_POINTER_PREFIX)) return stored
        val path = stored.removePrefix(FILE_POINTER_PREFIX)
        if (path.isBlank()) return ""
        return runCatching {
            val file = File(path)
            if (file.exists() && file.isFile) file.readText(StandardCharsets.UTF_8) else ""
        }.getOrDefault("")
    }

    fun isSpilled(stored: String?): Boolean =
        stored != null && stored.startsWith(FILE_POINTER_PREFIX)

    fun deleteIfSpilled(stored: String?) {
        if (stored == null || !stored.startsWith(FILE_POINTER_PREFIX)) return
        val path = stored.removePrefix(FILE_POINTER_PREFIX)
        if (path.isNotBlank()) {
            runCatching { File(path).delete() }
        }
    }
}
