package com.danielsapps.suite1337.core.ai.tagging

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class LibraryAutoTagCheckpoint(
    val batchId: String,
    val totalDiscovered: Int = 0,
    val taggedCount: Int = 0,
    val skippedPrivateCount: Int = 0,
    val failedCount: Int = 0,
    val updatedAtMs: Long = 0L,
    val completedUris: Set<String> = emptySet()
)

/**
 * Pure-JVM crash-resumable checkpoint store for whole-library auto-tagging batches.
 *
 * Uses an atomic `.tmp` rename for `<batchId>.meta` and an append-only UTF-8 URI log
 * `<batchId>.done.log` so long-running jobs resume smoothly across WorkManager preemption,
 * OS memory trim events, or Android 15/16 FGS budget checkpoints without duplicating Room rows.
 */
class LibraryAutoTagCheckpointStore(
    private val rootDir: File
) {
    private val lock = Any()

    private fun safeId(batchId: String): String =
        batchId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }

    private fun metaFile(batchId: String): File = File(rootDir, "${safeId(batchId)}.meta")
    private fun metaTempFile(batchId: String): File = File(rootDir, "${safeId(batchId)}.meta.tmp")
    private fun doneLogFile(batchId: String): File = File(rootDir, "${safeId(batchId)}.done.log")

    fun load(batchId: String): LibraryAutoTagCheckpoint? = synchronized(lock) {
        val meta = metaFile(batchId)
        val log = doneLogFile(batchId)
        if (!meta.exists() && !log.exists()) return@synchronized null

        val map = HashMap<String, String>()
        if (meta.exists()) {
            runCatching {
                meta.readLines(StandardCharsets.UTF_8).forEach { line ->
                    val sep = line.indexOf('=')
                    if (sep > 0) {
                        val key = line.substring(0, sep).trim()
                        val value = line.substring(sep + 1)
                        map[key] = decode(value)
                    }
                }
            }
        }

        val completed = HashSet<String>()
        if (log.exists()) {
            runCatching {
                log.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                    lines.forEach { raw ->
                        val trimmed = raw.trim()
                        if (trimmed.isNotEmpty()) {
                            completed.add(decode(trimmed))
                        }
                    }
                }
            }
        }

        LibraryAutoTagCheckpoint(
            batchId = map["batchId"] ?: batchId,
            totalDiscovered = map["totalDiscovered"]?.toIntOrNull() ?: 0,
            taggedCount = map["taggedCount"]?.toIntOrNull() ?: 0,
            skippedPrivateCount = map["skippedPrivateCount"]?.toIntOrNull() ?: 0,
            failedCount = map["failedCount"]?.toIntOrNull() ?: 0,
            updatedAtMs = map["updatedAtMs"]?.toLongOrNull() ?: 0L,
            completedUris = completed
        )
    }

    fun saveHeader(
        batchId: String,
        totalDiscovered: Int,
        taggedCount: Int,
        skippedPrivateCount: Int,
        failedCount: Int,
        updatedAtMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        ensureDir()
        writeMetaAtomic(
            batchId = batchId,
            totalDiscovered = totalDiscovered,
            taggedCount = taggedCount,
            skippedPrivateCount = skippedPrivateCount,
            failedCount = failedCount,
            updatedAtMs = updatedAtMs
        )
    }

    fun appendCompletedBatch(
        batchId: String,
        processedUris: Collection<String>,
        totalDiscovered: Int,
        taggedCount: Int,
        skippedPrivateCount: Int,
        failedCount: Int,
        updatedAtMs: Long = System.currentTimeMillis()
    ) = synchronized(lock) {
        ensureDir()
        if (processedUris.isNotEmpty()) {
            val log = doneLogFile(batchId)
            BufferedWriter(OutputStreamWriter(FileOutputStream(log, true), StandardCharsets.UTF_8)).use { writer ->
                for (uri in processedUris) {
                    if (uri.isNotBlank()) {
                        writer.write(encode(uri))
                        writer.newLine()
                    }
                }
                writer.flush()
            }
        }
        writeMetaAtomic(
            batchId = batchId,
            totalDiscovered = totalDiscovered,
            taggedCount = taggedCount,
            skippedPrivateCount = skippedPrivateCount,
            failedCount = failedCount,
            updatedAtMs = updatedAtMs
        )
    }

    fun delete(batchId: String) = synchronized(lock) {
        runCatching { metaTempFile(batchId).delete() }
        runCatching { metaFile(batchId).delete() }
        runCatching { doneLogFile(batchId).delete() }
    }

    private fun ensureDir() {
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
    }

    private fun writeMetaAtomic(
        batchId: String,
        totalDiscovered: Int,
        taggedCount: Int,
        skippedPrivateCount: Int,
        failedCount: Int,
        updatedAtMs: Long
    ) {
        val target = metaFile(batchId)
        val tmp = metaTempFile(batchId)
        val content = buildString {
            append("batchId=").append(encode(batchId)).append('\n')
            append("totalDiscovered=").append(totalDiscovered).append('\n')
            append("taggedCount=").append(taggedCount).append('\n')
            append("skippedPrivateCount=").append(skippedPrivateCount).append('\n')
            append("failedCount=").append(failedCount).append('\n')
            append("updatedAtMs=").append(updatedAtMs).append('\n')
        }
        tmp.writeText(content, StandardCharsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, StandardCharsets.UTF_8)
            runCatching { tmp.delete() }
        }
    }

    private fun encode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name())

    private fun decode(encoded: String): String =
        runCatching { URLDecoder.decode(encoded, StandardCharsets.UTF_8.name()) }.getOrDefault(encoded)
}
